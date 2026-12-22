package dev.nuvioremote.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTest {
    private fun playing(pos: Long, at: Long, speed: Float = 1f, duration: Long = 3_600_000L) =
        Reading("com.nuvio.tv", Play.Playing, pos, speed, duration, "Movie", at)

    private fun paused(pos: Long, at: Long, duration: Long = 3_600_000L) =
        Reading("com.nuvio.tv", Play.Paused, pos, 0f, duration, "Movie", at)

    private fun joined() = Track().apply { joined = true }

    @Test
    fun clockRunsAndStops() {
        val c = Clock(paused = false, positionMs = 10_000, at = 1_000)
        assertEquals(15_000, c.positionAt(6_000))
        val p = c.pause(6_000)
        assertTrue(p.paused)
        assertEquals(15_000, p.positionAt(60_000))
        assertEquals(20_000, p.play(60_000).positionAt(65_000))
        assertEquals(0, c.moveTo(-500, 2_000).positionMs)
    }

    @Test
    fun inStepIsLeftAlone() {
        val clock = Clock(false, 60_000, 0)
        val step = Sync.decide(clock, playing(70_050, 10_000), joined(), 10_100, precise = true)
        assertEquals(Step.Wait, step)
    }

    @Test
    fun smallDriftIsNudged() {
        val clock = Clock(false, 60_000, 0)
        // 600 ms ahead: slow down.
        assertEquals(Step.Speed(0.95f), Sync.decide(clock, playing(70_600, 10_000), joined(), 10_100, true))
        // 600 ms behind: speed up.
        assertEquals(Step.Speed(1.05f), Sync.decide(clock, playing(69_400, 10_000), joined(), 10_100, true))
    }

    @Test
    fun nudgeStopsOnlyWhenClose() {
        val clock = Clock(false, 60_000, 0)
        val t = joined().apply { nudge = 0.95f }
        // Still 150 ms ahead while nudging: keep going (it stops under 80 ms).
        assertEquals(Step.Wait, Sync.decide(clock, playing(70_150, 10_000), t, 10_100, true))
        assertEquals(Step.Speed(1f), Sync.decide(clock, playing(70_040, 10_000), t, 10_100, true))
    }

    @Test
    fun bigDriftIsASeekAimedAhead() {
        val clock = Clock(false, 60_000, 0)
        val t = joined().apply { lead = 800 }
        val step = Sync.decide(clock, playing(64_000, 10_000), t, 10_200, true)
        assertEquals(Step.Seek(70_200 + 800), step)
    }

    @Test
    fun withoutSpeedAnAheadTvIsHeld() {
        val clock = Clock(false, 60_000, 0)
        val t = joined().apply { speedOk = false }
        assertEquals(Step.Hold(600), Sync.decide(clock, playing(70_600, 10_000), t, 10_100, true))
        // Without the helper: hold when far ahead, and nothing to do when behind.
        assertEquals(Step.Hold(3_000), Sync.decide(clock, playing(73_000, 10_000), joined(), 10_100, precise = false))
        assertEquals(Step.Wait, Sync.decide(clock, playing(67_000, 10_000), joined(), 10_100, precise = false))
    }

    @Test
    fun ourOwnCommandsAreNotTheViewers() {
        val clock = Clock(false, 60_000, 0)
        val t = joined().apply { graceUntil = 12_000 }
        assertEquals(Step.Wait, Sync.decide(clock, paused(70_000, 10_000), t, 10_100, true))
    }

    @Test
    fun viewerPauseAndResumeTakeTheParty() {
        val clock = Clock(false, 60_000, 0)
        assertEquals(
            Step.Viewer(Step.Action.Paused, 70_000),
            Sync.decide(clock, paused(70_000, 10_000), joined(), 10_100, true),
        )
        val stopped = Clock(true, 70_000, 10_000)
        assertEquals(
            Step.Viewer(Step.Action.Resumed, 70_500),
            Sync.decide(stopped, playing(70_500, 20_000), joined(), 20_100, true),
        )
    }

    @Test
    fun pauseAtTheEndIsTheEnd() {
        val clock = Clock(false, 3_590_000, 0)
        val r = paused(3_598_000, 8_000, duration = 3_600_000)
        assertEquals(Step.Wait, Sync.decide(clock, r, joined(), 8_100, true))
    }

    @Test
    fun jumpIsConfirmedOnTheSecondLook() {
        val clock = Clock(false, 0, 0)
        val t = joined()
        Sync.learn(clock, playing(10_000, 10_000), t, 10_000)        // in step
        val first = Sync.decide(clock, playing(311_000, 11_000), t, 11_000, true)
        assertEquals(Step.Suspect(300_000), first)
        t.jumpSeen = (first as Step.Suspect).drift
        val second = Sync.decide(clock, playing(312_000, 12_000), t, 12_000, true)
        assertEquals(Step.Viewer(Step.Action.Jumped, 312_000), second)
    }

    @Test
    fun aHiccupIsNotAJump() {
        val clock = Clock(false, 0, 0)
        val t = joined()
        Sync.learn(clock, playing(10_000, 10_000), t, 10_000)
        t.jumpSeen = 300_000
        // Back in step on the second look: not a jump, and nothing to correct.
        assertEquals(Step.Wait, Sync.decide(clock, playing(12_050, 12_000), t, 12_000, true))
    }

    @Test
    fun pausedTvsAreLinedUp() {
        val clock = Clock(true, 70_000, 0)
        assertEquals(Step.Seek(70_000), Sync.decide(clock, paused(72_000, 5_000), joined(), 5_100, true))
        assertEquals(Step.Wait, Sync.decide(clock, paused(70_300, 5_000), joined(), 5_100, true))
    }

    @Test
    fun seekLeadIsLearned() {
        val clock = Clock(false, 0, 0)
        val t = joined().apply {
            lead = 500
            seekSent = SeekSent(target = 20_500, at = 20_000, paused = false)
            graceUntil = 22_500
        }
        // It plays again 1.2 s late: aim further ahead next time.
        Sync.learn(clock, playing(28_800, 30_000), t, 30_000)
        assertEquals(1_700, t.lead)
        assertEquals(true, t.seekOk)
        assertNull(t.seekSent)
    }

    @Test
    fun aSeekThatDidNothingIsNoticed() {
        // The party is at 1:40; the TV stays at 0:05 after two seeks to 1:40.
        val clock = Clock(false, 99_000, 0)
        val t = joined()
        repeat(2) {
            t.seekSent = SeekSent(target = 100_000, at = 1_000, paused = false)
            Sync.learn(clock, playing(5_000, 5_000), t, 5_000)
        }
        assertEquals(false, t.seekOk)
        // So it isn't asked to seek again: behind, it can only wait; ahead, it's held.
        assertEquals(Step.Wait, Sync.decide(clock, playing(5_000, 5_000), t, 5_000, true))
        assertEquals(Step.Hold(40_000), Sync.decide(Clock(false, 0, 0), playing(45_000, 5_000), t, 5_000, true))
    }

    @Test
    fun speedThatDoesNotTakeIsNoticed() {
        val clock = Clock(false, 0, 0)
        val t = joined().apply {
            nudge = 1.05f
            nudgeAt = 0
        }
        Sync.learn(clock, playing(5_000, 5_000, speed = 1f), t, 5_000)
        assertNull(t.speedOk)
        Sync.learn(clock, playing(6_000, 6_000, speed = 1f), t, 6_000)
        assertEquals(false, t.speedOk)
        assertNull(t.nudge)

        val ok = joined().apply {
            nudge = 0.95f
            nudgeAt = 0
        }
        Sync.learn(clock, playing(5_000, 5_000, speed = 0.95f), ok, 5_000)
        assertEquals(true, ok.speedOk)
    }

    @Test
    fun sameVideoByLengthThenTitle() {
        val v = Video("Agent Kim Reactivated", 2_520_000)
        // The title got rewritten (looked up), same length: same video.
        assertTrue(v.matches(playing(1_000, 0, duration = 2_521_000).copy(title = "Agent Kim Reactivated · S1 E4")))
        // Next episode: another length, even with the same (show) title.
        assertFalse(v.matches(playing(1_000, 0, duration = 2_700_000).copy(title = "Agent Kim Reactivated")))
        // No lengths: titles decide; a blank one can't tell.
        val noLength = Video("A", 0)
        assertTrue(noLength.matches(playing(1_000, 0, duration = 0).copy(title = "A")))
        assertFalse(noLength.matches(playing(1_000, 0, duration = 0).copy(title = "B")))
        assertTrue(noLength.matches(playing(1_000, 0, duration = 0).copy(title = "")))
        // A length that comes in later is kept.
        assertEquals(Video("A", 5_000), noLength.update(playing(1_000, 0, duration = 5_000).copy(title = "A")))
    }

    @Test
    fun startsAtTheFurthest() {
        assertEquals(42_000, Sync.startAt(listOf(1_200, 42_000, -1)))
        assertEquals(0, Sync.startAt(emptyList()))
        assertFalse(Sync.startAt(listOf(-1)) < 0)
    }

    @Test
    fun timeLine() {
        assertEquals(1_800_000, Sync.atFraction(0.5f, 3_600_000))
        assertEquals(3_600_000, Sync.atFraction(1.4f, 3_600_000))
        assertEquals(0, Sync.atFraction(0.5f, 0))
        assertEquals(0.25f, Sync.fractionOf(900_000, 3_600_000), 0.0001f)
        assertEquals(1f, Sync.fractionOf(4_000_000, 3_600_000), 0.0001f)
        assertEquals(0f, Sync.fractionOf(5_000, 0), 0.0001f)
        assertEquals("+2:15", Sync.jump(135_000))
        assertEquals("−0:40", Sync.jump(-40_000))
    }

    @Test
    fun times() {
        assertEquals("0:42", Sync.time(42_000))
        assertEquals("1:02:03", Sync.time(3_723_000))
    }

    @Test
    fun ownScreensAreHeldCloser() {
        val clock = Clock(false, 10_000L, 0L)
        fun step(exact: Boolean, drift: Long, nudged: Boolean = false): Step {
            val t = Track().apply { joined = true; this.exact = exact; if (nudged) nudge = 0.95f }
            return Sync.decide(clock, Reading("p", Play.Playing, 11_000L + drift, 1f, 3_600_000L, "", at = 1_000L), t, 1_000L, precise = true)
        }
        assertEquals(Step.Wait, step(exact = false, drift = 150))
        assertEquals(Step.Speed(1f - Sync.NUDGE), step(exact = true, drift = 150))
        assertEquals(Step.Wait, step(exact = true, drift = 60))
        assertEquals(Step.Wait, step(exact = true, drift = 50, nudged = true))      // still closing in
        assertEquals(Step.Speed(1f), step(exact = true, drift = 20, nudged = true))
    }
}
