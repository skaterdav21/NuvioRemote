package dev.nuvioremote.watch

import android.content.Context
import android.net.Uri
import dadb.Dadb
import dev.nuvioremote.Meta
import dev.nuvioremote.TvLink
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.screen.HereScreen.isHere
import dev.nuvioremote.screen.OnPhone
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Sends a live channel or a YouTube video to one TV, the best way that TV has:
 *  - a box with Nuvio Launcher: the channel opens in its Live TV (its guide, its player);
 *  - a box with SmartTube or YouTube: the video opens there;
 *  - a smart TV: YouTube in its own YouTube app (DIAL);
 *  - otherwise the plain link plays in the TV's player, like a cast, with the remote's controls.
 */
object Beam {
    private val tubeApps = listOf(
        "com.teamsmart.videomanager.tv",        // SmartTube
        "com.liskovsoft.smarttubetv.beta",
        "com.liskovsoft.smarttubetv",
        "com.google.android.youtube.tv",        // YouTube for Android TV
        "com.amazon.firetv.youtube",
        "com.google.android.youtube.googletv",
    )

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private suspend fun <T> adb(context: Context, host: String, block: (Dadb) -> T): T = withContext(Dispatchers.IO) {
        withTimeout(TvLink.TIMEOUT_MS) {
            Dadb.create(host.trim(), TvLink.PORT, TvLink.keyPair(context)).use(block)
        }
    }

    private fun packages(d: Dadb): Set<String> = Wire.parsePackages(d.shell("pm list packages").output)

    /** Opens [c] in a box's Nuvio Launcher or Notflix Launcher; false when it has neither. */
    private suspend fun inLauncher(context: Context, c: LiveTv.Channel, target: Party.Member): Boolean {
        if (target.kind != Party.Kind.Box) return false
        return runCatching {
            adb(context, target.host) { d ->
                val pkg = packages(d).let { p -> Wire.launcherPackages.firstOrNull { it in p } } ?: return@adb false
                val link = "nuvio://livetv/channel/" + Uri.encode(c.key)
                val r = d.shell("am start -a android.intent.action.VIEW -d ${q(link)} -f 0x14000000 $pkg")
                r.exitCode == 0 && !r.allOutput.contains("Error")
            }
        }.getOrDefault(false)
    }

    /** Opens [v] in the screen's own YouTube app; which one, or null when it has none. */
    private suspend fun inYouTube(context: Context, v: Tube.Video, target: Party.Member): String? {
        if (target.screenId != null) return null        // an iPad, tablet or PC with this app: it takes links
        if (target.kind != Party.Kind.Box) return if (Dial.youTube(target.host, v.id)) "the TV's YouTube" else null
        val app = runCatching {
            adb(context, target.host) { d ->
                val pkg = packages(d).let { p -> tubeApps.firstOrNull { it in p } } ?: return@adb null
                val r = d.shell("am start -a android.intent.action.VIEW -d ${q("https://www.youtube.com/watch?v=${v.id}")} -f 0x14000000 $pkg")
                if (r.exitCode == 0 && !r.allOutput.contains("Error")) pkg else null
            }
        }.getOrNull() ?: return null
        return if (app.contains("smarttube") || app.contains("videomanager")) "SmartTube" else "YouTube"
    }

    private fun media(c: LiveTv.Channel) =
        Party.Media(item = Meta.Item("live:" + c.key, c.name, false, poster = c.logo), source = Source("Live TV", c.name, c.group, c.url, c.headers))

    private suspend fun media(v: Tube.Video): Party.Media {
        val (url, live) = Tube.playable(v) ?: error("YouTube didn't give a link for that video.")
        // The links say nothing about the file; TVs want to know what it is before they take it.
        val hls = live || url.contains(".m3u8") || url.contains("/manifest/")
        return Party.Media(
            item = Meta.Item("yt:" + v.id, v.title, false, poster = v.thumb),
            source = Source("YouTube", v.title, v.channel, url, filename = v.id + if (hls) ".m3u8" else ".mp4"),
        )
    }

    /** What happened, in a line for the screen. */
    suspend fun channel(context: Context, c: LiveTv.Channel, target: Party.Member): String {
        if (target.isHere) { OnPhone.channel(context, c); return "${c.name} on this phone" }
        if (inLauncher(context, c, target)) return "${c.name} is on in Nuvio Launcher"
        cast(context, media(c), listOf(target))
        return "Playing ${c.name}"
    }

    suspend fun video(context: Context, v: Tube.Video, target: Party.Member): String {
        if (target.isHere) { OnPhone.video(context, v); return "Playing on this phone" }
        inYouTube(context, v, target)?.let { return "Playing in $it" }
        cast(context, media(v), listOf(target))
        return "Playing on the TV's player"
    }

    /** A channel on several screens: each in its own Live TV where it has one, the rest as one party. */
    suspend fun channel(context: Context, c: LiveTv.Channel, tvs: List<Party.Member>): String {
        val rest = apart(tvs) { inLauncher(context, c, it) }
        // Only this phone left: nothing to keep in step, so it plays in the phone's own player.
        if (rest.singleOrNull()?.isHere == true) OnPhone.channel(context, c)
        else if (rest.isNotEmpty()) cast(context, media(c), rest)
        return "${c.name} on ${count(tvs)}"
    }

    /**
     * A video on several screens. [together]: a watch party, the same second everywhere, from one plain link (YouTube
     * gives those up to 720p). Otherwise each opens its own YouTube app, in full quality but on its own; screens
     * without one play the link, together.
     */
    suspend fun video(context: Context, v: Tube.Video, tvs: List<Party.Member>, together: Boolean): String {
        tvs.singleOrNull()?.takeIf { it.isHere }?.let { return video(context, v, it) }
        if (together) {
            cast(context, media(v), tvs)
            return "Watch party on ${count(tvs)}"
        }
        val rest = apart(tvs) { inYouTube(context, v, it) != null }
        if (rest.singleOrNull()?.isHere == true) OnPhone.video(context, v)
        else if (rest.isNotEmpty()) cast(context, media(v), rest)
        return "Playing on ${count(tvs)}"
    }

    private fun count(tvs: List<Party.Member>) = tvs.singleOrNull()?.let { it.name.ifBlank { it.host } } ?: "${tvs.size} screens"

    /** Opens it on every one of [tvs] at the same time; those that couldn't. */
    private suspend fun apart(tvs: List<Party.Member>, open: suspend (Party.Member) -> Boolean): List<Party.Member> = coroutineScope {
        tvs.map { tv -> async { tv.takeUnless { open(tv) } } }.awaitAll().filterNotNull()
    }

    private fun cast(context: Context, m: Party.Media, tvs: List<Party.Member>) = Party.group(context, m, tvs)
}
