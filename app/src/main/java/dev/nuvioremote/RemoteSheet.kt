package dev.nuvioremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.unit.dp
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
            if (remote.host.isNotBlank() && remote.smartTv == null) { remote.press(code); true } else false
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
            verticalArrangement = Arrangement.spacedBy(18.dp),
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
                        "Watch party · ${party.summary}",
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
                                if (remote.host.isBlank()) "No TV picked" else remote.tvLabel,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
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

            // In a party: which TV the D-pad, back, home and volume go to.
            if (party.active && party.members.size > 1) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in party.members) {
                        FilterChip(
                            selected = remote.host.trim() == m.host,
                            onClick = { remote.pick(m.host, m.name, openPending = false) },
                            label = { Text(m.name.ifBlank { m.host }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) },
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
            }

            VoiceSearchRow(remote)
            NuvioLinksRow(remote)
            ExtrasRow(remote)

            // Buttons or a touchpad (swipe to move, tap for OK), as you like it.
            val ctx = LocalContext.current
            var pad by remember { mutableStateOf(ctx.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE).getBoolean("touchpad", false)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((on, label) in listOf(false to "Buttons", true to "Touchpad")) {
                    FilterChip(
                        selected = pad == on, shape = CircleShape, label = { Text(label) },
                        onClick = { pad = on; ctx.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE).edit().putBoolean("touchpad", on).apply() },
                    )
                }
            }
            if (pad) Touchpad(remote) else DPad(remote)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                PillKey("Back", Icons.AutoMirrored.Rounded.ArrowBack, { remote.press(TvKeys.BACK) }, Modifier.weight(1f))
                PillKey("Home", Icons.Rounded.Home, { remote.press(TvKeys.HOME) }, Modifier.weight(1f))
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                RemoteKey({ remote.press(TvKeys.REWIND) }, Modifier.size(68.dp), repeat = true, fill = SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Icon(AppIcons.FastRewind, "Rewind", Modifier.size(30.dp))
                }
                RemoteKey({ remote.press(TvKeys.PLAY_PAUSE) }, Modifier.size(88.dp), fill = GlowBrush) {
                    Icon(AppIcons.PlayPause, "Play or pause", Modifier.size(40.dp), tint = Color.White)
                }
                RemoteKey({ remote.press(TvKeys.FAST_FORWARD) }, Modifier.size(68.dp), repeat = true, fill = SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Icon(AppIcons.FastForward, "Fast forward", Modifier.size(30.dp))
                }
            }

            // Volume: − mute +
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RemoteKey({ remote.press(TvKeys.VOLUME_DOWN) }, Modifier.weight(1f).height(56.dp), repeat = true) {
                        Icon(AppIcons.VolumeDown, "Volume down")
                    }
                    RemoteKey({ remote.press(TvKeys.MUTE) }, Modifier.weight(1f).height(56.dp)) {
                        Icon(AppIcons.VolumeOff, "Mute")
                    }
                    RemoteKey({ remote.press(TvKeys.VOLUME_UP) }, Modifier.weight(1f).height(56.dp), repeat = true) {
                        Icon(AppIcons.VolumeUp, "Volume up")
                    }
                }
            }

            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SwitchRow(
                    "Remote in notifications",
                    "Keeps these controls in your notifications and on the lock screen",
                    remote.notifyOn, remote::changeNotify,
                )
                // On, but Android blocks the app's notifications (declined when asked, or turned off): say so.
                val context = LocalContext.current
                val blocked = remote.notifyOn &&
                    !context.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
                if (blocked) {
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Notifications are turned off for Nuvio Remote, so the remote can't show there.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            androidx.compose.material3.TextButton(onClick = {
                                context.startActivity(
                                    android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }) { Text("Turn on", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
                if (RemoteService.canStayOpen) ChoiceRow(
                    "Remote notification",
                    "Your phone folds it, except as a live update: that one stays open, but has room for three buttons only",
                    listOf(false to "Folds, all buttons", true to "Always open, 3 buttons"),
                    remote.notifyOpen, remote::changeNotifyOpen, enabled = remote.notifyOn,
                )
                if (remote.notifyOpen && RemoteService.canStayOpen && android.os.Build.VERSION.SDK_INT >= 36 &&
                    !context.getSystemService(android.app.NotificationManager::class.java).canPostPromotedNotifications()
                ) {
                    TextButton(onClick = {
                        for (page in listOf("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS", android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)) {
                            val opened = runCatching {
                                context.startActivity(
                                    android.content.Intent(page).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.isSuccess
                            if (opened) break
                        }
                    }) { Text("Your phone has live updates off for this app: turn on") }
                }
                ChoiceRow(
                    "Phone volume buttons",
                    "Which volume they turn while the remote is in your notifications",
                    listOf(RemoteService.VOLUME_PLAYING to "TV while it plays", RemoteService.VOLUME_ALWAYS to "Always TV", RemoteService.VOLUME_OFF to "Phone"),
                    remote.volumeMode, remote::changeVolumeMode, enabled = remote.notifyOn,
                )
                ChoiceRow(
                    "Close the remote when idle",
                    "After this long with the TV not playing and no button pressed",
                    listOf(15 to "15 min", 30 to "30 min", 60 to "1 hour", 0 to "Never"),
                    remote.idleMinutes, remote::changeIdle, enabled = remote.notifyOn,
                )
                openDim?.let { DimSettings(it, "Keep the app open, and dim it when left alone", "Off") }
            }
        }
    }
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

/** The ring: four arrows around a big gradient OK. */
@Composable
private fun DPad(remote: Remote) {
    Box(
        Modifier
            .size(268.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .glowBorder(134.dp, active = false, idleAlpha = 0.45f),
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
        Modifier.size(268.dp).clip(RoundedCornerShape(40.dp))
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
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ExtrasRow(remote: Remote) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var dialog by remember { mutableStateOf<String?>(null) }   // "keyboard", "sleep", "shot"
    var shot by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var shotBytes by remember { mutableStateOf<ByteArray?>(null) }
    var sleepAt by remember { mutableStateOf(SleepTimer.endsAt(context)) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        PillKey("Keyboard", AppIcons.Keyboard, { dialog = "keyboard" }, Modifier.weight(1f))
        PillKey(sleepAt?.let { "Sleep " + ((it - System.currentTimeMillis()) / 60_000 + 1) + "m" } ?: "Sleep", AppIcons.Moon, { dialog = "sleep" }, Modifier.weight(1f))
        PillKey("Screen", AppIcons.Screen, {
            dialog = "shot"
            shot = null
            scope.launch {
                val bytes = TvKeys.screenshot(context, remote.host)
                shotBytes = bytes
                shot = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                if (bytes == null) { dialog = null; android.widget.Toast.makeText(context, "Couldn't take a picture of the TV's screen.", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }, Modifier.weight(1f))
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
private fun NuvioLinksRow(remote: Remote) {
    var ask by remember { mutableStateOf<String?>(null) }     // "party" or "addon"
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        PillKey("Live TV", AppIcons.LiveTv, { remote.openOnTv("nuvio://livetv", "Opening Live TV…") }, Modifier.weight(1f))
        PillKey("Join party", AppIcons.Party, { ask = "party" }, Modifier.weight(1f))
        PillKey("Add addon", AppIcons.Link, { ask = "addon" }, Modifier.weight(1f))
    }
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
private fun VoiceSearchRow(remote: Remote) {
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
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        PillKey("Voice search", AppIcons.Mic, { speak() }, Modifier.weight(1f))
        PillKey("Type", Icons.Rounded.Search, { typing = true }, Modifier.weight(1f))
    }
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

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(title: String, subtitle: String, options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit, enabled: Boolean = true) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.foundation.layout.FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((v, label) in options) {
                androidx.compose.material3.FilterChip(
                    selected = v == value, enabled = enabled, onClick = { onChange(v) },
                    label = { Text(label) }, shape = CircleShape,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary),
        )
    }
}
