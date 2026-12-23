package dev.nuvioremote.account

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchTrackerTest {
    private val length = 2_700_000L

    /** Plays from [from] for [seconds], a look a second; the spots where it saved. */
    private fun WatchTracker.play(from: Long, seconds: Int, start: Long = 1_000L): List<Long> =
        (0..seconds).mapNotNull { s ->
            val now = start + s * 1_000L
            if (look(from + s * 1_000L, length, true, now)) { saved(now); positionMs } else null
        }

    @Test fun savesAfterHalfAMinuteThenEveryMinute() {
        assertEquals(listOf(630_000L, 690_000L, 750_000L), WatchTracker().play(600_000, 160))
    }

    @Test fun aMomentOfTheWrongEpisodeSavesNothing() {
        val w = WatchTracker()
        assertTrue(w.play(600_000, 20).isEmpty())
        assertFalse(w.leaving())
        assertFalse(w.ended())
    }

    @Test fun aPauseSavesAtOnceAndOnlyOnce() {
        val w = WatchTracker()
        w.play(600_000, 40)
        assertTrue(w.look(641_000, length, false, 42_000)); w.saved(42_000)
        assertFalse(w.look(641_000, length, false, 200_000))
        assertFalse(w.leaving())
    }

    @Test fun ninetyPercentIsWatchedAndTheEndIsTheEnd() {
        val w = WatchTracker()
        val saved = w.play(2_390_000, 45)
        assertTrue(saved.any { it >= length * 9 / 10 })
        assertTrue(w.finished)
        assertTrue(w.ended())
        assertEquals(length, w.positionMs)
        w.saved(100_000)
        assertFalse(w.ended()); assertFalse(w.leaving())
    }

    @Test fun aPlayerFallingBackToZeroKeepsTheSpot() {
        val w = WatchTracker()
        w.play(600_000, 40)
        w.look(0, 0, false, 42_000)
        assertEquals(640_000L, w.positionMs)
        assertEquals(length, w.durationMs)
    }

    @Test fun phoneAsleepDoesntCountAsWatched() {
        val w = WatchTracker()
        w.look(600_000, length, true, 1_000)
        assertFalse(w.look(900_000, length, true, 301_000))
    }

    private fun entry(episode: Int, at: Long, position: Long = 1_000_000) =
        WatchSaver.Entry("me@x.com", 2, "tt0903747", "Breaking Bad", true, 1, episode, position, length, at)

    @Test fun waitingKeepsTheNewestOfEachEpisodeAndSurvivesARestart() {
        var list = emptyList<WatchSaver.Entry>()
        for (e in listOf(entry(1, 10), entry(2, 20), entry(1, 30, 2_000_000))) list = WatchSaver.put(list, e)
        assertEquals(listOf(2 to 20L, 1 to 30L), list.map { it.episode to it.at })
        assertEquals(list, WatchSaver.decode(WatchSaver.encode(list)))
    }

    @Test fun ownersAndTitles() {
        assertEquals("me@x.com" to 2, WatchSaver.owner("me@x.com#2"))
        assertEquals(null, WatchSaver.owner(""))
        assertTrue(WatchSaver.saves("tt0903747"))
        assertFalse(WatchSaver.saves("yt:abc")); assertFalse(WatchSaver.saves("live:cnn"))
    }

    @Test fun sentTheWayNuvioSendsIt() {
        val p = NuvioAccount.progressParams(2, listOf(entry(3, 99).progress), "nuvio-remote-x")
        val e = p.getJSONArray("p_entries").getJSONObject(0)
        assertEquals(2, p.getInt("p_profile_id"))
        assertEquals("tt0903747_s1e3", e.getString("progress_key"))
        assertEquals("tt0903747:1:3", e.getString("video_id"))
        assertEquals(99L, e.getLong("last_watched"))
        val movie = WatchSaver.Entry("me@x.com", 1, "tt0133093", "The Matrix", false, 0, 0, length, length, 5)
        val m = NuvioAccount.progressParams(1, listOf(movie.progress), "c").getJSONArray("p_entries").getJSONObject(0)
        assertEquals("tt0133093", m.getString("progress_key")); assertFalse(m.has("season"))
        val w = NuvioAccount.watchedParams(1, listOf(movie.progress to "The Matrix"), "c").getJSONArray("p_items").getJSONObject(0)
        assertTrue(w.isNull("season")); assertTrue(w.has("season")); assertEquals("The Matrix", w.getString("title"))
        assertTrue(JSONObject(w.toString()).has("episode"))
    }

    @Test fun aSavedPartyIsNuviosNextUp() {
        val r = ContinueRow.picks(listOf(entry(1, 10, length).progress, entry(4, 40, length).progress))
        assertEquals(4, r.single().episode); assertTrue(r.single().finished)
    }
}
