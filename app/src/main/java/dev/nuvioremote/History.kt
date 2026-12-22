package dev.nuvioremote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * What was sent to the TV, newest first, kept on the phone: the "Continue watching" row. For a series it remembers
 * the episode played and the one after it, so "Next episode" is one tap. Each entry belongs to the Nuvio profile it
 * was played in ([Entry.owner]); the row only ever shows one profile's.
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
        /** The account and profile it was played in ([AccountSync.owner]), or "" when signed out. */
        val owner: String = "",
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
    fun add(e: Entry): List<Entry> = synchronized(lock) {
        val list = put(load(), e)
        save(list)
        return list
    }

    /** Takes a title out of one profile's list. */
    fun remove(id: String, owner: String): List<Entry> = synchronized(lock) {
        val list = load().filter { it.item.id != id || it.owner != owner }
        save(list)
        return list
    }

    private fun save(list: List<Entry>) {
        prefs.edit().putString(KEY, encode(list)).apply()
    }

    companion object {
        private const val KEY = "entries"
        private const val MAX = 20         // for each profile
        /** The app and a cast going on by itself (another thread) both write here. */
        private val lock = Any()

        /** [e] first; the same title stays in other profiles, and each profile keeps its own newest [MAX]. */
        fun put(list: List<Entry>, e: Entry): List<Entry> {
            val (mine, others) = list.partition { it.owner == e.owner }
            return (listOf(e) + mine.filter { it.item.id != e.item.id }).take(MAX) + others
        }

        /**
         * Continue watching for [owner] ("" signed out): the account's [row], plus what this phone sent in that
         * profile and the account doesn't know about yet. An entry older than the account's progress for the same
         * title ([seen]) gives way to it. Entries of other profiles never show, nor do ones from before profiles
         * were kept (nobody can tell whose they were).
         */
        fun merge(local: List<Entry>, owner: String, row: List<Entry>, seen: Map<String, Long>): List<Entry> {
            val mine = local.filter { it.owner == owner }
            if (owner.isEmpty()) return mine
            val fresh = mine.filter { l -> seen[l.item.id]?.let { l.at > it + 2 * 60_000 } ?: true }
            val ids = fresh.map { it.item.id }.toSet()
            return (fresh + row.filter { it.item.id !in ids }).sortedByDescending { it.at }.take(MAX)
        }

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
            .put("owner", e.owner)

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
                owner = o.optString("owner"),
            )
        }
    }
}
