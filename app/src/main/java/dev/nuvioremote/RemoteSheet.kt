package dev.nuvioremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.nuvioremote.party.DlnaLink
import dev.nuvioremote.party.NowPlaying
import dev.nuvioremote.party.PartyLink
import dev.nuvioremote.party.Party
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The remote: a D-pad with OK, back and home, play/pause between rewind and fast forward, and volume. Keys fire on
 * touch-down (it feels instant); the arrows, seeking and volume repeat while held.
 *
 * In a watch party, play/pause and seeking go to every TV in it; the D-pad, back, home and volume to the one picked
 * here (to pick a source in Nuvio, say).
 *
 * Under what's on, its time line: drag along it to skip to any time (the whole party's, in a party).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteSheet(remote: Remote, party: Party.View) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val error by TvKeys.error.collectAsState()
    // Opening the remote brings its notification back, even after it was swiped away.
    androidx.compose.runtime.LaunchedEffect(Unit) { remote.showNotification(force = true) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        MainActivity.remoteKeys = { code ->
            if (Party.view.value.active || remote.host.isNotBlank() && remote.smartTv == null) { remote.press(code); true } else false
        }
        onDispose { MainActivity.remoteKeys = null }
    }
    ModalBottomSheet(
        onDismissRequest = { remote.remoteSheet = false },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // What's on, and where.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val last = remote.recents.firstOrNull()
                val poster = if (party.active) party.media?.item?.poster else last?.item?.poster
                if (poster != null) {
                    AsyncImage(
                        poster, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(44.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (party.active) party.media?.item?.name else null) ?: last?.item?.name ?: "Remote",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (party.active) Text(
                        if (party.castingTo != null) party.summary else "Watch party · ${party.summary}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    ) else Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape).background(
                                if (remote.tvReady) Color(0xFF4ADE80) else if (remote.hasTv) Color(0xFFFBBF24)
                                else MaterialTheme.colorScheme.outline,
                            ),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            listOfNotNull(
                                last?.takeIf { it.item.series }?.let { "S${it.season} E${it.episode}" },
                                if (!remote.hasTv) "No TV picked" else remote.tvLabel,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (remote.smartTv == null && remote.host.isNotBlank() && !dev.nuvioremote.watch.Computers.isComputer(remote.host)) PowerButton(remote)
            }

            TimeLine(remote, party)

            AnimatedVisibility(visible = error != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(Modifier.width(10.dp))
                        Text(error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }

            // Playing on several boxes: which one the arrows, Back and Home go to.
            val targets = if (party.active) party.playingOn.filter { it.kind == Party.Kind.Box } else emptyList()
            if (targets.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in targets) FilterChip(
                    selected = remote.host.trim() == m.host,
                    onClick = { remote.pick(m.host, m.name, openPending = false) },
                    label = { Text(m.name.ifBlank { m.host }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) },
                    shape = CircleShape,
                )
            }

            // Buttons or a touchpad (swipe to move, tap for OK), as you like it.
            val ctx = LocalContext.current
            var pad by remember { mutableStateOf(ctx.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE).getBoolean("touchpad", false)) }
            val keys = remote.smartTv == null
            if (keys) {
                if (pad) Touchpad(remote) else DPad(remote)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    PillKey("Back", Icons.AutoMirrored.Rounded.ArrowBack, { remote.press(TvKeys.BACK) }, Modifier.weight(1f))
                    PillKey("Home", Icons.Rounded.Home, { remote.press(TvKeys.HOME) }, Modifier.weight(1f))
                }
            } else Blank(
                AppIcons.Cast,
                if (party.active) "${remote.tvLabel} plays with its own player, which has no arrows or Home. Play, skip and volume work below."
                else "${remote.tvLabel} takes what you cast to it, but has no remote buttons for this phone. Cast something, or pick an Android TV box.",
                if (party.active) null else "Pick another TV",
            ) { remote.tvSheet = true }

            if (keys || party.active) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    RemoteKey({ remote.press(TvKeys.REWIND) }, Modifier.size(64.dp), repeat = true, fill = SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Icon(AppIcons.FastRewind, "Rewind", Modifier.size(28.dp))
                    }
                    RemoteKey({ remote.press(TvKeys.PLAY_PAUSE) }, Modifier.size(80.dp), fill = GlowBrush) {
                        Icon(
                            if (!party.active) AppIcons.PlayPause else if (party.paused) Icons.Rounded.PlayArrow else AppIcons.Pause,
                            "Play or pause", Modifier.size(38.dp), tint = Color.White,
                        )
                    }
                    RemoteKey({ remote.press(TvKeys.FAST_FORWARD) }, Modifier.size(64.dp), repeat = true, fill = SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Icon(AppIcons.FastForward, "Fast forward", Modifier.size(28.dp))
                    }
                }

                // Volume: down, mute, up
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RemoteKey({ remote.press(TvKeys.VOLUME_DOWN) }, Modifier.weight(1f).height(52.dp), repeat = true) { Icon(AppIcons.VolumeDown, "Volume down") }
                        if (keys) RemoteKey({ remote.press(TvKeys.MUTE) }, Modifier.weight(1f).height(52.dp)) { Icon(AppIcons.VolumeOff, "Mute") }
                        RemoteKey({ remote.press(TvKeys.VOLUME_UP) }, Modifier.weight(1f).height(52.dp), repeat = true) { Icon(AppIcons.VolumeUp, "Volume up") }
                    }
                }
            }

            // Everything else a tap away, under the buttons used all the time.
            if (!keys) TextButton(onClick = { remote.remoteSettings = true }) { Text("Remote settings") }
            else FlowRow(
                Modifier.fillMaxWidth(), maxItemsInEachRow = 4,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                run {
                    SearchTiles(remote)
                    ExtraTiles(remote)
                    AllOffTile(remote)
                    Tile(if (pad) "Buttons" else "Touchpad", if (pad) AppIcons.Remote else AppIcons.Touch) {
                        pad = !pad
                        ctx.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE).edit().putBoolean("touchpad", pad).apply()
                    }
                    NuvioTiles(remote)
                }
                Tile("Settings", Icons.Rounded.Settings) { remote.remoteSettings = true }
                Spacer(Modifier.weight(2f))
            }
        }
    }
    if (remote.remoteSettings) RemoteSettingsSheet(remote) { remote.remoteSettings = false }
}

