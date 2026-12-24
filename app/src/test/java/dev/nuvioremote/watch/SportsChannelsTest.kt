package dev.nuvioremote.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsChannelsTest {
    private fun ch(name: String, group: String = "Sports") = LiveTv.Channel(name, "P", name, group, null, null, "http://x/$name", emptyMap())
    private fun league(id: String) = Sports.LEAGUES.first { it.id == id }
    private fun side(place: String, name: String) = Sports.Side(name, name.take(3).uppercase(), null, null, null, false, listOf("$place $name", name), place)
    private fun game(l: String, away: Sports.Side?, home: Sports.Side?, vararg tv: String, title: String = "") =
        Sports.Game("espn:$l:1", league(l), 0, Sports.State.PRE, "", away, home, title, tv.toList(), null)

    private val lakers = side("Los Angeles", "Lakers"); private val suns = side("Phoenix", "Suns")
    private fun names(g: Sports.Game, vararg c: LiveTv.Channel) = SportsChannels(c.toList()).find(g).map { it.channel.name }

    @Test fun theGamesOwnChannelFirstThenTheTeamsThenTheNetwork() = assertEquals(
        listOf("NBA 03: Los Angeles Lakers vs Phoenix Suns", "NBA: Lakers", "US: ESPN 4K", "US: ESPN HD", "UK: ESPN HD"),
        names(game("basketball/nba", lakers, suns, "ESPN"), ch("US: ESPN HD"), ch("UK: ESPN HD"), ch("US: ESPN 2 HD"), ch("ESPN News"), ch("US: ESPN 4K"), ch("NBA: Lakers"),
            ch("NBA 04: Lakers vs Celtics"), ch("##### NBA LAKERS #####"), ch("NBA 03: Los Angeles Lakers vs Phoenix Suns"), ch("Sunshine Kids")),
    )

    @Test fun networksDontMixUp() {
        assertEquals(listOf("US FOX HD"), names(game("football/nfl", side("Dallas", "Cowboys"), side("New York", "Giants"), "FOX"), ch("US FOX HD"), ch("FOX News HD"), ch("FOX Sports 1"), ch("Foxtel Movies")))
        assertEquals(listOf("US| FOX SPORTS 1 HD", "FS1"), names(game("football/nfl", side("Dallas", "Cowboys"), side("New York", "Giants"), "FS1"), ch("FS1"), ch("US| FOX SPORTS 1 HD"), ch("FOX Sports 2")))
        assertTrue(names(game("basketball/nba", lakers, suns, "NBA League Pass"), ch("NBA TV"), ch("ESPN")).isEmpty())
    }

    @Test fun aCityAloneIsntATeam() {
        assertTrue(names(game("basketball/nba", lakers, suns), ch("Los Angeles News"), ch("ABC 15 Phoenix")).isEmpty())
        assertEquals(listOf("NBA: Los Angeles at Phoenix"), names(game("basketball/nba", lakers, suns), ch("NBA: Los Angeles at Phoenix"), ch("Los Angeles vs Phoenix")))
    }

    @Test fun mensAndWomensGames() {
        val g = game("basketball/mens-college-basketball", side("Duke", "Blue Devils"), side("Kansas", "Jayhawks"))
        assertEquals(listOf("NCAAM 1: Duke Blue Devils @ Kansas Jayhawks"), names(g, ch("NCAAW 1: Duke Blue Devils @ Kansas Jayhawks"), ch("NCAAM 1: Duke Blue Devils @ Kansas Jayhawks")))
    }

    @Test fun fightsAndRaces() = assertEquals(
        listOf("UFC 312: Du Plessis vs Strickland", "UFC Fight Pass"),
        names(game("mma/ufc", null, null, title = "UFC 312: Du Plessis vs. Strickland 2"), ch("UFC Fight Pass"), ch("UFC 312: Du Plessis vs Strickland"), ch("Boxing")),
    )

    @Test fun finishedGamesHaveNone() =
        assertTrue(SportsChannels(listOf(ch("ESPN"))).find(game("basketball/nba", lakers, suns, "ESPN").copy(state = Sports.State.FINAL)).isEmpty())

    @Test fun quickWithABigList() {
        val c = SportsChannels((1..40_000).map { ch("US: Channel $it Sports HD") } + ch("ESPN"))
        val from = System.nanoTime()
        repeat(100) { assertEquals(1, c.find(game("basketball/nba", lakers, suns, "ESPN")).size) }
        assertTrue((System.nanoTime() - from) / 1_000_000 < 3_000)
    }

    @Test fun oneDayPerRequest() {
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard?dates=20261223&limit=1000", Sports.url(league("basketball/nba"), "20261223"))
        assertTrue(Sports.LEAGUES.none { Regex("dates=\\d+-").containsMatchIn(Sports.url(it, "20261223")) })
        assertTrue(Sports.url(league("football/college-football"), "20261223").endsWith("&groups=80"))
    }

    @Test fun theSharedCopy() {
        val file = """{"days":{"20261223":{"fetchedAt":1,"raw":"{\"events\":[]}"}}}"""
        assertEquals("""{"events":[]}""", Sports.shared(file, "20261223"))
        assertNull(Sports.shared(file, "20261224"))
    }

    @Test fun aFightCardGoesByItsOwnStatus() {
        val json = """{"events":[{"id":"1","date":"2026-12-20T03:00Z","name":"UFC 312: A vs. B","status":{"type":{"state":"in","name":"STATUS_IN_PROGRESS"}},
            "competitions":[{"status":{"type":{"state":"post","name":"STATUS_FINAL"}},"competitors":[{"athlete":{"displayName":"X"}},{"athlete":{"displayName":"Y"}}]}]}]}"""
        val g = Sports.parse(league("mma/ufc"), json).single()
        assertEquals(Sports.State.LIVE, g.state); assertEquals("UFC 312: A vs. B", g.title); assertNull(g.home)
        assertTrue(Sports.busy(g, 0)); assertFalse(Sports.busy(g.copy(state = Sports.State.FINAL), 0))
    }
}
