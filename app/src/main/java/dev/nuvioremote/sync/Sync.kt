package dev.nuvioremote.sync

import kotlin.math.abs

/**
 * The party's clock: where every TV should be. It runs at normal speed from [positionMs] at [at] (the phone's
 * SystemClock.elapsedRealtime), or stands still while [paused].
 */
data class Clock(val paused: Boolean, val positionMs: Long, val at: Long) {
    fun positionAt(now: Long): Long = if (paused) positionMs else positionMs + (now - at)
    fun pause(now: Long) = Clock(true, positionAt(now).coerceAtLeast(0L), now)
    fun play(now: Long) = Clock(false, positionAt(now).coerceAtLeast(0L), now)
    fun moveTo(positionMs: Long, now: Long) = Clock(paused, positionMs.coerceAtLeast(0L), now)
}

/** What the phone remembers about one TV between looks. */
class Track {
    /** Has played since the party started (in Nuvio: its source is picked). Until then it's left alone. */
    var joined = false
    /** A command of ours is landing until then: what the TV does now is ours, not the viewer's. */
    var graceUntil = 0L
    /** Paused by us so the others can catch up, until then. */
    var holdUntil = 0L
    /** The speed we set (1.05, 0.95), null at normal speed. */
    var nudge: Float? = null
    var nudgeAt = 0L
    /** Whether this TV's player takes a speed / a seek from its media session (null: not known yet). */
    var speedOk: Boolean? = null
    var speedMisses = 0
    var seekOk: Boolean? = null
    var seekMisses = 0
    /** How far ahead to aim a seek: the time the player takes to play again after one (learned from the last). */
    var lead = 600L
    var seekSent: SeekSent? = null
    /** Reports exact times and changes speed smoothly (this app's own screens): small drifts are worth closing. */
    var exact = false
    /** Speakers for a picture elsewhere: lips show what an echo between rooms hides, so it's held close whatever it can. */
    var lips = false
    /** Its timing was just set by hand: put it exactly there, however small the step. */
    var tighten = false
    /** Corrections that can be heard (a pause, a jump) since the last command, further and further apart. */
    var fixes = 0
    var nextFix = 0L
    var lastDrift: Long? = null
    /** A jump seen once (did someone seek on this TV?), confirmed when the next look shows the same. */
    var jumpSeen: Long? = null
    /** What it was playing when the party lined up, to notice it moved on to another video. */
    var key: Video? = null
    var last: Reading? = null
    var lastSeen = 0L

    /** The clock moved (a seek, a pause): the next drift isn't a jump of this TV's. */
    fun forgetDrift() {
        lastDrift = null
        jumpSeen = null
    }
}

data class SeekSent(val target: Long, val at: Long, val paused: Boolean)

/**
 * Which video a TV plays, from its media session. The length decides when both are known (the next episode is another
 * length, while a title gets rewritten once the player has looked it up); titles only without lengths.
 */
data class Video(val title: String, val durationMs: Long) {
    fun matches(r: Reading): Boolean {
        if (durationMs > 0L && r.durationMs > 0L) return abs(durationMs - r.durationMs) <= SAME_LENGTH_MS
        return title.isBlank() || r.title.isBlank() || title == r.title
    }

    /** The same video, with what's known now (a length that came in, a new title). */
    fun update(r: Reading) = Video(r.title.ifBlank { title }, if (r.durationMs > 0L) r.durationMs else durationMs)

    companion object {
        const val SAME_LENGTH_MS = 2_000L
        fun of(r: Reading) = Video(r.title, r.durationMs.coerceAtLeast(0L))
    }
}

/** What to do with one TV after a look at it. */
sealed interface Step {
    data object Wait : Step
    data class Seek(val toMs: Long) : Step
    data class Speed(val rate: Float) : Step
    /** Pause it for [ms], then play: it's that far ahead and can't be nudged. */
    data class Hold(val ms: Long) : Step
    /** It jumped once: look again before believing it. */
    data class Suspect(val drift: Long) : Step
    /** Someone used this TV's own remote: the party follows. */
    data class Viewer(val action: Action, val positionMs: Long) : Step

    enum class Action { Paused, Resumed, Jumped }
}

/**
 * Keeping TVs on the party's clock, the way Nuvio's own watch party does it: a small drift is nudged away by playing
 * 5% faster or slower (no jump on screen, and the pitch stays), a big one is a seek, aimed a little ahead to make up
 * for the time the player needs to play again. Players that take no speed are paused for a moment instead when ahead.
 *
 * And the other way round: a TV paused, resumed or moved by its own remote takes the whole party with it.
 */
object Sync {
    const val NUDGE_START_MS = 250L
    const val NUDGE_STOP_MS = 80L
    /** The same for a player with exact times ([Track.exact]): neighbouring rooms then don't echo. */
    const val EXACT_START_MS = 100L
    const val EXACT_STOP_MS = 30L
    /** Speakers that take no speed: a gap this small stays rather than a pause or a jump you'd hear. */
    const val LIPS_MS = 120L
    const val SEEK_OVER_MS = 1_500L
    const val SMALL_SEEK_MS = 700L
    const val PAUSED_TOLERANCE_MS = 600L
    const val JUMP_MS = 4_000L
    const val GRACE_MS = 2_500L
    const val NUDGE = 0.05f
    const val END_MS = 5_000L
    const val MAX_LEAD_MS = 6_000L

