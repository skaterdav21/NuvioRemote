package dev.nuvioremote.party

import android.content.Context
import android.os.SystemClock
import dev.nuvioremote.Meta
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Showing
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What the TVs are already playing in Nuvio, so the app can show it ("Playing now on Living room TV") and start a
 * party from it without starting it over.
 *
 * While the app is on screen it looks at every Android TV box on the Wi-Fi every 10 s, through each box's sync helper
 * (as a party does): Nuvio's media session gives the show or movie's name, the episode ("S1:E2 – Name") and its
 * poster's link, whose IMDb id (or else a search by name) finds the title.
 */
object Watching {
    data class OnTv(
        val host: String,
        val name: String,
        val showing: Showing,
        /** The title, when it could be found (needed to start a party from it). */
        val item: Meta.Item?,
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        /** When [positionMs] was read (SystemClock.elapsedRealtime). */
        val at: Long,
        /** The YouTube video's id, when it's nuTube (or a YouTube addon) that plays: it has no [item]. */
        val tube: String? = null,
    ) {
        fun positionAt(now: Long): Long {
            val p = if (playing) positionMs + (now - at).coerceAtLeast(0L) else positionMs
            return if (durationMs > 0L) p.coerceAtMost(durationMs) else p
        }
    }

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<List<OnTv>>(emptyList())
    val state: StateFlow<List<OnTv>> = _state

    /** Per box, what its media session says now (any app): the package and whether it's playing. Off boxes are left out. */
    data class Active(val host: String, val name: String, val pkg: String, val playing: Boolean)
    private val _active = MutableStateFlow<List<Active>>(emptyList())
    val active: StateFlow<List<Active>> = _active

    private lateinit var app: Context
    private var boxes: List<Pair<String, String>> = emptyList()
    private val links = HashMap<String, PartyLink>()
    private val titles = HashMap<String, Meta.Item?>()
    private var poll: Job? = null
    /** Per box or computer: the paused spot and when it was first seen there (elapsedRealtime). */
    private val pausedAt = HashMap<String, Pair<Long, Long>>()

    /** Paused this long on the same spot: left, not watching any more. */
    private const val STALE_MS = 20 * 60_000L

    /** True once [host] has been paused at [positionMs] for [STALE_MS]. */
    private fun pausedTooLong(host: String, positionMs: Long): Boolean {
        val now = now()
        val prev = pausedAt[host]
        val since = if (prev != null && kotlin.math.abs(prev.first - positionMs) < 3_000) prev.second
        else now.also { pausedAt[host] = positionMs to it }
        return now - since > STALE_MS
    }

