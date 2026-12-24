package dev.nuvioremote.screen

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Rational
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.nuvioremote.AppTheme
import dev.nuvioremote.History
import dev.nuvioremote.Look
import dev.nuvioremote.Meta
import dev.nuvioremote.Title
import dev.nuvioremote.account.WatchSaver
import dev.nuvioremote.account.WatchTracker
import dev.nuvioremote.addons.AddonClient
import dev.nuvioremote.addons.AddonStore
import dev.nuvioremote.addons.SourceMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Plays on this phone: a film or episode from your addons, a live channel or a YouTube video, full screen, either way
 * up. Leaving with Home keeps it going in a small window. A link that won't open makes way for the next one, and films
 * and episodes go to Nuvio's Continue Watching like anything a TV plays.
 */
@OptIn(UnstableApi::class)
class PhonePlayerActivity : ComponentActivity() {
    private val http = ScreenPlayer.httpFactory()
    private lateinit var exo: ExoPlayer
    private var play by mutableStateOf<OnPhone.Play?>(null)
    private var link = 0
    private var retries = 0
    /** When it last got going: a drop long after that has all its tries again. */
    private var steady = 0L
    /** This link did open: an error after that is a dropped connection, before it a link that doesn't work. */
    private var opened = false
    private var problem by mutableStateOf<String?>(null)
    private var controls by mutableStateOf(false)
    private var ended by mutableStateOf(false)
    /** The last seconds: the next episode is offered. */
    private var closing by mutableStateOf(false)
    private var small by mutableStateOf(false)
    /** The episode after this one, once known. */
    private var following by mutableStateOf<Meta.Episode?>(null)
    private var finding by mutableStateOf(false)
    private var choosing by mutableStateOf(false)
    private var shape = Rational(16, 9)

