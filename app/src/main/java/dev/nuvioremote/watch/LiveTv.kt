package dev.nuvioremote.watch

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/**
 * Live TV from the same setup as Nuvio Launcher (Nuvio One): its playlists and Xtream logins come from the launcher's
 * Setup Sync for your Nuvio account, and the channel list is read here the way the launcher reads it, so a channel
 * has the same key ("<playlist id>|<tvg-id>|<name>") and opens on a box with nuvio://livetv/channel/<key>.
 */
object LiveTv {
    data class Playlist(
        val id: String,
        val name: String,
        val url: String,
        val enabled: Boolean,
        val userAgent: String,
        val xtreamServer: String,
        val xtreamUsername: String,
        val xtreamPassword: String,
        val streamFormat: String,
        val importLive: Boolean,
        val stalker: Boolean,
        /** The guide links in the playlist itself count, unless that's turned off in the launcher. */
        val ownGuide: Boolean = true,
        val guideShift: Int = 0,
    ) {
        val xtream: Boolean get() = !stalker && xtreamServer.isNotBlank()
    }

    data class Channel(
        val key: String,
        val playlist: String,
        val name: String,
        val group: String,
        val logo: String?,
        val number: Int?,
        val url: String,
        val headers: Map<String, String>,
        /** Xtream only: where its now/next comes from (get_short_epg). */
        val epg: String? = null,
    )

    /** A programme in the guide. */
    data class Programme(val title: String, val startMs: Long, val endMs: Long, val about: String = "")

    data class Lineup(
        val playlists: List<Playlist>,
        val channels: List<Channel>,
        val favorites: List<String>,
        /** Playlists that couldn't be read, with why. */
        val problems: List<String>,
        val loadedAt: Long,
        /** Where these playlists' TV guides are. */
        val guides: List<GuideSource> = emptyList(),
    )

    private const val UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"

    // MARK: The setup

