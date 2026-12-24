package dev.nuvioremote.party

import android.content.Context
import android.os.SystemClock
import dadb.AdbShellPacket
import dadb.AdbShellStream
import dadb.Dadb
import dev.nuvioremote.TvLink
import dev.nuvioremote.agent.TvAgent
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * One TV in the watch party: an ADB connection of its own, and the sync helper ([TvAgent]) running on the TV over it.
 *
 * The helper comes from this app's own APK, pushed once to the TV's /data/local/tmp (again after an update) and started
 * with app_process. With it ([precise]) positions are exact and seeks and speed changes go straight to the player's
 * media session. Without it (Android 9 or older, or it didn't start), positions come from `dumpsys media_session` and
 * only play and pause can be sent, as keys.
 */
class PartyLink(context: Context, override val host: String) : TvControl {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connLock = Mutex()
    private val helperLock = Mutex()
    @Volatile private var dadb: Dadb? = null
    @Volatile private var helper: AdbShellStream? = null
    private var reader: Job? = null
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val ids = AtomicInteger()
    private var misses = 0
    private var lastStart = 0L
    @Volatile private var lastDumpsys = 0L

    /** The helper runs: exact positions, seeks and speed. */
    override val precise: Boolean get() = helper != null

    /** Why the helper isn't running, if it isn't. */
    @Volatile override var helperNote: String? = null
        private set

    /** Waiting for the TV to answer the first time (it may be asking "Allow USB debugging?"). */
    @Volatile var connecting = false
        private set

    // MARK: Connection

    private suspend fun conn(): Dadb = connLock.withLock {
        dadb?.let { return@withLock it }
        connecting = true
        try {
            val d = Dadb.create(host.trim(), TvLink.PORT, TvLink.keyPair(app))
            io(TvLink.TIMEOUT_MS, onTimeout = { runCatching { d.close() } }) { d.shell("echo ok") }
            dadb = d
            d
        } catch (e: IOException) {
            throw IOException("Can't reach the TV. Is it on, with USB debugging allowed for this phone?", e)
        } finally {
            connecting = false
        }
    }

    override suspend fun connect() {
        conn()
    }

    /** A shell command on the TV. A failure drops the connection (the next call makes a new one). */
    suspend fun shell(command: String, timeoutMs: Long = 15_000): String {
        val d = conn()
        return try {
            io(timeoutMs) { d.shell(command).allOutput }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            drop()
            throw IOException("The TV didn't answer.", e)
        }
    }

    /** The apps that can be opened. */
    suspend fun installed(): Set<String> = Wire.parsePackages(shell(Wire.LIST_APPS, 20_000))

    // MARK: The helper

    /** Pushes and starts the helper if it isn't running. True when it runs. Tried at most every 20 s. */
    suspend fun startHelper(): Boolean = helperLock.withLock {
        if (helper != null) return@withLock true
        val now = SystemClock.elapsedRealtime()
        if (now - lastStart < 20_000 && lastStart != 0L) return@withLock false
        lastStart = now
        val d = conn()
        try {
            val apk = File(app.applicationInfo.sourceDir)
            val stamp = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            val remote = "/data/local/tmp/nuvio-remote-$stamp.apk"
            // One push at a time per TV (a party and the remote's time line each have a connection to it).
            pushLock(host).withLock {
                val there = io(10_000) { d.shell("ls $remote 2>/dev/null").output.trim() }
                if (there != remote) {
                    // Older versions' copies go; this one is written once.
                    io(10_000) {
                        d.shell("for f in /data/local/tmp/nuvio-remote-*.apk; do [ \"${'$'}f\" = $remote ] || rm -f \"${'$'}f\"; done")
                    }
                    io(180_000) { d.push(apk, remote, 420 /* 0644 */, System.currentTimeMillis()) }
                }
            }
            val stream = io(10_000) {
                d.openShell("CLASSPATH=$remote exec app_process /system/bin ${TvAgent::class.java.name}")
            }
            val ready = CompletableDeferred<String>()
            reader = scope.launch { listen(stream, ready) }
            val line = withTimeoutOrNull(25_000) { ready.await() }
            if (line == null) {
                helperNote = "The helper didn't start in time"
                runCatching { stream.close() }
                return@withLock false
            }
            val words = line.split(' ', limit = 4)          // ready <sdk> ok | ready <sdk> err <why>
            if (words.getOrNull(2) != "ok") {
                helperNote = if ((words.getOrNull(1)?.toIntOrNull() ?: 99) < 29) "Android 9 or older: basic sync"
                else "Helper: " + words.drop(2).joinToString(" ").take(120)
                runCatching { stream.close() }
                return@withLock false
            }
            helper = stream
            helperNote = null
            misses = 0
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            helperNote = "Helper didn't start: " + (e.message ?: e.javaClass.simpleName).take(120)
            false
        }
    }

    /** The helper's output, line by line: the first is `ready …`, then `<id> <answer>`. */
    private fun listen(stream: AdbShellStream, ready: CompletableDeferred<String>) {
        val out = StringBuilder()
        val err = StringBuilder()
        try {
            loop@ while (true) {
                when (val p = stream.read()) {
                    is AdbShellPacket.StdOut -> {
                        out.append(String(p.payload))
                        while (true) {
                            val nl = out.indexOf("\n")
                            if (nl < 0) break
                            val line = out.substring(0, nl).trim()
                            out.delete(0, nl + 1)
                            if (line.startsWith("ready ")) ready.complete(line)
                            else {
                                val sp = line.indexOf(' ')
                                val id = if (sp > 0) line.substring(0, sp).toIntOrNull() else null
                                if (id != null) pending.remove(id)?.complete(line.substring(sp + 1))
                            }
                        }
                    }
                    is AdbShellPacket.StdError -> {
                        err.append(String(p.payload))
                        if (err.length > 600) err.delete(0, err.length - 600)
                    }
                    is AdbShellPacket.Exit -> break@loop
                }
            }
        } catch (_: Exception) {
        }
        if (helper === stream) helper = null
        val why = err.toString().lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        ready.completeExceptionally(IOException(if (why.isEmpty()) "The helper stopped." else "The helper stopped: $why"))
        for (id in pending.keys.toList()) pending.remove(id)?.completeExceptionally(IOException("The helper stopped."))
    }

    /** The app manager: an app's name, version and picture, from the helper (see TvAgent's `app`). */
    suspend fun appInfo(pkg: String): String? = ask("app $pkg", 8_000)

    /** A question to the helper; null if it isn't running or doesn't answer in time (twice: it's restarted). */
    private suspend fun ask(command: String, timeoutMs: Long = 3_000): String? {
        val s = helper ?: return null
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<String>()
        pending[id] = answer
        return try {
            io(3_000) { synchronized(s) { s.write("$id $command\n") } }
            withTimeout(timeoutMs) { answer.await() }.also { misses = 0 }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            if (++misses >= 2) stopHelper()
            null
        } catch (e: CancellationException) {
            pending.remove(id)
            throw e
        } catch (e: Exception) {
            pending.remove(id)
            if (helper === s) stopHelper()
            null
        }
    }

    private fun stopHelper() {
        val s = helper ?: return
        helper = null
        runCatching { s.close() }
    }

    // MARK: The player

    /**
     * Where [pkg]'s player is (`*`: whichever is playing). A None reading when there's no such session; null when
     * the TV can't be reached.
     */
    override suspend fun read(pkg: String): Reading? {
        if (helper == null && helperNote == null) {
            try {
                startHelper()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null
            }
        }
        if (helper != null) {
            val t0 = SystemClock.elapsedRealtime()
            val a = ask("state $pkg")
            val t1 = SystemClock.elapsedRealtime()
            if (a != null && a.startsWith("st ")) return Wire.parseState(a, (t0 + t1) / 2)
            // "none": the helper sees no session of that player. Rare, but some players register theirs where the
            // helper can't list it (another user profile): dumpsys sees them all.
            if (a != null && SystemClock.elapsedRealtime() - lastDumpsys < 5_000) return none(pkg, (t0 + t1) / 2)
        }
        val t0 = SystemClock.elapsedRealtime()
        lastDumpsys = t0
        val out = try {
            shell("cat /proc/uptime; dumpsys media_session", 8_000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        // The uptime is read first, a moment after the command leaves.
        return Wire.parseDumpsys(out, pkg, t0 + 40) ?: none(pkg, t0 + 40)
    }

    private fun none(pkg: String, at: Long) = Reading(pkg, Play.None, -1L, 0f, 0L, "", at, session = false)

    override suspend fun play(pkg: String): Boolean = ask("play $pkg") == "ok" || key(KEY_PLAY)

    override suspend fun pause(pkg: String): Boolean = ask("pause $pkg") == "ok" || key(KEY_PAUSE)

    /**
     * Pauses first, so Nuvio keeps the spot. A player that was handed a link is closed (what was behind it shows);
     * anything else goes to the home screen.
     */
    override suspend fun stop(pkg: String): Boolean {
        val p = if (pkg != "*") pkg else read("*")?.takeIf { it.session }?.pkg.orEmpty()
        if (p.isNotEmpty() && p != "*") {
            pause(p)
            delay(700)
        }
        return try {
            shell("input keyevent $KEY_STOP; " + if (Wire.urlPlayers.any { it.pkg == p }) "am force-stop $p" else "input keyevent $KEY_HOME")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Exact seek; false without the helper. */
    override suspend fun seek(pkg: String, positionMs: Long): Boolean = ask("seek $pkg ${positionMs.coerceAtLeast(0L)}") == "ok"

    /** Playback speed; false when the TV can't (no helper, or Android 9). */
    override suspend fun speed(pkg: String, rate: Float): Boolean = ask("speed $pkg $rate") == "ok"

    @Volatile private var silent = false

    /** A box is silent or not. Without the helper only the mute key is left, which flips: pressed only for a change. */
    override suspend fun level(percent: Int): Boolean {
        val off = percent < 50
        val a = ask("mute ${if (off) 1 else 0}")
        val done = a == "ok" || a == "unsure" || (a == null && (off == silent || key(KEY_MUTE)))
        if (done) silent = off
        return done
    }

    override suspend fun volume(up: Boolean): Boolean = key(if (up) KEY_LOUDER else KEY_QUIETER)

    private suspend fun key(code: Int): Boolean = try {
        shell("input keyevent $code", 8_000)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    // MARK: Plumbing

    private fun drop() {
        stopHelper()
        val d = dadb
        dadb = null
        runCatching { d?.close() }
    }

    /** Hangs up: the helper sees the end of its input and quits. Network work, so off the caller's thread. */
    override fun close() {
        scope.launch {
            drop()
            scope.cancel()
        }
    }

    /** Blocking ADB work off the caller's thread, given up after [timeoutMs] (then [onTimeout], to unblock it). */
    private suspend fun <T> io(timeoutMs: Long, onTimeout: () -> Unit = {}, block: () -> T): T {
        val work = scope.async { block() }
        return try {
            withTimeout(timeoutMs) { work.await() }
        } catch (e: TimeoutCancellationException) {
            onTimeout()
            work.cancel()
            throw IOException("The TV didn't answer in time.")
        }
    }

    private companion object {
        const val KEY_PLAY = 126      // KEYCODE_MEDIA_PLAY: plays, never toggles
        const val KEY_PAUSE = 127     // KEYCODE_MEDIA_PAUSE
        const val KEY_STOP = 86
        const val KEY_HOME = 3
        const val KEY_LOUDER = 24
        const val KEY_QUIETER = 25
        const val KEY_MUTE = 164

        private val pushLocks = HashMap<String, Mutex>()
        fun pushLock(host: String): Mutex = synchronized(pushLocks) { pushLocks.getOrPut(host.trim()) { Mutex() } }
    }
}
