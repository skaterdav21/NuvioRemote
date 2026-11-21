package dev.nuvioremote.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueRowTest {
    private fun p(
        id: String, type: String, video: String, pos: Long, dur: Long, at: Long,
        season: Int? = null, episode: Int? = null,
    ) = NuvioAccount.Progress("k-$video", id, type, video, season, episode, pos, dur, at)

    @Test
    fun movieInProgressShows() {
        val r = ContinueRow.picks(listOf(p("tt0133093", "movie", "tt0133093", 1_800_000, 8_160_000, 10)))
        assertEquals(1, r.size)
        assertFalse(r[0].series)
        assertFalse(r[0].finished)
        assertEquals(6_360_000, r[0].remainingMs)
    }

    @Test
    fun finishedMovieDropsOff() {
        val r = ContinueRow.picks(listOf(p("tt0133093", "movie", "tt0133093", 7_900_000, 8_160_000, 10)))
        assertTrue(r.isEmpty())
    }

    @Test
    fun newestEpisodeWinsAndFinishedOneBecomesUpNext() {
        val r = ContinueRow.picks(
            listOf(
                p("tt0903747", "series", "tt0903747:1:3", 1_000_000, 2_800_000, 10),
                p("tt0903747", "series", "tt0903747:1:4", 2_700_000, 2_800_000, 20),   // done, newer
            ),
        )
        assertEquals(1, r.size)
        assertTrue(r[0].finished)
        assertEquals(1, r[0].season)
        assertEquals(4, r[0].episode)
    }

    @Test
    fun episodeFromVideoIdWhenFieldsMissingAndNewestFirst() {
        val r = ContinueRow.picks(
            listOf(
                p("tt0903747", "series", "tt0903747:2:5", 600_000, 2_800_000, 10),
                p("tt0133093", "movie", "tt0133093", 60_000, 0, 30),       // length unknown: still in progress
                p("tmdb:123", "movie", "tmdb:123", 60_000, 1_000_000, 40), // not an IMDb id: skipped
            ),
        )
        assertEquals(listOf("tt0133093", "tt0903747"), r.map { it.contentId })
        assertEquals(2, r[1].season)
        assertEquals(5, r[1].episode)
        assertTrue(r[1].series)
    }

    @Test
    fun notStartedIsSkipped() {
        assertTrue(ContinueRow.picks(listOf(p("tt0133093", "movie", "tt0133093", 0, 8_160_000, 10))).isEmpty())
    }
}
