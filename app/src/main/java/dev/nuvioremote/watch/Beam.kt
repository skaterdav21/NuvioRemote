package dev.nuvioremote.watch

import android.content.Context
import android.net.Uri
import dadb.Dadb
import dev.nuvioremote.Meta
import dev.nuvioremote.TvLink
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.Dispatchers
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

    /** What happened, in a line for the screen. */
    suspend fun channel(context: Context, c: LiveTv.Channel, target: Party.Member): String {
        if (target.kind == Party.Kind.Box) {
            val opened = runCatching {
                adb(context, target.host) { d ->
                    val pkg = packages(d).let { p -> Wire.launcherPackages.firstOrNull { it in p } } ?: return@adb false
                    val link = "nuvio://livetv/channel/" + Uri.encode(c.key)
                    val r = d.shell("am start -a android.intent.action.VIEW -d ${q(link)} -f 0x14000000 $pkg")
                    r.exitCode == 0 && !r.allOutput.contains("Error")
                }
            }.getOrDefault(false)
            if (opened) return "${c.name} is on in Nuvio Launcher"
        }
        cast(context, target, Meta.Item("live:" + c.key, c.name, false, poster = c.logo), Source("Live TV", c.name, c.group, c.url, c.headers))
        return "Playing ${c.name}"
    }

    suspend fun video(context: Context, v: Tube.Video, target: Party.Member): String {
        val link = "https://www.youtube.com/watch?v=${v.id}"
        if (target.kind == Party.Kind.Box) {
            val app = runCatching {
                adb(context, target.host) { d ->
                    val pkg = packages(d).let { p -> tubeApps.firstOrNull { it in p } } ?: return@adb null
                    val r = d.shell("am start -a android.intent.action.VIEW -d ${q(link)} -f 0x14000000 $pkg")
                    if (r.exitCode == 0 && !r.allOutput.contains("Error")) pkg else null
                }
            }.getOrNull()
            if (app != null) return "Playing in " + if (app.contains("smarttube") || app.contains("videomanager")) "SmartTube" else "YouTube"
        } else if (Dial.youTube(target.host, v.id)) {
            return "Playing in the TV's YouTube"
        }
        val (url, _) = Tube.playable(v) ?: error("YouTube didn't give a link for that video.")
        cast(context, target, Meta.Item("yt:" + v.id, v.title, false, poster = v.thumb), Source("YouTube", v.title, v.channel, url))
        return "Playing on the TV's player"
    }

    private fun cast(context: Context, target: Party.Member, item: Meta.Item, source: Source) {
        Party.init(context)
        Party.cast(context, Party.Media(item = item, source = source), target)
    }
}
