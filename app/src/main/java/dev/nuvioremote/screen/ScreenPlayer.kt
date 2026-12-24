package dev.nuvioremote.screen

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.nuvioremote.party.Dlna
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * The party screen's video player: the device's own decoders for the picture, and FFmpeg for sound the device can't
 * decode (AC3, E-AC3, DTS, TrueHD: most phones and cheap tablets lack some of them). Everything runs on the main
 * thread; the phone's questions come in on the server's threads and wait for it.
 */
@OptIn(UnstableApi::class)
class ScreenPlayer(context: Context, private var offset: Int) : ScreenProtocol.Player {
    private val main = Handler(Looper.getMainLooper())
    private val http = httpFactory()
    val exo: ExoPlayer = build(context, http)

    /** A video is on (or loading): the player covers the page. */
    var showing by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var ended by mutableStateOf(false)
        private set
    /** Goes up with each video. */
    var opened by mutableIntStateOf(0)
        private set

    private var url = ""
    private var away = false
    private var tellAwayOnce = false
    private var hidden = false
    private var retries = 0
    private var volume = 100
    private var askSound = false
    private var refused = false
    /** This screen's part of the party's sound: 0 when it's in another room. */
    var level by mutableIntStateOf(100)
        private set

    init {
        // English sound when there's a choice; subtitles are off unless the film marks them as forced.
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setPreferredAudioLanguages("en").build()
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                // A dropped link halfway: open it again where it was, a few times.
                if (exo.currentPosition > 0L && e.errorCode in 2000..2999 && retries++ < 3) {
                    exo.prepare()
                    return
                }
                problem = "Couldn't play this source (${e.errorCodeName.lowercase().replace('_', ' ')})"
                hideAfter(20_000)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) onDim(false) }

            override fun onPlaybackStateChanged(state: Int) {
                ended = state == Player.STATE_ENDED
                if (ended) hideAfter(90_000)        // the phone may be about to start the next episode
            }
        })
    }

    // MARK: From the phone

    override fun open(url: String, title: String, headers: Map<String, String>) {
        main.post {
            this.url = url
            away = false
            tellAwayOnce = false
            retries = 0
            problem = null
            refused = false
            ended = false
            http.setDefaultRequestProperties(headers)
            exo.setPlaybackSpeed(1f)
            level = 100         // a new video has sound until the phone says otherwise
            loud()
            try {
                exo.setMediaItem(MediaItem.Builder().setUri(url).setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build())
                exo.prepare()
            } catch (e: RuntimeException) {
                // A kind of link this player has no part for: said here and to the phone, which tries another.
                refused = true
                exo.stop()
                exo.clearMediaItems()
                problem = "This device can't play that kind of source"
                hideAfter(20_000)
            }
            exo.playWhenReady = !hidden
            showing = true
            opened++
        }
    }

    override fun play() { main.post { exo.play() } }
    override fun pause() { main.post { exo.pause() } }
    override fun speed(rate: Float) { main.post { exo.setPlaybackSpeed(rate) } }
    override fun seek(positionMs: Long) { main.post { exo.seekTo((positionMs - offset).coerceAtLeast(0L)) } }

    override fun level(percent: Int) { main.post { level = percent; loud() } }
    override fun volume(step: Int) { main.post { volume = (volume + step).coerceIn(0, 100); loud() } }
    /** The screen dimmer of the activity. */
    var onDim: (Boolean) -> Unit = {}
    /** Stopped by the phone: nobody is watching here. */
    var onStopped: () -> Unit = {}
    override fun dim(on: Boolean) { main.post { onDim(on) } }
    private fun loud() { exo.volume = volume / 100f * (level / 100f) }

    /** Brings the party's sound to this screen: the phone does it when it next asks. */
    fun soundHere() {
        askSound = true
        level = 100
        loud()
    }

    override fun stop() {
        main.post {
            exo.stop()
            exo.clearMediaItems()
            url = ""
            hideAfter(2_500)            // often the next video follows right away
            onStopped()
        }
    }

    override fun state(forState: Boolean): ScreenProtocol.State {
        val task = FutureTask { read(forState) }
        main.post(task)
        return task.get(5, TimeUnit.SECONDS)
    }

    private fun read(forState: Boolean): ScreenProtocol.State {
        val failed = refused || exo.playerError != null
        val transport = when {
            away || hidden -> Dlna.OWN_AWAY
            failed -> "STOPPED"
            url.isEmpty() -> "NO_MEDIA_PRESENT"
            tellAwayOnce -> Dlna.OWN_AWAY.also { if (forState) tellAwayOnce = false }
            exo.playbackState == Player.STATE_ENDED -> "STOPPED"
            exo.playbackState != Player.STATE_READY -> "TRANSITIONING"
            exo.playWhenReady && exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "PLAYING"
            else -> "PAUSED_PLAYBACK"
        }
        return ScreenProtocol.State(
            transport = transport, failed = failed,
            positionMs = if (url.isEmpty()) 0L else (exo.currentPosition + offset).coerceAtLeast(0L),
            durationMs = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
            speed = exo.playbackParameters.speed, url = url,
            soundHere = (forState && askSound).also { if (it) askSound = false },
        )
    }

    // MARK: On this device

    /** Plays this device later (positive) or earlier than the party, for TVs whose sound comes late. */
    fun setOffset(ms: Int) {
        val change = offset - ms
        offset = ms
        if (url.isNotEmpty()) exo.seekTo((exo.currentPosition + change).coerceAtLeast(0L))
    }

    /** Closed here: the others play on without it. */
    fun leave() {
        exo.stop()
        exo.clearMediaItems()
        url = ""
        away = true
        showing = false
    }

    /** The app left the screen: stand still, and don't let that pause the others. */
    fun hide() {
        hidden = true
        exo.pause()
    }

    /** Back: the phone hears once more that it was away, and then puts it at the party's spot. */
    fun unhide() {
        if (!hidden) return
        hidden = false
        if (url.isNotEmpty() && !ended) {
            tellAwayOnce = true
            exo.play()
        }
    }

    fun release() = exo.release()

    private fun hideAfter(ms: Long) {
        val was = opened
        main.postDelayed({
            if (opened == was && (url.isEmpty() || ended || refused || exo.playerError != null)) showing = false
        }, ms)
    }

    companion object {
        fun httpFactory(): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)       // addons send you on to the debrid server
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(45_000)
            .setUserAgent(UA)

        const val UA = "Mozilla/5.0 (Linux; Android) NuvioRemote"

        /** The player both the party screen and playing on this phone use. */
        fun build(context: Context, http: DefaultHttpDataSource.Factory): ExoPlayer = ExoPlayer.Builder(
            context,
            DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true),
        )
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekParameters(SeekParameters.EXACT)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000)
            .build()
    }
}
