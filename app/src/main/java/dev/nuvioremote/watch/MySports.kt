package dev.nuvioremote.watch

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** The channels you set right by hand: for one game, a team, a network or a league, and the ones that don't show a game. */
data class Fixes(val picks: Map<String, String> = emptyMap(), val hidden: Set<String> = emptySet()) {
    /** Your channels for [g] (key and why), the closest pick first: the game's own, its teams', its networks', its league's. */
    fun picked(g: Sports.Game): List<Pair<String, String>> {
        if (picks.isEmpty()) return emptyList()
        // Only the closest kind: a channel picked for this game goes before the network's usual one.
        val kinds = listOf(
            listOf(game(g) to "Your pick for this game"),
            listOfNotNull(g.away, g.home).filter { it.id.isNotEmpty() }.map { team(g.league.id, it.id) to "Your pick for ${it.name}" },
            g.broadcasts.map { network(it) to "Your pick for $it" },
            listOf(league(g.league.id) to "Your pick for ${g.league.name}"),
        )
        return kinds.firstNotNullOfOrNull { k -> k.mapNotNull { (id, why) -> picks[id]?.let { it to why } }.distinctBy { it.first }.ifEmpty { null } }.orEmpty()
    }

    fun hidden(g: Sports.Game): List<String> = hidden.mapNotNull { h -> h.removePrefix(g.id + "|").takeIf { it != h } }

    fun toJson(): JSONObject = JSONObject().put("picks", JSONObject(picks as Map<*, *>)).put("hidden", JSONArray(hidden.toList()))

    companion object {
        fun game(g: Sports.Game) = "game:" + g.id
        fun team(league: String, id: String) = "team:" + Sports.family(league) + "|" + id
        fun network(name: String) = "net:" + SportsChannels.norm(name.replace("+", " plus ")).trim()
        fun league(id: String) = "league:$id"

        fun fromJson(raw: String?): Fixes = runCatching {
            val o = JSONObject(raw.orEmpty())
            val p = o.optJSONObject("picks")
            Fixes(p?.keys()?.asSequence()?.associateWith { p.optString(it) }.orEmpty(), o.optJSONArray("hidden").strings().toSet())
        }.getOrDefault(Fixes())
    }
}

private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

data class Team(val league: String, val id: String, val name: String, val logo: String?, val color: Int?) {
    /** The same for a club in its league and in Europe. */
    val key: String get() = Sports.family(league) + "|" + id
}

/** A game to be told about before it starts. */
data class Reminder(val game: String, val title: String, val startMs: Long, val league: String)

/**
 * What you follow, kept on the phone: leagues, teams, channel picks and reminders. Teams and picks made on the TV in
 * Nuvio Launcher come along with its Setup Sync, once each, so one you take off here stays off.
 */
