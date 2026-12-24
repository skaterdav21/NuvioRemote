package dev.nuvioremote.watch

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nuvioremote.AppIcons
import dev.nuvioremote.GlowBrush
import kotlinx.coroutines.launch

/** Nuvio Desktop computers on the Wi-Fi: each with its remote and Watch Together. */
@Composable
fun ComputersCard(remote: dev.nuvioremote.Remote, modifier: Modifier = Modifier) {
    val list = Computers.found
    if (list.isEmpty()) return
    var remoteFor by remember { mutableStateOf<Computers.Computer?>(null) }
    var partyFor by remember { mutableStateOf<Computers.Computer?>(null) }
    var moveFor by remember { mutableStateOf<Pair<Computers.Computer, Computers.State>?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in list) androidx.compose.runtime.key(c.host) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(GlowBrush), contentAlignment = Alignment.Center) {
                        Icon(AppIcons.Tv, null, Modifier.size(20.dp), tint = Color.White)
                    }
                    Spacer(Modifier.width(12.dp))
                    // What it shows (checked every 10 seconds by Home).
                    val st = Computers.states[Computers.hostOf(c)]
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        val s0 = st
                        Text(
                            when {
                                s0?.screen == "player" && s0.title.isNotBlank() ->
                                    (if (s0.playing) "Playing " else "Paused: ") + listOf(s0.title, s0.episode).filter { it.isNotBlank() }.joinToString(" · ")
                                s0?.screen == "details" && s0.title.isNotBlank() -> "Looking at ${s0.title}"
                                else -> "Nuvio on ${c.os.ifBlank { "your computer" }}"
                            },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    val playing = st?.takeIf { it.screen == "player" && it.title.isNotBlank() }
                    if (playing != null) TextButton(onClick = { moveFor = c to playing }) { Text("Move") }
                    else TextButton(onClick = { partyFor = c }) { Text("Party") }
                    if (c.update > c.build && c.build > 0) {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val scope = androidx.compose.runtime.rememberCoroutineScope()
                        TextButton(onClick = {
                            scope.launch {
                                val ok = runCatching { Computers.update(c) }.getOrDefault(false)
                                android.widget.Toast.makeText(
                                    ctx,
                                    if (ok) "Updating Nuvio on ${c.name}. It reopens in a minute." else "${c.name} is already up to date.",
                                    android.widget.Toast.LENGTH_LONG,
                                ).show()
                            }
                        }) { Text("Update", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                    }
                    TextButton(onClick = { remoteFor = c }) { Text("Remote", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
    remoteFor?.let { c -> ComputerRemote(c) { remoteFor = null } }
    moveFor?.let { (c, st) ->
        SendToSheet(
            remote, st.title, "Continue on another TV from ${dev.nuvioremote.sync.Sync.time(st.positionMs)}",
            "It pauses on ${c.name} and carries on there from the same spot: in Nuvio on a box (then set to the exact second), or in a smart TV's own player once you pick a source.",
            onDismiss = { moveFor = null },
            onHere = { moveFor = null; remote.moveFromComputer(c, st, dev.nuvioremote.screen.OnPhone.member) },
        ) { tv -> moveFor = null; remote.moveFromComputer(c, st, tv) }
    }
    partyFor?.let { c ->
        var text by remember { mutableStateOf("") }
        val code = text.uppercase().filter { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }
        AlertDialog(
            onDismissRequest = { partyFor = null },
            title = { Text("Join a Watch Together party") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The 6-letter code from the device hosting it. ${c.name} joins it in Nuvio.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text("ABC234") })
                }
            },
            confirmButton = {
                TextButton(enabled = code.length == 6, onClick = {
                    partyFor = null
                    scope.launch {
                        val r = runCatching { Computers.open(c, "nuvio://party/$code") }
                        Toast.makeText(context, if (r.isSuccess) "${c.name} is joining $code" else "Couldn't reach ${c.name}", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Join") }
            },
            dismissButton = { TextButton(onClick = { partyFor = null }) { Text("Cancel") } },
        )
    }
}

/** The computer's player, from the phone: play/pause, 10 s back and ahead, volume, back, subtitles and audio. */
@Composable
fun ComputerRemote(c: Computers.Computer, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    fun send(cmd: String) = scope.launch {
        note = runCatching { if (Computers.command(c, cmd)) null else "Nothing is playing in Nuvio on ${c.name}." }
            .getOrElse { "Couldn't reach ${c.name}." }
    }
    @Composable
    fun key(icon: ImageVector?, label: String, cmd: String) {
        FilledTonalIconButton(onClick = { send(cmd) }, modifier = Modifier.size(56.dp)) {
            if (icon != null) Icon(icon, label) else Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(c.name) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    key(AppIcons.FastRewind, "Back 10 seconds", "seek_back")
                    key(AppIcons.PlayPause, "Play or pause", "play_pause")
                    key(AppIcons.FastForward, "Ahead 10 seconds", "seek_forward")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    key(AppIcons.VolumeDown, "Volume down", "volume_down")
                    key(AppIcons.VolumeUp, "Volume up", "volume_up")
                    key(Icons.AutoMirrored.Rounded.ArrowBack, "Back", "back")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    key(null, "Subs", "subtitles")
                    key(null, "Audio", "audio")
                    key(null, "Eps", "episodes")
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
