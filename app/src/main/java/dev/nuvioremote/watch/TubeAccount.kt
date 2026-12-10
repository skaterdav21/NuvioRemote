package dev.nuvioremote.watch

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Your YouTube account on the phone, signed in the way TV apps do it (SmartTube and OneTube too): the phone shows a
 * code, you enter it at youtube.com/activate, and YouTube's TV interface then gives your home, history (with how far
 * you got), Watch later, liked videos, your playlists and subscriptions.
 */
object TubeAccount {
    data class Code(val userCode: String, val url: String, val deviceCode: String, val intervalMs: Long, val expiresAt: Long)

    data class Playlist(val id: String, val title: String, val thumb: String?, val line: String)

    /** One row of a page: its title, then its videos and playlists. */
    data class Shelf(val title: String, val videos: List<Tube.Video>, val playlists: List<Playlist>)

    /** Your library pages, by YouTube's TV ids. */
    val pages = listOf(
        "default" to "Home",
        "FEhistory" to "History",
        "VLWL" to "Watch later",
        "FEplaylist_aggregation" to "Playlists",
        "FEsubscriptions" to "Subscriptions",
        "VLLL" to "Liked",
    )

    private const val TV_UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
    private const val TV_VERSION = "7.20260901.15.00"
    private const val SCOPE = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"
    // The YouTube TV app's own (public) keys, used when they can't be read from youtube.com/tv.
    private const val FALLBACK_ID = "861556708454-d6dlm3lh05idd8npek18k6be8ba3oc68.apps.googleusercontent.com"
    private const val FALLBACK_SECRET = "SboVhoG9s0rNafixCSGGKXAT"