class MySports(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("sports", Context.MODE_PRIVATE)

    var leagues: List<String>
        get() = prefs.getString("leagues", null)?.split(',')?.filter { it.isNotBlank() } ?: START
        set(v) = prefs.edit().putString("leagues", v.joinToString(",")).apply()

    var teams: List<Team>
        get() = decodeTeams(prefs.getString("teams", null))
        set(v) = prefs.edit().putString("teams", encodeTeams(v)).apply()

    var fixes: Fixes
        get() = Fixes.fromJson(prefs.getString("fixes", null))
        set(v) = prefs.edit().putString("fixes", v.toJson().toString()).apply()

    var reminders: List<Reminder>
        get() = decodeReminders(prefs.getString("reminders", null))
        set(v) = prefs.edit().putString("reminders", encodeReminders(v)).apply()

    /** Told before every game of a team you follow. */
    var remindTeams: Boolean
        get() = prefs.getBoolean("remindTeams", true)
        set(v) = prefs.edit().putBoolean("remindTeams", v).apply()

    /** Games of your teams you said no to: "off:<game id>", and those told about already. */
    var told: Set<String>
        get() = prefs.getStringSet("told", emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet("told", v.toList().takeLast(300).toSet()).apply()

    /** Takes over what's new in the TV's setup; true when there was something. */
    fun import(data: JSONObject): Boolean {
        val had = prefs.getStringSet("imported", emptySet()).orEmpty().toMutableSet()
        val before = had.size
        fun value(name: String) = data.keys().asSequence().filter { it == name || Regex(Regex.escape(name) + "_p\\d+").matches(it) }.sorted()
            .mapNotNull { data.optJSONObject(it)?.optString("v")?.ifBlank { null } }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.toList()
        val add = value("sports_mine").flatMap { teamsOf(it) }.filter { had.add("team:" + it.key) }
        if (add.isNotEmpty()) {
            teams = (teams + add).distinctBy { it.key }
            leagues = (leagues + add.map { it.league }).distinct()
        }
        val picks = value("sports").fold(emptyMap<String, String>()) { m, o -> picksOf(o) + m }.filter { (k, v) -> had.add("pick:$k=$v") }
        if (picks.isNotEmpty()) fixes = fixes.let { it.copy(picks = picks + it.picks) }
        if (had.size == before) return false
        prefs.edit().putStringSet("imported", had).apply()
        return true
    }

    companion object {
        private val START = listOf("football/nfl", "football/college-football", "basketball/nba", "hockey/nhl", "baseball/mlb", "soccer/eng.1", "soccer/uefa.champions", "soccer/usa.1")

        /** The teams in the launcher's "My Sports". */
        internal fun teamsOf(o: JSONObject): List<Team> {
            val a = o.optJSONArray("teams") ?: return emptyList()
            return (0 until a.length()).mapNotNull { i ->
                val t = a.optJSONObject(i) ?: return@mapNotNull null
                val league = t.optString("l"); val id = t.optString("id")
                if (id.isBlank() || Sports.league(league) == null) return@mapNotNull null
                Team(league, id, t.optString("n"), t.optString("logo").ifBlank { null }, if (t.isNull("c")) null else (t.optLong("c") and 0xFFFFFF).toInt())
            }
        }

        /** The channels picked in the launcher, by the names used here. */
        internal fun picksOf(o: JSONObject): Map<String, String> = buildMap {
            fun each(name: String, key: (String) -> String) {
                val m = o.optJSONObject(name) ?: return
                for (k in m.keys()) m.optString(k).ifBlank { null }?.let { put(key(k), it) }
            }
            each("networkChannels") { Fixes.network(it) }
            each("teamChannels") { "team:$it" }
            each("leagueChannels") { Fixes.league(it) }
            each("eventChannels") { "game:$it" }
            // Those have the game's start after the channel.
            for (k in keys.filter { it.startsWith("game:") }) put(k, getValue(k).let { v -> v.substringBeforeLast('|').takeIf { v.substringAfterLast('|').toLongOrNull() != null } ?: v })
        }

        internal fun encodeTeams(l: List<Team>) = JSONArray(l.map { JSONObject().put("l", it.league).put("id", it.id).put("n", it.name).put("logo", it.logo ?: "").put("c", it.color ?: JSONObject.NULL) }).toString()
        internal fun decodeTeams(raw: String?): List<Team> = runCatching { teamsOf(JSONObject().put("teams", JSONArray(raw.orEmpty()))) }.getOrDefault(emptyList())

        internal fun encodeReminders(l: List<Reminder>) = JSONArray(l.map { JSONObject().put("g", it.game).put("t", it.title).put("s", it.startMs).put("l", it.league) }).toString()
        internal fun decodeReminders(raw: String?): List<Reminder> = runCatching {
            val a = JSONArray(raw.orEmpty())
            (0 until a.length()).map { a.getJSONObject(it) }.map { Reminder(it.getString("g"), it.optString("t"), it.getLong("s"), it.optString("l")) }
        }.getOrDefault(emptyList())

        fun isMine(g: Sports.Game, teams: Collection<Team>): Boolean =
            teams.any { t -> t.key.substringBeforeLast('|') == Sports.family(g.league.id) && (t.id == g.home?.id || t.id == g.away?.id) }
    }
}
