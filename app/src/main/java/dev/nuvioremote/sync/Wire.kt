package dev.nuvioremote.sync

import java.net.URLDecoder

/** What a TV's player is doing, from its media session (android.media.session.PlaybackState). */
enum class Play {
    None, Stopped, Paused, Playing, Buffering, Error, Other;

    companion object {
        fun of(state: Int): Play = when (state) {
            0 -> None
            1 -> Stopped
            2 -> Paused
            3 -> Playing
            6, 8 -> Buffering       // buffering, connecting
            7 -> Error
            else -> Other           // fast forwarding, rewinding, skipping
        }
    }
}

/**
 * One look at a TV's player: where it was ([positionMs]) at [at], the phone's clock (SystemClock.elapsedRealtime) at
 * the middle of the round trip.
 */
data class Reading(
    val pkg: String,
    val play: Play,
    val positionMs: Long,
    val speed: Float,
    val durationMs: Long,
    val title: String,
    val at: Long = 0L,
    /** False when the player has no media session at all (closed, or Just Player after a source error). */
    val session: Boolean = true,
    /** The session's second line: Nuvio's "S1:E2 – Episode name", or a movie's year. */
    val subtitle: String = "",
    /** The link of the artwork the session shows (Nuvio: the title's poster). */
    val art: String = "",
) {
    /** In its last seconds: a pause here is the end of the video, not someone pressing pause. */
    val nearEnd: Boolean get() = durationMs > 0L && positionMs > durationMs - Sync.END_MS
}

/** What Nuvio says a TV is playing ([Wire.showing]). [season] and [episode] are 0 for a movie. */
data class Showing(
    val name: String,
    val season: Int = 0,
    val episode: Int = 0,
    val episodeName: String? = null,
    val year: String? = null,
    val imdbId: String? = null,
) {
    val series: Boolean get() = season > 0 && episode > 0

    /** The same title (and episode) as [id] / [name]: by IMDb id when known, else by name. */
    fun sameAs(id: String, name: String, series: Boolean, season: Int, episode: Int): Boolean {
        val title = if (imdbId != null) imdbId == id else this.name.equals(name.trim(), ignoreCase = true)
        return title && this.series == series && (!series || (this.season == season && this.episode == episode))
    }
}

/** A video player on the TV that opens a link (a source picked on the phone). */
data class UrlPlayer(val pkg: String, val label: String, val component: String?, val headers: Boolean = false)

/** The texts that go to and come from the TV: the helper's answers, `dumpsys`, `pm`, and the `am start` lines. */
object Wire {
    /**
     * Players that open a link, best first. Just Player and mpv are ExoPlayer / libmpv with a full media session
     * (exact seeks, speed); VLC seeks; MX Player at least plays and pauses. Components as their docs give them; MX by
     * package only.
     */
    val urlPlayers = listOf(
        UrlPlayer("com.brouken.player", "Just Player", "com.brouken.player/.PlayerActivity"),
        UrlPlayer("org.videolan.vlc", "VLC", "org.videolan.vlc/.gui.video.VideoPlayerActivity"),
        UrlPlayer("is.xyz.mpv", "mpv", "is.xyz.mpv/.MPVActivity"),
        UrlPlayer("com.mxtech.videoplayer.pro", "MX Player Pro", null, headers = true),
        UrlPlayer("com.mxtech.videoplayer.ad", "MX Player", null, headers = true),
    )

    /**
     * The player for a source on a TV with [installed]: the first of [urlPlayers], except that a source that needs
     * request headers goes to one that sends them (Just Player, VLC and mpv take none from a link).
     */
    /**
     * The app in front, one line: "mCurrentFocus=Window{… u0 com.brouken.player/…PlayerActivity}". dumpsys window
     * is quick and reads the same on Android 9 to 14 (dumpsys activity activities is slow on some boxes and changed
     * its wording).
     */
    const val FRONT_COMMAND = "dumpsys window | grep -m 1 -E 'mCurrentFocus=|mFocusedApp='"

