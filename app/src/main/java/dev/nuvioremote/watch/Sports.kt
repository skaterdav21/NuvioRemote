package dev.nuvioremote.watch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
 * The sports hub's games, from the same ESPN scoreboards Notflix Launcher's hub reads, with the same event ids
 * ("espn:<league id>:<ESPN id>"), so nuvio://livetv/game/<id> on the TV plays the best channel for that game (or opens
 * the hub at it when no channel carries it).
 */
object Sports {
    data class League(val id: String, val name: String, val short: String, val sport: String)

    /** Notflix's main leagues, in its order. The id is Notflix's league id and ESPN's path. */
    val LEAGUES = listOf(
        League("football/nfl", "NFL", "NFL", "Football"),
        League("football/college-football", "College Football", "NCAAF", "Football"),
        League("basketball/nba", "NBA", "NBA", "Basketball"),
        League("basketball/wnba", "WNBA", "WNBA", "Basketball"),
        League("basketball/mens-college-basketball", "Men's College Basketball", "NCAAM", "Basketball"),
        League("basketball/womens-college-basketball", "Women's College Basketball", "NCAAW", "Basketball"),
        League("hockey/nhl", "NHL", "NHL", "Hockey"),
        League("baseball/mlb", "MLB", "MLB", "Baseball"),
        League("soccer/eng.1", "Premier League", "EPL", "Soccer"),
        League("soccer/uefa.champions", "Champions League", "UCL", "Soccer"),
        League("soccer/uefa.europa", "Europa League", "UEL", "Soccer"),
        League("soccer/esp.1", "LaLiga", "LALIGA", "Soccer"),
        League("soccer/ita.1", "Serie A", "SERIE A", "Soccer"),
        League("soccer/ger.1", "Bundesliga", "BUNDES", "Soccer"),
        League("soccer/fra.1", "Ligue 1", "LIGUE 1", "Soccer"),
        League("soccer/usa.1", "MLS", "MLS", "Soccer"),
        League("soccer/mex.1", "Liga MX", "LIGA MX", "Soccer"),
        League("soccer/eng.fa", "FA Cup", "FA CUP", "Soccer"),
    )

    enum class State { PRE, LIVE, FINAL, OFF }

    data class Side(val name: String, val abbr: String, val logo: String?, val score: String?, val record: String?, val winner: Boolean)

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
        /** The TV link: plays the game's channel in Notflix, or opens its hub at this game. */
        val link get() = "nuvio://livetv/game/" + URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    }

    private const val ESPN = "https://site.api.espn.com/apis/site/v2/sports/"

    /** Day key ESPN takes ("20261215"), in the phone's time zone. */
    fun day(ms: Long, tz: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = tz }.format(Date(ms))

    /** Games for [leagues] from yesterday to two days ahead, live first, then by start. Leagues that fail are skipped. */
    suspend fun load(leagues: List<League>, now: Long = System.currentTimeMillis()): List<Game> = coroutineScope {
        val from = day(now - 86_400_000L)
        val to = day(now + 2 * 86_400_000L)
        leagues.map { l ->
            async(Dispatchers.IO) {
                runCatching { parse(l, get("$ESPN${l.id}/scoreboard?dates=$from-$to&limit=300" + if (l.id.contains("college")) "&groups=50" else "")) }
                    .getOrDefault(emptyList())
            }
        }.awaitAll().flatten().sortedWith(order)
    }

    val order = compareBy<Game>({ when (it.state) { State.LIVE -> 0; State.PRE -> 1; State.FINAL -> 2; State.OFF -> 3 } }, { if (it.state == State.FINAL) -it.startMs else it.startMs })

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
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
            val type = (comp?.optJSONObject("status") ?: e.optJSONObject("status"))?.optJSONObject("type")
            val state = when {
                type == null -> State.PRE
                type.optString("name").let { it.contains("POSTPONED") || it.contains("CANCELED") || it.contains("SUSPENDED") } -> State.OFF
                type.optString("state") == "in" -> State.LIVE
                type.optString("state") == "post" -> State.FINAL
                else -> State.PRE
            }
            var away: Side? = null
            var home: Side? = null
            comp?.optJSONArray("competitors")?.let { cs ->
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
                title = e.optString("shortName").ifBlank { e.optString("name") },
                broadcasts = tv,
                detail = situation,
            )
        }
    }
}
