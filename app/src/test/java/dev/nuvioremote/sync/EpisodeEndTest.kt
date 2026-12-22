package dev.nuvioremote.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeEndTest {
    private val length = 2_700_000L
    private fun r(play: Play, pos: Long, at: Long = 0L, dur: Long = length, session: Boolean = true) =
        Reading("tv-player", play, pos, 1f, dur, "ep.mkv", at, session)

    @Test
    fun aTvThatStopsAtTheEnd() {
        val last = r(Play.Playing, length - 2_000)
        assertTrue(EpisodeEnd.ended(last, r(Play.Stopped, 0, 1_000, dur = 0)))
        assertTrue(EpisodeEnd.ended(last, r(Play.None, -1, 1_000, dur = 0, session = false)))
        assertTrue(EpisodeEnd.ended(last, r(Play.Paused, length - 500, 1_000)))
    }

    @Test
    fun stoppedHalfwayIsNotTheEnd() {
        assertFalse(EpisodeEnd.ended(r(Play.Playing, length / 2), r(Play.Stopped, 0, 1_000)))
        // Paused halfway for a long time, then stopped: time passing doesn't count.
        assertFalse(EpisodeEnd.ended(r(Play.Paused, length - 60_000), r(Play.Stopped, 0, 600_000)))
        // A long silence isn't taken for having watched it all.
        assertFalse(EpisodeEnd.ended(r(Play.Playing, length / 2), r(Play.Stopped, 0, 3_600_000)))
        assertFalse(EpisodeEnd.ended(null, r(Play.Stopped, 0)))
        assertFalse(EpisodeEnd.ended(r(Play.Playing, length - 2_000), null))
    }

    @Test
    fun aSlowTvLastSeenABitEarlier() {
        assertTrue(EpisodeEnd.ended(r(Play.Playing, length - 28_000), r(Play.Stopped, 0, 16_000)))
        assertFalse(EpisodeEnd.ended(r(Play.Playing, length - 28_000), r(Play.Stopped, 0, 1_000)))
    }

    @Test
    fun aTvThatFallsBackToTheStart() {
        val last = r(Play.Playing, length - 1_000)
        val back = r(Play.Paused, 0, 1_000)
        assertEquals(last, EpisodeEnd.keep(last, back))
        assertTrue(EpisodeEnd.ended(EpisodeEnd.keep(last, back), back))
    }

    @Test
    fun loadingForGoodAtTheEnd() {
        val last = r(Play.Playing, length - 1_000)
        assertFalse(EpisodeEnd.ended(last, r(Play.Buffering, length, 1_000), loadingMs = 1_000))
        assertTrue(EpisodeEnd.ended(last, r(Play.Buffering, length, 9_000), loadingMs = 9_000))
        assertFalse(EpisodeEnd.ended(r(Play.Playing, length / 2), r(Play.Buffering, length / 2, 9_000), loadingMs = 9_000))
    }

    @Test
    fun theLengthStaysKnown() {
        val kept = EpisodeEnd.keep(r(Play.Playing, length - 5_000), r(Play.Playing, length - 4_000, 1_000, dur = 0))!!
        assertEquals(length, kept.durationMs)
        assertEquals(length - 4_000, kept.positionMs)
    }
}
