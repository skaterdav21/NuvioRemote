package dev.nuvioremote.screen

import android.content.Context
import android.content.Intent
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.watch.LiveTv
import dev.nuvioremote.watch.Tube

/** Playing on this phone itself, picked like any TV: "This phone" in the lists of screens. */
object OnPhone {
    const val HOST = "this-phone"
    /** Stands for this phone wherever a screen is picked. It plays links by itself, like a smart TV. */
    val member = Party.Member(HOST, "This phone", Party.Kind.Tv)
    val Party.Member.isPhone: Boolean get() = host == HOST

    /** A link to try. [audioUrl]: YouTube's better pictures come without sound, which is a file of its own. */
    data class Link(val url: String, val headers: Map<String, String> = emptyMap(), val audioUrl: String? = null, val hls: Boolean = false)

    data class Play(
        val title: String,
        val subtitle: String,
        /** Tried in turn until one plays. */
        val links: List<Link>,
        val live: Boolean = false,
        val startMs: Long = 0L,
        /** A film or episode: saved to Continue Watching, and the next episode offered. */
        val media: Party.Media? = null,
    )

    /** What the player is to play; it takes it when it opens (or is open already). */
    internal var next: Play? = null

    fun open(context: Context, p: Play) {
        next = p
        context.startActivity(Intent(context, PhonePlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun media(context: Context, m: Party.Media) = open(context, of(m))

    internal fun of(m: Party.Media) = Play(
        m.item.name, m.subtitle, (listOfNotNull(m.source) + m.alternates).mapNotNull(::link), startMs = m.startMs, media = m,
    )

    private fun link(s: Source): Link? = s.url?.takeIf { s.playable }?.let { Link(it, s.headers, hls = isHls(it)) }

    fun channel(context: Context, c: LiveTv.Channel) = open(context, of(c))

    internal fun of(c: LiveTv.Channel): Play {
        // An Xtream channel comes as .ts and as .m3u8: when the provider turns one away, the other may work.
        val path = c.url.substringBefore('?')
        val other = when {
            "/live/" !in path -> null
            path.endsWith(".ts") -> c.url.replaceFirst(".ts", ".m3u8")
            path.endsWith(".m3u8") -> c.url.replaceFirst(".m3u8", ".ts")
            else -> null
        }
        return Play(c.name, c.group, listOfNotNull(c.url, other).map { Link(it, c.headers, hls = isHls(it)) }, live = true)
    }

    suspend fun video(context: Context, v: Tube.Video) {
        val links = Tube.links(v)
        if (links.isEmpty()) error("YouTube didn't give a link for that video.")
        open(context, Play(v.title, v.channel, links, live = v.live))
    }

    internal fun isHls(url: String) = url.substringBefore('?').endsWith(".m3u8", true) || "/manifest/hls" in url
}
