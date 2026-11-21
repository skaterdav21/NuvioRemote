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
        // From the Nuvio account: where playback stopped. 0 when it isn't known (a title sent from this phone).
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val fromAccount: Boolean = false,
    ) {
        val hasNext: Boolean get() = nextSeason > 0 && nextEpisode > 0
        /** Started and not finished, per the account: play it again to resume it. */
        val resuming: Boolean get() = positionMs > 0 && !hasNext
        val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val minutesLeft: Int get() = if (durationMs > 0) ((durationMs - positionMs).coerceAtLeast(0) / 60_000).toInt() else 0
    }

    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)

    fun load(): List<Entry> = decode(prefs.getString(KEY, "[]"))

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
        prefs.edit().putString(KEY, encode(list)).apply()
    }

    companion object {
        private const val KEY = "entries"
        private const val MAX = 20

        fun encode(list: List<Entry>): String = JSONArray(list.map(::json)).toString()

        fun decode(text: String?): List<Entry> = runCatching {
            val a = JSONArray(text ?: "[]")
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::entry) }
        }.getOrDefault(emptyList())

        private fun json(e: Entry) = JSONObject()
            .put("id", e.item.id).put("name", e.item.name).put("series", e.item.series)
            .put("poster", e.item.poster).put("background", e.item.background).put("logo", e.item.logo)
            .put("year", e.item.year).put("rating", e.item.rating)
            .put("season", e.season).put("episode", e.episode).put("episodeName", e.episodeName)
            .put("nextSeason", e.nextSeason).put("nextEpisode", e.nextEpisode).put("nextName", e.nextName)
            .put("at", e.at)
            .put("position", e.positionMs).put("duration", e.durationMs).put("fromAccount", e.fromAccount)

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
                positionMs = o.optLong("position"), durationMs = o.optLong("duration"), fromAccount = o.optBoolean("fromAccount"),
            )
        }
    }
}
