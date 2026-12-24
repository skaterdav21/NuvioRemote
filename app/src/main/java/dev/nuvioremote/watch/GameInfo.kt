package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject

/** How a game went, from ESPN's game page: the scoring, the teams' numbers and who stood out. */
data class GameInfo(val plays: List<Play>, val stats: List<Stat>, val leaders: List<Leader>, val venue: String?) {
    data class Play(val period: String, val clock: String, val team: String, val text: String, val score: String)
    data class Stat(val label: String, val away: String, val home: String)
    data class Leader(val what: String, val team: String, val name: String, val value: String)

    companion object {
        fun url(g: Sports.Game) = "https://site.api.espn.com/apis/site/v2/sports/${g.league.id}/summary?event=${g.espnId}"
        suspend fun load(g: Sports.Game): GameInfo = parse(Sports.get(url(g)), g)

        fun parse(json: String, g: Sports.Game): GameInfo {
            val o = JSONObject(json)
            val abbr = HashMap<String, String>()
            for (s in listOfNotNull(g.away, g.home)) abbr[s.id] = s.abbr
            var homeId = g.home?.id.orEmpty()
            o.optJSONObject("header")?.optJSONArray("competitions")?.optJSONObject(0)?.optJSONArray("competitors").each { c ->
                val id = c.optJSONObject("team")?.optString("id")?.ifBlank { null } ?: c.optString("id")
                c.optJSONObject("team")?.optString("abbreviation")?.ifBlank { null }?.let { abbr[id] = it }
                if (c.optString("homeAway") == "home") homeId = id
            }
            return GameInfo(plays(o, g, abbr), stats(o, homeId), leaders(o, abbr), o.optJSONObject("gameInfo")?.optJSONObject("venue")?.optString("fullName")?.ifBlank { null })
        }

        private fun plays(o: JSONObject, g: Sports.Game, abbr: Map<String, String>): List<Play> {
            val list = ArrayList<JSONObject>()
            o.optJSONArray("scoringPlays").each { list += it }
            if (list.isEmpty()) o.optJSONArray("plays").each { if (it.optBoolean("scoringPlay")) list += it }
            val soccer = list.isEmpty()
            if (soccer) o.optJSONArray("keyEvents").each { e ->
                val type = e.optJSONObject("type")?.optString("text").orEmpty().lowercase()
                if (e.optBoolean("scoringPlay") || "goal" in type || "penalty" in type || "red card" in type) list += e
            }
            // Basketball scores a hundred times: the last ones are what counts.
            return list.takeLast(40).map { p ->
                val team = p.optJSONObject("team")
                val n = p.optJSONObject("period")?.optInt("number") ?: 0
                val a = p.optString("awayScore"); val h = p.optString("homeScore")
                Play(
                    period = if (soccer) "" else p.optJSONObject("period")?.optString("displayValue")?.ifBlank { null } ?: period(g.league.sport, n),
                    clock = p.optJSONObject("clock")?.optString("displayValue").orEmpty(),
                    team = team?.optString("abbreviation")?.ifBlank { null } ?: abbr[team?.optString("id")].orEmpty(),
                    text = p.optString("text").ifBlank { p.optString("shortText") }.ifBlank { p.optJSONObject("type")?.optString("text").orEmpty() }.trim(),
                    score = if (a.isBlank() || h.isBlank()) "" else "$a-$h",
                )
            }.filter { it.text.isNotBlank() }.asReversed()
        }

        internal fun period(sport: String, n: Int): String = when {
            n <= 0 -> ""
            sport == "Baseball" -> "Inning $n"
            sport == "Hockey" -> if (n <= 3) "Period $n" else "Overtime"
            sport == "Soccer" || sport == "Rugby" -> if (n <= 2) "Half $n" else "Extra time"
            sport == "Volleyball" || sport == "Tennis" -> "Set $n"
            else -> if (n <= 4) "Q$n" else "Overtime"
        }

        private fun stats(o: JSONObject, homeId: String): List<Stat> {
            val teams = ArrayList<Pair<Boolean, LinkedHashMap<String, String>>>()
            o.optJSONObject("boxscore")?.optJSONArray("teams").each { t ->
                val m = LinkedHashMap<String, String>()
                fun add(s: JSONObject) {
                    val v = s.optString("displayValue").ifBlank { return }
                    val label = s.optString("label").ifBlank { s.optString("shortDisplayName") }.ifBlank { s.optString("displayName") }.ifBlank { words(s.optString("name")) }
                    if (label.isNotBlank() && label !in m) m[label] = v
                }
                t.optJSONArray("statistics").each { s ->
                    // Baseball groups them (batting, pitching, fielding), dozens in each: the ones people read.
                    val inner = s.optJSONArray("stats")
                    if (inner == null) add(s) else inner.each { if (it.optString("name") in BASEBALL[s.optString("name")].orEmpty()) add(it) }
                }
                val home = t.optString("homeAway").let { if (it.isBlank()) t.optJSONObject("team")?.optString("id") == homeId else it == "home" }
                teams += home to m
            }
            val away = teams.firstOrNull { !it.first }?.second ?: return emptyList()
            val home = teams.firstOrNull { it.first }?.second ?: return emptyList()
            return (away.keys + home.keys).distinct().take(24).map { Stat(it, away[it] ?: "-", home[it] ?: "-") }
        }

        private val BASEBALL = mapOf(
            "batting" to setOf("runs", "hits", "homeRuns", "RBIs", "walks", "strikeouts", "avg", "runnersLeftOnBase", "stolenBases"),
            "pitching" to setOf("ERA", "pitches"), "fielding" to setOf("errors", "doublePlays"),
        )

        /** "fieldGoalsMade" to "Field goals made". */
        internal fun words(s: String) = s.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase().replaceFirstChar { it.uppercase() }

        private fun leaders(o: JSONObject, abbr: Map<String, String>): List<Leader> {
            val out = ArrayList<Leader>()
            o.optJSONArray("leaders").each { t ->
                val team = abbr[t.optJSONObject("team")?.optString("id")] ?: t.optJSONObject("team")?.optString("abbreviation").orEmpty()
                t.optJSONArray("leaders").each { l ->
                    val top = l.optJSONArray("leaders")?.optJSONObject(0) ?: return@each
                    val who = top.optJSONObject("athlete")?.let { a -> a.optString("shortName").ifBlank { a.optString("displayName") } }.orEmpty()
                    if (who.isNotBlank()) out += Leader(l.optString("displayName").ifBlank { words(l.optString("name")) }, team, who, top.optString("displayValue"))
                }
            }
            return out.sortedBy { l -> out.indexOfFirst { it.what == l.what } }.take(12)
        }
    }
}

