package dev.nuvioremote.party

import android.os.SystemClock
import dev.nuvioremote.sync.Play
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What's playing on the remote's TV outside a party, for the remote's time line: where it is, how long it is, and a
 * jump to any time.
 *
 * It looks once a second while the remote is open, through a connection of its own, made the way a party reaches that
 * TV ([TvControl]): a box's helper (exact position and seek, Android TV 10 and later), or a smart TV's own player over
 * DLNA. The connection stays two minutes after the remote closes, so opening it again is quick.
 */
object NowPlaying {
    data class State(
        val pkg: String,
        val playing: Boolean,
        val buffering: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        /** When [positionMs] was read (SystemClock.elapsedRealtime). */
        val at: Long,
        /** A seek can go to the player (a box's helper runs: Android TV 10+; a smart TV that takes seeks). */
        val canSeek: Boolean,
    ) {
        /** Where it is at [now], moving on between looks while it plays. */
        fun positionAt(now: Long): Long {
            val p = if (playing) positionMs + (now - at).coerceAtLeast(0L) else positionMs
            return if (durationMs > 0L) p.coerceAtMost(durationMs) else p
        }
    }

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    private var link: TvControl? = null
    private var key: String? = null
    private var poll: Job? = null
    private var idle: Job? = null
    private var watchers = 0
    /** Right after a seek, looks may still show where it was: the line stays where it was dropped until then. */
    private var seekingUntil = 0L

    /**
     * Starts looking at a TV's player (the remote is showing it): [tvKey] names the TV, [make] makes the connection
     * when it isn't the one already open. Pair with [unwatch].
     */
    fun watch(tvKey: String, make: () -> TvControl) {
        idle?.cancel()
        if (key != tvKey) {
            link?.close()
            link = make()
            key = tvKey
            _state.value = null
        }
        watchers++
        if (poll == null) poll = main.launch {
            while (isActive) {
                look()
                delay(1_000)
            }
        }
    }

    fun unwatch() {
        watchers = (watchers - 1).coerceAtLeast(0)
        if (watchers > 0) return
        poll?.cancel()
        poll = null
        idle?.cancel()
        idle = main.launch {
            delay(120_000)
            link?.close()
            link = null
            key = null
            _state.value = null
        }
    }

    /** Jumps the TV's player to [positionMs]. */
    fun seekTo(positionMs: Long) {
        val s = _state.value ?: return
        val l = link ?: return
        val now = SystemClock.elapsedRealtime()
        _state.value = s.copy(positionMs = positionMs.coerceAtLeast(0L), at = now)
        seekingUntil = now + 2_500L
        main.launch { l.seek(s.pkg, positionMs.coerceAtLeast(0L)) }
    }

    private suspend fun look() {
        val l = link ?: return
        // Whichever player is playing on a box (Nuvio, or the player it handed the video to); a TV has its one.
        val x = try {
            l.connect()
            l.read("*")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (l !== link || SystemClock.elapsedRealtime() < seekingUntil) return
        _state.value = x?.takeIf {
            it.positionMs >= 0L && (it.play == Play.Playing || it.play == Play.Paused || it.play == Play.Buffering)
        }?.let {
            State(
                pkg = it.pkg,
                playing = it.play == Play.Playing,
                buffering = it.play == Play.Buffering,
                positionMs = it.positionMs,
                durationMs = it.durationMs,
                at = it.at,
                canSeek = l.precise,
            )
        }
    }
}
