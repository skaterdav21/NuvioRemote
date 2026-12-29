package dev.nuvioremote.watch

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.nuvioremote.Meta
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.party.Watching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What each profile of the Nuvio account is playing, on any device, at home or away.
 *
 * Nuvio tells an addon that asks for it when something starts, pauses, jumps and stops, and where it's at. The addon is
 * a small service on your own Cloudflare account (now-watching/ in this repo), with one link per profile; this reads
 * it. The player does nothing extra for it: the report is one tiny request beside the playback, and the time line here
 * moves on by itself in between.
 */
object NowWatching {
    /** One profile's playback, or a past one ([state] null). */
    data class Session(
        val profile: Int, val device: String, val app: String, val type: String, val video: String,
        val state: State?, val positionMs: Long, val durationMs: Long,
        /** When it was last heard of, on SystemClock.elapsedRealtime. */
        val at: Long,
    ) {
        enum class State { Playing, Paused }
        val key get() = "$profile|$device|$video"
        val title: Title get() = title(video, type)
        fun positionAt(now: Long): Long {
            val p = if (state == State.Playing) positionMs + (now - at).coerceAtLeast(0L) else positionMs
            return if (durationMs > 0L) p.coerceAtMost(durationMs) else p
        }
    }

    data class Title(val id: String, val series: Boolean, val season: Int, val episode: Int)
    data class Feed(val now: List<Session>, val recent: List<Session>)

    var feed by mutableStateOf<Feed?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var server by mutableStateOf<String?>(null)
        private set
    private var loaded = false

    const val DEPLOY = "https://deploy.workers.cloudflare.com/?url=https://github.com/skaterdav21/NuvioRemote/tree/main/now-watching"
    private val OURS = Regex("""/p/[0-9a-f]{40}/\d+(/manifest\.json)?/?$""")

