package dev.nuvioremote

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Nuvio's Watch Together server and the Nuvio on TV boxes, as far as the phone sees them, following NuvioTV's own code:
 * the invitation fills in its code and then puts the focus on Join; a box that's in hears only what's said while its
 * channel is up; "You're in" shows for 1.6 s, then the source list, with the shared source focused once it came.
 */
class FakeWatchTogether(port: Int = 0) {
    inner class Tv(val name: String) {
        /** What it does wrong: "" nothing, "signedOut" can't join, "badSource" its player gives up. */
        @Volatile var fault = ""
        @Volatile var where = "home"
        @Volatile var room: Room? = null
        @Volatile var member = ""
        @Volatile var hears = false
        @Volatile var focus = false
        @Volatile var stream: JSONObject? = null
        @Volatile var spot: JSONObject? = null
        /** OK pressed while the video was already open: it would pause or play it. */
        @Volatile var strayOk = 0

        fun invite(code: String) {
            where = "join"; focus = false; stream = null; spot = null; hears = false
            val r = rooms.first { it.code == code }
            thread { Thread.sleep(900); if (fault != "signedOut") { room = r; focus = true } }
        }

        /** OK on the remote. */
        fun ok() {
            when {
                where == "join" && focus -> {
                    val r = room!!
                    if (r.members.size >= 3) return
                    member = "$name-${System.nanoTime()}"
                    r.members += member
                    where = "in"; focus = false
                    r.say("member_joined", JSONObject().put("member_id", member))
                    spot = r.playback
                    r.tvs += this
                    thread {
                        Thread.sleep(600); hears = true
                        r.say("state_request", JSONObject().put("member_id", member))
                        status("browsing")
                        Thread.sleep(1_000); where = "sources"
                    }
                }
                where == "sources" && stream != null -> {
                    where = "player"
                    status("loading")
                    thread {
                        Thread.sleep(1_200)
                        if (fault == "badSource") { status("browsing"); return@thread }
                        status("ready")
                    }
                }
                where == "player" -> strayOk++
            }
        }

        fun heard(event: String, o: JSONObject) {
            if (!hears) return
            if (event == "stream") stream = o.optJSONObject("stream")?.takeIf { it.getString("media_key") == room?.key }
            if (event == "state") spot = o
        }

        private fun status(s: String) = room?.say("status", JSONObject().put("member_id", member).put("status", s)
            .put("media_key", if (s == "browsing") JSONObject.NULL else room!!.key))
    }

    inner class Room(val id: String, val code: String, val media: JSONObject) {
        val key = listOf(media.getString("meta_type"), media.getString("meta_id"), media.opt("season") ?: "", media.opt("episode") ?: "").joinToString("|")
        val members = CopyOnWriteArrayList(listOf("host-$id"))
        val tvs = CopyOnWriteArrayList<Tv>()
        @Volatile var playback: JSONObject? = null
        @Volatile var ended = false
        @Volatile var host: WebSocket? = null
        fun say(event: String, o: JSONObject) {
            host?.send(JSONObject().put("topic", "realtime:watch-party:$id").put("event", "broadcast").put("ref", JSONObject.NULL)
                .put("payload", JSONObject().put("type", "broadcast").put("event", event).put("payload", o)).toString())
        }
    }

    val rooms = CopyOnWriteArrayList<Room>()
    val problems = CopyOnWriteArrayList<String>()
    /** An error for every new room. */
    @Volatile var refuse = ""
    /** What else is asked of this server: path and body in, JSON out. */
    @Volatile var other: (path: String, body: String) -> String = { _, _ -> "[]" }

    private val web = MockWebServer()
    val url: String

    init {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/realtime/v1/websocket?")) return MockResponse().withWebSocketUpgrade(HostChannel())
                val body = request.body.readUtf8()
                val o = if (body.startsWith("{")) JSONObject(body) else JSONObject()
                fun room() = rooms.firstOrNull { it.id == o.optString("p_party_id") }
                fun told(r: Room) = JSONObject().put("party", JSONObject().put("id", r.id).put("code", r.code).put("host_member_id", "host-${r.id}")
                    .put("media", r.media).putOpt("playback", r.playback).put("max_members", 3))
                    .put("members", JSONArray(r.members.map { JSONObject().put("id", it).put("display_name", it) }))
                    .put("member_id", "host-${r.id}").put("server_time_ms", 1_790_000_000_000L).put("error", JSONObject.NULL)
                val answer = when (path.substringAfterLast("/rpc/")) {
                    "watch_party_create" -> if (refuse.isNotEmpty()) JSONObject().put("error", refuse) else {
                        if (o.getString("p_device_id").length !in 16..96) problems += "device id"
                        val n = rooms.size + 1
                        rooms += Room("room$n", "ABCDE" + "FGHJK"[n % 5], o.getJSONObject("p_media")); told(rooms.last())
                    }
                    "watch_party_update" -> { room()!!.playback = o.optJSONObject("p_playback"); told(room()!!) }
                    "watch_party_heartbeat" -> told(room()!!)
                    "watch_party_end" -> { room()!!.ended = true; JSONObject().put("ok", true) }
                    else -> return MockResponse().setBody(other(path, body))
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(answer.toString())
            }
        }
        web.start(InetAddress.getByName("127.0.0.1"), port)
        url = "http://127.0.0.1:${web.port}"
    }

    private inner class HostChannel : WebSocketListener() {
        private var room: Room? = null
        override fun onMessage(webSocket: WebSocket, text: String) {
            val o = JSONObject(text)
            val p = o.getJSONObject("payload")
            when (o.getString("event")) {
                "phx_join" -> {
                    room = rooms.firstOrNull { "realtime:watch-party:${it.id}" == o.getString("topic") }
                    val c = p.getJSONObject("config")
                    val ok = room != null && p.getString("access_token").isNotEmpty() && c.getBoolean("private")
                    if (!ok) problems += "join: $text"
                    room?.host = webSocket
                    webSocket.send(JSONObject().put("topic", o.getString("topic")).put("event", "phx_reply").put("ref", o.getString("ref"))
                        .put("payload", JSONObject().put("status", if (ok) "ok" else "error").put("response", JSONObject())).toString())
                }
                "broadcast" -> room!!.tvs.forEach { it.heard(p.getString("event"), p.getJSONObject("payload")) }
            }
        }
        override fun onOpen(webSocket: WebSocket, response: Response) {}
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    }

    fun close() = runCatching { web.shutdown() }
}