/**
 * Where the video is, to drag: in a party (or casting), the party's (every TV moves); otherwise what plays on the
 * remote's TV, a box or a smart TV, read from its player while the remote is open. Nothing while nothing plays.
 */
@Composable
private fun TimeLine(remote: Remote, party: Party.View) {
    if (party.active) {
        if (party.phase == Party.Phase.Playing) {
            val now = rememberNow(running = !party.paused)
            ScrubBar(party.positionAt(now), party.durationMs, onSeek = { Party.seekTo(it) })
        }
        return
    }
    val context = LocalContext.current
    val tv = remote.smartTv
    val box = remote.host.trim()
    val key = tv?.let { "tv:${it.host}" } ?: box.takeIf { it.isNotEmpty() }?.let { "box:$it" } ?: return
    DisposableEffect(key) {
        NowPlaying.watch(key) { if (tv != null) DlnaLink(tv.host, tv.location) else PartyLink(context, box) }
        onDispose { NowPlaying.unwatch() }
    }
    val s by NowPlaying.state.collectAsState()
    val playing = s ?: return
    val now = rememberNow(running = playing.playing)
    ScrubBar(
        playing.positionAt(now), playing.durationMs, onSeek = { NowPlaying.seekTo(it) },
        enabled = playing.canSeek,
        note = when {
            !playing.canSeek -> if (tv != null) "This TV won't skip to a time" else "Skipping to a time needs Android TV 10+"
            playing.buffering -> "Loading…"
            else -> null
        },
    )
}

