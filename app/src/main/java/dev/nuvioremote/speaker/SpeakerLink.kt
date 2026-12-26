package dev.nuvioremote.speaker

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.SoundPrefs
import dev.nuvioremote.party.TestVideoServer
import dev.nuvioremote.party.TvControl
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * A Google speaker or speaker group in a party: only the sound. It plays Google's own Default Media Receiver, which
 * every speaker has, and gets the film's sound from this phone ([FilmSound]). It takes the party's jumps, pauses and
 * small speed changes like a screen.
 */
class SpeakerLink(private val app: Context, override val host: String, private val name: String) : TvControl {
    override val precise: Boolean get() = true
    override val helperNote: String? get() = null

    /** Something else plays there now, or it was told to stop: it's out, and stays out. */
    @Volatile var gone = false
        private set
    @Volatile private var line: Line? = null
    @Volatile private var transport: String? = null
    @Volatile private var session: String? = null
    @Volatile private var media = 0
    private var sound: FilmSound? = null
    private var usual: Double? = null
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var finding: Job? = null

    /** This much later than it says, its sound is heard (set by ear). */
    private val late: Long get() = (SoundPrefs.late[host] ?: 0).toLong()

    // MARK: The connection

    override suspend fun connect() { line() }

    private suspend fun line(): Line = lock.withLock {
        line?.takeIf { it.open }?.let { return it }
        val s = SpeakerFinder.locate(host) ?: throw IOException("$name isn't on this Wi-Fi right now")
        val l = withContext(Dispatchers.IO) { Line(s.host, s.port, ::heard) }
        line = l
        l.send(CastMessage.CONNECTION, HUB, JSONObject().put("type", "CONNECT"))
        // The Wi-Fi dropped for a moment: back to what was playing, if it still is.
        val was = session
        if (was != null && !gone) {
            val a = l.ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "GET_STATUS"))?.let(::receiver)
            if (a?.optString("sessionId") == was) {
                transport = a.getString("transportId")
                l.send(CastMessage.CONNECTION, transport!!, JSONObject().put("type", "CONNECT"))
            } else gone = true
        }
        l
    }

    private fun heard(m: CastMessage, j: JSONObject) {
        when {
            m.channel == CastMessage.CONNECTION && j.optString("type") == "CLOSE" && m.from == transport -> gone = true
            m.channel == CastMessage.RECEIVER && j.optString("type") == "RECEIVER_STATUS" ->
                if (session != null && receiver(j)?.optString("sessionId") != session) gone = true
        }
    }

    /** The app on the speaker, from its status. */
    private fun receiver(j: JSONObject): JSONObject? = j.optJSONObject("status")?.optJSONArray("applications")?.optJSONObject(0)

    // MARK: Playing

    /** Plays the sound of [url] from [startMs], decoded on this phone. */
    suspend fun open(url: String, headers: Map<String, String>, title: String, startMs: Long) {
        gone = false
        session = null
        transport = null
        media = 0
        sound?.close()
        val s = FilmSound(app, url, headers, startMs) { Party.log(host, it) }
        sound = s
        val l = line()
        withContext(Dispatchers.IO) { s.await() }
        val file = withContext(Dispatchers.IO) { TestVideoServer.get(app).soundFor(l.host, s) }
        var a = l.ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "LAUNCH").put("appId", PLAYER), 15_000)?.let { j ->
            if (j.optString("type") == "LAUNCH_ERROR") throw IOException("$name wouldn't start its player (${j.optString("reason").lowercase()})")
            receiver(j)
        }
        val began = now()
        while (a?.optString("appId") != PLAYER || a?.optString("transportId").isNullOrEmpty()) {
            if (now() - began > 15_000) throw IOException("$name didn't start its player")
            delay(500)
            a = l.ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "GET_STATUS"))?.let(::receiver)
        }
        val player = a ?: throw IOException("$name didn't start its player")
        val to = player.getString("transportId")
        transport = to
        session = player.getString("sessionId")
        l.send(CastMessage.CONNECTION, to, JSONObject().put("type", "CONNECT"))
        val r = l.ask(
            CastMessage.MEDIA, to,
            JSONObject().put("type", "LOAD").put("autoplay", true).put("currentTime", (startMs + late).coerceAtLeast(0L) / 1000.0).put("sessionId", session).put(
                "media",
                JSONObject().put("contentId", file).put("contentType", "audio/wav").put("streamType", "BUFFERED").put("duration", s.durationMs / 1000.0)
                    .put("metadata", JSONObject().put("metadataType", 0).put("title", title).put("subtitle", "Nuvio Remote")),
            ),
            45_000,
        ) ?: throw IOException("$name didn't answer")
        if (r.optString("type") != "MEDIA_STATUS") {
            Party.log(host, "load: $r")
            throw IOException("$name couldn't play the sound")
        }
        status(r)
    }

    private fun status(j: JSONObject): JSONObject? =
        j.optJSONArray("status")?.optJSONObject(0)?.also { media = it.optInt("mediaSessionId", media) }

    override suspend fun read(pkg: String): Reading? = try {
        when {
            gone -> reading(Play.Stopped, -1L, 0f, now())
            transport == null -> reading(Play.Buffering, -1L, 0f, now())
            // Finding it again takes seconds, and the other TVs are looked at in the same round: on the side.
            line?.open != true -> null.also { again() }
            else -> look() ?: look()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (gone) reading(Play.Stopped, -1L, 0f, now()) else null
    }

    private fun again() {
        if (finding?.isActive != true) finding = scope.launch { runCatching { line() } }
    }

    /** One look; null when the answer took too long to say where it is now. */
    private suspend fun look(): Reading? {
        val l = line()
        val to = transport ?: return reading(Play.Buffering, -1L, 0f, now())
        val t0 = now()
        val j = l.ask(CastMessage.MEDIA, to, JSONObject().put("type", "GET_STATUS"), 1_200) ?: return null
        val t1 = now()
        if (t1 - t0 > 400) return null
        val s = status(j) ?: return reading(Play.Buffering, -1L, 0f, t1)
        val play = when (s.optString("playerState")) {
            "PLAYING" -> Play.Playing
            "PAUSED" -> Play.Paused
            "BUFFERING", "LOADING" -> Play.Buffering
            else -> if (s.optString("idleReason") == "ERROR") Play.Error else Play.Stopped
        }
        return reading(play, (s.optDouble("currentTime", 0.0) * 1000).toLong() - late, s.optDouble("playbackRate", 1.0).toFloat(), (t0 + t1) / 2)
    }

    private fun reading(play: Play, position: Long, rate: Float, at: Long) =
        Reading(PLAYER, play, if (position < 0L && play != Play.Playing && play != Play.Paused) -1L else position.coerceAtLeast(0L), if (play == Play.Playing) rate else 0f, sound?.durationMs ?: 0L, "", at)

    private suspend fun tell(j: JSONObject): Boolean = try {
        val to = transport
        if (gone || to == null || media == 0) false
        else line().ask(CastMessage.MEDIA, to, j.put("mediaSessionId", media))?.optString("type") == "MEDIA_STATUS"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    override suspend fun play(pkg: String) = tell(JSONObject().put("type", "PLAY"))
    override suspend fun pause(pkg: String) = tell(JSONObject().put("type", "PAUSE"))
    override suspend fun seek(pkg: String, positionMs: Long) =
        tell(JSONObject().put("type", "SEEK").put("currentTime", (positionMs + late).coerceAtLeast(0L) / 1000.0))
    override suspend fun speed(pkg: String, rate: Float) = tell(JSONObject().put("type", "SET_PLAYBACK_RATE").put("playbackRate", rate.toDouble()))

    /** Closes the player there: the sound comes from this phone, so there's nothing it could go on with. */
    override suspend fun stop(pkg: String): Boolean {
        val id = session
        val l = line
        session = null
        transport = null
        sound?.close()
        sound = null
        val done = id != null && !gone && l != null &&
            runCatching { l.ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "STOP").put("sessionId", id), 5_000) }.getOrNull() != null
        gone = true
        return done
    }

    // MARK: Its volume

    override suspend fun level(percent: Int): Boolean {
        if (percent == 0) return volume(JSONObject().put("muted", true))
        if (percent < 100) {
            val v = usual ?: loudness() ?: return false
            usual = v
            return volume(JSONObject().put("level", v * percent / 100)) && volume(JSONObject().put("muted", false))
        }
        val back = usual
        usual = null
        return (back == null || volume(JSONObject().put("level", back))) && volume(JSONObject().put("muted", false))
    }

    override suspend fun volume(up: Boolean): Boolean {
        val v = loudness() ?: return false
        return volume(JSONObject().put("level", (v + if (up) 0.04 else -0.04).coerceIn(0.0, 1.0)))
    }

    private suspend fun loudness(): Double? = runCatching {
        line().ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "GET_STATUS"))?.optJSONObject("status")?.optJSONObject("volume")?.optDouble("level")
    }.getOrNull()?.takeIf { !it.isNaN() }

    private suspend fun volume(v: JSONObject): Boolean = runCatching {
        line().ask(CastMessage.RECEIVER, HUB, JSONObject().put("type", "SET_VOLUME").put("volume", v))?.optString("type") == "RECEIVER_STATUS"
    }.getOrDefault(false)

    override fun close() {
        val l = line
        val id = session.takeIf { !gone }
        gone = true
        sound?.close()
        sound = null
        line = null
        scope.cancel()
        if (l != null) thread(isDaemon = true) {
            runCatching {
                if (id != null) {
                    l.send(CastMessage.RECEIVER, HUB, JSONObject().put("type", "STOP").put("sessionId", id).put("requestId", 999_999))
                    Thread.sleep(500)
                }
            }
            l.close()
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** One connection to a speaker: questions with a number, answers that carry it, and a sign of life every 5 s. */
    private class Line(val host: String, port: Int, private val heard: (CastMessage, JSONObject) -> Unit) {
        private val socket = (tls.socketFactory.createSocket() as SSLSocket).apply {
            connect(InetSocketAddress(host, port), 5_000)
            soTimeout = 20_000              // it answers a ping every 5 s: longer without a word, and it's gone
            tcpNoDelay = true
            startHandshake()
        }
        private val out = socket.outputStream
        private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
        private val ids = AtomicInteger()
        @Volatile var open = true
            private set

        init {
            thread(isDaemon = true, name = "speaker") {
                try {
                    val input = DataInputStream(socket.inputStream.buffered())
                    while (open) {
                        val m = CastMessage.read(input) ?: continue
                        val j = runCatching { JSONObject(m.text) }.getOrNull() ?: continue
                        if (m.channel == CastMessage.HEARTBEAT && j.optString("type") == "PING") sendNow(CastMessage.HEARTBEAT, m.from, JSONObject().put("type", "PONG"))
                        // Anything it says first, so an answer finds the state it speaks of.
                        heard(m, j)
                        waiting.remove(j.optInt("requestId"))?.complete(j)
                    }
                } catch (_: Exception) {
                } finally {
                    close()
                }
            }
            thread(isDaemon = true, name = "speaker-ping") {
                while (open) {
                    runCatching { sendNow(CastMessage.HEARTBEAT, HUB, JSONObject().put("type", "PING")) }.onFailure { close() }
                    Thread.sleep(5_000)
                }
            }
        }

        private fun sendNow(channel: String, to: String, j: JSONObject) {
            val b = CastMessage(ME, to, channel, j.toString()).bytes()
            synchronized(out) { out.write(b); out.flush() }
        }

        fun send(channel: String, to: String, j: JSONObject) = sendNow(channel, to, j)

        /** Sends [j] and waits for its answer; null when none comes in time. */
        suspend fun ask(channel: String, to: String, j: JSONObject, timeoutMs: Long = 4_000): JSONObject? {
            if (!open) throw IOException("The speaker hung up")
            val id = ids.incrementAndGet()
            val answer = CompletableDeferred<JSONObject?>()
            waiting[id] = answer
            try {
                withContext(Dispatchers.IO) { sendNow(channel, to, j.put("requestId", id)) }
                return withTimeoutOrNull(timeoutMs) { answer.await() } ?: run {
                    if (!open) throw IOException("The speaker hung up")
                    null
                }
            } catch (e: IOException) {
                close()
                throw e
            } finally {
                waiting.remove(id)
            }
        }

        fun close() {
            open = false
            runCatching { socket.close() }
            for (id in waiting.keys.toList()) waiting.remove(id)?.complete(null)
        }
    }

    companion object {
        /** Google's Default Media Receiver. */
        const val PLAYER = "CC1AD845"
        private const val HUB = "receiver-0"
        private const val ME = "sender-nuvio"

        /** A speaker signs for itself, with a certificate no phone knows: this is only for speakers on the home Wi-Fi. */
        private val tls: SSLContext by lazy {
            @SuppressLint("CustomX509TrustManager")
            val any = object : X509TrustManager {
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {}
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(any), SecureRandom()) }
        }
    }
}
