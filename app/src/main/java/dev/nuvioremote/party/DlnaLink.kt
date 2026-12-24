package dev.nuvioremote.party

import android.os.SystemClock
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A smart TV's own player, over DLNA: the phone hands it the link (AVTransport SetAVTransportURI), then plays,
 * pauses, seeks and asks where it is about once a second. No app on the TV. It can't change speed, so the party
 * fixes drift with short pauses and jumps; positions in whole seconds are sharpened by [Dlna.Phase].
 */
class DlnaLink(override val host: String, private var location: String?) : TvControl {
    private var renderer: Dlna.Renderer? = null
    private val phase = Dlna.Phase()
    private val lock = Mutex()
    /** Seeks with ".500" milliseconds until the TV turns one down, then whole seconds. */
    @Volatile private var msSeek = true
    @Volatile private var seekWorks = true
    @Volatile var lastError: String? = null
        private set

    override val precise: Boolean get() = seekWorks
    override val helperNote: String? get() = if (seekWorks) null else "this TV's player won't jump to a spot"
    val name: String get() = renderer?.name ?: host
    val isOwn: Boolean get() = renderer?.isOwn == true
    /** "Sound here" was tapped on that iPad, tablet or PC; read once. */
    @Volatile private var soundAsked = false
    fun takeSoundAsked(): Boolean = soundAsked.also { soundAsked = false }
    /** A smart TV's own volume before it was turned down. */
    private var usual: Int? = null
    /** An iPad that was closed, put to sleep or left the party: not to be followed, and lined up again when it's back. */
    @Volatile var away = false
        private set

    /** This phone's own screen listens somewhere else after it was closed. */
    fun moved(to: String) {
        if (to == location && renderer != null) return
        location = to
        renderer = null
    }

    override suspend fun connect() {
        if (renderer != null) return
        val loc = location ?: DlnaFinder.find(host)?.location ?: throw IOException("No TV player answers at $host")
        renderer = describe(loc) ?: run {
            // The address moved (the TV got a new port after a restart): look it up again.
            val fresh = DlnaFinder.find(host)?.location ?: throw IOException("The TV at $host has no player for links")
            describe(fresh) ?: throw IOException("The TV at $host has no player for links")
        }
        location = renderer?.location
    }

    private suspend fun describe(loc: String): Dlna.Renderer? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(loc).openConnection() as HttpURLConnection
            c.connectTimeout = 3_000
            c.readTimeout = 5_000
            try {
                Dlna.parseDescription(c.inputStream.bufferedReader().readText(), loc)
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }

    /** Hands the TV the link and starts it (from [startMs] when resuming). */
    suspend fun open(url: String, title: String, mime: String, startMs: Long, headers: Map<String, String> = emptyMap()) {
        connect()
        runCatching { action("Stop", emptyList()) }
        phase.reset()
        action(
            "SetAVTransportURI",
            listOf("InstanceID" to "0", "CurrentURI" to url, "CurrentURIMetaData" to Dlna.metadata(
                url, title, mime, if (isOwn && headers.isNotEmpty()) org.json.JSONObject(headers).toString() else null,
            )),
            timeoutMs = 30_000,
        )
        // The TV can sit on Play while it opens the link: wait, and don't fail on a slow answer (readings tell).
        try {
            action("Play", listOf("InstanceID" to "0", "Speed" to "1"), timeoutMs = 25_000)
        } catch (e: java.net.SocketTimeoutException) {
            lastError = "Play: no answer in 25 s"
        }
        if (startMs > 0) {
            // Most TVs only take a seek once the video is playing.
            for (i in 0 until 20) {
                val r = read("")
                if (r?.play == Play.Playing) break
                kotlinx.coroutines.delay(500)
            }
            seek("", startMs)
        }
    }

    suspend fun stop() {
        runCatching { action("Stop", emptyList()) }
    }

