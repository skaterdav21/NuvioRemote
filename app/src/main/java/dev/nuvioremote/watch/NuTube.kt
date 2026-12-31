package dev.nuvioremote.watch

import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.Wire
import java.net.URLEncoder

/**
 * nuTube, the YouTube inside Nuvio Launcher: the links that open things in it (its docs/LINKS.md), which launchers
 * take them, and which video its player is on. It plays in the launcher's own player, so play, pause and jumps go
 * through the same media session as a film's.
 */
object NuTube {
    fun video(id: String) = "nuvio://nutube/video/$id"

    /** Plays a playlist from its start. YouTube's TV pages name a playlist "VL" + its id. */
    fun playlist(id: String) = "nuvio://nutube/playlist/" + id.removePrefix("VL")

    fun search(words: String) = "nuvio://nutube/search?q=" + URLEncoder.encode(words.trim(), "UTF-8")

    /**
     * Whether the launcher [pkg] at [version] opens these links: Nuvio Launcher from 1.3.0 (its betas too), Notflix
     * Launcher from 1.0.75, Nuvio Prime always. An older one opens and does nothing with them.
     */
    fun takes(pkg: String, version: String): Boolean {
        val first = when {
            pkg.startsWith("com.nuvio.tv.prime") -> return true // nuTube is in every version
            pkg.startsWith("com.nuvio.tv.notflixlauncher") -> listOf(1, 0, 75)
            pkg.startsWith("com.nuvio.tv.launcher") -> listOf(1, 3, 0)
            else -> return false
        }
        val n = Regex("""^\D*(\d+)\.(\d+)(?:\.(\d+))?""").find(version)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: 0 } ?: return false
        return compareValuesBy(n, first, { it[0] }, { it[1] }, { it[2] }) >= 0
    }

    /** The YouTube video a Nuvio plays: its session's picture is the video's own. Null for anything else. */
    fun playing(r: Reading): String? = if (Wire.isNuvio(r.pkg)) Wire.youTubeId(r.art) else null
}
