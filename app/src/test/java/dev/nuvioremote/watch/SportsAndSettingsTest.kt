package dev.nuvioremote.watch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SportsAndSettingsTest {
    private val nfl = Sports.LEAGUES.first { it.id == "football/nfl" }

    @Test
    fun espnScoreboard() {
        val json = """{"events":[{"id":"401772","date":"2026-12-16T01:15Z","shortName":"DET @ CHI","competitions":[{
            "status":{"type":{"state":"in","name":"STATUS_IN_PROGRESS","shortDetail":"3rd - 4:12"}},
            "situation":{"downDistanceText":"2nd & 7 at CHI 38"},
            "broadcasts":[{"names":["ESPN","ABC"]}],
            "competitors":[
              {"homeAway":"home","score":"17","team":{"shortDisplayName":"Bears","abbreviation":"CHI","logo":"https://x/chi.png"}},
              {"homeAway":"away","score":"21","team":{"shortDisplayName":"Lions","abbreviation":"DET","logo":"https://x/det.png"}}]}]}]}"""
        val g = Sports.parse(nfl, json).single()
        assertEquals("espn:football/nfl:401772", g.id)
        assertEquals("nuvio://livetv/game/espn%3Afootball%2Fnfl%3A401772", g.link)
        assertEquals(Sports.State.LIVE, g.state)
        assertEquals("Lions", g.away?.name)
        assertEquals("17", g.home?.score)
        assertEquals(listOf("ESPN", "ABC"), g.broadcasts)
        assertTrue(g.startMs > 0)
    }

    @Test
    fun liveFirst() {
        fun g(id: String, s: Sports.State, t: Long) = Sports.Game(id, nfl, t, s, "", null, null, id, emptyList(), null)
        val sorted = listOf(g("a", Sports.State.FINAL, 1), g("b", Sports.State.PRE, 5), g("c", Sports.State.LIVE, 9)).sortedWith(Sports.order)
        assertEquals(listOf("c", "b", "a"), sorted.map { it.id })
    }

    @Test
    fun settingsExport() {
        val data = JSONObject()
            .put("tv_setting_v1_launcher/launcher_notflix_look/hover_trailers", JSONObject().put("t", "b").put("v", true))
            .put("tv_setting_v1_datastore_global_torrent.p2p_enabled", JSONObject().put("t", "b").put("v", false))
            .put("clean_vod_group_names", JSONObject().put("t", "b").put("v", false))
        val out = "Result: Bundle[{b64=" + Base64.getEncoder().encodeToString(data.toString().toByteArray()) + "}]"
        assertNull(TvSettings.problem(out))
        val s = TvSettings.parse(out)
        assertEquals(3, s.size)
        val hover = s.first { it.key.endsWith("hover_trailers") }
        assertEquals("Notflix Look" to "Hover Trailers", hover.group to hover.label)
        assertEquals("Torrent" to "P2P Enabled", TvSettings.name("tv_setting_v1_datastore_global_torrent.p2p_enabled"))
        assertEquals("Live TV" to "Clean Vod Group Names".replace("Vod", "VOD"), TvSettings.name("clean_vod_group_names"))
    }

    @Test
    fun oldNotflixSaysUpdate() {
        assertTrue(TvSettings.problem("Error while accessing provider:com.nuvio.tv.notflixlauncher.phonesettings\njava.lang.IllegalArgumentException: Unknown authority")!!.contains("Update"))
        val cmd = TvSettings.applyCommand("com.nuvio.tv.notflixlauncher", mapOf("a" to true))
        assertTrue(cmd.startsWith("content call --uri content://com.nuvio.tv.notflixlauncher.phonesettings --method apply --arg '"))
    }
}