/** The power button of a real remote: a tap turns the TV off, or on when it's asleep. Holding it picks one of the two. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PowerButton(remote: Remote) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    /** [on] null: whichever it isn't now. */
    fun power(on: Boolean?) {
        menu = false
        if (busy) return    // A second tap while the first is on its way would turn it straight back
        busy = true
        val name = remote.tvLabel
        val host = remote.host.trim()
        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
        scope.launch {
            val now = when (on) {
                null -> dev.nuvioremote.party.Power.toggleBox(host)
                true -> true.takeIf { dev.nuvioremote.party.Power.wakeBox(host) }
                false -> false.takeIf { dev.nuvioremote.party.Power.sleepBox(host) }
            }
            busy = false
            if (now == false && Party.view.value.tvs.any { it.host == host }) Party.removeTv(host, pause = false)
            android.widget.Toast.makeText(context, when (now) { null -> "Couldn't reach $name"; true -> "Turning on $name"; false -> "$name is off" }, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    Box {
        Box(
            Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                onClickLabel = "Turn the TV off or on", role = androidx.compose.ui.semantics.Role.Button,
                onLongClickLabel = "Pick on or off", onLongClick = { menu = true }, onClick = { power(null) },
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(AppIcons.Power, "Power", tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (busy) 0.4f else 1f)) }
        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { Text("Turn on") }, onClick = { power(true) })
            androidx.compose.material3.DropdownMenuItem(text = { Text("Turn off") }, onClick = { power(false) })
        }
    }
}