    private fun prefs(c: Context) = c.getSharedPreferences("watching", Context.MODE_PRIVATE)

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        server = prefs(context).getString("server", null)
    }

    /** Made on this phone and only used to read; the links on the TVs carry a hash of it, which can only report. */
    private fun key(context: Context): String = prefs(context).getString("key", null)
        ?: ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            .also { prefs(context).edit().putString("key", it).commit() }

    internal fun house(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)

    fun link(context: Context, profile: Int): String = "$server/p/${house(key(context))}/$profile/manifest.json"

    /** What was pasted, as the service's address; null when it isn't one. */
    internal fun address(raw: String): String? {
        val t = raw.trim().let { if ("://" in it) it else "https://$it" }
        val u = runCatching { URL(t) }.getOrNull() ?: return null
        if (u.host.isNullOrBlank() || (u.protocol != "https" && u.host != "127.0.0.1")) return null
        if ('.' !in u.host || ' ' in u.host) return null
        return "${u.protocol}://${u.host}" + if (u.port > 0) ":${u.port}" else ""
    }

    /** Tries the pasted address and keeps it when Now watching answers there. */
    suspend fun connect(context: Context, raw: String) {
        val a = address(raw) ?: throw IOException("That isn't an address. It looks like https://now-watching.yourname.workers.dev")
        val f = parse(ask(a, key(context)), SystemClock.elapsedRealtime())
        prefs(context).edit().putString("server", a).apply()
        server = a
        feed = f
        problem = null
    }

    fun disconnect(context: Context) {
        prefs(context).edit().remove("server").apply()
        server = null
        feed = null
        problem = null
    }

    suspend fun forgetHistory(context: Context) {
        val s = server ?: return
        ask(s, key(context), "DELETE")
        refresh(context)
    }

    suspend fun refresh(context: Context) {
        load(context)
        val s = server ?: return
        try {
            val f = parse(ask(s, key(context)), SystemClock.elapsedRealtime())
            if (server != s) return
            feed = f
            problem = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = e.message ?: "Now watching didn't answer."
        }
    }

    private suspend fun ask(server: String, key: String, method: String = "GET"): JSONObject = withContext(Dispatchers.IO) {
        val c = try { URL("$server/now").openConnection() as HttpURLConnection } catch (e: Exception) { throw IOException("That address doesn't work.") }
        try {
            c.requestMethod = method
            c.connectTimeout = 8_000
            c.readTimeout = 10_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer $key")
            val code = try { c.responseCode } catch (e: IOException) { throw IOException("Couldn't reach Now watching. Check the internet and the address.") }
            if (code !in 200..299) throw IOException(if (code == 404) "Now watching isn't at that address." else "Now watching answered $code.")
            runCatching { JSONObject(c.inputStream.bufferedReader().use { it.readText() }) }.getOrNull()
                ?.takeIf { it.has("now") || it.has("ok") } ?: throw IOException("Something else is at that address, not Now watching.")
        } finally {
            c.disconnect()
        }
    }

    internal fun parse(o: JSONObject, now: Long): Feed {
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { i ->
            val s = a!!.optJSONObject(i) ?: return@mapNotNull null
            Session(
                profile = s.optInt("profile", 1), device = s.optString("device"), app = s.optString("app").ifBlank { "Nuvio" },
                type = s.optString("type"), video = s.optString("video").ifBlank { return@mapNotNull null },
                state = when (s.optString("state")) { "playing" -> Session.State.Playing; "paused" -> Session.State.Paused; else -> null },
                positionMs = s.optLong("position"), durationMs = s.optLong("duration"), at = now - s.optLong("ago"),
            )
        }
        return Feed(list(o.optJSONArray("now")), list(o.optJSONArray("recent")))
    }

    /** Stremio's ids: tt0133093, tt0944947:1:2 (season, episode), tmdb:1396:1:2, kitsu:1:5 (episode only). */
    internal fun title(video: String, type: String): Title {
        val p = video.split(':')
        val named = !p[0].startsWith("tt") && p.size > 1
        val id = if (named) p[0] + ":" + p[1] else p[0]
        val rest = p.drop(if (named) 2 else 1).map { it.toIntOrNull() ?: 0 }
        val (season, episode) = when (rest.size) { 0 -> 0 to 0; 1 -> 1 to rest[0]; else -> rest[0] to rest[1] }
        return Title(id, type != "movie" || rest.isNotEmpty(), season, episode)
    }

    // MARK: On which profiles

    fun isOn(rows: List<NuvioAccount.AddonRow>, link: String) = rows.any { it.enabled && same(it.url, link) }

    /** Nuvio keeps links with or without /manifest.json. */
    private fun same(a: String, b: String) = a.trimEnd('/').removeSuffix("/manifest.json").equals(b.trimEnd('/').removeSuffix("/manifest.json"), true)

    /** The profile's addons with this link in (last, so nothing else moves) or out; links from an earlier setup go too. Null: already so. */
    internal fun withLink(rows: List<NuvioAccount.AddonRow>, link: String, on: Boolean): List<NuvioAccount.AddonRow>? {
        val others = rows.filterNot { OURS.containsMatchIn(it.url) }
        val out = if (on) others + NuvioAccount.AddonRow(link, null, true, others.size) else others
        val asIs = if (on) rows.size == others.size + 1 && isOn(rows, link) else rows.size == others.size
        return if (asIs) null else out
    }

    // MARK: With the boxes at home

    /** The box on the Wi-Fi that plays this very thing at this spot: it gives the room's name and the exact time. */
    internal fun boxFor(s: Session, boxes: List<Watching.OnTv>, now: Long): Watching.OnTv? {
        val t = s.title
        return boxes.filter { b ->
            b.item?.id == t.id && (!t.series || (b.showing.season == t.season && b.showing.episode == t.episode)) &&
                kotlin.math.abs(b.positionAt(now) - s.positionAt(now)) < 90_000
        }.minByOrNull { kotlin.math.abs(it.positionAt(now) - s.positionAt(now)) }
    }

    /** Who a profile's link stands for: profiles that use the first one's addons report as the first. */
    fun who(profile: Int, all: List<NuvioAccount.Profile>): String {
        val own = all.firstOrNull { it.index == profile }?.name ?: "Profile $profile"
        val sharing = if (profile == 1) all.filter { it.sharesAddons }.map { it.name } else emptyList()
        return (listOf(own) + sharing).joinToString(" or ")
    }

    private val pages = HashMap<String, Meta.Details?>()
    suspend fun details(t: Title): Meta.Details? {
        if (!t.id.startsWith("tt")) return null
        return pages[t.id] ?: Meta.details(t.id, t.series)?.also { pages[t.id] = it }
    }
    fun known(t: Title): Meta.Details? = pages[t.id]
}
