package dev.nuvioremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.View
import android.widget.RemoteViews
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * The remote as an ordinary notification, in the shade's normal list and on the lock screen (not the media player,
 * which tucked it away in the Now Bar). Folded it shows what's on the TV with rewind, play/pause and fast forward;
 * opened it adds back, home, the arrows and OK, and volume. Every button is a key press on the TV.
 *
 * A media session stays behind the scenes for the phone's volume keys ("volume buttons" on): they turn the TV's
 * volume while nothing is playing on the phone itself.
 *
 * A foreground service so it stays while the app is closed. Close it from its ✕, by swiping it away, or in the remote.
 *
 * During a watch party it also keeps the party running with the phone in a pocket (a partial wake lock and a Wi-Fi
 * lock, only while the party lasts), shows the party in the notification, and its play/pause, rewind and fast forward
 * go to every TV in the party.
 */
class RemoteService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSession
    private val prefs by lazy { getSharedPreferences("remote", Context.MODE_PRIVATE) }
    private val host: String get() = prefs.getString("host", "").orEmpty()

    private var title = "Nuvio Remote"
    private var subtitle = ""
    private var tv = ""
    private var artUrl: String? = null
    private var art: Bitmap? = null
    private var playing = false
    private var syncJob: Job? = null

    /** The party, while one runs: it takes over the notification's title, line and play button. */
    private var party: Party.View? = null
    private var partyArtUrl: String? = null
    private var partyArt: Bitmap? = null
    private val wake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NuvioRemote:party")
            .apply { setReferenceCounted(false) }
    }
    @Suppress("DEPRECATION")    // the high-performance lock still keeps Wi-Fi awake where it matters (Android 13 and older)
    private val wifi by lazy {
        applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "NuvioRemote:party")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TvKeys.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_CHANNEL)      // v2.1's: silent, so it sank to the bottom
        // Default importance keeps it with your other notifications, not folded into "Silent"; no sound or buzz.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "TV remote", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Remote controls for the TV, in your notifications and on the lock screen"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        session = MediaSession(this, "NuvioRemote").apply {
            setCallback(callback)
            setSessionActivity(openApp())
            isActive = true
        }
        applyVolumeKeys()
        Party.init(this)
        scope.launch {
            // What the notification shows of the party: re-drawn only when that changes.
            Party.view
                .map { v -> v.takeIf { it.active } }
                .distinctUntilChangedBy { v -> v?.let { listOf(it.media, it.summary, it.paused) } }
                .collect { v -> onParty(v) }
        }
    }

    private fun onParty(v: Party.View?) {
        val was = party != null
        party = v
        if (v != null) {
            if (!wake.isHeld) wake.acquire(6 * 60 * 60_000L)
            if (!wifi.isHeld) runCatching { wifi.acquire() }
            val url = v.media?.item?.let { it.background ?: it.poster }
            if (url != partyArtUrl) {
                partyArtUrl = url
                partyArt = null
                if (url != null) scope.launch {
                    partyArt = withContext(Dispatchers.IO) { thumb(url) }
                    refresh()
                }
            }
            refresh()
        } else if (was) {
            releaseLocks()
            if (!prefs.getBoolean(PREF_NOTIFY, true)) stopSelf() else refresh()
        }
    }

    private fun releaseLocks() {
        if (wake.isHeld) runCatching { wake.release() }
        if (wifi.isHeld) runCatching { wifi.release() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Show it first: a start via startForegroundService must always reach startForeground.
                goForeground()
                if (party != null) Party.end()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_KEY -> key(intent.getIntExtra(EXTRA_KEY, 0))
            ACTION_SETTINGS -> applyVolumeKeys()
            ACTION_PARTY -> {}      // a party started: just be in the foreground
            else -> intent?.getStringExtra(EXTRA_TITLE)?.let { t ->
                title = t
                subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
                tv = intent.getStringExtra(EXTRA_TV).orEmpty()
                if (intent.getBooleanExtra(EXTRA_JUST_SENT, false)) playing = false     // it opens on the stream picker
                val url = intent.getStringExtra(EXTRA_ART)
                if (url != artUrl) {
                    artUrl = url
                    art = null
                    if (url != null) scope.launch {
                        art = withContext(Dispatchers.IO) { thumb(url) }
                        refresh()
                    }
                }
                sync(1_500)
            }
        }
        goForeground()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseLocks()
        scope.cancel()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = key(TvKeys.PLAY_PAUSE)
        override fun onPause() = key(TvKeys.PLAY_PAUSE)
        override fun onFastForward() = key(TvKeys.FAST_FORWARD)
        override fun onRewind() = key(TvKeys.REWIND)
        override fun onSkipToNext() = key(TvKeys.FAST_FORWARD)
        override fun onSkipToPrevious() = key(TvKeys.REWIND)
        override fun onStop() = stopSelf()
    }

    private fun key(code: Int) {
        if (code == 0) return
        // In a party, play/pause and seeking go to every TV, through the party.
        if (party != null) when (code) {
            TvKeys.PLAY_PAUSE -> return Party.togglePause()
            TvKeys.FAST_FORWARD -> return Party.seekBy(SEEK_STEP_MS)
            TvKeys.REWIND -> return Party.seekBy(-SEEK_STEP_MS)
        }
        TvKeys.press(this, host, code)
        if (code == TvKeys.PLAY_PAUSE) {
            playing = !playing      // right away; then what the TV says
            refresh()
        }
        if (code == TvKeys.PLAY_PAUSE || code == TvKeys.FAST_FORWARD || code == TvKeys.REWIND) sync(900)
    }

    /** Ask the TV whether Nuvio is playing, after [wait] ms (keys take a moment to land). */
    private fun sync(wait: Long) {
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(wait)
            TvKeys.nuvioPlaying(this@RemoteService, host)?.let {
                if (it != playing) {
                    playing = it
                    refresh()
                }
            }
        }
    }

    /** The phone's volume keys to the TV (a "remote" playback), or back to the phone. */
    private fun applyVolumeKeys() {
        if (prefs.getBoolean(PREF_VOLUME_KEYS, true)) {
            session.setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
                override fun onAdjustVolume(direction: Int) {
                    when (direction) {
                        1 -> TvKeys.press(this@RemoteService, host, TvKeys.VOLUME_UP)
                        -1 -> TvKeys.press(this@RemoteService, host, TvKeys.VOLUME_DOWN)
                        -100, 100, 101 -> TvKeys.press(this@RemoteService, host, TvKeys.MUTE)
                    }
                }
            })
        } else {
            session.setPlaybackToLocal(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        }
    }

    private val shownTitle: String get() = party?.media?.item?.name ?: title
    private val shownLine: String
        get() = party?.let { p -> listOfNotNull(p.media?.subtitle, p.summary).joinToString(" · ") }
            ?: subtitle.ifEmpty { "On ${tv.ifEmpty { "your TV" }}" }
    private val shownPlaying: Boolean get() = party?.let { !it.paused } ?: playing
    private val shownArt: Bitmap? get() = if (party != null) partyArt else art

    private fun refresh() {
        if (!::session.isInitialized) return
        // The session only carries the volume keys (and headset buttons) now; its title labels the volume slider.
        // No media-style notification is tied to it, so it doesn't turn into a media player.
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, shownTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, tv.ifEmpty { "Nuvio Remote" })
                .build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(if (shownPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND,
                )
                .build(),
        )
        getSystemService(NotificationManager::class.java).notify(ID, notification())
    }

    private fun goForeground() {
        refresh()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, notification())
    }

    private fun notification(): Notification {
        val title = shownTitle
        val line = shownLine
        val playing = shownPlaying
        val art = shownArt
        val close = PendingIntent.getService(
            this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Swiping it away mid-party (Android 14 allows it) shouldn't end the party: it just comes back.
        val dismissed = if (party == null) close else PendingIntent.getService(
            this, 3, Intent(this, RemoteService::class.java).setAction(ACTION_PARTY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun RemoteViews.common() {
            setTextViewText(R.id.title, title)
            setTextViewText(R.id.subtitle, line)
            setImageViewResource(R.id.play, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
            setContentDescription(R.id.play, if (playing) "Pause" else "Play")
            setOnClickPendingIntent(R.id.rewind, press(TvKeys.REWIND))
            setOnClickPendingIntent(R.id.play, press(TvKeys.PLAY_PAUSE))
            setOnClickPendingIntent(R.id.forward, press(TvKeys.FAST_FORWARD))
        }
        val small = RemoteViews(packageName, R.layout.notif_remote_small).apply { common() }
        val big = RemoteViews(packageName, R.layout.notif_remote_big).apply {
            common()
            art?.let { setImageViewBitmap(R.id.art, it) }
            setViewVisibility(R.id.art, if (art != null) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.close, close)
            listOf(
                R.id.back to TvKeys.BACK, R.id.home to TvKeys.HOME,
                R.id.up to TvKeys.UP, R.id.down to TvKeys.DOWN, R.id.left to TvKeys.LEFT, R.id.right to TvKeys.RIGHT,
                R.id.ok to TvKeys.OK,
                R.id.vol_down to TvKeys.VOLUME_DOWN, R.id.mute to TvKeys.MUTE, R.id.vol_up to TvKeys.VOLUME_UP,
            ).forEach { (id, code) -> setOnClickPendingIntent(id, press(code)) }
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(title)
            .setContentText(line)
            .setSubText(if (party != null) "Watch party" else tv.ifEmpty { null })
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(small)
            .setCustomBigContentView(big)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(0xFF9B6BFF.toInt())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    /** A notification button: one key press on the TV. */
    private fun press(code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, RemoteService::class.java).setAction(ACTION_KEY).putExtra(EXTRA_KEY, code),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Tapping it opens the app on its remote. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 2,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_REMOTE, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The backdrop (or poster) as a small 16:9 picture with rounded corners, for the opened notification. */
    private fun thumb(url: String): Bitmap? = runCatching {
        val bytes = (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 6000
            readTimeout = 10000
            try { inputStream.readBytes() } finally { disconnect() }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_H) sample *= 2
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        // Centre-crop to 16:9 at THUMB_H tall, then round the corners (a notification can't clip its pictures).
        val w = THUMB_H * 16 / 9
        val scale = maxOf(w.toFloat() / src.width, THUMB_H.toFloat() / src.height)
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate((w - src.width * scale) / 2f, (THUMB_H - src.height * scale) / 2f)
            })
        }
        Bitmap.createBitmap(w, THUMB_H, Bitmap.Config.ARGB_8888).also { out ->
            val r = THUMB_H * 0.16f
            Canvas(out).drawRoundRect(RectF(0f, 0f, w.toFloat(), THUMB_H.toFloat()), r, r,
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.shader = shader })
        }
    }.getOrNull()

    companion object {
        private const val CHANNEL = "tv_remote"
        private const val OLD_CHANNEL = "remote"
        private const val THUMB_H = 180
        private const val ID = 7
        private const val ACTION_KEY = "dev.nuvioremote.KEY"
        private const val ACTION_STOP = "dev.nuvioremote.STOP"
        private const val ACTION_SETTINGS = "dev.nuvioremote.SETTINGS"
        private const val ACTION_PARTY = "dev.nuvioremote.PARTY"
        const val SEEK_STEP_MS = 10_000L
        private const val EXTRA_KEY = "key"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_TV = "tv"
        private const val EXTRA_ART = "art"
        private const val EXTRA_JUST_SENT = "justSent"
        const val PREF_NOTIFY = "notify"
        const val PREF_VOLUME_KEYS = "volumeKeys"

        /** Shows (or updates) the remote for what's on the TV. Call while the app is on screen. */
        fun show(context: Context, title: String, subtitle: String, tv: String, art: String?, justSent: Boolean = false) {
            runCatching {
                context.startForegroundService(
                    Intent(context, RemoteService::class.java)
                        .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_SUBTITLE, subtitle).putExtra(EXTRA_TV, tv)
                        .putExtra(EXTRA_ART, art).putExtra(EXTRA_JUST_SENT, justSent),
                )
            }
        }

        /** A watch party started: keep running (in the foreground) while it lasts. Call while the app is on screen. */
        fun party(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, RemoteService::class.java).setAction(ACTION_PARTY))
            }
        }

        /** The volume-keys setting changed. */
        fun settingsChanged(context: Context) {
            runCatching {
                context.startService(Intent(context, RemoteService::class.java).setAction(ACTION_SETTINGS))
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RemoteService::class.java))
        }
    }
}