    override suspend fun read(pkg: String): Reading? {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            // A TV busy opening a stream can be slow to answer: give it a few seconds.
            val transport = action("GetTransportInfo", emptyList(), timeoutMs = 8_000)
            val position = action("GetPositionInfo", emptyList(), timeoutMs = 8_000)
            val t1 = SystemClock.elapsedRealtime()
            val at = (t0 + t1) / 2
            val state = Dlna.value(transport, "CurrentTransportState").orEmpty()
            val status = Dlna.value(transport, "CurrentTransportStatus").orEmpty()
            away = state == Dlna.OWN_AWAY || (isOwn && state == "NO_MEDIA_PRESENT")
            if (Dlna.value(transport, "X_SoundHere") == "1") soundAsked = true
            val rate = if (isOwn) Dlna.value(transport, "CurrentSpeed")?.toFloatOrNull() ?: 1f else 1f
            val play = when {
                status.equals("ERROR_OCCURRED", true) -> Play.Error
                state == "PLAYING" -> Play.Playing
                state == "PAUSED_PLAYBACK" || state == "PAUSED" -> Play.Paused
                state == "TRANSITIONING" -> Play.Buffering
                state == "STOPPED" -> Play.Stopped
                state == "NO_MEDIA_PRESENT" -> Play.None
                else -> Play.Other
            }
            val rel = Dlna.parseTime(Dlna.value(position, "RelTime")) ?: -1L
            val dur = Dlna.parseTime(Dlna.value(position, "TrackDuration")) ?: 0L
            val pos = phase.estimate(rel, at, play == Play.Playing)
            Reading(
                pkg = pkg, play = play, positionMs = pos, speed = if (play == Play.Playing) rate else 0f,
                durationMs = dur, title = Dlna.value(position, "TrackURI").orEmpty().substringAfterLast('/').take(80),
                at = at, session = play != Play.None,
            )
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            null
        }
    }

    override suspend fun play(pkg: String): Boolean = ok { action("Play", listOf("InstanceID" to "0", "Speed" to "1")) }

    override suspend fun pause(pkg: String): Boolean = ok { action("Pause", emptyList()) }

    override suspend fun stop(pkg: String): Boolean = ok { action("Stop", emptyList()) }

    /** An iPad's or tablet's screen: down to nearly off (it stays in reach of the phone), or back up. */
    suspend fun dim(on: Boolean): Boolean = ok { action("X_Dim", listOf("On" to if (on) "1" else "0")) }

    override suspend fun seek(pkg: String, positionMs: Long): Boolean {
        phase.reset()
        if (msSeek) {
            if (ok { seekTo(Dlna.formatTime(positionMs, withMs = true)) }) return true
            msSeek = false
        }
        // Whole seconds: round to the nearest.
        val done = ok { seekTo(Dlna.formatTime(positionMs + 500)) }
        if (!done) seekWorks = false
        return done
    }

    private suspend fun seekTo(target: String) =
        action("Seek", listOf("InstanceID" to "0", "Unit" to "REL_TIME", "Target" to target), timeoutMs = 8_000)

    /** TVs only play at normal speed; the iPad app takes the party's 5% nudges. */
    override suspend fun speed(pkg: String, rate: Float): Boolean =
        if (isOwn) ok { action("X_SetSpeed", listOf("Speed" to rate.toString())) } else rate == 1f

    override suspend fun level(percent: Int): Boolean {
        if (runCatching { connect() }.isFailure) return false
        if (isOwn) return ok { action("X_SetLevel", listOf("Level" to percent.toString())) }
        if (percent == 0) return ok { rendering("SetMute", "DesiredMute" to "1") }
        if (percent < 100) {
            val v = usual ?: volumeNow() ?: return false
            usual = v
            return ok { rendering("SetVolume", "DesiredVolume" to (v * percent / 100).toString()); rendering("SetMute", "DesiredMute" to "0") }
        }
        val back = usual
        usual = null
        return ok {
            if (back != null) rendering("SetVolume", "DesiredVolume" to back.toString())
            rendering("SetMute", "DesiredMute" to "0")
        }
    }

    override suspend fun volume(up: Boolean): Boolean {
        if (runCatching { connect() }.isFailure) return false
        if (isOwn) return ok { action("X_Volume", listOf("Step" to if (up) "5" else "-5")) }
        val v = volumeNow() ?: return false
        return ok { rendering("SetVolume", "DesiredVolume" to (v + if (up) 2 else -2).coerceIn(0, 100).toString()) }
    }

    private suspend fun volumeNow(): Int? =
        runCatching { Dlna.value(rendering("GetVolume"), "CurrentVolume")?.toIntOrNull() }.getOrNull()

    private suspend fun rendering(name: String, vararg args: Pair<String, String>): String {
        val url = renderer?.rendering ?: throw IOException("This TV's volume can't be set from the phone")
        return action(name, listOf("InstanceID" to "0", "Channel" to "Master") + args, service = Dlna.RENDERING, url = url)
    }

    override fun close() {}

    private suspend fun ok(block: suspend () -> Unit): Boolean = try {
        block(); true
    } catch (e: Exception) {
        lastError = e.message
        false
    }

    /** One AVTransport action; the answer's XML, or an IOException with the TV's error. */
    private suspend fun action(name: String, args: List<Pair<String, String>>, timeoutMs: Int = 6_000, service: String = Dlna.AV_TRANSPORT, url: String? = null): String {
        connect()
        val r = renderer ?: throw IOException("Not connected")
        val all = if (args.none { it.first == "InstanceID" }) listOf("InstanceID" to "0") + args else args
        val body = Dlna.envelope(name, all, service)
        return lock.withLock {
            withContext(Dispatchers.IO) {
                val c = URL(url ?: r.avTransport).openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 3_000
                    c.readTimeout = timeoutMs
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                    c.setRequestProperty("SOAPACTION", "\"$service#$name\"")
                    c.outputStream.use { it.write(body.toByteArray()) }
                    val code = c.responseCode
                    val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) throw IOException("$name: ${Dlna.fault(text) ?: "HTTP $code"}")
                    text
                } finally {
                    c.disconnect()
                }
            }
        }
    }
}
