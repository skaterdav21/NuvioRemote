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
}
