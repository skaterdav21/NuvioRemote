package dev.nuvioremote.watch

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The sports hub's games, read the way Nuvio Launcher reads them: ESPN's public scoreboards, one day per request (it
 * turns a range of days away), and the launcher project's shared copy when ESPN doesn't answer. With the same event ids
 * ("espn:<league id>:<ESPN id>"), so nuvio://livetv/game/<id> on the TV plays the best channel for that game (or opens
 * the hub at it when no channel carries it).
 */
object Sports {
    data class League(
        val id: String, val name: String, val short: String, val sport: String,
        /** What a channel or guide calls it. */
        val words: List<String> = listOf(name, short),
        /** Which games ESPN lists: all of college, not only the ranked teams. */
        val query: String = "",
        /** One event with many entrants (a race, a fight card), not two teams. */
        val event: Boolean = false,
    )

    /** The main leagues, then every other one ESPN keeps a scoreboard for. The id is Nuvio Launcher's and ESPN's path. */
    val LEAGUES: List<League> by lazy { MAIN + Leagues.more }

    private val byId by lazy { LEAGUES.associateBy { it.id } }
    fun league(id: String): League? = byId[id]

    /** Where team ids are the same: a football club has one id in its league, the cups and in Europe. */
    fun family(leagueId: String): String = leagueId.substringBefore('/').takeIf { it in setOf("soccer", "rugby", "lacrosse") } ?: leagueId

    val MAIN = listOf(
        League("football/nfl", "NFL", "NFL", "Football"),
        League("football/college-football", "College Football", "NCAAF", "Football", listOf("College Football", "NCAA Football", "NCAAF", "CFB"), "&groups=80"),
        League("basketball/nba", "NBA", "NBA", "Basketball"),
        League("basketball/wnba", "WNBA", "WNBA", "Basketball"),
        League("basketball/mens-college-basketball", "Men's College Basketball", "NCAAM", "Basketball", listOf("College Basketball", "NCAA Basketball", "NCAAM", "NCAAB"), "&groups=50"),
        League("basketball/womens-college-basketball", "Women's College Basketball", "NCAAW", "Basketball", listOf("Women's College Basketball", "NCAAW"), "&groups=50"),
        League("hockey/nhl", "NHL", "NHL", "Hockey"),
        League("baseball/mlb", "MLB", "MLB", "Baseball"),
        League("soccer/eng.1", "Premier League", "EPL", "Soccer"),
        League("soccer/uefa.champions", "Champions League", "UCL", "Soccer"),
        League("soccer/uefa.europa", "Europa League", "UEL", "Soccer"),
        League("soccer/esp.1", "LaLiga", "LALIGA", "Soccer", listOf("LaLiga", "La Liga")),
        League("soccer/ita.1", "Serie A", "SERIE A", "Soccer"),
        League("soccer/ger.1", "Bundesliga", "BUNDES", "Soccer", listOf("Bundesliga")),
        League("soccer/fra.1", "Ligue 1", "LIGUE 1", "Soccer"),
        League("soccer/usa.1", "MLS", "MLS", "Soccer"),
        League("soccer/mex.1", "Liga MX", "LIGA MX", "Soccer"),
        League("soccer/eng.fa", "FA Cup", "FA CUP", "Soccer"),
        League("soccer/eng.league_cup", "Carabao Cup", "EFL CUP", "Soccer", listOf("Carabao Cup", "EFL Cup", "League Cup")),
        League("soccer/eng.2", "Championship", "EFL", "Soccer", listOf("Championship", "EFL")),
        League("soccer/usa.nwsl", "NWSL", "NWSL", "Soccer"),
        League("soccer/fifa.world", "World Cup", "WORLD CUP", "Soccer", listOf("World Cup", "FIFA")),
        League("mma/ufc", "UFC", "UFC", "Fighting", listOf("UFC"), event = true),
        League("racing/f1", "Formula 1", "F1", "Racing", listOf("Formula 1", "Formula One", "F1"), event = true),
    )

    enum class State { PRE, LIVE, FINAL, OFF }

    data class Side(val name: String, val abbr: String, val logo: String?, val score: String?, val record: String?, val winner: Boolean,
        /** Every way a channel may name it: "Los Angeles Lakers", "Lakers". */
        val names: List<String> = listOf(name),
        /** Its city ("Los Angeles"): on its own, not enough to tell a team. */
        val place: String = "",
        /** The team colour, 0xRRGGBB. */
        val color: Int? = null,
        /** ESPN's id for the team ("" for a player). */
        val id: String = "")

    data class Game(
        val id: String,
        val league: League,
        val startMs: Long,
        val state: State,
        val status: String,
        val away: Side?,
        val home: Side?,
        val title: String,
        val broadcasts: List<String>,
        val detail: String?,
    ) {
        val espnId get() = id.substringAfterLast(':')
        /** The TV link: plays the game's channel in Notflix, or opens its hub at this game. */
        val link get() = "nuvio://livetv/game/" + URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    }

    private const val ESPN = "https://site.api.espn.com/apis/site/v2/sports/"
    /** The launcher project's public copy of the same scoreboards, refreshed every hour or two. */
    private const val SHARED = "https://raw.githubusercontent.com/zoga2o3-ops/nuvioone-sports-data/data/espn/"

    /** A day as ESPN names it ("20261215"). */
    fun day(ms: Long, tz: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = tz }.format(Date(ms))

    /** Exactly one day: ESPN answers a range with an error. */
    fun url(league: League, day: String) = "$ESPN${league.id}/scoreboard?dates=$day&limit=1000${league.query}"

