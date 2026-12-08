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
                if (x.play == Play.Playing || x.play == Play.Paused) seen += Active(host, name, x.pkg, x.play == Play.Playing)
                if ((x.play != Play.Playing && x.play != Play.Paused) || x.positionMs < 0L) return@async null
                val s = Wire.showing(x) ?: return@async null
                OnTv(host, name, s, title(s), x.play == Play.Playing, x.positionMs, x.durationMs, x.at)
            }
        }.awaitAll().filterNotNull()
        _state.value = found
        _active.value = seen.toList()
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
