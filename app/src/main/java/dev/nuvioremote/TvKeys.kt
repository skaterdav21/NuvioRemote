package dev.nuvioremote

import android.content.Context
import android.view.KeyEvent
import dadb.Dadb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import dev.nuvioremote.sync.Wire

/**
 * The remote's buttons: key presses on the TV (`input keyevent`), sent in order over one ADB connection that stays
 * open, so a press costs a shell call and not a handshake. Used by the in-app remote and the notification alike.
 *
 * Nuvio's player takes the media keys: play/pause toggles, fast forward / rewind seek, and D-pad left/right scrub
 * while its controls are hidden.
 */
object TvKeys {
    const val UP = KeyEvent.KEYCODE_DPAD_UP
    const val DOWN = KeyEvent.KEYCODE_DPAD_DOWN
    const val LEFT = KeyEvent.KEYCODE_DPAD_LEFT
    const val RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT
    const val OK = KeyEvent.KEYCODE_DPAD_CENTER
    const val BACK = KeyEvent.KEYCODE_BACK
    const val HOME = KeyEvent.KEYCODE_HOME
    const val PLAY_PAUSE = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    const val FAST_FORWARD = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
    const val REWIND = KeyEvent.KEYCODE_MEDIA_REWIND
    const val VOLUME_UP = KeyEvent.KEYCODE_VOLUME_UP
    const val VOLUME_DOWN = KeyEvent.KEYCODE_VOLUME_DOWN
    const val MUTE = KeyEvent.KEYCODE_VOLUME_MUTE

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var conn: Dadb? = null
    private var connHost: String? = null

    /** Held buttons repeat; if the TV falls behind, extra presses are dropped rather than piling up. */
    private val presses = Channel<Pair<String, Int>>(capacity = 3, onBufferOverflow = BufferOverflow.DROP_LATEST)

    /** The last failure ("Can't reach the TV"), cleared by the next press that works. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private lateinit var app: Context

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        scope.launch {
            for ((host, code) in presses) {
                try {
                    shell(host, "input keyevent $code")
                    _error.value = null
                } catch (e: Exception) {
                    _error.value = e.message ?: "Can't reach the TV."
                }
            }
        }
    }

    /** Queue a key press for the TV at [host]. Returns at once. */
    fun press(context: Context, host: String, code: Int) {
        init(context)
        if (host.isBlank()) return
        // A computer with Nuvio Desktop: its player's own commands.
        if (dev.nuvioremote.watch.Computers.isComputer(host)) {
            val pc = dev.nuvioremote.watch.Computers.fromHost(host) ?: return
            val cmd = dev.nuvioremote.watch.Computers.commandFor(code) ?: return
            scope.launch {
                runCatching { dev.nuvioremote.watch.Computers.command(pc, cmd) }
                    .onSuccess { _error.value = null }.onFailure { _error.value = "Can't reach ${pc.name}." }
            }
            return
        }
        presses.trySend(host.trim() to code)
    }

    /**
     * Whether Nuvio's player is playing, from the TV's media sessions (`dumpsys media_session`). Null when Nuvio has
     * no session (not in the player) or the TV can't be reached.
     */
    suspend fun nuvioPlaying(context: Context, host: String): Boolean? {
        init(context)
        if (host.isBlank()) return null
        dev.nuvioremote.watch.Computers.fromHost(host)?.let { pc ->
            return dev.nuvioremote.watch.Computers.state(pc)?.takeIf { it.screen == "player" }?.playing
        }
        val out = runCatching { shell(host.trim(), "dumpsys media_session") }.getOrNull() ?: return null
        val at = Wire.nuvioSessionAt(out)
        if (at < 0) return null
        val block = out.substring(at, minOf(out.length, at + 4000))
        // "state=PlaybackState {state=PLAYING(3), …" on newer Android, "state=PlaybackState {state=3, …" on older.
        val s = Regex("""state=PlaybackState \{state=(\w+)""").find(block)?.groupValues?.get(1) ?: return null
        return s.startsWith("PLAYING") || s == "3" || s.startsWith("BUFFERING") || s == "6"
    }