    private var tracker: WatchTracker? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        exo = ScreenPlayer.build(applicationContext, http)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setPreferredAudioLanguages("en").build()
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) = failed(e)
            override fun onPlaybackStateChanged(state: Int) {
                ended = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) { problem = null; opened = true; steady = SystemClock.elapsedRealtime() }
                if (ended) look()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                look()
                pip()
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width <= 0 || size.height <= 0) return
                // Android takes nothing longer than 2.39 : 1 for the small window.
                val r = size.width.toFloat() / size.height
                shape = if (r > 2.35f) Rational(235, 100) else if (r < 0.45f) Rational(45, 100) else Rational(size.width, size.height)
                pip()
            }
        })
        val asked = OnPhone.next
        OnPhone.next = null
        if (asked == null) return finish()          // brought back after Android closed the app: nothing to play
        begin(asked)
        setContent { AppTheme { Screen() } }
        lifecycleScope.launch {
            while (true) {
                delay(2_000)
                look()
                closing = exo.duration.let { it != C.TIME_UNSET && it > 0 && exo.currentPosition > it - 40_000 }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        OnPhone.next?.let { OnPhone.next = null; begin(it) }
    }

    private fun begin(p: OnPhone.Play) {
        leave()
        play = p
        link = 0
        retries = 0
        opened = false
        ended = false
        following = null
        finding = false
        tracker = p.media?.let { m -> WatchTracker().takeIf { WatchSaver.saves(m.item.id) && WatchSaver.owner(m.owner) != null } }
        open(p.startMs)
        val m = p.media
        if (m != null && m.item.series) lifecycleScope.launch {
            val d = Meta.details(m.item.id, true)
            if (play === p) following = d?.after(m.season, m.episode)
        }
    }

    private fun open(atMs: Long) {
        val p = play ?: return
        val l = p.links.getOrNull(link)
        if (l == null) {
            problem = "There's no link in this to play."
            return
        }
        problem = null
        http.setUserAgent(l.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: ScreenPlayer.UA)
        http.setDefaultRequestProperties(l.headers.filterKeys { !it.equals("User-Agent", true) })
        val item = MediaItem.Builder().setUri(l.url).apply { if (l.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        if (l.audioUrl != null) {
            val f = DefaultMediaSourceFactory(http)
            exo.setMediaSource(MergingMediaSource(f.createMediaSource(item), f.createMediaSource(MediaItem.fromUri(l.audioUrl))), atMs.coerceAtLeast(0))
        } else if (atMs > 0) {
            exo.setMediaItem(item, atMs)
        } else {
            exo.setMediaItem(item)
        }
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun failed(e: PlaybackException) {
        val p = play ?: return
        val at = if (p.live) 0L else exo.currentPosition.takeIf { it > 0 } ?: p.startMs
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            exo.seekToDefaultPosition()
            exo.prepare()
            return
        }
        if (opened && SystemClock.elapsedRealtime() - steady > 60_000) { retries = 0; steady = SystemClock.elapsedRealtime() }
        // It did play: the connection dropped. Again from the same spot, a few times.
        if (opened && e.errorCode in 2000..2999 && retries < 3) {
            retries++
            val now = p
            lifecycleScope.launch {
                delay(1_000L * retries)
                if (play === now) open(at)
            }
            return
        }
        if (link < p.links.lastIndex) {
            link++
            opened = false
            retries = 0
            open(at)
            return
        }
        problem = when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> if (p.live) "The provider turned this channel away. It may be off the air, or your login may be in use on another screen." else "The link was refused. Pick another source."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "No connection to the server."
            in 4000..4999 -> "This phone can't decode this one. Try a 1080p source, or a TV."
            else -> "It didn't play (${e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})."
        }
    }

    // MARK: Continue Watching

    private fun look() {
        val w = tracker ?: return
        val length = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        val due = if (ended) w.ended() else w.look(exo.currentPosition, length, exo.isPlaying, SystemClock.elapsedRealtime())
        if (due) save(w, show = w.finished || !exo.isPlaying)
    }

    private fun save(w: WatchTracker, show: Boolean) {
        val m = play?.media ?: return
        val (email, profile) = WatchSaver.owner(m.owner) ?: return
        w.saved(SystemClock.elapsedRealtime())
        WatchSaver.save(
            applicationContext,
            WatchSaver.Entry(email, profile, m.item.id, m.item.name, m.item.series, m.season, m.episode, w.positionMs, w.durationMs, System.currentTimeMillis()),
            show,
        )
    }

    /** Something else starts, or the player closes: the last spot. */
    private fun leave() {
        look()
        tracker?.takeIf { it.leaving() }?.let { save(it, show = true) }
        tracker = null
    }

    /** The next episode, from the source most like this one. */
    private fun playNext() {
        val p = play ?: return
        val m = p.media ?: return
        val ep = following ?: return
        val like = m.source ?: return
        if (finding) return
        finding = true
        lifecycleScope.launch {
            val next = try {
                val id = Title(m.item.id, m.item.name, true, ep.season, ep.episode).videoId
                val found = AddonClient.streams(AddonStore(applicationContext).load(), "series", id).flatMap { it.sources }
                val ranked = SourceMatch.rank(like, found)
                ranked.firstOrNull()?.let { m.copy(season = ep.season, episode = ep.episode, episodeName = ep.name, source = it, alternates = ranked.drop(1).take(3), startMs = 0L) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (play !== p) return@launch
            finding = false
            if (next == null) {
                exo.pause()
                problem = "None of your addons has a source for S${ep.season} E${ep.episode}."
                return@launch
            }
            History(applicationContext).add(History.Entry(next.item, next.season, next.episode, next.episodeName, owner = next.owner))
            begin(OnPhone.of(next))
        }
    }

    // MARK: Life

    private fun pip() {
        val b = PictureInPictureParams.Builder().setAspectRatio(shape)
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(exo.isPlaying).setSeamlessResizeEnabled(true)
        runCatching { setPictureInPictureParams(b.build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && exo.isPlaying) {
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(shape).build()) }
        }
    }

    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config)
        small = on
        // Closed with its ✕ (opened up again, it would be started by now).
        if (!on && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) finishAndRemoveTask()
    }

    override fun onStop() {
        // Closed small window, screen off, or another app over it.
        exo.pause()
        look()
        super.onStop()
    }

    override fun onDestroy() {
        leave()
        exo.release()
        super.onDestroy()
    }

    private fun bars(show: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (show) c.show(WindowInsetsCompat.Type.systemBars()) else c.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun canChange(p: OnPhone.Play) = p.media?.item?.id?.startsWith("tt") == true

    @Composable
    private fun Screen() {
        val p = play ?: return
        LaunchedEffect(Unit) { bars(false) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        setShowSubtitleButton(true)
                        setShowPreviousButton(false)
                        setShowNextButton(false)
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        controllerShowTimeoutMs = 3_500
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { controls = it == View.VISIBLE })
                        player = exo
                    }
                },
                update = { v ->
                    v.useController = !small && problem == null
                    v.setShowFastForwardButton(!p.live)
                    v.setShowRewindButton(!p.live)
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            if (small) return@Box
            if (controls || problem != null || ended) PhonePlayerTop(
                p.title, p.subtitle, p.live, Modifier.align(Alignment.TopStart), source = if (canChange(p)) ({ choosing = true }) else null,
            ) { finishAndRemoveTask() }
            val next = following
            if (next != null && p.media?.source != null && problem == null && (controls || ended || closing)) {
                Button(
                    onClick = { playNext() }, enabled = !finding,
                    modifier = Modifier.align(if (ended) Alignment.Center else Alignment.CenterEnd).navigationBarsPadding().padding(20.dp),
                ) { Text(if (finding) "Finding a source…" else "Next · S${next.season} E${next.episode}") }
            }
            val m = p.media
            if (choosing && m != null) dev.nuvioremote.ChangeSourceSheet(m, close = { choosing = false }) { s, more ->
                choosing = false
                // Not opened yet: from where it was to start.
                val at = exo.currentPosition.takeIf { it > 0 && !ended } ?: p.startMs
                begin(OnPhone.of(m.copy(source = s, alternates = more, startMs = at)))
            }
            problem?.let { PhonePlayerProblem(it, other = if (canChange(p)) ({ choosing = true }) else null, retry = { link = 0; retries = 0; opened = false; open(if (p.live) 0L else exo.currentPosition) }) { finishAndRemoveTask() } }
        }
    }
}

@Composable
internal fun PhonePlayerTop(title: String, subtitle: String, live: Boolean, modifier: Modifier = Modifier, source: (() -> Unit)? = null, close: () -> Unit) {
    Row(modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).safeDrawingPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close", tint = Color.White) }
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val under = listOfNotNull("Live".takeIf { live }, subtitle.ifBlank { null }).joinToString(" · ")
            if (under.isNotBlank()) Text(under, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (source != null) TextButton(onClick = source) { Text("Source", color = Color.White, fontWeight = FontWeight.Bold) }
    }
}

@Composable
internal fun PhonePlayerProblem(text: String, other: (() -> Unit)? = null, retry: () -> Unit, close: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            Button(onClick = retry) { Text("Try again") }
            if (other != null) Button(onClick = other) { Text("Change source") }
            OutlinedButton(onClick = close) { Text("Close", color = Color.White) }
        }
    }
}
