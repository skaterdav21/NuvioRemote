package dev.nuvioremote.watch

import android.content.Context
import android.net.Uri
import dadb.Dadb
import dev.nuvioremote.Meta
import dev.nuvioremote.TvLink
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.TestVideoServer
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
 *  - a box with Nuvio Launcher 1.3.0 or newer: the video opens in its nuTube;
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

    private fun packages(d: Dadb): Set<String> = Wire.parsePackages(d.shell(Wire.LIST_APPS).output)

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

    private enum class Tubed { Opened, TooOld, None }

    /** Opens a [NuTube] link in the box's launcher. */
    private fun nuTube(d: Dadb, installed: Set<String>, link: String): Tubed {
        val launchers = Wire.launcherPackages.filter { it in installed }
        if (launchers.isEmpty()) return Tubed.None
        val pkg = launchers.firstOrNull { NuTube.takes(it, LauncherSettings.version(d.shell(LauncherSettings.versionCommand(it)).output)) }
            ?: return Tubed.TooOld
        val r = d.shell(TvLink.linkCommand(pkg, link))
        return if (r.exitCode == 0 && !r.allOutput.contains("Error")) Tubed.Opened else Tubed.None
    }

    /** Opens a playlist or a search ([NuTube]) in nuTube on the box at [host]; null when it did, else why not. */
    suspend fun inNuTube(context: Context, host: String, link: String): String? = try {
        when (adb(context, host) { d -> nuTube(d, packages(d), link) }) {
            Tubed.Opened -> null
            Tubed.TooOld -> "$NEEDS on that TV."
            Tubed.None -> "That TV has no Nuvio Launcher."
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        "The TV didn't answer."
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        "Can't reach the TV."
    }

    private const val NEEDS = "nuTube needs Nuvio Launcher 1.3.0 or newer"

    /**
     * Carries on the YouTube video [v] on another screen from [atMs], and pauses it on [from]. nuTube is put on the
     * spot through its media session once it plays; other players start where they start.
     */
    suspend fun move(context: Context, v: Tube.Video, from: String, to: Party.Member, atMs: Long): String {
        val done = video(context, v, to)
        dev.nuvioremote.TvKeys.press(context, from, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        if (to.isHere || to.kind != Party.Kind.Box || atMs < 5_000L) return done
        val link = dev.nuvioremote.party.PartyLink(context, to.host)
        try {
            if (!link.startHelper()) return done
            val end = android.os.SystemClock.elapsedRealtime() + 45_000
            while (android.os.SystemClock.elapsedRealtime() < end) {
                kotlinx.coroutines.delay(1_000)
                val r = link.read("*") ?: continue
                if (NuTube.playing(r) != v.id || r.play != dev.nuvioremote.sync.Play.Playing || r.durationMs <= 0L) continue
                if (kotlin.math.abs(r.positionMs - atMs) > 5_000) link.seek(r.pkg, atMs)
                return "Picked up at ${dev.nuvioremote.sync.Sync.time(atMs)} on ${to.name.ifBlank { to.host }}"
            }
        } finally {
            link.close()
        }
        return done
    }

    /** Opens [v] in the screen's own YouTube (nuTube first, on a box); which one, or null when it has none. */
    private suspend fun inYouTube(context: Context, v: Tube.Video, target: Party.Member): String? {
        if (target.screenId != null) return null        // an iPad, tablet or PC with this app: it takes links
        if (target.kind != Party.Kind.Box) return if (Dial.youTube(target.host, v.id)) "the TV's YouTube" else null
        return runCatching {
            adb(context, target.host) { d ->
                val p = packages(d)
                val own = nuTube(d, p, NuTube.video(v.id))
                if (own == Tubed.Opened) return@adb "nuTube"
                val pkg = tubeApps.firstOrNull { it in p } ?: return@adb null
                val r = d.shell("am start -a android.intent.action.VIEW -d ${q("https://www.youtube.com/watch?v=${v.id}")} -f 0x14000000 $pkg")
                if (r.exitCode != 0 || r.allOutput.contains("Error")) return@adb null
                val app = if (pkg.contains("smarttube") || pkg.contains("videomanager")) "SmartTube" else "YouTube"
                if (own == Tubed.TooOld) "$app ($NEEDS)" else app
            }
        }.getOrNull()
    }

    private fun media(c: LiveTv.Channel) =
        Party.Media(item = Meta.Item("live:" + c.key, c.name, false, poster = c.logo), source = Source("Live TV", c.name, c.group, c.url, c.headers))

    /**
     * A YouTube video for [tvs], through this phone: YouTube's links are made for the device that asked, and what it gives
     * is often a playlist that only some players manage. Those get one clean stream of it. A smart TV's own player seldom
     * takes playlists: with one of those along, the single file goes first.
     */
    private suspend fun media(context: Context, v: Tube.Video, tvs: List<Party.Member>): Party.Media {
        val l = Tube.sources(v)
        val host = tvs.firstOrNull { !it.isHere && !it.isSpeaker }?.host ?: tvs.firstOrNull { it.isHere }?.host ?: error("No screen to play on")
        val server = TestVideoServer.get(context)
        val hls = l.hls?.let { Source("YouTube", v.title, v.channel, withContext(Dispatchers.IO) { server.streamFor(host, it, Tube.headers) }, filename = v.id + ".m3u8") }
        val file = l.file?.let { Source("YouTube", v.title, v.channel, withContext(Dispatchers.IO) { server.relayFor(host, it, Tube.headers, v.id + ".mp4", "video/mp4") }, filename = v.id + ".mp4") }
        val smart = tvs.any { it.kind == Party.Kind.Tv && it.screenId == null }
        val all = if (smart) listOfNotNull(file, hls) else listOfNotNull(hls, file)
        return Party.Media(
            item = Meta.Item("yt:" + v.id, v.title, false, poster = v.thumb),
            source = all.firstOrNull() ?: error("YouTube didn't give a link for that video."), alternates = all.drop(1),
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
        cast(context, media(context, v, listOf(target)), listOf(target))
        return "Playing on the TV's player"
    }

    /** A channel on several screens: each in its own Live TV where it has one, the rest as one party. */
    suspend fun channel(context: Context, c: LiveTv.Channel, all: List<Party.Member>): String {
        val tvs = all.filter { !it.isSpeaker }      // a live channel has no spot to keep speakers in step with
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
        if (together || tvs.any { it.isSpeaker }) {
            cast(context, media(context, v, tvs), tvs)
            return "Watch party on ${count(tvs)}"
        }
        val rest = apart(tvs) { inYouTube(context, v, it) != null }
        if (rest.singleOrNull()?.isHere == true) OnPhone.video(context, v)
        else if (rest.isNotEmpty()) cast(context, media(context, v, rest), rest)
        return "Playing on ${count(tvs)}"
    }

    private fun count(tvs: List<Party.Member>) = tvs.singleOrNull()?.let { it.name.ifBlank { it.host } } ?: "${tvs.size} screens"

    /** Opens it on every one of [tvs] at the same time; those that couldn't. */
    private suspend fun apart(tvs: List<Party.Member>, open: suspend (Party.Member) -> Boolean): List<Party.Member> = coroutineScope {
        tvs.map { tv -> async { tv.takeUnless { open(tv) } } }.awaitAll().filterNotNull()
    }

    private fun cast(context: Context, m: Party.Media, tvs: List<Party.Member>) = Party.group(context, m, tvs)
}
