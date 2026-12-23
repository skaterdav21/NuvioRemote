package dev.nuvioremote.screen

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.nuvioremote.AppIcons
import dev.nuvioremote.AppTheme
import dev.nuvioremote.AutoDim
import dev.nuvioremote.DimCover
import dev.nuvioremote.Look
import java.util.UUID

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        name = prefs.getString("name", null) ?: defaultName()
        player = ScreenPlayer(applicationContext, prefs.getInt("offset", 0))
        dim = AutoDim(this, PREFS, 60) { player.showing && player.exo.isPlaying }
        player.onDim = { if (it) dim.dimNow() else dim.wake() }
        player.onStopped = { dim.rest(soon = true) }
        setContent {
            LaunchedEffect(player.opened) { dim.wake() }        // a video starts: full brightness
            AppTheme {
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    if (player.showing) Video() else Ready()
                }
                DimCover(dim)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        listen()
        player.unhide()
        dim.start()
    }

    override fun onStop() {
        dim.stop()
        player.hide()
        server?.stop()
        server = null
        super.onStop()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = dim.touched(ev) || super.dispatchTouchEvent(ev)
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean { dim.wake(); return super.dispatchKeyEvent(e) }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    private fun listen() {
        server?.stop()
        val id = prefs.getString("id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("id", it).apply() }
        val s = ScreenServer(this, name, ScreenProtocol(id, Build.MODEL, { name }, player))
        problem = runCatching { s.start() }.exceptionOrNull()?.message
        server = s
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
        BackHandler { player.leave() }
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
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            if (controls && player.problem == null && !player.ended) {
                Button(onClick = { player.soundHere() }, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(16.dp)) {
                    Icon(if (player.level == 0) AppIcons.VolumeOff else AppIcons.VolumeUp, null, Modifier.size(20.dp))
                    Text("  Sound here")
                }
            }
            val text = player.problem ?: if (player.ended) "The end. Waiting for the phone." else null
            if (text != null) {
                Column(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Text(text, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { player.leave() }) { Text("Close") }
                }
            }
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

        fun open(context: Context) = context.startActivity(Intent(context, PartyScreenActivity::class.java))

        /** A tablet that's only ever a party screen: the app opens here. */
        fun opensHere(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OPEN_HERE, false)
    }
}