    var signedIn by mutableStateOf(false)
        private set
    var name by mutableStateOf<String?>(null)
        private set

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("youtube", Context.MODE_PRIVATE)
    private var access: String? = null
    private var accessUntil = 0L
    private val lock = Mutex()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        signedIn = prefs.getString("refresh", null) != null
        name = prefs.getString("name", null)
    }

    fun signOut() {
        prefs.edit().remove("refresh").remove("name").apply()
        access = null
        signedIn = false
        name = null
    }

    // MARK: Signing in

    /** The YouTube TV app's client keys, read from youtube.com/tv like SmartTube does (kept a week). */
    private fun keys(): Pair<String, String> {
        val p = prefs
        val at = p.getLong("keysAt", 0)
        val id = p.getString("clientId", null)
        val secret = p.getString("clientSecret", null)
        if (id != null && secret != null && System.currentTimeMillis() - at < 7 * 86_400_000L) return id to secret
        val found = runCatching {
            val page = get("https://www.youtube.com/tv")
            val js = listOf(
                Regex("""id="base-js" src="(.*?)""""),
                Regex("""\.src = '(.*?m=base)'"""),
                Regex("""\.src = '(.*?)'; .\.id = 'base-js'"""),
            ).firstNotNullOfOrNull { it.find(page)?.groupValues?.get(1) } ?: error("no base js")
            val src = get(if (js.startsWith("http")) js else "https://www.youtube.com$js")
            val m = Regex("""clientId:"([-\w]+\.apps\.googleusercontent\.com)",\n?[$\w]+:"(\w+)"""").find(src) ?: error("no keys")
            m.groupValues[1] to m.groupValues[2]
        }.getOrNull()
        val (cid, cs) = found ?: (FALLBACK_ID to FALLBACK_SECRET)
        if (found != null) p.edit().putString("clientId", cid).putString("clientSecret", cs).putLong("keysAt", System.currentTimeMillis()).apply()
        return cid to cs
    }

    suspend fun startSignIn(): Code = withContext(Dispatchers.IO) {
        val (id, _) = keys()
        val device = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device", it).apply() }
        val o = post(
            "https://www.youtube.com/o/oauth2/device/code",
            JSONObject().put("client_id", id).put("device_id", device).put("model_name", "ytlr::").put("scope", SCOPE),
        )
        Code(
            userCode = o.getString("user_code"),
            url = o.optString("verification_url").ifBlank { "https://www.youtube.com/activate" },
            deviceCode = o.getString("device_code"),
            intervalMs = o.optLong("interval", 5) * 1000,
            expiresAt = System.currentTimeMillis() + o.optLong("expires_in", 1800) * 1000,
        )
    }

    /** True once the code was entered (and the account is saved); false while still waiting. */
    suspend fun poll(code: Code): Boolean = withContext(Dispatchers.IO) {
        val (id, secret) = keys()
        val o = post(
            "https://www.youtube.com/o/oauth2/token",
            JSONObject().put("code", code.deviceCode).put("client_id", id).put("client_secret", secret)
                .put("grant_type", "http://oauth.net/grant_type/device/1.0"),
            allowError = true,
        )
        when {
            o.has("refresh_token") -> {
                prefs.edit().putString("refresh", o.getString("refresh_token")).apply()
                access = o.optString("access_token").ifBlank { null }
                accessUntil = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000 - 60_000
                withContext(Dispatchers.Main) { signedIn = true }
                runCatching { loadName() }
                true
            }
            o.optString("error") in setOf("authorization_pending", "slow_down", "") -> false
            else -> error(o.optString("error_description").ifBlank { o.optString("error") })
        }
    }

    private suspend fun token(): String = lock.withLock {
        access?.takeIf { System.currentTimeMillis() < accessUntil }?.let { return it }
        val refresh = prefs.getString("refresh", null) ?: error("Not signed in to YouTube.")
        val (id, secret) = keys()
        val o = post(
            "https://www.youtube.com/o/oauth2/token",
            JSONObject().put("refresh_token", refresh).put("client_id", id).put("client_secret", secret).put("grant_type", "refresh_token"),
            allowError = true,
        )
        val t = o.optString("access_token").ifBlank {
            if (o.optString("error") == "invalid_grant") withContext(Dispatchers.Main) { signOut() }
            error("YouTube sign-in expired: sign in again.")
        }
        access = t
        accessUntil = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000 - 60_000
        t
    }

    private suspend fun loadName() {
        val o = innertube("account/accounts_list", JSONObject().put("accountReadMask", JSONObject().put("returnOwner", true)))
        val n = find(o, "accountName")?.let(::text)
        if (!n.isNullOrBlank()) {
            prefs.edit().putString("name", n).apply()
            withContext(Dispatchers.Main) { name = n }
        }
    }

    // MARK: Pages

    /** A library page (see [pages]) or a playlist ("VL…"), as rows. */
    suspend fun page(browseId: String): List<Shelf> = pageWithMore(browseId).first

    /** A page and the token for its next part (long histories, playlists and feeds come in parts). */
    suspend fun pageWithMore(browseId: String): Pair<List<Shelf>, String?> = withContext(Dispatchers.IO) {
        if (name == null) runCatching { loadName() }
        val o = innertube("browse", JSONObject().put("browseId", browseId))
        shelves(o) to next(o)
    }

    /** The next part of a page, from [pageWithMore]'s token. */
    suspend fun more(token: String): Pair<List<Shelf>, String?> = withContext(Dispatchers.IO) {
        val o = innertube("browse", JSONObject().put("continuation", token))
        shelves(o) to next(o)
    }

    /** The continuation token in a TV page: nextContinuationData, or a continuation command's token. */
    internal fun next(o: Any?): String? {
        when (o) {
            is JSONObject -> {
                o.optJSONObject("nextContinuationData")
                    ?.optString("continuation")?.takeIf { it.isNotBlank() }?.let { return it }
                o.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }?.let { return it }
                for (k in o.keys()) next(o.get(k))?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) next(o.get(i))?.let { return it }
        }
        return null
    }

    /** "Continue watching": started, unfinished videos from your history. */
    suspend fun continueWatching(): List<Tube.Video> =
        page("FEhistory").flatMap { it.videos }.filter { it.progress in 0.03f..0.95f }.distinctBy { it.id }

    private suspend fun innertube(endpoint: String, body: JSONObject): JSONObject {
        val ctx = JSONObject().put(
            "client",
            JSONObject().put("clientName", "TVHTML5").put("clientVersion", TV_VERSION).put("hl", "en").put("gl", "US")
                .put("userAgent", TV_UA),
        )
        body.put("context", ctx)
        val t = token()
        return post(
            "https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false", body,
            headers = mapOf(
                "Authorization" to "Bearer $t",
                "X-Youtube-Client-Name" to "7",
                "X-Youtube-Client-Version" to TV_VERSION,
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/tv",
            ),
        )
    }

    // MARK: Reading YouTube's TV pages

    private fun text(o: Any?): String? = when (o) {
        is JSONObject -> o.optString("simpleText").ifBlank {
            o.optJSONArray("runs")?.let { r -> (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text").orEmpty() } }.orEmpty()
        }.ifBlank { o.optString("content").ifBlank { null } }
        is String -> o
        else -> null
    }

    private fun find(o: Any?, key: String): Any? {
        when (o) {
            is JSONObject -> {
                if (o.has(key)) return o.get(key)
                for (k in o.keys()) find(o.get(k), key)?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) find(o.get(i), key)?.let { return it }
        }
        return null
    }

    private fun path(o: JSONObject?, vararg keys: String): Any? {
        var cur: Any? = o
        for (k in keys) cur = when (cur) {
            is JSONObject -> cur.opt(k)
            is JSONArray -> k.toIntOrNull()?.let { cur.opt(it) }
            else -> return null
        }
        return cur
    }

    internal fun shelves(root: JSONObject): List<Shelf> {
        val out = ArrayList<Shelf>()
        fun walk(o: Any?, inShelf: Boolean) {
            when (o) {
                is JSONObject -> {
                    val shelf = o.optJSONObject("shelfRenderer") ?: o.optJSONObject("gridRenderer")?.takeIf { !inShelf }
                    if (shelf != null && !inShelf) {
                        val title = text(find(shelf.opt("headerRenderer"), "title")) ?: text(shelf.opt("title")) ?: ""
                        val (videos, lists) = tiles(shelf)
                        if (videos.isNotEmpty() || lists.isNotEmpty()) out += Shelf(title, videos, lists)
                        return
                    }
                    for (k in o.keys()) walk(o.get(k), inShelf)
                }
                is JSONArray -> for (i in 0 until o.length()) walk(o.get(i), inShelf)
            }
        }
        walk(root, false)
        if (out.isEmpty()) {
            val (v, p) = tiles(root)
            if (v.isNotEmpty() || p.isNotEmpty()) out += Shelf("", v, p)
        }
        return out
    }

    /** Every video and playlist tile inside [o]. */
    private fun tiles(o: Any?): Pair<List<Tube.Video>, List<Playlist>> {
        val videos = LinkedHashMap<String, Tube.Video>()
        val lists = LinkedHashMap<String, Playlist>()
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("tileRenderer")?.let { t -> tile(t, videos, lists); return }
                    for (k in listOf("videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer")) {
                        x.optJSONObject(k)?.let { v -> classic(v)?.let { videos.putIfAbsent(it.id, it) }; return }
                    }
                    for (k in x.keys()) walk(x.get(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.get(i))
            }
        }
        walk(o)
        return videos.values.toList() to lists.values.toList()
    }

    private fun thumbOf(thumbs: Any?): String? {
        val arr = (thumbs as? JSONObject)?.optJSONArray("thumbnails") ?: thumbs as? JSONArray ?: return null
        var best: String? = null
        var w = -1
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            if (t.optInt("width", 0) >= w) { w = t.optInt("width", 0); best = t.optString("url") }
        }
        return best?.let { if (it.startsWith("//")) "https:$it" else it }
    }

    private fun tile(t: JSONObject, videos: MutableMap<String, Tube.Video>, lists: MutableMap<String, Playlist>) {
        val meta = path(t, "metadata", "tileMetadataRenderer") as? JSONObject
        val title = text(meta?.opt("title")).orEmpty()
        val lines = (meta?.optJSONArray("lines"))?.let { ls ->
            (0 until ls.length()).flatMap { i ->
                val items = path(ls.optJSONObject(i), "lineRenderer", "items") as? JSONArray ?: return@flatMap emptyList<String>()
                (0 until items.length()).mapNotNull { j -> text(path(items.optJSONObject(j), "lineItemRenderer", "text")) }
            }
        }.orEmpty().filter { it.isNotBlank() && it != "•" }
        val header = path(t, "header", "tileHeaderRenderer") as? JSONObject
        val thumb = thumbOf(header?.opt("thumbnail"))
        var progress = 0f
        var duration = ""
        var live = false
        header?.optJSONArray("thumbnailOverlays")?.let { ov ->
            for (i in 0 until ov.length()) {
                val x = ov.optJSONObject(i) ?: continue
                x.optJSONObject("thumbnailOverlayResumePlaybackRenderer")?.let { progress = it.optInt("percentDurationWatched", 0) / 100f }
                x.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let {
                    duration = text(it.opt("text")).orEmpty()
                    live = it.optString("style") == "LIVE"
                }
            }
        }
        val cmd = t.optJSONObject("onSelectCommand")
        val videoId = (path(cmd, "watchEndpoint", "videoId") as? String)
            ?: t.optString("contentId").takeIf { t.optString("contentType").endsWith("VIDEO") && it.length == 11 }
        val browse = path(cmd, "browseEndpoint", "browseId") as? String
        val playlist = (path(cmd, "watchPlaylistEndpoint", "playlistId") as? String)?.let { "VL$it" }
        when {
            videoId != null -> videos.putIfAbsent(
                videoId,
                Tube.Video(
                    id = videoId, url = "https://www.youtube.com/watch?v=$videoId", title = title,
                    channel = lines.firstOrNull().orEmpty(), thumb = thumb ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    seconds = seconds(duration), live = live, views = -1, ago = lines.drop(1).joinToString(" · ").ifBlank { null },
                    progress = progress,
                ),
            )
            (browse?.startsWith("VL") == true) || playlist != null -> {
                val id = browse?.takeIf { it.startsWith("VL") } ?: playlist!!
                lists.putIfAbsent(id, Playlist(id, title, thumb, lines.joinToString(" · ")))
            }
        }
    }

    private fun classic(v: JSONObject): Tube.Video? {
        val id = v.optString("videoId").takeIf { it.length == 11 } ?: return null
        return Tube.Video(
            id, "https://www.youtube.com/watch?v=$id", text(v.opt("title")).orEmpty(),
            text(v.opt("shortBylineText")) ?: text(v.opt("ownerText")).orEmpty(),
            thumbOf(v.opt("thumbnail")) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            seconds(text(v.opt("lengthText")).orEmpty()), false, -1, null,
        )
    }

    private fun seconds(s: String): Long =
        s.split(':').mapNotNull { it.trim().toLongOrNull() }.takeIf { it.isNotEmpty() && s.contains(':') }
            ?.fold(0L) { acc, n -> acc * 60 + n } ?: 0L

    // MARK: HTTP

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", TV_UA)
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun post(url: String, body: JSONObject, headers: Map<String, String> = emptyMap(), allowError: Boolean = false): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", TV_UA)
            for ((k, v) in headers) c.setRequestProperty(k, v)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299 && !allowError) error("YouTube answered $code")
            return runCatching { JSONObject(text) }.getOrElse { JSONObject().put("error", "http_$code") }
        } finally {
            c.disconnect()
        }
    }
}
