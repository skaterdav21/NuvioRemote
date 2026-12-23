package dev.nuvioremote

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Keeps [activity] open and its screen on, turned down to the least the backlight does once it's left alone. The app
 * goes on running, so the remote is one touch away and a party's phone still reaches it. [busy]: a video plays.
 */
class AutoDim(private val activity: Activity, private val store: String, defaultSeconds: Int, private val busy: () -> Boolean = { false }) {
    private val prefs = activity.getSharedPreferences(store, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var swallow = false
    private var shown = false

    /** Dims after this long without a touch; 0: never. */
    var seconds by mutableIntStateOf(prefs.getInt("dimAfter", defaultSeconds))
        private set
    /** All black with a faint clock, instead of a dark version of the page. */
    var black by mutableStateOf(prefs.getBoolean("dimBlack", false))
        private set
    var dimmed by mutableStateOf(false)
        private set

    private val due = Runnable { if (busy()) rest() else set(true) }

    fun after(s: Int) { seconds = s; prefs.edit().putInt("dimAfter", s).apply(); keepOn(); rest() }
    fun black(on: Boolean) { black = on; prefs.edit().putBoolean("dimBlack", on).apply() }

    fun start() { shown = true; keepOn(); rest() }
    fun stop() { shown = false; main.removeCallbacks(due); set(false) }

    /** Starts the wait again; [soon]: the phone stopped the video, nobody is looking. */
    fun rest(soon: Boolean = false) {
        main.removeCallbacks(due)
        if (shown && seconds > 0) main.postDelayed(due, if (soon) minOf(seconds, 10) * 1_000L else seconds * 1_000L)
    }

    fun wake() { set(false); rest() }
    fun dimNow() { main.removeCallbacks(due); if (shown) set(true) }

    /** Every touch passes here first. True: it only woke a black screen, and shouldn't also press something. */
    fun touched(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            swallow = dimmed && black
            wake()
        }
        return swallow.also { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) swallow = false }
    }

    private fun keepOn() {
        if (seconds > 0) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else if (store != "screen") activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun set(on: Boolean) {
        if (dimmed == on) return
        dimmed = on
        val w = activity.window
        // The window's own brightness: the device's setting stays as it is.
        w.attributes = w.attributes.apply { screenBrightness = if (on) 0f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }
}

/** Drawn over the page while it's dimmed. Touches go through: [AutoDim.touched] has seen them already. */
@Composable
fun DimCover(dim: AutoDim) {
    if (!dim.dimmed) return
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (dim.black) 1f else 0.5f))) {
        if (dim.black) {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { delay(60_000 - System.currentTimeMillis() % 60_000); now = System.currentTimeMillis() } }
            // Moves a little each minute, so nothing burns in.
            val m = (now / 60_000).toInt()
            Text(
                android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current).format(java.util.Date(now)),
                color = Color.White.copy(alpha = 0.25f), fontSize = 56.sp, fontWeight = FontWeight.Light,
                modifier = Modifier.align(Alignment.Center).offset((m * 37 % 160 - 80).dp, (m * 53 % 240 - 120).dp),
            )
        }
    }
}

@Composable
fun DimSettings(dim: AutoDim, title: String, offLabel: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, s) in listOf(offLabel to 0, "15 s" to 15, "30 s" to 30, "1 min" to 60, "5 min" to 300))
                FilterChip(selected = dim.seconds == s, onClick = { dim.after(s) }, label = { Text(label) }, shape = CircleShape)
        }
        if (dim.seconds > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, b) in listOf("Dark, still readable" to false, "Black with a clock" to true))
                FilterChip(selected = dim.black == b, onClick = { dim.black(b) }, label = { Text(label) }, shape = CircleShape)
        }
    }
}
