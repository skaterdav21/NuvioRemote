package dev.nuvioremote.watch

import dev.nuvioremote.Meta
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.account.NuvioAccount.AddonRow
import dev.nuvioremote.party.Watching
import dev.nuvioremote.sync.Showing
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowWatchingTest {
    private val link = "https://now-watching.dave.workers.dev/p/" + "a".repeat(40) + "/2/manifest.json"
    private val rows = listOf(AddonRow("https://one/manifest.json", "One", true, 0), AddonRow("https://two/cfg?x=1", null, false, 1))

    @Test
    fun idsOfEveryKind() {
        assertEquals(NowWatching.Title("tt0133093", false, 0, 0), NowWatching.title("tt0133093", "movie"))
        assertEquals(NowWatching.Title("tt14452776", true, 2, 4), NowWatching.title("tt14452776:2:4", "series"))
        assertEquals(NowWatching.Title("tmdb:1396", true, 1, 2), NowWatching.title("tmdb:1396:1:2", "series"))
        assertEquals(NowWatching.Title("tmdb:603", false, 0, 0), NowWatching.title("tmdb:603", "movie"))
        assertEquals(NowWatching.Title("kitsu:1", true, 1, 5), NowWatching.title("kitsu:1:5", "series"))
    }

    @Test
    fun turningOnKeepsEveryOtherAddonAsItWas() {
        val on = NowWatching.withLink(rows, link, true)!!
        assertEquals(rows, on.dropLast(1))
        assertEquals(link, on.last().url)
        assertNull("already on", NowWatching.withLink(on, link, true))
        assertEquals(rows, NowWatching.withLink(on, link, false))
        assertNull("already off", NowWatching.withLink(rows, link, false))
        val sent = NuvioAccount.addonParams(2, on, "me").getJSONArray("p_addons")
        assertEquals("One", sent.getJSONObject(0).getString("name"))
        assertFalse(sent.getJSONObject(1).getBoolean("enabled"))
        assertFalse(sent.getJSONObject(1).has("name"))
        assertEquals(listOf(0, 1, 2), (0..2).map { sent.getJSONObject(it).getInt("sort_order") })
    }

    @Test
    fun aLinkFromBeforeIsReplacedAndNuviosShortFormIsKnown() {
        val old = AddonRow("https://old.workers.dev/p/" + "b".repeat(40) + "/2", null, true, 2)
        assertEquals(rows + AddonRow(link, null, true, 2), NowWatching.withLink(rows + old, link, true))
        assertTrue(NowWatching.isOn(listOf(old.copy(url = link.removeSuffix("/manifest.json"))), link))
    }

    @Test
    fun theTimeLineMovesOnlyWhilePlaying() {
        val o = JSONObject("""{"now":[{"profile":2,"device":"d","app":"Nuvio TV","type":"movie","video":"tt1","state":"playing","position":10000,"duration":60000,"ago":5000},
            {"profile":3,"device":"d","app":"Nuvio TV","type":"movie","video":"tt1","state":"paused","position":10000,"duration":60000,"ago":5000}],"recent":[]}""")
        val (a, b) = NowWatching.parse(o, 100_000).now
        assertEquals(16_000, a.positionAt(101_000))
        assertEquals(60_000, a.positionAt(900_000))
        assertEquals(10_000, b.positionAt(900_000))
    }

    @Test
    fun aBoxAtHomeIsMatchedByWhatItPlaysAndWhere() {
        val s = NowWatching.Session(2, "d", "Nuvio TV", "series", "tt5:1:2", NowWatching.Session.State.Playing, 600_000, 3_000_000, 0)
        fun box(host: String, episode: Int, at: Long) = Watching.OnTv(host, host, Showing("X", 1, episode), Meta.Item("tt5", "X", true), true, at, 3_000_000, 0)
        assertEquals("near", NowWatching.boxFor(s, listOf(box("far", 2, 640_000), box("near", 2, 603_000), box("other", 3, 600_000)), 0)?.host)
        assertNull(NowWatching.boxFor(s, listOf(box("elsewhere", 2, 1_600_000)), 0))
    }

    @Test
    fun profilesThatShareAddonsAreNamedTogether() {
        val all = listOf(NuvioAccount.Profile(1, "Dave", null, null, false), NuvioAccount.Profile(2, "Kids", null, null, false, sharesAddons = true), NuvioAccount.Profile(3, "Guest", null, null, false))
        assertEquals("Dave or Kids", NowWatching.who(1, all))
        assertEquals("Guest", NowWatching.who(3, all))
        assertEquals("Profile 9", NowWatching.who(9, all))
    }

    @Test
    fun whatGetsPasted() {
        assertEquals("https://now-watching.dave.workers.dev", NowWatching.address(" now-watching.dave.workers.dev/ "))
        assertEquals("https://now-watching.dave.workers.dev", NowWatching.address("https://now-watching.dave.workers.dev/p/x"))
        assertNull(NowWatching.address("hello"))
        assertNull(NowWatching.address("http://now-watching.dave.workers.dev"))
    }

    @Test
    fun theLinkHasAHashNotTheKey() {
        // The service works this out the same way (now-watching/test).
        val key = "ab".repeat(32)
        assertEquals("271a413bd339c5709fdceaec41f14f11e9fbfb50", NowWatching.house(key))
        assertFalse(key.contains(NowWatching.house(key)))
    }
}