    /**
     * The next step for a TV that's in the party and playing the party's video. [precise]: its helper runs (exact
     * seeks and speed); without it there are only play and pause keys.
     */
    fun decide(clock: Clock, r: Reading, t: Track, now: Long, precise: Boolean): Step {
        val busy = now < t.graceUntil || now < t.holdUntil
        val expected = clock.positionAt(r.at)       // where it should have been when it was read
        val drift = r.positionMs - expected
        val canSeek = precise && t.seekOk != false
        val canNudge = precise && t.speedOk != false
        return when (r.play) {
            Play.Playing -> when {
                clock.paused -> if (busy) Step.Wait else Step.Viewer(Step.Action.Resumed, r.positionMs)
                busy -> Step.Wait
                else -> jump(t, drift, r.positionMs) ?: when {
                    abs(drift) > SEEK_OVER_MS -> when {
                        canSeek -> Step.Seek(clock.positionAt(now) + t.lead)
                        drift > 0 -> Step.Hold(drift)
                        else -> Step.Wait       // behind on a TV that can't seek: the others won't wait for it
                    }
                    canNudge -> {
                        val limit = if (t.exact) (if (t.nudge != null || t.tighten) EXACT_STOP_MS else EXACT_START_MS)
                        else if (t.nudge != null) NUDGE_STOP_MS else NUDGE_START_MS
                        when {
                            abs(drift) > limit -> {
                                val rate = if (drift > 0) 1f - NUDGE else 1f + NUDGE
                                if (t.nudge == rate) Step.Wait else Step.Speed(rate)
                            }
                            t.nudge != null -> Step.Speed(1f)
                            else -> Step.Wait
                        }
                    }
                    t.lips -> when {
                        now < t.nextFix || abs(drift) <= (if (t.tighten) EXACT_STOP_MS else LIPS_MS) -> Step.Wait
                        drift > 0 -> Step.Hold(drift)
                        canSeek -> Step.Seek(clock.positionAt(now) + t.lead)
                        else -> Step.Wait
                    }
                    drift > NUDGE_START_MS -> Step.Hold(drift)
                    drift < -SMALL_SEEK_MS && canSeek -> Step.Seek(clock.positionAt(now) + t.lead)
                    else -> Step.Wait
                }
            }
            Play.Paused -> when {
                !clock.paused -> if (busy || r.nearEnd) Step.Wait else Step.Viewer(Step.Action.Paused, r.positionMs)
                busy -> Step.Wait
                else -> jump(t, drift, r.positionMs)
                    ?: if (abs(drift) > PAUSED_TOLERANCE_MS && canSeek) Step.Seek(expected) else Step.Wait
            }
            else -> Step.Wait
        }
    }

    /** After a correction that could be heard: the next one waits 8 s, then 16, up to five minutes. */
    fun fixed(t: Track, now: Long) {
        t.nextFix = now + (8_000L shl t.fixes.coerceAtMost(5)).coerceAtMost(300_000L)
        t.fixes++
    }

    /** A sudden jump while it was in step is someone seeking on that TV, once it's seen twice. */
    private fun jump(t: Track, drift: Long, position: Long): Step? {
        val seen = t.jumpSeen
        if (seen != null && abs(drift - seen) < SEEK_OVER_MS) return Step.Viewer(Step.Action.Jumped, position)
        val before = t.lastDrift ?: return null
        if (seen == null && abs(before) < SEEK_OVER_MS && abs(drift) > JUMP_MS) return Step.Suspect(drift)
        return null
    }

    /**
     * After a look: learn from the last seek (did it take? how long did the player need?) and the last speed (did it
     * take?), and remember this drift for the next jump check.
     */
    fun learn(clock: Clock, r: Reading, t: Track, now: Long) {
        val expected = clock.positionAt(r.at)
        val drift = r.positionMs - expected
        val sent = t.seekSent
        if (sent != null && now >= t.graceUntil && (r.play == Play.Playing || (sent.paused && r.play == Play.Paused))) {
            val moved = if (sent.paused || r.play != Play.Playing) 0L else r.at - sent.at
            val took = abs(r.positionMs - (sent.target + moved)) < 10_000L || abs(drift) < SEEK_OVER_MS
            if (took) {
                t.seekOk = true
                t.seekMisses = 0
                if (!sent.paused && r.play == Play.Playing) t.lead = (t.lead - drift).coerceIn(0L, MAX_LEAD_MS)
            } else if (++t.seekMisses >= 2) {
                t.seekOk = false
            }
            t.seekSent = null
        }
        val nudge = t.nudge
        if (nudge != null && r.play == Play.Playing && now - t.nudgeAt > 1_500L && t.speedOk == null) {
            when {
                abs(r.speed - nudge) < 0.01f -> t.speedOk = true
                ++t.speedMisses >= 2 -> {
                    t.speedOk = false
                    t.nudge = null
                }
            }
        }
        if (t.tighten && r.play == Play.Playing && now >= t.graceUntil && abs(drift) <= EXACT_STOP_MS) t.tighten = false
        t.lastDrift = if (r.play == Play.Playing || r.play == Play.Paused) drift else null
        t.last = r
        t.lastSeen = now
    }

    /** Where to start everyone: the furthest of the TVs that are ready (one may have resumed where you left off). */
    fun startAt(positions: List<Long>): Long = positions.filter { it >= 0L }.maxOrNull() ?: 0L

    /** The time a spot on the time line stands for: [fraction] of the way through [durationMs]. */
    fun atFraction(fraction: Float, durationMs: Long): Long =
        if (durationMs <= 0L) 0L else (fraction.coerceIn(0f, 1f).toDouble() * durationMs).toLong()

    /** Where [positionMs] is on a time line [durationMs] long, 0 to 1. */
    fun fractionOf(positionMs: Long, durationMs: Long): Float =
        if (durationMs <= 0L) 0f else (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)

    /** How far a drag jumps: "+2:15", "−0:40". */
    fun jump(deltaMs: Long): String = (if (deltaMs < 0L) "−" else "+") + time(abs(deltaMs))

    /** "0:42", "1:02:03". */
    fun time(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) / 1000)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