    /**
     * A paused session is only "watching" while the box is awake with that player on screen: Nuvio keeps its paused
     * session after you go home, start another app or the box sleeps, and it said "Paused on Living room" for days.
     */
    private suspend fun stillWatching(host: String, link: PartyLink, pkg: String, positionMs: Long): Boolean {
        if (pausedTooLong(host, positionMs)) return false
        val out = try {
            link.shell("dumpsys power | grep -m1 mWakefulness=; " + Wire.FRONT_COMMAND, 6_000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return true     // can't tell: keep it
        }
        if (Regex("mWakefulness=(Asleep|Dozing)").containsMatchIn(out)) return false
        // The app in front ("mCurrentFocus=Window{… u0 com.brouken.player/…}"): still the player, or the screensaver
        // or Home took over.
        val front = Regex("\\s([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)/").find(out.substringAfter("mCurrentFocus=", out.substringAfter("mFocusedApp=", "")))
            ?.groupValues?.get(1)
        return front == null || front == pkg
    }

    /** The boxes to look at (host, name): those found on the Wi-Fi with USB debugging on. */
    fun setBoxes(list: List<Pair<String, String>>) {
        boxes = list.distinctBy { it.first }
        val hosts = boxes.map { it.first }.toSet()
        for (h in links.keys.toList()) if (h !in hosts) links.remove(h)?.close()
        _state.value = _state.value.filter { it.host in hosts }
    }

    /** The app came on screen: look now, then every 10 s. */
    fun start(context: Context) {
        app = context.applicationContext
        if (poll != null) return
        poll = main.launch {
            while (isActive) {
                look()
                delay(10_000)
            }
        }
    }

    /** The app went off screen: stop looking (the helpers on the TVs quit with their connections). */
    fun stop() {
        poll?.cancel()
        poll = null
        for (l in links.values) l.close()
        links.clear()
    }

    /** Looks now and returns when done (the Rescan button). */
    suspend fun lookNow() {
        if (::app.isInitialized) look()
    }

    /** Look again soon (after a play, a party's end). */
    fun refresh() {
        if (poll == null || !::app.isInitialized) return
        main.launch { look() }
    }

    private suspend fun look() {
        val seen = java.util.Collections.synchronizedList(ArrayList<Active>())
        val found = boxes.map { (host, name) ->
            main.async {
                val link = links.getOrPut(host) { PartyLink(app, host) }
                val x = try {
                    link.read("*")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                } ?: return@async null
                if (x.play == Play.Playing) pausedAt.remove(host)
                // Paused, but gone from the screen (home, another app, asleep) or untouched for 20 min: not watching.
                if (x.play == Play.Paused && !stillWatching(host, link, x.pkg, x.positionMs)) return@async null
                if (x.play == Play.Playing || x.play == Play.Paused) seen += Active(host, name, x.pkg, x.play == Play.Playing)
                if ((x.play != Play.Playing && x.play != Play.Paused) || x.positionMs < 0L) return@async null
                // Nuvio's own player, or a link player (Just Player, mpv, VLC, MX) that Nuvio or Notflix Launcher
                // handed the source to: they show the title Nuvio passed.
                dev.nuvioremote.watch.NuTube.playing(x)?.let { id ->
                    return@async OnTv(host, name, Showing(x.title.ifBlank { "YouTube video" }), null, x.play == Play.Playing, x.positionMs, x.durationMs, x.at, tube = id)
                }
                val s = Wire.showing(x) ?: Wire.showingExternal(x) ?: return@async null
                OnTv(host, name, s, title(s), x.play == Play.Playing, x.positionMs, x.durationMs, x.at)
            }
        }.awaitAll().filterNotNull() + computers()
        // What's playing first, then what's paused.
        _state.value = found.sortedByDescending { it.playing }
        _active.value = seen.toList()
    }

    /** Nuvio Desktop players (Computers, checked by Home every 10 s) as OnTv: shown, moved and controlled like a box. */
    private suspend fun computers(): List<OnTv> = dev.nuvioremote.watch.Computers.states.toMap().mapNotNull { (h, st) ->
        if (st.screen != "player" || st.title.isBlank()) return@mapNotNull null
        if (st.playing) pausedAt.remove(h) else if (pausedTooLong(h, st.positionMs)) return@mapNotNull null
        val series = st.series && st.season > 0 && st.episodeNumber > 0
        val showing = Showing(
            st.title, if (series) st.season else 0, if (series) st.episodeNumber else 0,
            imdbId = st.metaId.takeIf { it.startsWith("tt") },
        )
        val item = title(showing) ?: st.metaId.takeIf { it.isNotBlank() }?.let { Meta.Item(it, st.title, st.series) }
        OnTv(h, dev.nuvioremote.watch.Computers.fromHost(h)?.name ?: "Computer", showing, item, st.playing, st.positionMs, st.durationMs, now())
    }

    /** The title Nuvio plays: by the IMDb id in its poster's link, else the best match by name. Remembered. */
    private suspend fun title(s: Showing): Meta.Item? {
        val key = s.imdbId ?: "${s.name.lowercase()}|${s.series}|${s.year}"
        if (titles.containsKey(key)) return titles[key]
        val item = try {
            s.imdbId?.let { Meta.details(it, s.series)?.item ?: Meta.details(it)?.item }
                ?: Meta.search(s.name).let { all ->
                    val sameType = all.filter { it.series == s.series && it.name.equals(s.name, ignoreCase = true) }
                    sameType.firstOrNull { s.year != null && it.year?.startsWith(s.year) == true } ?: sameType.firstOrNull()
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null     // no internet: try again next time
        }
        titles[key] = item
        return item
    }

    fun now() = SystemClock.elapsedRealtime()
}
