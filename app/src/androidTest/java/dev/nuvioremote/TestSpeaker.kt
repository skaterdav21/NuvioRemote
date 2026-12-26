package dev.nuvioremote

import android.content.Context
import android.os.SystemClock
import dev.nuvioremote.speaker.CastMessage
import dev.nuvioremote.speaker.SpeakerFinder
import dev.nuvioremote.speaker.SpeakerLink
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/**
 * A pretend Google speaker group: talks Cast over TLS, opens the file it's given like a real one (a look at the start,
 * then the spot), and moves on like a clock. Takes 0.8 s to jump.
 */
class TestSpeaker(tests: Context, val name: String, private val takesSpeed: Boolean = true) {
    private val server = SSLContext.getInstance("TLS").apply {
        val ks = KeyStore.getInstance("PKCS12").apply { tests.assets.open("speaker/speaker.p12").use { load(it, "speaker".toCharArray()) } }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "speaker".toCharArray()) }
        init(km.keyManagers, null, null)
    }.serverSocketFactory.createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    val found = SpeakerFinder.Speaker("test-$name", name, SpeakerFinder.GROUP, "127.0.0.1", server.localPort)
    val member = found.member

    private var app = false
    private var session = 0
    @Volatile var url: String? = null
        private set
    /** The first bytes of what it got, from the spot it plays at. */
    @Volatile var got: ByteArray? = null
        private set
    @Volatile var muted = false
    @Volatile var level = 0.5
    val rates = mutableListOf<Double>()
    val asked = mutableListOf<String>()
    private var base = 0.0
    private var at = 0L
    private var rate = 1.0
    private var playing = false
    private var readyAt = 0L
    private val lines = java.util.concurrent.CopyOnWriteArrayList<Socket>()

    init { thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept() }.getOrNull()?.let { c -> lines += c; thread(isDaemon = true) { runCatching { serve(c) } } } } }

    @Synchronized fun position(now: Long = SystemClock.elapsedRealtime()) = (base + if (playing) (now - at).coerceAtLeast(0L) * rate else 0.0).toLong()
    @Synchronized private fun settle(ms: Double = position().toDouble()) { base = ms; at = maxOf(SystemClock.elapsedRealtime(), readyAt) }
    val on: Boolean @Synchronized get() = app && playing && url != null

    private fun serve(c: Socket) {
        val input = DataInputStream(c.getInputStream())
        while (true) {
            val m = CastMessage.read(input) ?: continue
            val j = JSONObject(m.text)
            val answer = answer(m, j) ?: continue
            say(c, m.channel, m.to, answer.put("requestId", j.optInt("requestId")))
        }
    }

    private fun say(c: Socket, channel: String, from: String, j: JSONObject) = synchronized(c) {
        c.getOutputStream().run { write(CastMessage(from, "*", channel, j.toString()).bytes()); flush() }
    }

    @Synchronized private fun answer(m: CastMessage, j: JSONObject): JSONObject? {
        val type = j.getString("type")
        if (m.channel != CastMessage.HEARTBEAT && type != "GET_STATUS") asked += type
        return when (m.channel) {
            CastMessage.HEARTBEAT -> if (type == "PING") JSONObject().put("type", "PONG") else null
            CastMessage.RECEIVER -> {
                when (type) {
                    "LAUNCH" -> { check(j.getString("appId") == SpeakerLink.PLAYER); if (!app) session++; app = true }
                    "STOP" -> { check(j.getString("sessionId") == "s$session"); app = false; url = null; playing = false }
                    "SET_VOLUME" -> j.getJSONObject("volume").let { v -> if (v.has("muted")) muted = v.getBoolean("muted"); if (v.has("level")) level = v.getDouble("level") }
                }
                receiver()
            }
            CastMessage.MEDIA -> {
                if (m.to != "t$session" || !app) return JSONObject().put("type", "INVALID_REQUEST")
                when (type) {
                    "LOAD" -> {
                        val a = j.getJSONObject("media")
                        check(a.getString("contentType") == "audio/wav")
                        url = a.getString("contentId")
                        rate = 1.0
                        playing = true
                        readyAt = SystemClock.elapsedRealtime() + 1_500
                        settle(j.getDouble("currentTime") * 1000)
                        val spot = j.getDouble("currentTime")
                        val u = url!!
                        thread(isDaemon = true) { runCatching { got = open(u, spot) } }
                    }
                    "PLAY" -> { settle(); playing = true }
                    "PAUSE" -> { settle(); playing = false }
                    "SEEK" -> { readyAt = SystemClock.elapsedRealtime() + 800; settle(j.getDouble("currentTime") * 1000) }
                    "SET_PLAYBACK_RATE" -> {
                        if (!takesSpeed) return JSONObject().put("type", "INVALID_REQUEST")
                        settle(); rate = j.getDouble("playbackRate"); rates += rate
                    }
                }
                media()
            }
            else -> null
        }
    }

    private fun receiver() = JSONObject().put("type", "RECEIVER_STATUS").put("status", JSONObject()
        .put("volume", JSONObject().put("level", level).put("muted", muted))
        .apply { if (app) put("applications", JSONArray().put(JSONObject().put("appId", SpeakerLink.PLAYER).put("sessionId", "s$session").put("transportId", "t$session"))) })

    private fun media() = JSONObject().put("type", "MEDIA_STATUS").put("status", JSONArray().apply {
        if (url != null) put(JSONObject().put("mediaSessionId", session).put("playbackRate", rate).put("currentTime", position() / 1000.0)
            .put("playerState", if (SystemClock.elapsedRealtime() < readyAt) "BUFFERING" else if (playing) "PLAYING" else "PAUSED"))
    })

    /** As the browser inside a speaker does it: the start first, then a jump. */
    private fun open(u: String, spot: Double): ByteArray {
        val first = URL(u).openConnection().apply { setRequestProperty("Range", "bytes=0-") }.getInputStream()
        val head = ByteArray(44).also { DataInputStream(first).readFully(it) }
        check(String(head, 0, 4) == "RIFF")
        first.close()
        val hz = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24)
        return read(u, (spot * hz).toLong(), hz)
    }

    /** Pause, as when you ask the speaker to. */
    @Synchronized fun pauseHere() { settle(); playing = false }

    /** Someone else casts to it: this app is gone. */
    fun takenOver() {
        val s = synchronized(this) { app = false; url = null; playing = false; session++; receiver().put("requestId", 0) }
        for (c in lines) runCatching { say(c, CastMessage.RECEIVER, "receiver-0", s) }
    }

    /** The Wi-Fi drops for a moment. */
    fun hangUp() { for (c in lines) runCatching { c.close() }; lines.clear() }
    fun close() { server.close(); hangUp() }

    companion object {
        /** [frames] of the file at [url] from frame [from]. */
        fun read(url: String, from: Long, frames: Int): ByteArray {
            val a = 44 + from * 4
            return URL(url).openConnection().apply { readTimeout = 30_000; setRequestProperty("Range", "bytes=$a-${a + frames * 4L - 1}") }.getInputStream()
                .use { s -> ByteArray(frames * 4).also { DataInputStream(s).readFully(it) } }
        }
    }
}
