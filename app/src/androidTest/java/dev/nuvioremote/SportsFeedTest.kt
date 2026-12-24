package dev.nuvioremote

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nuvioremote.watch.GameInfo
import dev.nuvioremote.watch.LeagueTeams
import dev.nuvioremote.watch.NextGame
import dev.nuvioremote.watch.Sports
import dev.nuvioremote.watch.Table
import dev.nuvioremote.watch.Team
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real scoreboards, asked the way the app asks: every league answers for today. */
@RunWith(AndroidJUnit4::class)
class SportsFeedTest {
    @Test
    fun everyLeagueAnswers() = runBlocking {
        val got = Sports.load(Sports.LEAGUES, Sports.day(System.currentTimeMillis()))
        for (l in got) println("sports ${l.league.short}: ${l.games.size} games${if (l.stale) " (shared copy)" else ""} ${l.problem ?: ""}")
        android.util.Log.i("SportsFeedTest", got.joinToString { "${it.league.short}=${it.games.size}${if (it.stale) "s" else ""}${it.problem ?: ""}" })
        assertTrue(got.mapNotNull { it.problem }.joinToString(), got.none { it.problem != null })
    }

    /** The rest of the hub on the real feeds: teams, tables, a finished game's page and a team's next game. */
    @Test
    fun teamsTablesAndGamePages() = runBlocking {
        val said = StringBuilder()
        fun say(s: String) { said.append(s).append('\n'); android.util.Log.i("SportsFeedTest", s) }
        val wrong = ArrayList<String>()
        for (id in listOf("football/nfl", "basketball/nba", "hockey/nhl", "baseball/mlb", "soccer/eng.1", "basketball/mens-college-basketball", "soccer/uefa.champions", "racing/f1")) {
            val l = Sports.league(id)!!
            val tables = runCatching { withContext(Dispatchers.IO) { Table.load(l) } }.getOrElse { wrong += "$id table: $it"; emptyList() }
            say("$id: ${tables.size} tables, ${tables.firstOrNull()?.let { t -> t.name + " " + t.columns + " " + t.rows.take(3).map { r -> r.name + r.cells } }}")
            if (tables.isEmpty() || tables.any { t -> t.columns.size < (if (l.event) 1 else 3) }) wrong += "$id tables"
            if (l.event) continue
            val teams = runCatching { withContext(Dispatchers.IO) { LeagueTeams.load(l) } }.getOrElse { wrong += "$id teams: $it"; emptyList() }
            say("$id: ${teams.size} teams, ${teams.take(2)}")
            if (teams.size < 16) wrong += "$id teams"
            // The last day with a finished game (up to ten days back; out of season there's none).
            var g: Sports.Game? = null
            for (back in 0..9) { g = Sports.load(listOf(l), Sports.day(System.currentTimeMillis() - back * 86_400_000L)).single().games.firstOrNull { it.state == Sports.State.FINAL && it.home?.id?.isNotEmpty() == true }; if (g != null) break }
            if (g == null) { say("$id: no finished game"); continue }
            val i = runCatching { withContext(Dispatchers.IO) { GameInfo.load(g) } }.getOrElse { wrong += "$id page: $it"; null } ?: continue
            say("$id ${g.title}: ${i.plays.size} plays ${i.plays.firstOrNull()}, ${i.stats.size} stats ${i.stats.take(3)}, ${i.leaders.size} leaders ${i.leaders.firstOrNull()}, ${i.venue}")
            val scored = listOf(g.home, g.away).any { (it?.score?.toIntOrNull() ?: 0) > 0 }
            if (scored && i.plays.isEmpty()) wrong += "$id plays"
            if (i.stats.isEmpty()) wrong += "$id stats"
        }
        val lakers = Team("basketball/nba", "13", "Lakers", null, null)
        say("next: " + withContext(Dispatchers.IO) { NextGame.load(lakers) })
        assertTrue(wrong.joinToString() + "\n" + said, wrong.isEmpty())
    }
}
