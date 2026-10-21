package dev.nuvioremote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * What was sent to the TV, newest first, kept on the phone: the "Continue watching" row. For a series it remembers
 * the episode played and the one after it, so "Next episode" is one tap.
 */
class History(context: Context) {
    data class Entry(
        val item: Meta.Item,
        val season: Int = 0,
        val episode: Int = 0,
        val episodeName: String? = null,
        val nextSeason: Int = 0,        // 0 = no next episode out yet (or a movie)
        val nextEpisode: Int = 0,
        val nextName: String? = null,
        val at: Long = System.currentTimeMillis(),
    ) {
        val hasNext: Boolean get() = nextSeason > 0 && nextEpisode > 0
    }

    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun load(): List<Entry> = runCatching {
        val a = JSONArray(prefs.getString(KEY, "[]"))
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::entry) }
    }.getOrDefault(emptyList())

    /** Adds (or moves to the front) and returns the new list. */
    fun add(e: Entry): List<Entry> {
        val list = (listOf(e) + load().filter { it.item.id != e.item.id }).take(MAX)
        save(list)
        return list
    }

    fun remove(id: String): List<Entry> {
        val list = load().filter { it.item.id != id }
        save(list)
        return list
    }

    private fun save(list: List<Entry>) {
        prefs.edit().putString(KEY, JSONArray(list.map(::json)).toString()).apply()
    }

    private fun json(e: Entry) = JSONObject()
        .put("id", e.item.id).put("name", e.item.name).put("series", e.item.series)
        .put("poster", e.item.poster).put("background", e.item.background).put("logo", e.item.logo)
        .put("year", e.item.year).put("rating", e.item.rating)
        .put("season", e.season).put("episode", e.episode).put("episodeName", e.episodeName)
        .put("nextSeason", e.nextSeason).put("nextEpisode", e.nextEpisode).put("nextName", e.nextName)
        .put("at", e.at)

    private fun entry(o: JSONObject): Entry? {
        val id = o.optString("id").takeIf { Title.isImdbId(it) } ?: return null
        fun s(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
        return Entry(
            item = Meta.Item(
                id = id, name = o.optString("name"), series = o.optBoolean("series"),
                poster = s("poster"), background = s("background"), logo = s("logo"), year = s("year"), rating = s("rating"),
            ),
            season = o.optInt("season"), episode = o.optInt("episode"), episodeName = s("episodeName"),
            nextSeason = o.optInt("nextSeason"), nextEpisode = o.optInt("nextEpisode"), nextName = s("nextName"),
            at = o.optLong("at"),
        )
    }

    private companion object {
        const val KEY = "entries"
        const val MAX = 20
    }
}
