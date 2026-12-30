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
 * A media session stays behind the scenes for the phone's volume keys: by default they turn the TV's volume only
 * while the TV plays (or a party runs); otherwise they're the phone's again. "Always" and "Off" in the remote.
 *
 * A foreground service so it stays while the app is closed, but not all day: it closes itself after a while with
 * the TV not playing and no button pressed (30 minutes by default). Swiped away or closed from its ✕, it stays away
 * until you send something to the TV or open the remote again.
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
    /** When a button was last used or the TV was last seen playing (elapsedRealtime). */
    private var lastUse = android.os.SystemClock.elapsedRealtime()
    /** Whether the volume keys go to the TV right now. */
    private var volumeToTv: Boolean? = null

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
        Look.init(this)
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
        }
        applyVolumeKeys()
        Party.init(this)
        scope.launch { idleWatch() }
        scope.launch {
            // What the notification shows of the party: re-drawn only when that changes.
            Party.view
                .map { v -> v.takeIf { it.active } }
                .distinctUntilChangedBy { v ->
                    v?.let { listOf(it.media, it.summary, it.paused, it.upNext, it.nextOffer, it.nextQueued, it.castingTo, it.soundIn, it.tvs.size, it.durationMs > 0, it.positionMs / 15_000) }
                }
                .collect { v -> onParty(v) }
        }
    }

    private fun onParty(v: Party.View?) {
        val was = party != null
        party = v
        if (v != null) {
            wake.acquire(6 * 60 * 60_000L)     // six hours from now each time: a long binge outlasts one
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
                // Closed by hand: it stays away until something is sent or the remote is opened.
                prefs.edit().putBoolean(PREF_DISMISSED, true).apply()
                // Show it first: a start via startForegroundService must always reach startForeground.
                goForeground()
                if (party != null) Party.end()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_KEY -> { used(); key(intent.getIntExtra(EXTRA_KEY, 0)) }
            ACTION_CUSTOM -> { used(); intent.getStringExtra(EXTRA_ACTION)?.let { if (it == A_PLAY) key(TvKeys.PLAY_PAUSE) else custom(it) } }
            ACTION_SETTINGS -> { volumeToTv = null; applyVolumeKeys() }
            ACTION_PARTY -> {}      // a party started: just be in the foreground
            else -> intent?.getStringExtra(EXTRA_TITLE)?.let { t ->
                used()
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

    private fun used() {
        lastUse = android.os.SystemClock.elapsedRealtime()
    }

    /**
     * Every minute outside a party: asks the TV whether it plays (so the play button and the volume keys follow it),
     * and closes the remote once it has been idle for the chosen time.
     */
    private suspend fun idleWatch() {
        while (true) {
            delay(60_000)
            if (party != null) {
                used()
                continue
            }
            val now = TvKeys.nuvioPlaying(this@RemoteService, host)
            if (now != null && now != playing) {
                playing = now
                refresh()
            }
            if (playing) used()
            val idle = prefs.getInt(PREF_IDLE_MIN, 30)
            if (idle > 0 && android.os.SystemClock.elapsedRealtime() - lastUse > idle * 60_000L) {
                stopSelf()
                return
            }
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = key(TvKeys.PLAY_PAUSE)
        override fun onPause() = key(TvKeys.PLAY_PAUSE)
        override fun onFastForward() = key(TvKeys.FAST_FORWARD)
        override fun onRewind() = key(TvKeys.REWIND)
        override fun onSkipToNext() = key(TvKeys.FAST_FORWARD)
        override fun onSkipToPrevious() = key(TvKeys.REWIND)
        override fun onStop() = stopSelf()
        override fun onSeekTo(pos: Long) {
            if (party != null) Party.seekTo(pos)
        }
        override fun onCustomAction(action: String, extras: android.os.Bundle?) = custom(action)
    }

    /** The notification's own buttons (media controls on Android 13+ show them from the session). */
    private fun custom(action: String) {
        val p = party
        when (action) {
            A_BACK -> if (p != null) Party.seekBy(-SEEK_STEP_MS) else key(TvKeys.REWIND)
            A_AHEAD -> if (p != null) Party.seekBy(AHEAD_MS) else key(TvKeys.FAST_FORWARD)
            A_SOUND -> Party.nextSound()
            A_NEXT -> Party.playNextNow()
            A_QUEUE -> Party.queueNext(true)
            A_UNQUEUE -> Party.cancelUpNext()
        }
    }

    /** The buttons for now, in order: back, play/pause, ahead (the compact three), then next/queue and TVs. */
    private fun buttons(): List<Triple<String, String, Int>> {
        val p = party
        val list = mutableListOf(
            Triple(A_BACK, if (p != null) "Back 10 s" else "Rewind", R.drawable.ic_n_replay10),
            Triple(A_PLAY, if (shownPlaying) "Pause" else "Play", if (shownPlaying) R.drawable.ic_n_pause else R.drawable.ic_n_play),
            Triple(A_AHEAD, if (p != null) "Ahead 30 s" else "Fast forward", if (p != null) R.drawable.ic_n_forward30 else R.drawable.ic_n_forward),
        )
        when {
            p == null -> list += Triple(A_REMOTE, "Remote", R.drawable.ic_stat_remote)
            p.nextOffer != null && !p.nextQueued -> list += Triple(A_NEXT, "Play next", R.drawable.ic_n_next)
            p.nextQueued -> list += Triple(A_UNQUEUE, "Unqueue next", R.drawable.ic_n_queue)
            p.canQueueNext -> list += Triple(A_QUEUE, "Queue next", R.drawable.ic_n_queue)
        }
        if (p != null && p.tvs.size > 1) list += Triple(A_SOUND, p.soundIn?.let { "Sound: $it" } ?: "Sound: all", R.drawable.ic_n_vol_up)
        list += Triple(A_TVS, "TVs", R.drawable.ic_n_tv)
        return list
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

    /**
     * The phone's volume keys to the TV (a "remote" playback), or back to the phone: "always", "playing" (only while
     * the TV plays or a party runs, the default) or "off".
     */
    private fun applyVolumeKeys() {
        val mode = volumeMode(prefs)
        val toTv = mode == VOLUME_ALWAYS || (mode == VOLUME_PLAYING && (party != null || playing))
        if (toTv == volumeToTv) return
        volumeToTv = toTv
        // Inactive while the keys are the phone's: then no app's leftover session catches them either.
        session.isActive = toTv
        if (toTv) {
            session.setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
                override fun onAdjustVolume(direction: Int) {
                    // In a party the keys go to the rooms where the sound is.
                    if (party != null && (direction == 1 || direction == -1)) {
                        Party.volume(direction == 1)
                        return
                    }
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
        get() = party?.let { p ->
            listOfNotNull(
                p.media?.subtitle?.takeIf { it.isNotBlank() },
                p.upNext ?: p.nextOffer?.let { (if (p.nextQueued) "Queued: " else "Up next: ") + it } ?: p.summary,
            ).joinToString(" · ")
        } ?: subtitle.ifEmpty { "On ${tv.ifEmpty { "your TV" }}" }
    private val shownWhere: String
        get() = party?.let { p -> p.castingTo ?: "Watch party · ${p.tvs.size} TVs" } ?: tv.ifEmpty { "Nuvio Remote" }
    private val shownPlaying: Boolean get() = party?.let { !it.paused } ?: playing
    private val shownArt: Bitmap? get() = if (party != null) partyArt else art

    private fun refresh() {
        if (!::session.isInitialized) return
        applyVolumeKeys()
        val p = party
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, shownTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, shownLine)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, shownWhere)
                .apply {
                    shownArt?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
                    // A party knows the length and the spot: the media controls get a seek bar.
                    if (p != null && p.durationMs > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, p.durationMs)
                }
                .build(),
        )
        val state = PlaybackState.Builder()
            .setState(
                if (shownPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                if (p != null && p.durationMs > 0) p.positionMs else PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (p != null && !p.paused) 1f else 0f,
            )
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    (if (p != null && p.durationMs > 0) PlaybackState.ACTION_SEEK_TO else 0L),
            )
        // No skip actions: Android 13+ puts the first two custom ones beside play (back, ahead), the rest after.
        // TVs and Remote open screens, which only a notification button may do: there they're tap targets, and on
        // the Android 13+ media player tapping it opens the full remote.
        for ((id, label, icon) in buttons()) if (id != A_PLAY && id != A_TVS && id != A_REMOTE) {
            state.addCustomAction(PlaybackState.CustomAction.Builder(id, label, icon).build())
        }
        session.setPlaybackState(state.build())
        getSystemService(NotificationManager::class.java).notify(ID, notification())
        RemoteWidget.show(this, shownTitle, listOfNotNull(shownLine.ifBlank { null }, shownWhere.ifBlank { null }).joinToString(" · "), shownPlaying, shownArt)
    }

    private fun goForeground() {
        refresh()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, notification())
    }

    /**
     * A media notification tied to the session: artwork, what's on and where, play/pause with back and ahead, the
     * next episode (queue it, or play it when offered) and a TVs button (switch, add or drop TVs). Android 13+ also
     * shows it as a media player in Quick Settings and on the lock screen, with a seek bar during a party or cast.
     */
    private fun notification(): Notification {
        val close = PendingIntent.getService(
            this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Swiping it away mid-party (Android 14 allows it) shouldn't end the party: it just comes back.
        val dismissed = if (party == null) close else PendingIntent.getService(
            this, 3, Intent(this, RemoteService::class.java).setAction(ACTION_PARTY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_logo)
            .setContentTitle(shownTitle)
            .setContentText(shownLine)
            // The header carries what's on and where (the folded view is all buttons). No large icon: the decorated
            // view keeps a column free for it, which squeezed the buttons to one side; the art is drawn in instead.
            .setSubText(listOfNotNull(shownTitle.ifBlank { null }, shownWhere.ifBlank { null }).joinToString(" · "))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setPriority(Notification.PRIORITY_MAX)
            .setContentIntent(openApp())
            .setDeleteIntent(dismissed)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(party != null)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColor(Look.primaryArgb)
        if (alwaysOpen(prefs)) return open(b)
        // An ordinary notification with the buttons drawn in (not a media-style one: Android 13+ moves those out of
        // the notification list into the media player and the Now Bar, where it couldn't be found). Folded: what's on,
        // back, play/pause, ahead. Opened: the D-pad, back, home and volume too. The rest (next episode, TVs,
        // remote) as buttons under it.
        val playing = shownPlaying
        val p = party
        fun RemoteViews.common() {
            setTextViewText(R.id.title, shownTitle)
            setTextViewText(R.id.subtitle, listOfNotNull(shownLine.ifBlank { null }, shownWhere.ifBlank { null }).joinToString(" · "))
            setImageViewResource(R.id.play, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
            setContentDescription(R.id.play, if (playing) "Pause" else "Play")
            setImageViewResource(R.id.rewind, R.drawable.ic_n_replay10)
            setImageViewResource(R.id.forward, if (p != null) R.drawable.ic_n_forward30 else R.drawable.ic_n_forward)
            setOnClickPendingIntent(R.id.rewind, customIntent(A_BACK, 90))
            setOnClickPendingIntent(R.id.play, customIntent(A_PLAY, 91))
            setOnClickPendingIntent(R.id.forward, customIntent(A_AHEAD, 92))
        }
        val small = RemoteViews(packageName, R.layout.notif_remote_small).apply {
            with(RemoteWidget) { accent(R.id.play) }
            setImageViewResource(R.id.play, if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play)
            setContentDescription(R.id.play, if (playing) "Pause" else "Play")
            setImageViewResource(R.id.rewind, R.drawable.ic_n_replay10)
            setImageViewResource(R.id.forward, if (p != null) R.drawable.ic_n_forward30 else R.drawable.ic_n_forward)
            setOnClickPendingIntent(R.id.rewind, customIntent(A_BACK, 90))
            setOnClickPendingIntent(R.id.play, customIntent(A_PLAY, 91))
            setOnClickPendingIntent(R.id.forward, customIntent(A_AHEAD, 92))
            setOnClickPendingIntent(R.id.back, press(TvKeys.BACK))
            setOnClickPendingIntent(R.id.home, press(TvKeys.HOME))
        }
        val big = RemoteViews(packageName, R.layout.notif_remote_big).apply {
            common()
            with(RemoteWidget) { accent(R.id.play) }
            shownArt?.let { setImageViewBitmap(R.id.art, it) }
            setViewVisibility(R.id.art, if (shownArt != null) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.close, close)
            listOf(
                R.id.back to TvKeys.BACK, R.id.home to TvKeys.HOME,
                R.id.up to TvKeys.UP, R.id.down to TvKeys.DOWN, R.id.left to TvKeys.LEFT, R.id.right to TvKeys.RIGHT,
                R.id.ok to TvKeys.OK,
                R.id.vol_down to TvKeys.VOLUME_DOWN, R.id.mute to TvKeys.MUTE, R.id.vol_up to TvKeys.VOLUME_UP,
            ).forEach { (id, code) -> setOnClickPendingIntent(id, press(code)) }
        }
        buttons().forEachIndexed { i, (id, label, icon) ->
            if (id == A_BACK || id == A_PLAY || id == A_AHEAD) return@forEachIndexed     // drawn in, above
            val intent = when (id) {
                A_TVS -> openQuick()
                A_REMOTE -> openApp()
                else -> customIntent(id, 100 + i)
            }
            b.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), label, intent).build())
        }
        b.setStyle(Notification.DecoratedCustomViewStyle())
        b.setCustomContentView(small)
        b.setCustomBigContentView(big)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    /**
     * Always open: Android's "live update" (Android 16 and newer), the one kind of notification the phone never folds
     * (Samsung folds every other one, and no app can change that). Android draws it: the title, the spot, and three
     * buttons, so the arrows and volume are in the full remote, a tap away.
     */
    private fun open(b: Notification.Builder): Notification {
        val p = party
        for ((id, label, icon) in buttons().filter { it.first == A_BACK || it.first == A_PLAY || it.first == A_AHEAD }) {
            b.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), label, customIntent(id, when (id) { A_BACK -> 90; A_PLAY -> 91; else -> 92 })).build())
        }
        shownArt?.let { b.setLargeIcon(it) }
        b.setSubText(shownWhere)
        b.setOngoing(true)
        b.addExtras(android.os.Bundle().apply { putBoolean(EXTRA_PROMOTE, true) })
        if (Build.VERSION.SDK_INT >= 36 && p != null && p.durationMs > 0) {
            b.setStyle(
                Notification.ProgressStyle().setStyledByProgress(true)
                    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(1_000).setColor(Look.primaryArgb)))
                    .setProgress((p.positionMs * 1_000 / p.durationMs).toInt().coerceIn(0, 1_000)),
            )
        } else b.setStyle(Notification.BigTextStyle().bigText(shownLine))
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    /** One of the notification's own buttons ([buttons]): back, play/pause, ahead, next episode… */
    private fun customIntent(id: String, request: Int): PendingIntent = PendingIntent.getService(
        this, request, Intent(this, RemoteService::class.java).setAction(ACTION_CUSTOM).putExtra(EXTRA_ACTION, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** A notification button: one key press on the TV. */
    private fun press(code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, RemoteService::class.java).setAction(ACTION_KEY).putExtra(EXTRA_KEY, code),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The quick panel: what's playing, the TVs (switch, add, drop, turn off), the next episode, the remote. */
    private fun openQuick(): PendingIntent = PendingIntent.getActivity(
        this, 4, Intent(this, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The app on its remote: what a tap on the notification or the media player opens. */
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
        private const val ACTION_CUSTOM = "dev.nuvioremote.CUSTOM"
        private const val EXTRA_ACTION = "action"
        private const val A_BACK = "back"
        private const val A_PLAY = "play"
        private const val A_AHEAD = "ahead"
        private const val A_NEXT = "next"
        private const val A_QUEUE = "queue"
        private const val A_UNQUEUE = "unqueue"
        private const val A_TVS = "tvs"
        private const val A_REMOTE = "remote"
        private const val A_SOUND = "sound"
        private const val AHEAD_MS = 30_000L
        const val SEEK_STEP_MS = 10_000L
        private const val EXTRA_KEY = "key"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_TV = "tv"
        private const val EXTRA_ART = "art"
        private const val EXTRA_JUST_SENT = "justSent"
        const val PREF_NOTIFY = "notify"
        const val PREF_OPEN = "notifyAlwaysOpen"
        /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING. */
        private const val EXTRA_PROMOTE = "android.requestPromotedOngoing"
        /** Phones that have notifications that stay open. */
        val canStayOpen: Boolean get() = Build.VERSION.SDK_INT >= 36
        fun alwaysOpen(prefs: android.content.SharedPreferences) = canStayOpen && prefs.getBoolean(PREF_OPEN, false)
        const val PREF_VOLUME_KEYS = "volumeKeys"
        /** "always", "playing" or "off" (see [applyVolumeKeys]); the old on/off switch maps to always/off. */
        const val PREF_VOLUME_MODE = "volumeMode"
        const val VOLUME_ALWAYS = "always"
        const val VOLUME_PLAYING = "playing"
        const val VOLUME_OFF = "off"
        /** Minutes idle before the remote closes itself; 0 = never. */
        const val PREF_IDLE_MIN = "idleMinutes"
        private const val PREF_DISMISSED = "notifyDismissed"

        fun volumeMode(prefs: android.content.SharedPreferences): String =
            prefs.getString(PREF_VOLUME_MODE, null) ?: if (prefs.getBoolean(PREF_VOLUME_KEYS, true)) VOLUME_PLAYING else VOLUME_OFF

        /** The remote was closed by hand and shouldn't come back by itself. */
        fun dismissed(context: Context) =
            context.getSharedPreferences("remote", Context.MODE_PRIVATE).getBoolean(PREF_DISMISSED, false)

        /** Shows (or updates) the remote for what's on the TV. Call while the app is on screen. */
        fun show(context: Context, title: String, subtitle: String, tv: String, art: String?, justSent: Boolean = false, force: Boolean = false) {
            val prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE)
            // Closed by hand: only something sent to the TV, or opening the remote, brings it back.
            if (prefs.getBoolean(PREF_DISMISSED, false)) {
                if (!justSent && !force) return
                prefs.edit().putBoolean(PREF_DISMISSED, false).apply()
            }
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
            context.getSharedPreferences("remote", Context.MODE_PRIVATE).edit().putBoolean(PREF_DISMISSED, false).apply()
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

        /** For the widget and tiles: one key press on your TV, through the service (party-aware). */
        fun keyIntent(context: Context, code: Int): Intent =
            Intent(context, RemoteService::class.java).setAction(ACTION_KEY).putExtra(EXTRA_KEY, code)

        /** For the widget: back 10 s or ahead (30 s in a party), as the notification's own buttons. */
        fun skipIntent(context: Context, ahead: Boolean): Intent =
            Intent(context, RemoteService::class.java).setAction(ACTION_CUSTOM).putExtra(EXTRA_ACTION, if (ahead) A_AHEAD else A_BACK)
    }
}