    fun playlists(data: JSONObject): List<Playlist> {
        val raw = data.optJSONObject("playlists")?.optString("v").orEmpty()
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val type = o.optString("sourceType")
            Playlist(
                id = o.optString("id"),
                name = o.optString("name").ifBlank { "Playlist" },
                url = o.optString("url"),
                enabled = o.optBoolean("enabled", true),
                userAgent = o.optString("userAgent"),
                xtreamServer = o.optString("xtreamServer"),
                xtreamUsername = o.optString("xtreamUsername"),
                xtreamPassword = o.optString("xtreamPassword"),
                streamFormat = o.optString("streamFormat").ifBlank { "auto" },
                importLive = o.optBoolean("importLive", true),
                stalker = type == "stalker" || o.has("stalkerConfig"),
                ownGuide = o.optBoolean("useEmbeddedEpg", true),
                guideShift = o.optInt("guideShiftMinutes", 0),
            )
        }
    }

    /** Favorites of every profile ("favorites", "favorites_p2", …), the main one first. */
    fun favorites(data: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        val keys = data.keys().asSequence().filter { it == "favorites" || Regex("""favorites_p\d+""").matches(it) }.sorted()
        for (k in keys) {
            val v = data.optJSONObject(k)?.optString("v") ?: continue
            runCatching { JSONArray(v) }.getOrNull()?.let { a -> for (i in 0 until a.length()) out += a.optString(i) }
        }
        return out.toList()
    }

    /** Guides added in the launcher by hand, when its sync has them. */
    internal fun guides(data: JSONObject): List<GuideSource> {
        val arr = runCatching { JSONArray(data.optJSONObject("epg_sources")?.optString("v").orEmpty()) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url").trim()
            if (!o.optBoolean("enabled", true) || !url.startsWith("http", true)) null else GuideSource(url, o.optString("userAgent"), o.optInt("shiftMinutes", 0))
        }
    }

    /** The guide links on an M3U's first line. */
    internal fun headerGuides(line: String): List<String> {
        if (!line.trimStart('\uFEFF', ' ').startsWith("#EXTM3U", true)) return emptyList()
        return attr.findAll(line).filter { it.groupValues[1].lowercase() in setOf("url-tvg", "x-tvg-url", "tvg-url") }
            .flatMap { it.groupValues[2].split(',') }.map { it.trim() }.filter { it.startsWith("http", true) }.distinct().toList()
    }

    // MARK: Channels

    suspend fun load(context: Context, data: JSONObject): Lineup = coroutineScope {
        val lists = playlists(data).filter { it.enabled && it.importLive }
        val problems = java.util.Collections.synchronizedList(ArrayList<String>())
        val headers = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        val parts = lists.map { pl ->
            async(Dispatchers.IO) {
                when {
                    pl.stalker -> Result.failure(IllegalStateException("${pl.name}: portals play on the TV only"))
                    pl.xtream -> runCatching { xtream(pl) }
                    pl.url.isNotBlank() -> runCatching { m3u(pl) { headers[pl.id] = it } }
                    else -> Result.success(emptyList())
                }.onFailure { problems += if (it.message?.startsWith(pl.name) == true) it.message!! else "${pl.name}: ${it.message ?: "couldn't load"}" }
                    .getOrDefault(emptyList())
            }
        }.awaitAll()
        val own = lists.filter { it.ownGuide }.flatMap { pl ->
            val urls = if (pl.xtream) listOf("${xtreamBase(pl.xtreamServer)}/xmltv.php?username=${enc(pl.xtreamUsername)}&password=${enc(pl.xtreamPassword)}") else headers[pl.id].orEmpty()
            urls.map { GuideSource(it, pl.userAgent, pl.guideShift) }
        }
        val lineup = Lineup(lists, parts.flatten(), favorites(data), problems, System.currentTimeMillis(), (own + guides(data)).distinctBy { it.url })
        save(context, lineup)
        lineup
    }

    private fun xtreamBase(raw: String): String {
        var s = raw.trim()
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
        return runCatching {
            val u = URL(s)
            u.protocol + "://" + u.host + (if (u.port > 0) ":${u.port}" else "")
        }.getOrDefault(s.trimEnd('/'))
    }

    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8")

    /** An Xtream login through its API, as the launcher does: categories in the provider's order, then the streams. */
    private fun xtream(pl: Playlist): List<Channel> {
        val base = xtreamBase(pl.xtreamServer)
        val api = "$base/player_api.php?username=${enc(pl.xtreamUsername)}&password=${enc(pl.xtreamPassword)}"
        val info = JSONObject(text(api, pl.userAgent))
        val user = info.optJSONObject("user_info") ?: error("not an Xtream server")
        if (user.optString("auth") == "0") error("login failed")
        val allowed = user.optJSONArray("allowed_output_formats")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.toSet() }.orEmpty()
        val ext = when (pl.streamFormat) {
            "ts" -> "ts"
            "m3u8" -> "m3u8"
            else -> if (allowed.isNotEmpty() && "ts" !in allowed && "m3u8" in allowed) "m3u8" else "ts"
        }
        val categories = LinkedHashMap<String, String>()
        runCatching {
            val arr = JSONArray(text("$api&action=get_live_categories", pl.userAgent))
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { categories[it.optString("category_id")] = it.optString("category_name") }
        }
        val order = HashMap<String, Int>().also { m -> categories.keys.forEachIndexed { i, id -> m[id] = i } }
        val byCategory = java.util.TreeMap<Int, MutableList<Triple<Map<String, String>, String, String>>>()
        open("$api&action=get_live_streams", pl.userAgent).use { input ->
            JsonReader(input.reader()).use { r ->
                val keyed = r.peek() == JsonToken.BEGIN_OBJECT
                if (keyed) r.beginObject() else r.beginArray()
                while (r.hasNext()) {
                    if (keyed) {
                        r.nextName()
                        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                    }
                    val f = HashMap<String, String>()
                    r.beginObject()
                    while (r.hasNext()) {
                        val n = r.nextName()
                        when (r.peek()) {
                            JsonToken.STRING, JsonToken.NUMBER -> f[n] = r.nextString()
                            JsonToken.BOOLEAN -> f[n] = r.nextBoolean().toString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                    val id = f["stream_id"]?.takeIf { it.isNotBlank() } ?: continue
                    val title = (f["name"] ?: "Channel $id").replace("\n", " ").trim()
                    val url = "$base/live/${enc(pl.xtreamUsername)}/${enc(pl.xtreamPassword)}/$id.$ext"
                    byCategory.getOrPut(order[f["category_id"]] ?: Int.MAX_VALUE) { ArrayList() } += Triple(f, title, url)
                }
                if (keyed) r.endObject() else r.endArray()
            }
        }
        val used = HashSet<String>()
        val headers = if (pl.userAgent.isNotBlank()) mapOf("User-Agent" to pl.userAgent) else emptyMap()
        return byCategory.values.flatten().map { (f, title, url) ->
            val tvgId = f["epg_channel_id"]?.takeIf { it.isNotBlank() }
            Channel(
                key = unique("${pl.id}|${tvgId ?: ""}|$title", used),
                playlist = pl.name,
                name = title,
                group = categories[f["category_id"]] ?: "Uncategorized",
                logo = f["stream_icon"]?.takeIf { it.isNotBlank() },
                number = f["num"]?.toIntOrNull(),
                url = url,
                headers = headers,
                epg = f["stream_id"]?.let { "$api&action=get_short_epg&stream_id=$it&limit=2" },
            )
        }
    }

    /** What's on now and next (Xtream channels; empty when the provider has no guide for it). */
    suspend fun nowNext(c: Channel): List<Programme> = withContext(Dispatchers.IO) {
        val url = c.epg ?: return@withContext emptyList()
        runCatching { parseShortEpg(JSONObject(text(url, c.headers["User-Agent"].orEmpty()))) }.getOrDefault(emptyList())
    }

    /** The next dozen or so programmes of an Xtream channel, for a game later today. */
    suspend fun programmes(c: Channel): List<Programme> = nowNext(c.copy(epg = c.epg?.replace("&limit=2", "&limit=16")))

    /** Xtream's get_short_epg: titles are usually base64, times in seconds. */
    internal fun parseShortEpg(o: JSONObject): List<Programme> {
        val arr = o.optJSONArray("epg_listings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            fun plain(raw: String) = runCatching {
                String(java.util.Base64.getDecoder().decode(raw), Charsets.UTF_8).takeIf { t -> t.isNotBlank() && t.all { !it.isISOControl() || it.isWhitespace() } }
            }.getOrNull() ?: raw
            val title = plain(e.optString("title")).trim()
            val start = e.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val end = (e.optString("stop_timestamp").ifBlank { e.optString("end_timestamp") }).toLongOrNull() ?: return@mapNotNull null
            Programme(title, start * 1000, end * 1000, plain(e.optString("description")).take(300))
        }.sortedBy { it.startMs }
    }

    private val attr = Regex("""([\w-]+)="([^"]*)"""")
    private val vod = Regex("""/(movie|movies|series|vod)/""", RegexOption.IGNORE_CASE)

    /** An M3U playlist: #EXTINF lines with their attributes, #EXTVLCOPT headers, then the link. */
    private fun m3u(pl: Playlist, guides: (List<String>) -> Unit): List<Channel> =
        open(pl.url, pl.userAgent).bufferedReader().useLines { lines ->
            var first = true
            parseM3u(lines.onEach { if (first && it.isNotBlank()) { first = false; guides(headerGuides(it)) } }, pl)
        }

    /** Reads an M3U's lines into channels, keyed like Nuvio Launcher (see [LiveTv]); film and series links skipped. */
    internal fun parseM3u(lines: Sequence<String>, pl: Playlist): List<Channel> {
        val out = ArrayList<Channel>()
        val used = HashSet<String>()
        run {
            var info: Map<String, String>? = null
            var name = ""
            val headers = HashMap<String, String>()
            for (raw in lines) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXTINF", true) -> {
                        val comma = line.lastIndexOf("\",").let { if (it >= 0) it + 1 else line.indexOf(',') }
                        info = attr.findAll(if (comma > 0) line.substring(0, comma) else line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        name = if (comma >= 0) line.substring(comma + 1).trim() else ""
                        headers.clear()
                    }
                    line.startsWith("#EXTVLCOPT:", true) -> {
                        val opt = line.substringAfter(':')
                        val k = opt.substringBefore('=').trim().lowercase()
                        val v = opt.substringAfter('=', "").trim()
                        when (k) {
                            "http-user-agent" -> headers["User-Agent"] = v
                            "http-referrer", "http-referer" -> headers["Referer"] = v
                            "http-origin" -> headers["Origin"] = v
                        }
                    }
                    line.isEmpty() || line.startsWith("#") -> {}
                    info != null -> {
                        val i = info!!
                        info = null
                        if (vod.containsMatchIn(line)) continue
                        val title = name.ifBlank { i["tvg-name"].orEmpty() }.ifBlank { "Channel" }
                        val tvgId = i["tvg-id"]?.takeIf { it.isNotBlank() }
                        val h = HashMap(headers)
                        if ("User-Agent" !in h && pl.userAgent.isNotBlank()) h["User-Agent"] = pl.userAgent
                        out += Channel(
                            key = unique("${pl.id}|${tvgId ?: ""}|$title", used),
                            playlist = pl.name,
                            name = title,
                            group = i["group-title"]?.takeIf { it.isNotBlank() } ?: "Uncategorized",
                            logo = i["tvg-logo"]?.takeIf { it.isNotBlank() },
                            number = (i["tvg-chno"] ?: i["channel-number"])?.toIntOrNull(),
                            url = line,
                            headers = h,
                        )
                    }
                }
            }
        }
        return out
    }

    private fun unique(base: String, used: MutableSet<String>): String {
        var key = base
        var n = 2
        while (!used.add(key)) key = "$base#${n++}"
        return key
    }

    internal fun open(url: String, ua: String): InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", ua.ifBlank { UA })
        c.setRequestProperty("Accept-Encoding", "gzip")
        val code = c.responseCode
        if (code !in 200..299) {
            c.disconnect()
            error("the server answered $code")
        }
        val s = c.inputStream
        if (c.contentEncoding.equals("gzip", true)) {
            return unzip(GZIPInputStream(s))        // a .gz file sent compressed once more
        }
        return unzip(s)
    }

    /** Opens a gzip file, whatever its name or the server says it is. */
    internal fun unzip(s: InputStream): InputStream {
        val b = java.io.BufferedInputStream(s, 64 * 1024)
        b.mark(2)
        val gz = b.read() == 0x1f && b.read() == 0x8b
        b.reset()
        return if (gz) GZIPInputStream(b, 64 * 1024) else b
    }

    private fun text(url: String, ua: String) = open(url, ua).bufferedReader().use { it.readText() }

    // MARK: Cache (so the list shows at once next time; reloaded in the background)

    private fun file(context: Context) = File(context.filesDir, "livetv.json")

    private fun save(context: Context, l: Lineup) = runCatching {
        val o = JSONObject().put("at", l.loadedAt)
            .put("favorites", JSONArray(l.favorites))
            .put("problems", JSONArray(l.problems))
            .put("guides", JSONArray(l.guides.map { JSONObject().put("u", it.url).put("a", it.userAgent).put("s", it.shiftMinutes) }))
            .put("channels", JSONArray().also { a ->
                for (c in l.channels) a.put(
                    JSONObject().put("k", c.key).put("p", c.playlist).put("n", c.name).put("g", c.group)
                        .put("l", c.logo ?: "").put("c", c.number ?: -1).put("u", c.url)
                        .put("h", JSONObject(c.headers as Map<*, *>)).put("e", c.epg ?: ""),
                )
            })
        file(context).writeText(o.toString())
    }

    /** The channels, for screens that only look them up: the saved list, loaded anew when there's none or it's over a day old. */
    suspend fun lineup(context: Context, account: dev.nuvioremote.AccountSync): Lineup? {
        val saved = cached(context)
        if (saved != null && saved.channels.isNotEmpty() && System.currentTimeMillis() - saved.loadedAt < 24 * 3_600_000L) return saved
        if (!account.signedIn) return saved
        val setup = try { account.liveTvSetup() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
        return setup?.let { load(context, it) }?.takeIf { it.channels.isNotEmpty() } ?: saved
    }

    suspend fun cached(context: Context): Lineup? = withContext(Dispatchers.IO) {
        runCatching {
            val o = JSONObject(file(context).readText())
            val a = o.getJSONArray("channels")
            val chans = (0 until a.length()).map { i ->
                val c = a.getJSONObject(i)
                val h = c.optJSONObject("h")
                Channel(
                    c.getString("k"), c.optString("p"), c.optString("n"), c.optString("g"),
                    c.optString("l").ifBlank { null }, c.optInt("c", -1).takeIf { it >= 0 }, c.optString("u"),
                    h?.keys()?.asSequence()?.associateWith { h.optString(it) }.orEmpty(),
                    c.optString("e").ifBlank { null },
                )
            }
            val fav = o.optJSONArray("favorites")?.let { f -> (0 until f.length()).map { f.optString(it) } }.orEmpty()
            val probs = o.optJSONArray("problems")?.let { f -> (0 until f.length()).map { f.optString(it) } }.orEmpty()
            // Saved by a version before guides: old, so it's loaded anew and gets them.
            val guides = o.optJSONArray("guides")?.let { f -> (0 until f.length()).mapNotNull { f.optJSONObject(it) }.map { GuideSource(it.optString("u"), it.optString("a"), it.optInt("s")) } }
            Lineup(emptyList(), chans, fav, probs, if (guides == null) 0L else o.optLong("at"), guides.orEmpty())
        }.getOrNull()
    }
}
