package dev.nuvioremote.addons

import java.util.Locale

/**
 * Picks the source most like one already chosen: the backup sources for a party (tried in turn if a TV can't open
 * the first), and the next episode's source when a party moves on by itself. Same addon first, then the same
 * quality, then the release words in common (group, codec, HDR, audio), so the next episode keeps the look and sound
 * of this one.
 */
object SourceMatch {
    private val noise = setOf(
        "the", "and", "of", "a", "mkv", "mp4", "avi", "gb", "mb", "web", "dl", "x", "h", "s", "e", "torbox", "rd",
        "cached", "download", "stream", "http", "https", "www", "com",
    )

    /** Release words of [s]: lower case, without episode numbers, sizes, years or title-ish filler. */
    fun words(s: Source): Set<String> =
        listOfNotNull(s.filename, s.name, s.description).joinToString(" ")
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9+]+"))
            .filter { w ->
                w.length >= 2 && w !in noise &&
                    !Regex("""^s\d{1,2}(e\d{1,3})?$|^e\d{1,3}$|^\d+$|^\d+(\.\d+)?(gb|mb)$""").matches(w)
            }
            .toSet()

    fun score(like: Source, other: Source): Double {
        var score = 0.0
        if (other.addon == like.addon) score += 100
        if (other.quality != null && other.quality == like.quality) score += 60
        score += 10.0 * other.tags.intersect(like.tags.toSet()).size
        val a = words(like)
        val b = words(other)
        if (a.isNotEmpty() && b.isNotEmpty()) score += 50.0 * a.intersect(b).size / a.union(b).size
        return score
    }

    /** [candidates] that a TV can open, most like [like] first ([like] itself left out). */
    fun rank(like: Source, candidates: List<Source>): List<Source> =
        candidates.filter { it.playable && it.url != like.url }
            .withIndex()
            .sortedWith(compareByDescending<IndexedValue<Source>> { score(like, it.value) }.thenBy { it.index })
            .map { it.value }

    fun best(like: Source, candidates: List<Source>): Source? = rank(like, candidates).firstOrNull()

    /**
     * The source to suggest first for a screen. A TV's own player ([tvPlayer]): 1080p over 4K (it may come through
     * the phone), nothing it can't handle (request headers, Dolby Vision, DTS). A box: the best quality. Ties keep the
     * addons' own order, which is usually their ranking.
     */
    fun suggest(sources: List<Source>, tvPlayer: Boolean): Source? =
        sources.withIndex()
            .filter { it.value.playable }
            .maxWithOrNull(compareBy<IndexedValue<Source>> { fit(it.value, tvPlayer) }.thenByDescending { it.index })
            ?.value

    fun fit(s: Source, tvPlayer: Boolean): Int {
        val q = (s.quality ?: "").lowercase(Locale.ROOT)
        val text = listOfNotNull(s.filename, s.name, s.description).joinToString(" ").lowercase(Locale.ROOT) + " " +
            s.tags.joinToString(" ").lowercase(Locale.ROOT)
        val res = when {
            "2160" in q || "4k" in q || "uhd" in q -> if (tvPlayer) 30 else 40
            "1080" in q -> if (tvPlayer) 40 else 30
            "720" in q -> 20
            q.isBlank() -> 15
            else -> 10
        }
        var score = res * 10
        if (tvPlayer) {
            if (s.headers.isNotEmpty()) score -= 300
            if (Regex("""\b(dv|dovi|dolby[ .]?vision)\b""").containsMatchIn(text)) score -= 60
            if (Regex("""\bdts\b""").containsMatchIn(text)) score -= 40
        }
        if (Regex("""\b(cam|ts|telesync|hdcam)\b""").containsMatchIn(text)) score -= 200
        return score
    }
}