    /** One league's day: its games, or why there are none. [stale]: from the shared copy, so scores may lag. */
    data class Loaded(val league: League, val day: String, val games: List<Game>, val problem: String? = null, val stale: Boolean = false)

    private val slots = Semaphore(6)

    /** [day]'s games for each of [leagues]. A league that can't be had says why; the others still come. */
    suspend fun load(leagues: List<League>, day: String): List<Loaded> = coroutineScope {
        leagues.map { l -> async(Dispatchers.IO) { slots.withPermit { loadOne(l, day) } } }.awaitAll()
    }

    private suspend fun loadOne(l: League, day: String): Loaded {
        val why = try {
            return Loaded(l, day, parse(l, get(url(l, day))))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            when (e) {
                is java.net.UnknownHostException -> "no internet"
                is java.net.SocketTimeoutException -> "timed out"
                else -> e.message ?: e.javaClass.simpleName
            }
        }
        val copy = try {
            shared(get(SHARED + l.id.replace(Regex("[^a-zA-Z0-9]+"), "_") + ".json"), day)?.let { parse(l, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return if (copy != null) Loaded(l, day, copy, stale = true) else Loaded(l, day, emptyList(), "${l.short}: $why")
    }

    /** One day's scoreboard out of a shared file; null when it isn't in there. */
    internal fun shared(file: String, day: String): String? =
        JSONObject(file).optJSONObject("days")?.optJSONObject(day)?.optString("raw")?.ifBlank { null }

    /** Worth asking again every half minute: on now, or about to start (or late to). */
    fun busy(g: Game, now: Long) = g.state == State.LIVE ||
        (g.state == State.PRE && g.startMs > 0 && now > g.startMs - 5 * 60_000L && now < g.startMs + 3 * 3_600_000L)

    val order = compareBy<Game>({ when (it.state) { State.LIVE -> 0; State.PRE -> 1; State.FINAL -> 2; State.OFF -> 3 } }, { if (it.state == State.FINAL) -it.startMs else it.startMs })

    internal suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private val iso = listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mmX", "yyyy-MM-dd'T'HH:mm:ssX")
    fun time(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        for (p in iso) {
            val f = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            runCatching { return f.parse(s)!!.time }
        }
        return 0L
    }

    /** ESPN's scoreboard JSON to games. */
    fun parse(league: League, json: String): List<Game> {
        val events = JSONObject(json).optJSONArray("events") ?: return emptyList()
        return (0 until events.length()).mapNotNull { i ->
            val e = events.optJSONObject(i) ?: return@mapNotNull null
            val espnId = e.optString("id").ifBlank { return@mapNotNull null }
            val comp = e.optJSONArray("competitions")?.optJSONObject(0)
            // A fight card or race weekend has its own status: its first part (a prelim, practice) may be long over.
            val own = e.optJSONObject("status"); val first = comp?.optJSONObject("status")
            val type = (if (league.event) own ?: first else first ?: own)?.optJSONObject("type")
            val state = when {
                type == null -> State.PRE
                type.optString("name").let { n -> listOf("POSTPONED", "CANCELED", "SUSPENDED").any { it in n } } -> State.OFF
                type.optString("state") == "in" -> State.LIVE
                type.optString("state") == "post" -> State.FINAL
                else -> State.PRE
            }
            var away: Side? = null
            var home: Side? = null
            if (!league.event) comp?.optJSONArray("competitors")?.let { cs ->
                for (j in 0 until cs.length()) {
                    val c = cs.optJSONObject(j) ?: continue
                    val t = c.optJSONObject("team") ?: c.optJSONObject("athlete")
                    val side = Side(
                        name = t?.optString("shortDisplayName")?.ifBlank { null } ?: t?.optString("displayName").orEmpty(),
                        abbr = t?.optString("abbreviation").orEmpty(),
                        logo = t?.optString("logo")?.ifBlank { null } ?: t?.optJSONArray("logos")?.optJSONObject(0)?.optString("href"),
                        score = c.optString("score").ifBlank { null }.takeIf { state != State.PRE },
                        record = c.optJSONArray("records")?.optJSONObject(0)?.optString("summary")?.ifBlank { null },
                        winner = c.optBoolean("winner"),
                        names = listOf("displayName", "shortDisplayName", "name").mapNotNull { t?.optString(it)?.ifBlank { null } }.distinct(),
                        place = t?.optString("location").orEmpty(),
                        color = t?.optString("color")?.toIntOrNull(16),
                        id = c.optJSONObject("team")?.optString("id").orEmpty(),
                    )
                    if (c.optString("homeAway") == "home") home = side else away = side
                }
            }
            val tv = buildList {
                comp?.optJSONArray("broadcasts")?.let { b ->
                    for (j in 0 until b.length()) b.optJSONObject(j)?.optJSONArray("names")?.let { n -> for (k in 0 until n.length()) add(n.optString(k)) }
                }
                comp?.optJSONArray("geoBroadcasts")?.let { b ->
                    for (j in 0 until b.length()) b.optJSONObject(j)?.optJSONObject("media")?.optString("shortName")?.let { add(it) }
                }
            }.filter { it.isNotBlank() }.distinct()
            val situation = comp?.optJSONObject("situation")?.optString("downDistanceText")?.ifBlank { null }
            Game(
                id = "espn:${league.id}:$espnId",
                league = league,
                startMs = time(e.optString("date")),
                state = state,
                status = type?.optString("shortDetail")?.ifBlank { null } ?: type?.optString("detail").orEmpty(),
                away = away,
                home = home,
                title = if (league.event) e.optString("name").ifBlank { e.optString("shortName") } else e.optString("shortName").ifBlank { e.optString("name") },
                broadcasts = tv,
                detail = situation,
            )
        }
    }
}
