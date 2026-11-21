package dev.nuvioremote.account

/**
 * Nuvio's Continue Watching, from the account's watch progress, by the rules Nuvio itself uses: one card per title
 * (its newest progress), in progress when it's started and under 90% watched. A finished movie drops off; a finished
 * episode turns into "up next" (the caller looks up which episode that is).
 */
object ContinueRow {
    data class Pick(
        val contentId: String,
        val series: Boolean,
        val season: Int,
        val episode: Int,
        val positionMs: Long,
        val durationMs: Long,
        val finished: Boolean,      // a series whose newest episode is done: show the one after it
        val lastWatched: Long,
    ) {
        /** 0..1, or 0 when the length isn't known. */
        val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val remainingMs: Long get() = if (durationMs > 0) (durationMs - positionMs).coerceAtLeast(0) else 0
    }

    const val DONE_AT = 0.90
    private val IMDB = Regex("^tt\\d{5,10}$")

    fun picks(records: List<NuvioAccount.Progress>, limit: Int = 20): List<Pick> =
        records
            .filter { IMDB.matches(it.contentId) }
            .groupBy { it.contentId }
            .mapNotNull { (_, rows) -> pick(rows.maxBy { it.lastWatched }) }
            .sortedByDescending { it.lastWatched }
            .take(limit)

    private fun pick(p: NuvioAccount.Progress): Pick? {
        val parts = p.videoId.split(':')
        val series = p.contentType.equals("series", true) || p.contentType.equals("tv", true) || parts.size >= 3
        val season = p.season ?: parts.getOrNull(1)?.toIntOrNull() ?: 0
        val episode = p.episode ?: parts.getOrNull(2)?.toIntOrNull() ?: 0
        val done = p.durationMs > 0 && p.positionMs >= p.durationMs * DONE_AT
        val started = p.positionMs > 0
        return when {
            series && (season <= 0 && episode <= 0) -> null       // no episode to resume
            done && !series -> null                               // a finished movie leaves the row
            done -> Pick(p.contentId, true, season, episode, p.positionMs, p.durationMs, finished = true, p.lastWatched)
            started -> Pick(p.contentId, series, season, episode, p.positionMs, p.durationMs, finished = false, p.lastWatched)
            else -> null
        }
    }
}
