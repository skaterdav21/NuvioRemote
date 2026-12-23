package dev.nuvioremote.account

import kotlin.math.abs

/**
 * When to save where a party or cast is, the way Nuvio's own player does: about once a minute, on a pause, when it
 * counts as watched (90%), and when it ends or something else starts. Nothing is saved until it has really played for
 * [MIN_MS], so opening the wrong episode for a moment changes nothing.
 */
class WatchTracker {
    var positionMs = 0L
        private set
    var durationMs = 0L
        private set
    /** Counts as watched: Nuvio goes on to the next episode, a movie leaves the row. */
    val finished: Boolean get() = durationMs > 0 && positionMs >= durationMs * ContinueRow.DONE_AT

    private var playedMs = 0L
    private var lookedAt = 0L
    private var wasPlaying = false
    private var savedAt = 0L
    private var savedPosition = -1L
    private var savedFinished = false

    /** One look at the video, at [now] (any clock that only goes up). True when it's time to save. */
    fun look(position: Long, duration: Long, playing: Boolean, now: Long): Boolean {
        if (playing && wasPlaying && lookedAt > 0L) playedMs += (now - lookedAt).coerceIn(0L, MAX_STEP_MS)
        val justPaused = wasPlaying && !playing
        lookedAt = now
        wasPlaying = playing
        // Players lose the length at the very end now and then: the one known stays.
        if (duration > 0L) durationMs = duration
        // 0:00 is where a player falls back to when it fails: never a spot to save.
        if (position < MIN_POSITION_MS) return false
        positionMs = if (durationMs > 0L) position.coerceAtMost(durationMs) else position
        return worthSaving() && (justPaused || savedAt == 0L || now - savedAt >= EVERY_MS || finished != savedFinished)
    }

    /** It played to the end on every TV. True when that isn't saved yet. */
    fun ended(): Boolean {
        if (durationMs <= 0L || playedMs < MIN_MS) return false
        if (savedFinished && savedPosition == durationMs) return false
        positionMs = durationMs
        return true
    }

    /** The party ended or goes on to something else. True when the last spot isn't saved yet. */
    fun leaving(): Boolean = worthSaving()

    fun saved(now: Long) {
        savedAt = now
        savedPosition = positionMs
        savedFinished = finished
    }

    private fun worthSaving() =
        playedMs >= MIN_MS && positionMs >= MIN_POSITION_MS && (savedPosition < 0L || abs(positionMs - savedPosition) >= 1_000L)

    companion object {
        const val MIN_MS = 30_000L
        const val EVERY_MS = 60_000L
        private const val MIN_POSITION_MS = 10_000L
        /** Looks are a second or two apart; a longer gap (the phone slept) doesn't count as watched. */
        private const val MAX_STEP_MS = 5_000L
    }
}
