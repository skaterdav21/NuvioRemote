package dev.nuvioremote.watch

import dev.nuvioremote.screen.OnPhone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.util.zip.GZIPOutputStream

class GuideTest {
    private val H = 3_600_000L
    private val start = GuideStore.time("20261223193000 -0800")
    private fun league(id: String) = Sports.league(id)!!
    private fun side(place: String, name: String, id: String) = Sports.Side(name, name.take(3).uppercase(), null, null, null, false, listOf("$place $name", name), place, id = id)
    private val lakers = side("Los Angeles", "Lakers", "13"); private val suns = side("Phoenix", "Suns", "21")
    private val game = Sports.Game("espn:basketball/nba:1", league("basketball/nba"), start, Sports.State.PRE, "", lakers, suns, "LAL @ PHX", listOf("ESPN", "NBA League Pass"), null)
    private fun e(title: String, about: String = "", at: Long = start, hours: Double = 2.5, ch: String = "c") = Guide.Entry(ch, at, at + (hours * H).toLong(), title, about)
    private fun ch(id: String, name: String) = LiveTv.Channel("p|$id|$name", "P", name, "Sports", null, null, "http://x", emptyMap())

    @Test fun times() {
        assertEquals(1_798_083_000_000L, start)
        assertEquals(start, GuideStore.time("20261224033000 +0000"))
        assertEquals(start, GuideStore.time("20261224033000"))
        assertEquals(start, GuideStore.time("202612240430 +0100"))
        assertEquals(0L, GuideStore.time("tomorrow"))
    }

    @Test fun whichProgrammeIsTheGame() {
        assertEquals(100, Guide.score(game, e("NBA Basketball: Los Angeles Lakers at Phoenix Suns")))
        assertEquals(90, Guide.score(game, e("Lakers at Phoenix")))
        assertEquals(82, Guide.score(game, e("NBA Basketball", "The Lakers visit the Suns.")))
        assertEquals(58, Guide.score(game, e("NBA: Lakers Tonight")))
        assertEquals(0, Guide.score(game, e("NBA: Lakers at Celtics")))
        assertEquals(0, Guide.score(game, e("SportsCenter")))
        // Yesterday's, shown again in the morning.
        assertEquals(0, Guide.score(game, e("Lakers at Suns", at = start - 12 * H)))
        // The hour before belongs to it; a programme that long before is a little less sure.
        assertEquals(100, Guide.score(game, e("Lakers at Suns", at = start - H)))
        assertEquals(90, Guide.score(game, e("Lakers at Suns", at = start - 90 * 60_000L, hours = 4.0)))
        assertEquals(0, Guide.score(game, e("Women's College Basketball: Lakers at Suns")))
        val ufc = Sports.Game("espn:mma/ufc:1", league("mma/ufc"), start, Sports.State.PRE, "", null, null, "UFC 330: Pereira vs. Ankalaev", listOf("PPV"), null)
        assertEquals(92, Guide.score(ufc, e("UFC 330: Pereira vs Ankalaev 3")))
        assertEquals(0, Guide.score(ufc, e("UFC Unleashed")))
    }

    @Test fun theGuideDecides() {
        val c = SportsChannels(listOf(ch("espn.us", "US: ESPN HD"), ch("espn.us", "US: ESPN FHD"), ch("espn.uk", "UK: ESPN"), ch("tsn1", "TSN 1"), ch("", "ESPN Backup")))
        val g = Guide(listOf(e("NBA Basketball: Lakers at Suns", ch = "tsn1"), e("NFL Football: Bears at Packers", ch = "espn.us")))
        val m = c.find(game, guide = g)
        assertEquals("TSN 1", m[0].channel.name); assertTrue(m[0].sure)
        // Both ESPNs have football on; the one without a guide may show it.
        assertEquals(listOf("TSN 1", "ESPN Backup", "UK: ESPN"), m.map { it.channel.name })
        assertFalse(m[1].sure)
        assertEquals(5 - 1, c.find(game).size)
    }

