package dev.nuvioremote.sync

/**
 * Did the video play to its end, or did someone stop it? Players show the end differently: a box's player closes, a
 * TV's own player stops, falls back to 0:00, or sits "loading" for good. All of them only count when the last look
 * while it played was near the end, so stopping halfway never starts the next episode.
 */
object EpisodeEnd {
    /** How close to the end the last look must have been (a TV can take seconds to answer). */
    const val WINDOW_MS = 20_000L
    /** Loading this long at the very end is the end. */
    const val STUCK_MS = 8_000L
    /** The most the position is carried on past the last look. */
    private const val MAX_CARRY_MS = 30_000L
    private const val START_MS = 3_000L

    /** [last]: the last look while it played or was paused; [now]: this look; [loadingMs]: how long it's been loading. */
    fun ended(last: Reading?, now: Reading?, loadingMs: Long = 0L): Boolean {
        if (last == null || now == null || last.durationMs <= 0L) return false
        // Where it had got to by now: a slow TV may not have been asked in the last seconds.
        val carried = if (last.play == Play.Playing) (now.at - last.at).coerceIn(0L, MAX_CARRY_MS) else 0L
        val reached = last.positionMs + carried
        if (reached <= last.durationMs - WINDOW_MS) return false
        return when {
            !now.session || now.play == Play.None || now.play == Play.Stopped -> true
            now.play == Play.Paused -> now.nearEnd || backAtStart(last, now)
            now.play == Play.Buffering -> loadingMs >= STUCK_MS && reached > last.durationMs - Sync.END_MS
            else -> false
        }
    }

    /** Nuvio goes on to the next episode by itself, from the credits on: was it that far? */
    fun nearlyOver(last: Reading?): Boolean =
        last != null && last.durationMs > 0L && last.positionMs >= last.durationMs * 9 / 10

    /** Fell back to 0:00 on its own after the end: that look says nothing about how far it got. */
    fun backAtStart(last: Reading?, now: Reading): Boolean =
        last != null && last.durationMs > 0L && last.positionMs > last.durationMs - WINDOW_MS &&
            now.play == Play.Paused && now.positionMs in 0L..START_MS

    /** What to keep as "the last look": the length stays known when a TV drops it in its final seconds. */
    fun keep(last: Reading?, now: Reading): Reading? = when {
        backAtStart(last, now) -> last
        now.durationMs <= 0L && last != null && last.durationMs > 0L -> now.copy(durationMs = last.durationMs)
        else -> now
    }
}