/** Every box asleep at once, for bedtime. Shown when there's more than one. */
@Composable
private fun FlowRowScope.AllOffTile(remote: Remote) {
    val boxes = remote.tvs.filter { it.ready }
    if (boxes.size < 2) return
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Tile(if (busy) "Turning off" else "All TVs off", AppIcons.Power) {
        if (busy) return@Tile
        busy = true
        if (Party.view.value.active) Party.stopAll()
        scope.launch {
            val off = dev.nuvioremote.party.Power.sleepAll(boxes.map { it.host })
            busy = false
            android.widget.Toast.makeText(context, if (off == boxes.size) "All $off TVs are off" else "$off of ${boxes.size} TVs turned off", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

/** The ring: four arrows around a big gradient OK. */
@Composable
private fun DPad(remote: Remote) {
    Box(
        Modifier
            .size(256.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .glowBorder(128.dp, active = false, idleAlpha = 0.45f),
    ) {
        val arrow = Modifier.size(36.dp)
        RemoteKey({ remote.press(TvKeys.UP) }, Modifier.align(Alignment.TopCenter).size(width = 116.dp, height = 82.dp), RoundedCornerShape(40.dp), repeat = true) {
            Icon(Icons.Rounded.KeyboardArrowUp, "Up", arrow)
        }
        RemoteKey({ remote.press(TvKeys.DOWN) }, Modifier.align(Alignment.BottomCenter).size(width = 116.dp, height = 82.dp), RoundedCornerShape(40.dp), repeat = true) {
            Icon(Icons.Rounded.KeyboardArrowDown, "Down", arrow)
        }
        RemoteKey({ remote.press(TvKeys.LEFT) }, Modifier.align(Alignment.CenterStart).size(width = 82.dp, height = 116.dp), RoundedCornerShape(40.dp), repeat = true) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left", arrow)
        }
        RemoteKey({ remote.press(TvKeys.RIGHT) }, Modifier.align(Alignment.CenterEnd).size(width = 82.dp, height = 116.dp), RoundedCornerShape(40.dp), repeat = true) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right", arrow)
        }
        RemoteKey({ remote.press(TvKeys.OK) }, Modifier.align(Alignment.Center).size(104.dp), fill = GlowBrush) {
            Text("OK", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
        }
    }
}

/** Swipe to move (one step per swipe distance, held drags keep going), tap for OK, long-press for Back. */
@Composable
private fun Touchpad(remote: Remote) {
    val haptics = LocalHapticFeedback.current
    val step = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.toPx() }
    Box(
        Modifier.fillMaxWidth().height(256.dp).clip(RoundedCornerShape(40.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .glowBorder(40.dp, active = false, idleAlpha = 0.45f)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); remote.press(TvKeys.OK) },
                    onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); remote.press(TvKeys.BACK) },
                )
            }
            .pointerInput(Unit) {
                var dx = 0f
                var dy = 0f
                detectDragGestures(onDragStart = { dx = 0f; dy = 0f }) { change, drag ->
                    change.consume()
                    dx += drag.x
                    dy += drag.y
                    while (kotlin.math.abs(dx) >= step || kotlin.math.abs(dy) >= step) {
                        if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) {
                            remote.press(if (dx > 0) TvKeys.RIGHT else TvKeys.LEFT)
                            dx -= if (dx > 0) step else -step
                        } else {
                            remote.press(if (dy > 0) TvKeys.DOWN else TvKeys.UP)
                            dy -= if (dy > 0) step else -step
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Swipe to move\nTap for OK · hold for Back",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** Typing on the TV, a sleep timer, and a picture of the TV's screen. */
@Composable
private fun FlowRowScope.ExtraTiles(remote: Remote) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var dialog by remember { mutableStateOf<String?>(null) }   // "keyboard", "sleep", "shot"
    var shot by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var shotBytes by remember { mutableStateOf<ByteArray?>(null) }
    var sleepAt by remember { mutableStateOf(SleepTimer.endsAt(context)) }
        Tile("Keyboard", AppIcons.Keyboard) { dialog = "keyboard" }
        Tile(sleepAt?.let { "Sleep " + ((it - System.currentTimeMillis()) / 60_000 + 1) + "m" } ?: "Sleep", AppIcons.Moon) { dialog = "sleep" }
        Tile("Screenshot", AppIcons.Screen) {
            dialog = "shot"
            shot = null
            scope.launch {
                val bytes = TvKeys.screenshot(context, remote.host)
                shotBytes = bytes
                shot = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                if (bytes == null) { dialog = null; android.widget.Toast.makeText(context, "Couldn't take a picture of the TV's screen.", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    when (dialog) {
        "keyboard" -> {
            var text by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Type on the TV") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Goes into whatever field is selected on the TV.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            text, { text = it }, singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { TvKeys.type(context, remote.host, text); text = "" }),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { remote.press(android.view.KeyEvent.KEYCODE_DEL) }) { Text("Delete") }
                            TextButton(onClick = { remote.press(android.view.KeyEvent.KEYCODE_ENTER) }) { Text("Enter") }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { TvKeys.type(context, remote.host, text); text = "" }, enabled = text.isNotEmpty()) { Text("Send") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Done") } },
            )
        }
        "sleep" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Sleep timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        sleepAt?.let { "The TV sleeps in about ${(it - System.currentTimeMillis()) / 60_000 + 1} minutes." }
                            ?: "Pauses and puts your TV box to sleep after:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in listOf(15, 30, 45, 60, 90, 120)) {
                            FilterChip(selected = false, shape = CircleShape, label = { Text(if (m < 60) "$m min" else "${m / 60}${if (m % 60 != 0) ".5" else ""} h") }, onClick = {
                                SleepTimer.set(context, remote.host, m)
                                sleepAt = SleepTimer.endsAt(context)
                                dialog = null
                            })
                        }
                    }
                }
            },
            confirmButton = {
                if (sleepAt != null) TextButton(onClick = { SleepTimer.cancel(context); sleepAt = null; dialog = null }) { Text("Turn off timer") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Close") } },
        )
        "shot" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("The TV's screen") },
            text = {
                val img = shot
                if (img == null) Text("Taking a picture…")
                else androidx.compose.foundation.Image(img, "The TV's screen", Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)))
            },
            confirmButton = {
                TextButton(enabled = shotBytes != null, onClick = {
                    shotBytes?.let { bytes ->
                        val f = java.io.File(context.cacheDir, "tv-screen.png").apply { writeBytes(bytes) }
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
                        context.startActivity(
                            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the TV's screen")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Close") } },
        )
    }
}

/**
 * Notflix Launcher / Nuvio on the TV, by link: its Live TV, joining a Watch Together party by its code, and adding
 * an addon from a link on the phone.
 */
@Composable
private fun FlowRowScope.NuvioTiles(remote: Remote) {
    var ask by remember { mutableStateOf<String?>(null) }     // "party" or "addon"
    Tile("Live TV", AppIcons.LiveTv) { remote.openOnTv("nuvio://livetv", "Opening Live TV…") }
    Tile("Join party", AppIcons.Party) { ask = "party" }
    Tile("Add addon", AppIcons.Link) { ask = "addon" }
    ask?.let { what ->
        var text by remember { mutableStateOf("") }
        val party = what == "party"
        val code = text.uppercase().filter { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }
        val ok = if (party) code.length == 6 else text.trim().let { it.contains('.') && !it.contains(' ') }
        val send = {
            if (party) remote.openOnTv("nuvio://party/$code", "Joining party $code…")
            else {
                val rest = text.trim().substringAfter("://")
                remote.openOnTv("stremio://$rest", "Sending the addon to the TV…")
            }
            ask = null
        }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(if (party) "Join a Watch Together party" else "Add an addon on the TV") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (party) "The 6-letter code shown on the TV hosting the party. Your TV joins it in Nuvio."
                        else "The addon's manifest link (…/manifest.json). Nuvio on the TV asks to install it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        text, { text = it }, singleLine = true,
                        placeholder = { Text(if (party) "ABC234" else "https://…/manifest.json") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (ok) send() }),
                    )
                }
            },
            confirmButton = { TextButton(onClick = send, enabled = ok) { Text(if (party) "Join" else "Send") } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
        )
    }
}

