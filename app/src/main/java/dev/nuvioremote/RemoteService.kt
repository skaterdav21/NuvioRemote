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
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * The remote in the notification shade and on the lock screen: a media session for what was last sent to the TV,
 * so it shows as a media player (the lock screen's media controls, Samsung's Now Bar). Its buttons are key presses
 * on the TV: rewind, play/pause, fast forward, back. With "volume buttons" on, the phone's volume keys turn the TV's
 * volume while nothing is playing on the phone itself.
 *
 * A foreground service so it stays while the app is closed. Close it from its ✕ (or turn it off in the remote).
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TvKeys.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "TV remote", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Remote controls for the TV, in the shade and on the lock screen"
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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Show it first: a start via startForegroundService must always reach startForeground.
                goForeground()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_KEY -> key(intent.getIntExtra(EXTRA_KEY, 0))
            ACTION_SETTINGS -> applyVolumeKeys()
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
                        art = withContext(Dispatchers.IO) { bitmap(url) }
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
        override fun onCustomAction(action: String, extras: android.os.Bundle?) {
            when (action) {
                CUSTOM_REWIND -> key(TvKeys.REWIND)
                CUSTOM_FORWARD -> key(TvKeys.FAST_FORWARD)
                CUSTOM_BACK -> key(TvKeys.BACK)
                CUSTOM_CLOSE -> stop(this@RemoteService)
            }
        }
    }

    private fun key(code: Int) {
        if (code == 0) return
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

    private fun refresh() {
        if (!::session.isInitialized) return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle.ifEmpty { "On ${tv.ifEmpty { "your TV" }}" })
                .putString(MediaMetadata.METADATA_KEY_ALBUM, tv.ifEmpty { "Nuvio Remote" })
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build(),
        )
        // Android 13+ draws its media controls from this: play/pause in the middle, the custom actions around it.
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_REWIND, "Rewind", R.drawable.ic_n_rewind).build())
                .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_FORWARD, "Fast forward", R.drawable.ic_n_forward).build())
                .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_BACK, "Back", R.drawable.ic_n_back).build())
                .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_CLOSE, "Close remote", R.drawable.ic_n_close).build())
                .build(),
        )
        getSystemService(NotificationManager::class.java).notify(ID, notification())
    }

    private fun goForeground() {
        refresh()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, notification())
    }

    /** For Android 12 and older (13+ uses the session's actions): the same buttons as notification actions. */
    private fun notification(): Notification {
        fun action(icon: Int, label: String, code: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, icon), label,
            PendingIntent.getService(
                this, code, Intent(this, RemoteService::class.java).setAction(ACTION_KEY).putExtra(EXTRA_KEY, code),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()
        val close = PendingIntent.getService(
            this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(title)
            .setContentText(subtitle.ifEmpty { "On ${tv.ifEmpty { "your TV" }}" })
            .setSubText(tv.ifEmpty { null })
            .setLargeIcon(art)
            .setContentIntent(openApp())
            .setDeleteIntent(close)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setShowWhen(false)
            .setColor(0xFF9B6BFF.toInt())
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(action(R.drawable.ic_n_rewind, "Rewind", TvKeys.REWIND))
            .addAction(
                if (playing) action(R.drawable.ic_n_pause, "Pause", TvKeys.PLAY_PAUSE)
                else action(R.drawable.ic_n_play, "Play", TvKeys.PLAY_PAUSE),
            )
            .addAction(action(R.drawable.ic_n_forward, "Fast forward", TvKeys.FAST_FORWARD))
            .addAction(action(R.drawable.ic_n_back, "Back", TvKeys.BACK))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_n_close), "Close", close).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    /** Tapping it opens the app on its remote. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 2,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_REMOTE, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** A poster or backdrop for the media card, scaled down to about 512 px. */
    private fun bitmap(url: String): Bitmap? = runCatching {
        val bytes = (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 6000
            readTimeout = 10000
            try { inputStream.readBytes() } finally { disconnect() }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    companion object {
        private const val CHANNEL = "remote"
        private const val ID = 7
        private const val ACTION_KEY = "dev.nuvioremote.KEY"
        private const val ACTION_STOP = "dev.nuvioremote.STOP"
        private const val ACTION_SETTINGS = "dev.nuvioremote.SETTINGS"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_TV = "tv"
        private const val EXTRA_ART = "art"
        private const val EXTRA_JUST_SENT = "justSent"
        private const val CUSTOM_REWIND = "rewind"
        private const val CUSTOM_FORWARD = "forward"
        private const val CUSTOM_BACK = "back"
        private const val CUSTOM_CLOSE = "close"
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
