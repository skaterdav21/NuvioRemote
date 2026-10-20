package dev.nuvioremote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Titles from Cinemeta, the free catalog Stremio and Nuvio use (no key): search by name, the popular and featured
 * rows, and a title's full page (description, logo, and for a series every episode with its still).
 */
object Meta {
    /** One poster in a list: enough to show it and to open its page. */
    data class Item(
        val id: String,
        val name: String,
        val series: Boolean,
        val poster: String? = null,
        val background: String? = null,
        val logo: String? = null,
        val year: String? = null,       // "2001", "2005-2013"
        val rating: String? = null,     // IMDb, "8.9"
        val genres: List<String> = emptyList(),
    )

    data class Episode(
        val season: Int,
        val episode: Int,
        val name: String,
        val thumbnail: String?,
        val overview: String?,
        val released: Instant?,
        val rating: String?,
    ) {
        val aired: Boolean get() = released == null || released.isBefore(Instant.now())
    }

    /** A title's page. [episodes] is empty for a movie (or a series Cinemeta has no episodes for). */
    data class Details(
        val item: Item,
        val description: String?,
        val runtime: String?,
        val cast: List<String>,
        val episodes: List<Episode>,
    ) {
        /** Seasons in order, specials (season 0) last. */
        val seasons: List<Int> get() = episodes.map { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

        /** The episode after this one (across seasons, specials skipped), if it's out. */
        fun after(season: Int, episode: Int): Episode? {
            val main = episodes.filter { it.season > 0 }
            val i = main.indexOfFirst { it.season == season && it.episode == episode }
            return if (i < 0) null else main.getOrNull(i + 1)?.takeIf { it.aired }
        }

        fun first(): Episode? = episodes.firstOrNull { it.season > 0 } ?: episodes.firstOrNull()
    }

    private const val CINEMETA = "https://v3-cinemeta.strem.io"
    private val pages = ConcurrentHashMap<String, Details>()
    private val rows = ConcurrentHashMap<String, List<Item>>()

    /** The rows on the home screen, in order: (title, type, catalog). */
    val homeRows = listOf(
        Triple("Popular movies", "movie", "top"),
        Triple("Popular shows", "series", "top"),
        Triple("Featured movies", "movie", "imdbRating"),
        Triple("Featured shows", "series", "imdbRating"),
        Triple("New movies", "movie", "year"),
    )

    /** Movies and series that match, best first: an exact name beats a partial one, whichever type it is. */
    suspend fun search(query: String): List<Item> = coroutineScope {
        val q = query.trim()
        if (q.isEmpty()) return@coroutineScope emptyList()
        val enc = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val movies = async { list("$CINEMETA/catalog/movie/top/search=$enc.json") }
        val shows = async { list("$CINEMETA/catalog/series/top/search=$enc.json") }
        val lower = q.lowercase()
        fun score(i: Item): Int {
            val n = i.name.lowercase()
            return when {
                n == lower -> 3
                n.startsWith(lower) -> 2
                n.contains(lower) -> 1
                else -> 0
            }
        }
        (movies.await().withIndex() + shows.await().withIndex())
            .sortedWith(compareBy({ -score(it.value) }, { it.index }))
            .map { it.value }
            .distinctBy { it.id }
    }

    /** A home row; cached for the session. */
    suspend fun catalog(type: String, catalog: String): List<Item> {
        val key = "$type/$catalog"
        rows[key]?.let { return it }
        return list("$CINEMETA/catalog/$type/$catalog.json").also { if (it.isNotEmpty()) rows[key] = it }
    }

    /** The full page. With no type (a shared IMDb link), both are asked and the one that knows it wins. */
    suspend fun details(id: String, series: Boolean? = null): Details? {
        pages[id]?.let { return it }
        val found = when (series) {
            true -> page("series", id)
            false -> page("movie", id)
            null -> coroutineScope {
                val movie = async { page("movie", id) }
                val show = async { page("series", id) }
                movie.await() ?: show.await()
            }
        }
        return found?.also { pages[id] = it }
    }

    private suspend fun page(type: String, id: String): Details? =
        get("$CINEMETA/meta/$type/$id.json", followRedirects = false)    // the wrong type redirects (307)
            ?.optJSONObject("meta")
            ?.takeIf { it.optString("name").isNotBlank() }
            ?.let { m ->
                Details(
                    item = item(m, type == "series").copy(id = id),
                    description = m.text("description"),
                    runtime = m.text("runtime"),
                    cast = m.optJSONArray("cast").strings().take(4),
                    episodes = if (type == "series") episodes(m.optJSONArray("videos")) else emptyList(),
                )
            }

    private fun episodes(videos: JSONArray?): List<Episode> {
        if (videos == null) return emptyList()
        return (0 until videos.length()).mapNotNull { i ->
            val v = videos.optJSONObject(i) ?: return@mapNotNull null
            val season = v.optInt("season", -1)
            val episode = v.optInt("episode", v.optInt("number", -1))
            if (season < 0 || episode < 0) return@mapNotNull null
            Episode(
                season = season,
                episode = episode,
                name = v.text("name") ?: v.text("title") ?: "Episode $episode",
                thumbnail = v.text("thumbnail")?.takeIf { it.startsWith("http") },
                overview = v.text("overview") ?: v.text("description"),
                released = v.text("released")?.let { runCatching { Instant.parse(it) }.getOrNull() },
                rating = v.text("rating")?.takeIf { it != "0" && it != "0.0" },
            )
        }.distinctBy { it.season to it.episode }.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    private suspend fun list(url: String): List<Item> {
        val metas = get(url)?.optJSONArray("metas") ?: return emptyList()
        return (0 until metas.length()).mapNotNull { i ->
            val m = metas.optJSONObject(i) ?: return@mapNotNull null
            val id = m.optString("imdb_id").ifBlank { m.optString("id") }
            if (!Title.isImdbId(id) || m.optString("name").isBlank()) null
            else item(m, m.optString("type") == "series")
        }
    }

    private fun item(m: JSONObject, series: Boolean) = Item(
        id = m.optString("imdb_id").ifBlank { m.optString("id") },
        name = m.optString("name"),
        series = series,
        poster = m.text("poster")?.takeIf { it.startsWith("http") },
        background = m.text("background")?.takeIf { it.startsWith("http") },
        logo = m.text("logo")?.takeIf { it.startsWith("http") },
        year = m.text("releaseInfo") ?: m.text("year"),
        rating = m.text("imdbRating"),
        genres = (m.optJSONArray("genres") ?: m.optJSONArray("genre")).strings().take(3),
    )

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

    /** Off the main thread; null on any failure (no internet, not found). */
    private suspend fun get(url: String, followRedirects: Boolean = true): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 6000
            c.readTimeout = 10000
            c.instanceFollowRedirects = followRedirects
            try {
                if (c.responseCode != 200) return@runCatching null
                JSONObject(c.inputStream.bufferedReader().readText())
            } finally {
                c.disconnect()
            }
        }.getOrNull()
    }
}