/** A league's tables: one, or one for each division, conference or group. */
data class Table(val name: String, val columns: List<String>, val rows: List<Row>) {
    data class Row(val rank: Int, val id: String, val name: String, val logo: String?, val cells: List<String>)

    companion object {
        /** Column -> the names ESPN gives that number, in turn. */
        private val soccer = listOf("P" to listOf("gamesPlayed"), "W" to listOf("wins"), "D" to listOf("ties"), "L" to listOf("losses"), "GD" to listOf("pointDifferential"), "Pts" to listOf("points"))
        private val hockey = listOf("GP" to listOf("gamesPlayed"), "W" to listOf("wins"), "L" to listOf("losses"), "OTL" to listOf("otLosses", "overtimeLosses"), "Pts" to listOf("points"))
        private val record = listOf("W" to listOf("wins"), "L" to listOf("losses"), "T" to listOf("ties"), "Pct" to listOf("winPercent", "leagueWinPercent"), "GB" to listOf("gamesBehind"), "Strk" to listOf("streak"))
        private val racing = listOf("Pts" to listOf("championshipPts", "points"))

        fun has(l: Sports.League) = !l.event || l.sport == "Racing"
        fun url(l: Sports.League) = "https://site.api.espn.com/apis/v2/sports/${l.id}/standings"
        suspend fun load(l: Sports.League): List<Table> = parse(Sports.get(url(l)), l)

        fun parse(json: String, l: Sports.League): List<Table> {
            val out = ArrayList<Table>()
            fun walk(o: JSONObject) {
                val entries = o.optJSONObject("standings")?.optJSONArray("entries")
                if (entries != null && entries.length() > 0) table(o.optString("name").ifBlank { l.name }, entries, l)?.let { out += it }
                o.optJSONArray("children").each { walk(it) }
            }
            walk(JSONObject(json))
            return out
        }

        private fun table(name: String, entries: JSONArray, l: Sports.League): Table? {
            class Line(val row: Row, val order: Double, val cells: Map<String, String>)
            val want = when (l.sport) { "Soccer", "Rugby" -> soccer; "Hockey" -> hockey; "Racing" -> racing; else -> record }
            val lines = ArrayList<Line>()
            entries.each { e ->
                val t = e.optJSONObject("team") ?: e.optJSONObject("athlete") ?: return@each
                val stats = HashMap<String, JSONObject>()
                e.optJSONArray("stats").each { s -> for (k in listOf(s.optString("name"), s.optString("type"))) if (k.isNotBlank()) stats.putIfAbsent(k, s) }
                fun shown(s: JSONObject?) = s?.let { it.optString("displayValue").ifBlank { it.optString("summary") }.ifBlank { null } }
                val cells = want.mapNotNull { (c, names) -> names.firstNotNullOfOrNull { shown(stats[it]) }?.let { c to it } }.toMap(LinkedHashMap())
                // College records come as one "12-3".
                if ("W" !in cells && want === record) shown(stats["total"] ?: stats["overall"])?.split('-')?.let { r -> if (r.size >= 2) { cells["W"] = r[0]; cells["L"] = r[1] } }
                val order = listOf("rank", "playoffSeed").firstNotNullOfOrNull { n -> stats[n]?.optDouble("value")?.takeIf { !it.isNaN() && it > 0 } } ?: (1000.0 + lines.size)
                lines += Line(
                    Row(0, t.optString("id"), t.optString("shortDisplayName").ifBlank { t.optString("displayName") }.ifBlank { t.optString("name") },
                        t.optJSONArray("logos")?.optJSONObject(0)?.optString("href")?.ifBlank { null } ?: t.optJSONObject("flag")?.optString("href")?.ifBlank { null }, emptyList()),
                    order, cells,
                )
            }
            if (lines.isEmpty()) return null
            // Only the columns this league fills in; draws only where there are any.
            val columns = want.map { it.first }.filter { c -> lines.any { it.cells[c] != null } && (c != "T" || lines.any { it.cells[c].let { v -> v != null && v != "0" } }) }
            if (columns.isEmpty()) return null
            return Table(name, columns, lines.sortedBy { it.order }.mapIndexed { i, x -> x.row.copy(rank = i + 1, cells = columns.map { x.cells[it] ?: "-" }) })
        }
    }
}