/**
 * Search on the TV: speak (the phone's own speech recognition) or type, and Nuvio on the TV opens Search with it.
 */
@Composable
private fun FlowRowScope.SearchTiles(remote: Remote) {
    var typing by remember { mutableStateOf(false) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !words.isNullOrBlank()) remote.searchOnTv(words)
    }
    val speak = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a movie, show or actor")
        // No speech recognition on this phone: type instead.
        if (runCatching { speech.launch(intent) }.isFailure) typing = true
    }
    Tile("Voice", AppIcons.Mic) { speak() }
    Tile("Search", Icons.Rounded.Search) { typing = true }
    if (typing) {
        var text by remember { mutableStateOf("") }
        val send = { remote.searchOnTv(text); typing = false }
        AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text("Search on the TV") },
            text = {
                OutlinedTextField(
                    text, { text = it }, singleLine = true, placeholder = { Text("Movie, show or actor") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { send() }),
                )
            },
            confirmButton = { TextButton(onClick = { send() }, enabled = text.isNotBlank()) { Text("Search") } },
            dismissButton = { TextButton(onClick = { typing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FlowRowScope.Tile(label: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.weight(1f).height(68.dp)) {
        Column(Modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(6.dp))
            FitText(label, MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PillKey(label: String, icon: ImageVector, onPress: () -> Unit, modifier: Modifier = Modifier) {
    RemoteKey(onPress, modifier.height(56.dp), CircleShape, fill = SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            FitText(label, MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * A remote button: fires on touch-down with a tick, shrinks a little while held, and with [repeat] keeps firing
 * while held (after a short pause, like a TV remote).
 */
@Composable
private fun RemoteKey(
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    repeat: Boolean = false,
    fill: Brush? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val press by rememberUpdatedState(onPress)
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "press")
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .then(if (fill != null) Modifier.background(fill) else Modifier)
            .background(if (pressed) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            // It listens to touches itself; TalkBack and switches press it this way.
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { press(); true } }
            .pointerInput(repeat) {
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown()
                        pressed = true
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        press()
                        val held = if (repeat) launch {
                            delay(450)
                            while (true) {
                                press()
                                delay(220)
                            }
                        } else null
                        waitForUpOrCancellation()
                        held?.cancel()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
        content = content,
    )
}