    /**
     * Search in Nuvio on the TV (Notflix Launcher, Nuvio Launcher, Notflix or Nuvio, whichever it has): opens its
     * Search page with [words]. Returns at once; a failure shows like a failed key press.
     */
    fun search(context: Context, host: String, words: String) {
        init(context)
        val text = words.trim()
        if (host.isBlank() || text.isEmpty()) return
        scope.launch {
            try {
                val tv = host.trim()
                val nuvio = Wire.nuvioIn(Wire.parsePackages(shell(tv, "pm list packages")))
                    ?: throw IllegalStateException("Nuvio isn't installed on that TV.")
                val out = shell(tv, TvLink.searchCommand(nuvio, text))
                if (out.contains("Error")) throw IllegalStateException(out.trim())
                _error.value = null
            } catch (e: Exception) {
                _error.value = e.message ?: "Can't reach the TV."
            }
        }
    }

    /**
     * Opens a nuvio:// link in Nuvio on the TV (Notflix Launcher first): nuvio://meta?type=movie&id=tt…,
     * nuvio://party/CODE (Watch Together), nuvio://livetv, or an addon (stremio://host/manifest.json). [onDone] gets
     * null when it opened, else why not.
     */
    fun openLink(context: Context, host: String, uri: String, onDone: (String?) -> Unit = {}) {
        init(context)
        if (host.isBlank()) return onDone("Pick your TV first.")
        dev.nuvioremote.watch.Computers.fromHost(host)?.let { pc ->
            scope.launch {
                val why = runCatching { dev.nuvioremote.watch.Computers.open(pc, uri) }.exceptionOrNull()?.let { "Can't reach ${pc.name}." }
                withContext(Dispatchers.Main) { onDone(why) }
            }
            return
        }
        scope.launch {
            val why = try {
                val tv = host.trim()
                val nuvio = Wire.nuvioIn(Wire.parsePackages(shell(tv, "pm list packages")))
                    ?: throw IllegalStateException("Nuvio isn't installed on that TV.")
                val out = shell(tv, TvLink.linkCommand(nuvio, uri))
                if (out.contains("Error")) throw IllegalStateException(out.trim())
                null
            } catch (e: Exception) {
                e.message ?: "Can't reach the TV."
            }
            withContext(Dispatchers.Main) { onDone(why) }
        }
    }

    /**
     * Types [text] into what has focus on the TV (a search box, a sign-in field), as its keyboard would. `input text`
     * takes no spaces or shell characters as-is: spaces become %s and the rest is quoted.
     */
    fun type(context: Context, host: String, text: String) {
        init(context)
        if (host.isBlank() || text.isEmpty() || dev.nuvioremote.watch.Computers.isComputer(host)) return
        scope.launch {
            try {
                for (chunk in text.chunked(40)) {
                    val arg = chunk.replace("%", "\\%").replace(" ", "%s")
                    shell(host.trim(), "input text " + "'" + arg.replace("'", "'\\''") + "'")
                }
                _error.value = null
            } catch (e: Exception) {
                _error.value = e.message ?: "Can't reach the TV."
            }
        }
    }

    /** What's on the TV's screen now, as a PNG (null when it can't be taken, e.g. a DRM-protected player). */
    suspend fun screenshot(context: Context, host: String): ByteArray? {
        init(context)
        if (host.isBlank() || dev.nuvioremote.watch.Computers.isComputer(host)) return null
        return runCatching {
            val b64 = shell(host.trim(), "screencap -p | base64 -w 0 2>/dev/null || screencap -p | base64")
                .filter { !it.isWhitespace() }
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT).takeIf { it.size > 1000 }
        }.getOrNull()
    }

    /** Runs [command] on the TV over the kept connection; reconnects once if it went stale. */
    private suspend fun shell(host: String, command: String): String = lock.withLock {
        try {
            exec(host, command)
        } catch (e: Exception) {
            drop()
            exec(host, command)
        }
    }

    private suspend fun exec(host: String, command: String): String {
        val work = scope.async {
            val d = conn?.takeIf { connHost == host }
                ?: Dadb.create(host, TvLink.PORT, TvLink.keyPair(app)).also { drop(); conn = it; connHost = host }
            d.shell(command).allOutput
        }
        return try {
            withTimeout(12_000) { work.await() }
        } catch (e: TimeoutCancellationException) {
            drop()
            work.cancel()
            throw IllegalStateException("The TV didn't answer. Is it on?")
        }
    }

    private fun drop() {
        runCatching { conn?.close() }
        conn = null
        connHost = null
    }
}