/** A team's next game, from its page. */
object NextGame {
    data class Next(val id: String, val startMs: Long, val name: String)

    suspend fun load(t: Team): Next? = parse(Sports.get("https://site.api.espn.com/apis/site/v2/sports/${t.league}/teams/${t.id}"), t.league)

    fun parse(json: String, league: String): Next? {
        val e = JSONObject(json).optJSONObject("team")?.optJSONArray("nextEvent")?.optJSONObject(0) ?: return null
        val at = Sports.time(e.optString("date"))
        return if (at == 0L) null else Next("espn:$league:${e.optString("id")}", at, e.optString("shortName").ifBlank { e.optString("name") })
    }
}

/** A league's teams, to follow one. */
object LeagueTeams {
    suspend fun load(l: Sports.League): List<Team> = parse(Sports.get("https://site.api.espn.com/apis/site/v2/sports/${l.id}/teams?limit=1000"), l)

    fun parse(json: String, l: Sports.League): List<Team> {
        val out = ArrayList<Team>()
        JSONObject(json).optJSONArray("sports").each { s ->
            s.optJSONArray("leagues").each { x ->
                x.optJSONArray("teams").each { w ->
                    val t = w.optJSONObject("team") ?: w
                    val id = t.optString("id")
                    if (id.isNotBlank()) out += Team(l.id, id, t.optString("displayName").ifBlank { t.optString("name") }, t.optJSONArray("logos")?.optJSONObject(0)?.optString("href")?.ifBlank { null }, t.optString("color").toIntOrNull(16))
                }
            }
        }
        return out.sortedBy { it.name }
    }
}

private inline fun JSONArray?.each(f: (JSONObject) -> Unit) {
    if (this != null) for (i in 0 until length()) optJSONObject(i)?.let(f)
}
