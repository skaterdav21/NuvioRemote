package com.nuvio.app.remote

/**
 * What Nuvio's player is playing right now, for Nuvio Remote's receiver: which title and episode (ids Nuvio on a TV
 * box understands), where it is and whether it plays. Kept up to date by the player screen (see desktop/patch.py).
 */
object RemotePlayer {
    data class Now(
        val metaId: String,
        val type: String,
        val videoId: String?,
        val title: String,
        val season: Int?,
        val episode: Int?,
        val positionMs: Long,
        val durationMs: Long,
        val playing: Boolean,
        val at: kotlin.time.TimeMark,
    ) {
        /** The position now, counting the time since the last update while it plays. */
        fun positionNow(): Long =
            if (playing) (positionMs + at.elapsedNow().inWholeMilliseconds).coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
            else positionMs
    }

    @Volatile var now: Now? = null
        private set

    fun update(
        metaId: String, type: String, videoId: String?, title: String, season: Int?, episode: Int?,
        positionMs: Long, durationMs: Long, playing: Boolean,
    ) {
        now = Now(metaId, type, videoId, title, season, episode, positionMs, durationMs, playing, kotlin.time.TimeSource.Monotonic.markNow())
    }

    fun clear() {
        now = null
    }
}
