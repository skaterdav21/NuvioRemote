package dev.nuvioremote.party

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hands Nuvio on the TV boxes the very source picked on the phone. Nuvio takes no link from another app, but its own
 * Watch Together lets a host share the source it plays: here the phone is the host. Each box is sent the invitation,
 * its Join and the shared source are pressed, and Nuvio opens that source held at the right spot. Then the room is
 * closed: from there the phone keeps the boxes together itself, as it does with any other player.
 *
 * No Android dependencies (tested against a pretend server and TV in NuvioRoomTest).
 */
class NuvioRoom private constructor(
    private val server: Server,
    private val media: JSONObject,
    private val stream: JSONObject,
    private val startMs: Long,
    private val log: (String) -> Unit,
) {
    /** The Nuvio server, as the signed-in user. */
    interface Server {
        suspend fun rpc(name: String, params: JSONObject): Any?
        suspend fun token(): String
        /** Its live channel, key and all. */
        val socketUrl: String
    }

    /** A box, as far as joining goes. */
    interface Box {
        /** Opens an invitation in its Nuvio. */
        suspend fun invite(link: String)
        /** OK on its remote. */
        suspend fun ok()
        /** Nuvio is what's on screen: only then is OK pressed. */
        suspend fun nuvioInFront(): Boolean
    }

    /** It didn't work. [joined]: the box did come in, so it was the source or its player, not Nuvio's Watch Together. */
    class Failed(message: String, val joined: Boolean) : IOException(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deviceId = "nuvio-remote-" + java.util.UUID.randomUUID().toString().replace("-", "")
    private val key = media.getString("meta_type") + "|" + media.getString("meta_id") + "|" + media.opt("season").orNothing() + "|" + media.opt("episode").orNothing()
    private lateinit var id: String
    private lateinit var code: String
    private lateinit var me: String
    private var serverTime = System.currentTimeMillis()
    private var seats = 2
    private var taken = 0

    private val members: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Each box's last word on this video: loading, buffering, ready… ; "browsing" when it isn't playing it. */
    private val status = ConcurrentHashMap<String, String>()
    /** One box joins at a time, so it's known which one came in. */
    private val door = Mutex()

    private var socket: WebSocket? = null
    private val refs = AtomicInteger(1)
    private val live = CompletableDeferred<Unit>()

    private suspend fun create() {
        val s = snapshot("watch_party_create", JSONObject().put("p_display_name", "Nuvio Remote").put("p_avatar_url", JSONObject.NULL)
            .put("p_avatar_color", JSONObject.NULL).put("p_media", media).put("p_playback", JSONObject.NULL), withParty = false)
        val party = s.optJSONObject("party") ?: throw IOException("Nuvio's Watch Together didn't answer.")
        id = party.getString("id")
        code = party.getString("code")
        me = s.getString("member_id")
        seats = (party.optInt("max_members", 3) - 1).coerceAtLeast(1)
        serverTime = s.optLong("server_time_ms", serverTime)
        // So a box finds the spot the moment it's in, before its player opens.
        try {
            snapshot("watch_party_update", JSONObject().put("p_playback", playback()))
        } catch (e: IOException) {
            log("the spot couldn't be left with the server: ${e.message}")
        }
        connect()
    }

    private suspend fun snapshot(name: String, params: JSONObject, withParty: Boolean = true): JSONObject {
        params.put("p_device_id", deviceId)
        if (withParty) params.put("p_party_id", id)
        val o = server.rpc(name, params) as? JSONObject ?: throw IOException("Nuvio's Watch Together gave no answer.")
        val error = if (o.isNull("error")) "" else o.optString("error")
        if (error.isNotBlank()) throw IOException("Nuvio's Watch Together: " + error.replace('_', ' '))
        return o
    }

    /** Held at the spot: Nuvio opens the video there, paused, until the phone starts all screens together. */
    private fun playback() = JSONObject().put("seq", 1).put("member_id", me).put("paused", true).put("position_ms", startMs)
        .put("rate", 1.0).put("at", serverTime).put("media_key", key).put("waiting", false)

    // MARK: The live channel

    private suspend fun connect() {
        val token = server.token()
        val topic = "realtime:watch-party:$id"
        val join = refs.getAndIncrement().toString()
        socket = client.newWebSocket(Request.Builder().url(server.socketUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(frame(topic, "phx_join", JSONObject()
                    .put("config", JSONObject()
                        .put("broadcast", JSONObject().put("ack", false).put("self", false))
                        .put("presence", JSONObject().put("key", me).put("enabled", true))
                        .put("postgres_changes", JSONArray())
                        .put("private", true))
                    .put("access_token", token), join))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                val payload = o.optJSONObject("payload") ?: return
                when (o.optString("event")) {
                    "phx_reply" -> if (o.optString("ref") == join) {
                        if (payload.optString("status") == "ok") live.complete(Unit)
                        else live.completeExceptionally(IOException("Nuvio's Watch Together turned the phone away: " + payload.optJSONObject("response").toString().take(160)))
                    }
                    "phx_error", "phx_close" -> if (o.optString("topic") == topic) live.completeExceptionally(IOException("Nuvio's Watch Together closed the room."))
                    "broadcast" -> heard(payload.optString("event"), payload.optJSONObject("payload") ?: return)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                live.completeExceptionally(IOException("Nuvio's Watch Together can't be reached: ${response?.code ?: t.message}"))
                log("live channel: ${response?.code ?: t}")
            }
        })
        withTimeoutOrNull(12_000) { live.await() } ?: throw IOException("Nuvio's Watch Together didn't answer in time.")
        scope.launch {
            while (true) {
                delay(20_000)
                socket?.send(frame("phoenix", "heartbeat", JSONObject()))
            }
        }
        // Said again and again: a box hears only what's sent while its own channel is up, and a repeat changes nothing.
        scope.launch {
            while (true) {
                if (members.isNotEmpty()) share()
                delay(1_200)
            }
        }
    }

    private fun frame(topic: String, event: String, payload: JSONObject, ref: String = refs.getAndIncrement().toString()) =
        JSONObject().put("topic", topic).put("event", event).put("payload", payload).put("ref", ref)
            .apply { if (topic != "phoenix") put("join_ref", "1") }.toString()

    private fun say(event: String, payload: JSONObject) {
        socket?.send(frame("realtime:watch-party:$id", "broadcast", JSONObject().put("type", "broadcast").put("event", event).put("payload", payload)))
    }

    private fun share() {
        say("state", playback())
        say("stream", JSONObject().put("member_id", me).put("stream", stream))
    }

    private fun heard(event: String, o: JSONObject) {
        val who = o.optString("member_id")
        if (who.isBlank() || who == me) return
        when (event) {
            "member_joined" -> members += who
            "member_left" -> { members -= who; status -= who }
            "state_request" -> { members += who; share() }
            "status" -> {
                members += who
                val s = if (o.optString("media_key") == key) o.optString("status") else "browsing"
                if (status.put(who, s) != s) log("${who.take(6)}: $s")
            }
        }
    }

    // MARK: A box

    private fun seat(): Boolean = if (taken < seats) { taken++; true } else false

    /** Brings [box] in and has it open the source, held at the spot. Throws [Failed] when it doesn't get there. */
    suspend fun bring(box: Box) {
        val who = door.withLock {
            // Any other box in the room is already known by now.
            val before = members.toSet()
            fun newcomer() = members.firstOrNull { it !in before }
            box.invite("nuvio://party/$code")
            val began = now()
            // The code types itself in and is looked up, then Join has the focus.
            var next = began + JOIN_LOOK_MS
            var asked = began + 5_000
            while (newcomer() == null) {
                val t = now()
                if (t - began > JOIN_TIMEOUT_MS) throw Failed("Nuvio on it didn't join", joined = false)
                if (t >= next) {
                    if (box.nuvioInFront()) box.ok()
                    next = now() + 2_500
                }
                if (t >= asked) {
                    asked = now() + 4_000
                    // In case the word that it joined was missed.
                    runCatching { snapshot("watch_party_heartbeat", JSONObject()) }.getOrNull()?.optJSONArray("members")?.let { a ->
                        for (i in 0 until a.length()) a.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() && it != me }?.let { members += it }
                    }
                }
                delay(150)
            }
            newcomer()!!
        }
        log("in: ${who.take(6)}")
        share()
        val came = now()
        var next = came + SOURCE_LOOK_MS
        var opened = 0L
        var gone = 0L
        while (true) {
            val t = now()
            when (status[who]) {
                "ready" -> return
                "loading", "buffering" -> { if (opened == 0L) opened = t; gone = 0L }
                else -> if (opened != 0L) {
                    // It had the video open and now hasn't: its player gave up (or someone pressed Back).
                    if (gone == 0L) gone = t else if (t - gone > 2_500) throw Failed("Nuvio couldn't play this source", joined = true)
                }
            }
            if (who !in members) throw Failed("Nuvio left again", joined = true)
            if (opened == 0L) {
                if (t - came > SOURCE_TIMEOUT_MS) throw Failed("Nuvio didn't open the source", joined = true)
                // The shared source is on top of the list with the focus on it.
                if (t >= next) {
                    if (box.nuvioInFront()) box.ok()
                    next = now() + 4_000
                }
            } else if (t - opened > PLAY_TIMEOUT_MS) throw Failed("Nuvio took too long to load this source", joined = true)
            delay(150)
        }
    }

    /** Ends the room; the boxes keep their player open, held where they are. */
    suspend fun close() = withContext(NonCancellable) {
        if (::id.isInitialized) withTimeoutOrNull(6_000) {
            try { snapshot("watch_party_end", JSONObject()) } catch (e: CancellationException) { throw e } catch (e: Exception) { log("ending the room: ${e.message}") }
        }
        scope.cancel()
        socket?.close(1000, null)
        socket = null
    }

    private fun now() = System.nanoTime() / 1_000_000

    /** As many rooms as the boxes need (a room has few seats, and the phone takes one), all for the same source. */
    class House(
        private val server: Server, private val media: JSONObject, private val stream: JSONObject, private val startMs: Long,
        private val log: (String) -> Unit,
    ) {
        private val lock = Mutex()
        private val rooms = mutableListOf<NuvioRoom>()
        private var refused: IOException? = null

        suspend fun bring(box: Box) {
            val room = lock.withLock {
                refused?.let { throw it }
                rooms.firstOrNull { it.seat() } ?: run {
                    val r = NuvioRoom(server, media, stream, startMs, log)
                    rooms += r
                    try {
                        r.create()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The same answer for the next box, without asking again.
                        throw Failed(e.message ?: "Nuvio's Watch Together didn't work", joined = false).also { refused = it }
                    }
                    r.also { it.seat() }
                }
            }
            room.bring(box)
        }

        suspend fun close() = withContext(NonCancellable) { rooms.toList().forEach { it.close() } }
    }

    companion object {
        private const val JOIN_LOOK_MS = 3_000L
        private const val JOIN_TIMEOUT_MS = 22_000L
        /** "You're in" shows for a moment, then the source list opens. */
        private const val SOURCE_LOOK_MS = 3_200L
        private const val SOURCE_TIMEOUT_MS = 25_000L
        private const val PLAY_TIMEOUT_MS = 60_000L

        private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build() }

        private fun Any?.orNothing() = if (this == null || this == JSONObject.NULL) "" else toString()

        /** What a room says it plays, and the source it shares, as Nuvio itself writes them. */
        fun media(m: Party.Media): JSONObject {
            val type = if (m.item.series) "series" else "movie"
            val s = m.source
            return JSONObject().put("type", type).put("meta_id", m.item.id).put("meta_type", type)
                .put("video_id", if (m.item.series) "${m.item.id}:${m.season}:${m.episode}" else m.item.id)
                .put("title", m.item.name).putOpt("poster", m.item.poster).putOpt("background", m.item.background)
                .apply {
                    if (m.item.series) put("season", m.season).put("episode", m.episode).putOpt("episode_title", m.episodeName)
                    if (s != null) put("source", JSONObject().putOpt("filename", s.filename).putOpt("video_size", s.sizeBytes).putOpt("name", s.name.ifBlank { null }))
                }
        }

        fun stream(m: Party.Media): JSONObject {
            val s = m.source!!
            val type = if (m.item.series) "series|${m.item.id}|${m.season}|${m.episode}" else "movie|${m.item.id}||"
            return JSONObject().put("media_key", type).put("url", s.url).put("headers", JSONObject(s.headers as Map<*, *>)).put("response_headers", JSONObject())
                .putOpt("name", s.name.ifBlank { null }).putOpt("description", s.description.ifBlank { null }).put("addon_name", s.addon).put("addon_id", "")
                .putOpt("filename", s.filename).putOpt("video_size", s.sizeBytes).put("badges", JSONArray())
        }
    }
}