    /** Whether [front] (the answer to [FRONT_COMMAND]) is [pkg]. */
    fun inFront(front: String, pkg: String): Boolean = Regex("(?<![\\w.])" + Regex.escape(pkg) + "/").containsMatchIn(front)

    fun playerFor(installed: Set<String>, needsHeaders: Boolean): UrlPlayer? {
        val have = urlPlayers.filter { it.pkg in installed }
        return if (needsHeaders) have.firstOrNull { it.headers } ?: have.firstOrNull() else have.firstOrNull()
    }

    /** The helper's answer to `state`: `st <pkg> <state> <positionMs> <speed> <durationMs> <title>`, or null. */
    fun parseState(answer: String, at: Long = 0L): Reading? {
        val w = answer.trim().split(' ')
        if (w.size < 6 || w[0] != "st") return null
        val state = w[2].toIntOrNull() ?: return null
        fun word(i: Int) = w.getOrNull(i)?.takeIf { it != "-" }
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }.orEmpty()
        val title = word(6)
        return Reading(
            pkg = w[1],
            play = Play.of(state),
            positionMs = w[3].toLongOrNull() ?: -1L,
            speed = w[4].toFloatOrNull() ?: 0f,
            durationMs = w[5].toLongOrNull() ?: 0L,
            title = title,
            at = at,
            subtitle = word(7),
            art = word(8),
        )
    }

    /**
     * The fallback for TVs where the helper can't run (Android 9 and older): `cat /proc/uptime; dumpsys media_session`.
     * The uptime is the TV's elapsedRealtime (both count deep sleep), so a playing session's position can be moved on
     * to "now" the way the helper does it. Of [pkg]'s sessions (`*`: anyone's), the playing one, else the one updated
     * last.
     *
     *     state=PlaybackState {state=PLAYING(3), position=123456, buffered position=…, speed=1.0, updated=98765432, …}
     *     metadata: size=7, description=Title, Subtitle, null
     */
    fun parseDumpsys(output: String, pkg: String, at: Long = 0L): Reading? {
        val lines = output.lines()
        val now = lines.firstOrNull()?.trim()?.split(' ')?.firstOrNull()?.toDoubleOrNull()?.let { (it * 1000).toLong() }
        data class Session(val pkg: String, var state: Int = -1, var position: Long = -1, var speed: Float = 0f, var updated: Long = 0, var title: String = "", var subtitle: String = "")
        val found = mutableListOf<Session>()
        var current: Session? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("package=")) {
                val name = line.removePrefix("package=").trim()
                current = if (pkg == "*" || name == pkg) Session(name).also { found += it } else null
                continue
            }
            val s = current ?: continue
            if (line.startsWith("state=PlaybackState")) {
                s.state = Regex("""\{state=(?:\w+\()?(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                s.position = Regex("""(?<!buffered )position=(-?\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: -1
                s.speed = Regex("""speed=(-?[\d.]+)""").find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                s.updated = Regex("""updated=(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            } else if (line.startsWith("metadata:")) {
                val parts = line.substringAfter("description=", "").split(", ")
                s.title = parts.getOrNull(0)?.trim()?.takeIf { it != "null" }.orEmpty()
                s.subtitle = parts.getOrNull(1)?.trim()?.takeIf { it != "null" }.orEmpty()
            }
        }
        val best = found.filter { it.state >= 0 }
            .maxByOrNull { (if (it.state == 3 || it.state == 6) 1L shl 60 else 0L) + it.updated } ?: return null
        var position = best.position
        if (best.state == 3 && position >= 0 && now != null && best.updated > 0) {
            position += ((now - best.updated) * (if (best.speed > 0f) best.speed else 1f)).toLong()
        }
        return Reading(best.pkg, Play.of(best.state), position, best.speed, 0L, best.title, at, subtitle = best.subtitle)
    }

    /**
     * Nuvio's package names: the GitHub build, the Play Store build, then their debug builds. Every one keeps the
     * GitHub build's class names (its main screen is com.nuvio.tv.MainActivity in all of them).
     */
    val nuvioPackages = listOf(
        // Nuvio Prime (skaterdav21: Nuvio Launcher with the best of the other forks): the one to use when a TV has it.
        "com.nuvio.tv.prime", "com.nuvio.tv.prime.test",
        // Notflix Launcher (Nuvio Launcher + Notflix's look, skaterdav21): when a TV has it, it's Home and in use.
        "com.nuvio.tv.notflixlauncher", "com.nuvio.tv.notflixlauncher.test",
        // Nuvio Launcher (Br0ck25's Nuvio One: OneTube, Live TV): when a TV has it, it's the one in use (it's Home).
        "com.nuvio.tv.launcher", "com.nuvio.tv.launcher.test",
        // Notflix (DaoeZ's Netflix-look Nuvio TV): same app inside, own package.
        "com.notflix.tv",
        "com.nuvio.tv", "com.nuvio.app", "com.nuviodebug.com", "com.nuvio.appdebug",
    )

    /** Nuvio Launcher's packages: its Live TV opens a channel from a nuvio://livetv link. */
    val launcherPackages = listOf(
        "com.nuvio.tv.prime", "com.nuvio.tv.prime.test",
        "com.nuvio.tv.notflixlauncher", "com.nuvio.tv.notflixlauncher.test",
        "com.nuvio.tv.launcher", "com.nuvio.tv.launcher.test",
    )

    /**
     * The apps that can be opened on a TV: plain `pm list packages` also names ones that are turned off, or removed for
     * the profile in use, and starting one of those says its screen "does not exist".
     */
    const val LIST_APPS = "u=$(am get-current-user 2>/dev/null); pm list packages -e --user \${u:-0}"
    /** The turned off ones. */
    const val LIST_OFF = "pm list packages -d"

    /** The Nuvio to open on a TV, from its apps ([LIST_APPS]), or null. */
    fun nuvioIn(installed: Set<String>): String? = nuviosIn(installed).firstOrNull()

    /** Every Nuvio on a TV, the one to open first. */
    fun nuviosIn(installed: Set<String>): List<String> =
        nuvioPackages.filter { it in installed } + installed.sorted().filter { it !in nuvioPackages && looksNuvio(it) }

    fun nuvioName(pkg: String): String = when {
        pkg.startsWith("com.nuvio.tv.prime") -> "Nuvio Prime"
        pkg.startsWith("com.nuvio.tv.notflixlauncher") -> "Notflix Launcher"
        pkg.startsWith("com.nuvio.tv.launcher") -> "Nuvio Launcher"
        "notflix" in pkg.lowercase() -> "Notflix"
        else -> "Nuvio"
    }

    /** A Nuvio fork not in [nuvioPackages] (they keep "nuvio" or "notflix" in the name). */
    fun looksNuvio(pkg: String): Boolean {
        val p = pkg.lowercase()
        return (p.contains("nuvio") || p.contains("notflix")) && !p.contains("remote") && !p.contains("updater") && !p.contains("setup")
    }

    /**
     * What a link player (Just Player, mpv, VLC, MX) plays when Nuvio or a fork (Notflix Launcher, Nuvio Launcher) set
     * to an external player opened it: Nuvio passes the show or movie's name as the title, or the file's name
     * ("Show.S01E02.1080p.mkv"), which is cleaned up here. Null for other apps' sessions and blank titles.
     */
    fun showingExternal(r: Reading): Showing? {
        if (urlPlayers.none { it.pkg == r.pkg } || r.title.isBlank()) return null
        var t = r.title.trim()
        if (t.startsWith("http", ignoreCase = true)) return null
        t = t.replace(Regex("\\.(mkv|mp4|avi|m4v|ts|webm|mov)$", RegexOption.IGNORE_CASE), "")
        val ep = Regex("[Ss](\\d{1,2})[ ._-]?[Ee](\\d{1,3})").find(t)
        val year = Regex("(?:^|[ .(\\[_-])((?:19|20)\\d{2})(?:[ .)\\]_-]|$)").find(t)
        val cut = listOfNotNull(ep?.range?.first, year?.range?.first?.takeIf { it > 0 }).minOrNull()
        val name = (if (cut != null) t.substring(0, cut) else t).replace(Regex("[._]+"), " ").trim(' ', '-', '(', '[')
        if (name.isBlank()) return null
        return Showing(
            name = name,
            season = ep?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            episode = ep?.groupValues?.get(2)?.toIntOrNull() ?: 0,
            year = if (ep == null) year?.groupValues?.get(1) else null,
        )
    }

    /** Whether [pkg] is Nuvio or one of its forks. */
    fun isNuvio(pkg: String): Boolean = pkg in nuvioPackages || looksNuvio(pkg)

    /** The video a YouTube picture's link belongs to ("https://i.ytimg.com/vi/<id>/hqdefault.jpg"), or null. */
    fun youTubeId(art: String): String? =
        Regex("""(?:ytimg|youtube)\.com/(?:vi|vi_webp|an_webp)/([\w-]{11})(?:/|$)""").find(art)?.groupValues?.get(1)

    /**
     * What Nuvio plays, from its session (null when it's a YouTube video, whose name could match a film's, or when it isn't Nuvio's, or says nothing): the show or movie's name, and
     * for an episode its "S1:E2 – Name" line; the IMDb id when the poster's link has it (Cinemeta's posters do).
     */
    fun showing(r: Reading): Showing? {
        if (!isNuvio(r.pkg) || r.title.isBlank() || youTubeId(r.art) != null) return null
        val ep = Regex("S(\\d+)\\s*:\\s*E(\\d+)(?:\\s*[–—-]\\s*(.+))?").find(r.subtitle)
        return Showing(
            name = r.title.trim(),
            season = ep?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            episode = ep?.groupValues?.get(2)?.toIntOrNull() ?: 0,
            episodeName = ep?.groupValues?.get(3)?.trim()?.takeIf { it.isNotEmpty() },
            year = if (ep == null) Regex("^\\d{4}").find(r.subtitle.trim())?.value else null,
            imdbId = Regex("tt\\d{5,}").find(r.art)?.value,
        )
    }

    /** Where Nuvio's session starts in `dumpsys media_session`, whichever build it is; -1 when there's none. */
    fun nuvioSessionAt(dumpsys: String): Int =
        Regex("package=(" + nuvioPackages.joinToString("|") { Regex.escape(it) } + ")(?![\\w.])").find(dumpsys)?.range?.first ?: -1

    /** `pm list packages`: the installed package names. */
    fun parsePackages(output: String): Set<String> =
        output.lines().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()

    /** Quoted for the TV's shell. */
    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Opens [url] in [player] from the start, as Nuvio itself hands a stream to an external player (title, headers,
     * and each player's start-position extra). VLC would otherwise resume where it last stopped that link.
     */
    fun urlCommand(
        player: UrlPlayer,
        url: String,
        title: String,
        headers: Map<String, String> = emptyMap(),
        startMs: Long = 0L,
    ): String = buildString {
        append("am start")
        if (player.component != null) append(" -n ").append(player.component) else append(" -p ").append(player.pkg)
        append(" -a android.intent.action.VIEW -t 'video/*' -d ").append(quote(url))
        append(" -f 0x14000000")
        if (title.isNotBlank()) {
            append(" --es title ").append(quote(title))
            append(" --es android.intent.extra.TITLE ").append(quote(title))
        }
        val start = startMs.coerceIn(0L, Int.MAX_VALUE.toLong())
        append(" --ei position $start --el extra_position $start")
        if (start == 0L) append(" --ez from_start true")
        if (headers.isNotEmpty() && player.headers) {
            // MX Player: a string array of name, value, name, value. am splits it on commas ("\," inside a value).
            val values = headers.entries.flatMap { (k, v) -> listOf(k, v) }.joinToString(",") { it.replace(",", "\\,") }
            append(" --esa headers ").append(quote(values))
        }
    }

    /** A link a TV can open: http(s), and not this phone's (or the TV's own) loopback. */
    fun isShareable(url: String): Boolean =
        Regex("""^https?://(?!localhost|127\.|0\.0\.0\.0|\[::1])[^\s/]+""", RegexOption.IGNORE_CASE).containsMatchIn(url.trim())
}