    @Test fun picksStayAndHiddenGo() {
        val c = SportsChannels(listOf(ch("a", "US: ESPN HD"), ch("b", "My Local 5"), ch("d", "ESPN Backup")))
        var f = Fixes(mapOf(Fixes.network("ESPN") to "p|b|My Local 5"))
        assertEquals("My Local 5", c.find(game, fixes = f)[0].channel.name)
        assertEquals("Your pick for ESPN", c.find(game, fixes = f)[0].why)
        // Picked for the team: goes before the network's.
        f = f.copy(picks = f.picks + (Fixes.team("basketball/nba", "13") to "p|d|ESPN Backup"), hidden = setOf("${game.id}|p|a|US: ESPN HD"))
        assertEquals(listOf("ESPN Backup"), c.find(game, fixes = f).map { it.channel.name })
        assertEquals(f, Fixes.fromJson(f.toJson().toString()))
        // Another game keeps the hidden one.
        assertTrue(c.find(game.copy(id = "espn:basketball/nba:2"), fixes = f).any { it.channel.name == "US: ESPN HD" })
    }

    private val xml = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE tv SYSTEM "xmltv.dtd">
<tv><channel id="ESPN.us"><display-name>ESPN</display-name></channel><channel id="77"><display-name>My  Local 5</display-name></channel>
<programme start="20261223193000 -0800" stop="20261223220000 -0800" channel="ESPN.us"><title>NBA Basketball</title><sub-title>Lakers at Suns</sub-title><desc>From
 Phoenix &amp; more</desc><category>Sports</category></programme>
<programme start="20261223193000 -0800" stop="20261223220000 -0800" channel="77"><title>NHL Hockey: Kings vs Ducks</title></programme>
<programme start="20261223193000 -0800" stop="20261223220000 -0800" channel="ESPN.us"><title>The Evening News</title></programme>
<programme start="20261223193000 -0800" stop="20261223220000 -0800" channel="other"><title>Lakers at Suns</title></programme>
<programme start="20261213193000 -0800" stop="20261213220000 -0800" channel="ESPN.us"><title>NBA: Old at Game</title></programme>
"""
    private fun read(text: String): Guide {
        val w = StringWriter()
        GuideStore.parse(ByteArrayInputStream(text.toByteArray()), setOf("espn.us"), setOf(SportsChannels.norm("My Local 5")), start - 4 * H, start + 40 * H, 0, 1000, w)
        return GuideStore.read(w.toString().lineSequence())
    }

    @Test fun readsAGuideAndKeepsOnlySportOnYourChannels() {
        val g = read(xml + "</tv>")
        assertEquals(2, g.size)
        val on = g.around(game).map { it.title }.toSet()
        assertEquals(setOf("NBA Basketball: Lakers at Suns", "NHL Hockey: Kings vs Ducks"), on)
        assertEquals("espn.us", g.idOf(ch("ESPN.us", "US: ESPN")))
        assertEquals("77", g.idOf(ch("", "My Local 5")))
        assertNull(g.idOf(ch("", "Nothing")))
        // Broken off halfway: what came before counts.
        assertEquals(2, read(xml).size)
        val m = SportsChannels(listOf(ch("ESPN.us", "Sports 1"), ch("", "My Local 5"))).find(game, guide = g)
        assertEquals(listOf("Sports 1"), m.map { it.channel.name })
    }

    @Test fun guideLinksAndZippedOnes() {
        assertEquals(listOf("http://a/x.xml.gz", "http://b/y.xml"), LiveTv.headerGuides("\uFEFF#EXTM3U url-tvg=\"http://a/x.xml.gz,http://b/y.xml\" x-tvg-url=\"http://a/x.xml.gz\""))
        assertTrue(LiveTv.headerGuides("#EXTINF:-1 url-tvg=\"http://a\",X").isEmpty())
        val z = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write("hello".toByteArray()) } }.toByteArray()
        assertEquals("hello", LiveTv.unzip(ByteArrayInputStream(z)).bufferedReader().readText())
        assertEquals("hello", LiveTv.unzip(ByteArrayInputStream("hello".toByteArray())).bufferedReader().readText())
        assertEquals("", LiveTv.unzip(ByteArrayInputStream(ByteArray(0))).bufferedReader().readText())
        val data = JSONObject().put("epg_sources", JSONObject().put("v", JSONArray().put(JSONObject().put("url", "http://g/1.xml").put("shiftMinutes", 60)).put(JSONObject().put("url", "http://g/2.xml").put("enabled", false)).toString()))
        assertEquals(listOf(GuideSource("http://g/1.xml", "", 60)), LiveTv.guides(data))
        assertTrue(LiveTv.guides(JSONObject()).isEmpty())
    }

    @Test fun teamsAndPicksFromTheTv() {
        val teams = MySports.teamsOf(JSONObject("""{"teams":[{"l":"basketball/nba","id":"13","n":"Lakers","a":"LAL","c":4283256967,"logo":"http://l"},{"l":"tsdb/1","id":"5","n":"X"}]}"""))
        assertEquals(listOf(Team("basketball/nba", "13", "Lakers", "http://l", (4283256967L and 0xFFFFFF).toInt())), teams)
        assertEquals(teams, MySports.decodeTeams(MySports.encodeTeams(teams)))
        assertTrue(MySports.isMine(game, teams))
        assertFalse(MySports.isMine(game.copy(league = league("basketball/wnba")), teams))
        // A club is the same one in Europe.
        val city = listOf(Team("soccer/eng.1", "382", "Man City", null, null))
        assertTrue(MySports.isMine(game.copy(league = league("soccer/uefa.champions"), home = side("Manchester", "City", "382")), city))
        val p = MySports.picksOf(JSONObject("""{"networkChannels":{"espn":"k1"},"teamChannels":{"basketball/nba|13":"p|x|K|2"},"eventChannels":{"espn:basketball/nba:1":"p|y|K|1798083000000"}}"""))
        assertEquals(mapOf("net:espn" to "k1", "team:basketball/nba|13" to "p|x|K|2", "game:espn:basketball/nba:1" to "p|y|K"), p)
    }

    @Test fun reminders() {
        val r = Reminder("g1", "A at B", start, "basketball/nba"); val later = Reminder("g2", "C at D", start + 3 * H, "basketball/nba")
        val at = start - GameAlarm.BEFORE_MS
        assertEquals(GameAlarm.Companion.Plan(emptyList(), at), GameAlarm.plan(listOf(r, later), emptySet(), start - 5 * H, null))
        assertEquals(GameAlarm.Companion.Plan(listOf(r), later.startMs - GameAlarm.BEFORE_MS), GameAlarm.plan(listOf(r, later), emptySet(), at, null))
        // Told once; one switched off isn't told; an alarm that comes hours late says nothing.
        assertEquals(GameAlarm.Companion.Plan(emptyList(), null), GameAlarm.plan(listOf(r, later), setOf("g1", "off:g2"), at, null))
        assertEquals(GameAlarm.Companion.Plan(emptyList(), null), GameAlarm.plan(listOf(r), emptySet(), start + 2 * H, null))
        assertEquals(listOf(r), MySports.decodeReminders(MySports.encodeReminders(listOf(r))))
    }

    @Test fun gamePageAndTable() {
        val i = GameInfo.parse("""{"header":{"competitions":[{"competitors":[{"homeAway":"home","team":{"id":"21","abbreviation":"PHX"}},{"homeAway":"away","team":{"id":"13","abbreviation":"LAL"}}]}]},
          "plays":[{"scoringPlay":true,"text":"James dunks","period":{"number":1},"clock":{"displayValue":"11:20"},"team":{"id":"13"},"awayScore":2,"homeScore":0},{"scoringPlay":false,"text":"Miss"},{"scoringPlay":true,"text":"Booker three","period":{"number":5},"clock":{"displayValue":"0:10"},"team":{"id":"21"},"awayScore":2,"homeScore":3}],
          "boxscore":{"teams":[{"homeAway":"away","team":{"id":"13"},"statistics":[{"name":"rebounds","displayValue":"40","label":"Rebounds"}]},{"homeAway":"home","team":{"id":"21"},"statistics":[{"name":"rebounds","displayValue":"38","label":"Rebounds"}]}]},
          "leaders":[{"team":{"id":"13"},"leaders":[{"displayName":"Points","leaders":[{"displayValue":"31","athlete":{"shortName":"L. James"}}]}]}]}""", game)
        assertEquals(GameInfo.Play("Overtime", "0:10", "PHX", "Booker three", "2-3"), i.plays[0])
        assertEquals("Q1", i.plays[1].period)
        assertEquals(listOf(GameInfo.Stat("Rebounds", "40", "38")), i.stats)
        assertEquals(listOf(GameInfo.Leader("Points", "LAL", "L. James", "31")), i.leaders)
        fun st(n: String, v: String, x: Double) = """{"name":"$n","type":"$n","displayValue":"$v","value":$x}"""
        val t = Table.parse("""{"name":"NBA","children":[{"name":"West","standings":{"entries":[
          {"team":{"id":"21","shortDisplayName":"Suns"},"stats":[${st("wins", "10", 10.0)},${st("losses", "5", 5.0)},${st("playoffSeed", "2", 2.0)},${st("ties", "0", 0.0)}]},
          {"team":{"id":"13","shortDisplayName":"Lakers"},"stats":[${st("wins", "12", 12.0)},${st("losses", "3", 3.0)},${st("playoffSeed", "1", 1.0)},${st("ties", "0", 0.0)}]}]}}]}""", league("basketball/nba")).single()
        assertEquals("West", t.name)
        assertEquals(listOf("W", "L"), t.columns)
        assertEquals(listOf("Lakers", "Suns"), t.rows.map { it.name })
        assertEquals(listOf("12", "3"), t.rows[0].cells)
    }

    @Test fun aLotOfLeaguesAllDifferent() {
        assertTrue(Sports.LEAGUES.size > 200)
        assertEquals(Sports.LEAGUES.size, Sports.LEAGUES.map { it.id }.toSet().size)
        assertTrue(Sports.LEAGUES.all { it.name.isNotBlank() && it.short.isNotBlank() && it.words.isNotEmpty() })
    }

    @Test fun channelsOnThePhoneHaveASecondWay() {
        val c = ch("a", "ESPN")
        assertEquals(listOf("http://h/live/u/p/1.ts", "http://h/live/u/p/1.m3u8"), OnPhone.of(c.copy(url = "http://h/live/u/p/1.ts")).links.map { it.url })
        assertEquals(listOf(false, true), OnPhone.of(c.copy(url = "http://h/live/u/p/1.ts")).links.map { it.hls })
        assertEquals(1, OnPhone.of(c.copy(url = "http://h/stream.m3u8?token=1")).links.size)
        assertTrue(OnPhone.of(c.copy(url = "http://h/stream.m3u8?token=1")).links[0].hls)
    }

    @Test fun quickWithABigGuide() {
        val g = Guide((1..60_000).map { e("NBA Basketball: Team $it at Other $it", at = start + (it % 40 - 20) * H / 2, ch = "c$it") } + e("Lakers at Suns", ch = "c5"))
        val c = SportsChannels((1..30_000).map { ch("c$it", "Channel $it") })
        val from = System.nanoTime()
        repeat(40) { assertEquals("Channel 5", c.find(game, guide = g)[0].channel.name) }
        assertTrue("${(System.nanoTime() - from) / 1_000_000} ms", (System.nanoTime() - from) / 1_000_000 < 6_000)
    }
}
