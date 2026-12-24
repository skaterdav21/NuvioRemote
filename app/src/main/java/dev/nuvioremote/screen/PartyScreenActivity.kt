package dev.nuvioremote.screen

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.nuvioremote.AppIcons
import dev.nuvioremote.AppTheme
import dev.nuvioremote.AutoDim
import dev.nuvioremote.DimCover
import dev.nuvioremote.Look
import dev.nuvioremote.MainActivity
import dev.nuvioremote.party.Party
import kotlinx.coroutines.delay

/**
 * This phone or tablet as a screen in a watch party run from another phone, next to the TVs (and the iPads with the
 * iPad app). While this is open it stays awake and answers the party; a video opens over the page.
 */
@OptIn(UnstableApi::class)
class PartyScreenActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private lateinit var player: ScreenPlayer
    private var server: ScreenServer? = null
    private lateinit var dim: AutoDim
    private var problem by mutableStateOf<String?>(null)
    private var name by mutableStateOf("")
    /** This phone runs the party too ([HereScreen]): opened and closed with it, and small while you're elsewhere. */
    private var here = false
    private var small by mutableStateOf(false)
    private var shape = Rational(16, 9)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        here = intent.getBooleanExtra(HERE, false)
        volumeControlStream = AudioManager.STREAM_MUSIC     // its own volume, not the TV's
        name = if (here) "This phone" else prefs.getString("name", null) ?: defaultName()
        player = ScreenPlayer(applicationContext, prefs.getInt("offset", 0))
        dim = AutoDim(this, PREFS, 60) { player.showing && player.exo.isPlaying }
        player.onDim = { if (it) dim.dimNow() else dim.wake() }
        player.onStopped = { if (!here) dim.rest(soon = true) }
        if (here) player.exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = pip()
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width <= 0 || size.height <= 0) return
                val r = size.width.toFloat() / size.height
                shape = if (r > 2.35f) Rational(235, 100) else if (r < 0.45f) Rational(45, 100) else Rational(size.width, size.height)
                pip()
            }
        })
        setContent {
            LaunchedEffect(player.opened) { dim.wake() }        // a video starts: full brightness
            AppTheme {
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    if (player.showing) Video() else if (here) Waiting() else Ready()
                }
                DimCover(dim)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (server == null) listen()
        player.unhide()
        if (here) {
            HereScreen.inSight = true
            Party.hereAgain()
        } else dim.start()
    }

    override fun onStop() {
        player.hide()
        if (here) {
            // It still answers, that it's away: the others go on, and it catches up when it's back.
            HereScreen.inSight = false
        } else {
            dim.stop()
            server?.stop()
            server = null
        }
        super.onStop()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = dim.touched(ev) || super.dispatchTouchEvent(ev)
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean { dim.wake(); return super.dispatchKeyEvent(e) }

    override fun onDestroy() {
        server?.stop()
        server = null
        if (here) HereScreen.port = null
        player.release()
        super.onDestroy()
    }

    private fun listen() {
        server?.stop()
        val s = ScreenServer(this, name, ScreenProtocol(HereScreen.id(this), Build.MODEL, { name }, player), announce = !here)
        val started = runCatching { s.start() }
        problem = started.exceptionOrNull()?.message
        if (here) HereScreen.port = started.getOrNull()
        server = s
    }

    /** Out of the party, and closed: the others go on. */
    private fun leaveHere() {
        player.leave()
        Party.removeTv(HereScreen.HOST, pause = false)
        finishAndRemoveTask()
    }

    private fun pip() {
        val b = PictureInPictureParams.Builder().setAspectRatio(shape)
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(player.exo.isPlaying).setSeamlessResizeEnabled(true)
        runCatching { setPictureInPictureParams(b.build()) }
    }

    private fun shrink() {
        runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(shape).build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (here && Build.VERSION.SDK_INT < 31 && player.exo.isPlaying) shrink()
    }

    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config)
        small = on
        // Closed with its X (opened up again, it would be started by now).
        if (here && !on && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) leaveHere()
    }

    /** The remote and the party's controls, with the picture small on top. */
    private fun toParty() {
        shrink()
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SECTION, "party").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun rename(to: String) {
        name = to.trim().take(40).ifBlank { defaultName() }
        prefs.edit().putString("name", name).apply()
        listen()
    }

    private fun defaultName(): String =
        Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    @Composable
    private fun Video() {
        LaunchedEffect(Unit) { bars(false) }
        BackHandler { if (here) leaveHere() else player.leave() }
        var controls by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // Media3's own controls: play, time line, 10 back, 30 ahead, sound track, subtitles. Using them moves the TVs too.
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        setShowSubtitleButton(true)
                        setShowPreviousButton(false)
                        setShowNextButton(false)
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        controllerShowTimeoutMs = 4_000
                        controllerAutoShow = false
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { controls = it == android.view.View.VISIBLE })
                        this.player = this@PartyScreenActivity.player.exo
                    }
                },
                update = { it.useController = !small },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            if (small) return@Box
            if (controls && player.problem == null && !player.ended) {
                Row(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (here) Button(onClick = { toParty() }) {
                        Icon(AppIcons.Party, null, Modifier.size(20.dp))
                        Text("  Party")
                    }
                    Button(onClick = { player.soundHere() }) {
                        Icon(if (player.level == 0) AppIcons.VolumeOff else AppIcons.VolumeUp, null, Modifier.size(20.dp))
                        Text("  Sound here")
                    }
                }
            }
            val text = player.problem ?: if (player.ended) (if (here) "The end." else "The end. Waiting for the phone.") else null
            if (text != null) {
                Column(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Text(text, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { if (here) leaveHere() else player.leave() }) { Text("Close") }
                }
            }
        }
    }

    /** This phone's screen before the video, between episodes, and for a moment after the party. */
    @Composable
    private fun Waiting() {
        val party by Party.view.collectAsState()
        val over = !party.active || party.tvs.none { it.host == HereScreen.HOST }
        LaunchedEffect(over) {
            if (!over) return@LaunchedEffect
            delay(2_500)
            finishAndRemoveTask()
        }
        BackHandler { leaveHere() }
        Column(
            Modifier.fillMaxSize().background(Color.Black).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text(problem ?: if (over) "The party's over" else "Joining the party…", style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center)
            party.media?.takeIf { !over && !small }?.let { Text(it.item.name, color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center) }
        }
    }

    @Composable
    private fun Ready() {
        LaunchedEffect(Unit) { bars(true) }
        var draft by remember { mutableStateOf(name) }
        var offset by remember { mutableFloatStateOf(prefs.getInt("offset", 0).toFloat()) }
        var first by remember { mutableStateOf(prefs.getBoolean(OPEN_HERE, false)) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            Icon(AppIcons.Party, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
            Text(
                if (problem == null) "Ready for the party" else "Not connected",
                style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Text(
                problem ?: ("On the phone that runs the party, open Nuvio Remote's watch party, tap Search again and tick $name. " +
                    "Leave this open: the screen stays on, and the video starts here with the TVs."),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 520.dp),
            )
            Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Name in the phone's list") }, modifier = Modifier.weight(1f))
                    TextButton(onClick = { rename(draft); draft = name }, enabled = draft.trim() != name) { Text("Save") }
                }
                Column {
                    val ms = offset.toInt()
                    Text("Sound timing: " + if (ms == 0) "with the TVs" else "${kotlin.math.abs(ms)} ms ${if (ms > 0) "later" else "earlier"}")
                    Slider(
                        offset, { offset = (Math.round(it / 20f) * 20).toFloat() }, valueRange = -1000f..1000f,
                        onValueChangeFinished = {
                            prefs.edit().putInt("offset", offset.toInt()).apply()
                            player.setOffset(offset.toInt())
                        },
                    )
                }
                dev.nuvioremote.DimSettings(dim, "Dim the screen when it's left alone", "Never")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Always open the app on this page", Modifier.weight(1f))
                    Switch(first, { first = it; prefs.edit().putBoolean(OPEN_HERE, it).apply() })
                }
            }
            TextButton(onClick = { finish() }) { Text("Back to the remote") }
        }
    }

    private fun bars(show: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (show) c.show(WindowInsetsCompat.Type.systemBars()) else c.hide(WindowInsetsCompat.Type.systemBars())
    }

    companion object {
        private const val PREFS = "screen"
        private const val OPEN_HERE = "openHere"

        private const val HERE = "here"

        /** In a task of its own, so the remote stays where it was. */
        internal fun openHere(context: Context) = context.startActivity(
            Intent(context, PartyScreenActivity::class.java).putExtra(HERE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )

        fun open(context: Context) = context.startActivity(Intent(context, PartyScreenActivity::class.java))

        /** A tablet that's only ever a party screen: the app opens here. */
        fun opensHere(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OPEN_HERE, false)
    }
}
