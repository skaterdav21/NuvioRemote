package dev.nuvioremote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nuvioremote.party.DlnaFinder
import dev.nuvioremote.party.Groups
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.SoundPrefs
import dev.nuvioremote.party.key
import dev.nuvioremote.speaker.SpeakerFinder
import kotlinx.coroutines.launch

/**
 * Saved groups as chips: a tap picks one. The pencil edits the picked one, Save keeps the [current] screens as a new
 * one (or changes the one being edited).
 */
@Composable
fun GroupChips(current: List<Party.Member>, onPick: (Groups.Group) -> Unit) {
    val keys = current.map { it.key }.toSet()
    val picked = Groups.all.firstOrNull { it.matches(keys) }
    var editing by remember { mutableStateOf<Groups.Group?>(null) }
    var saving by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (g in Groups.all) FilterChip(
            selected = g == picked, onClick = { onPick(g) }, shape = CircleShape, label = { Text(g.name) },
            leadingIcon = if (g.default) ({ Icon(Icons.Rounded.Star, "Default", Modifier.size(16.dp)) }) else null,
        )
        if (picked != null) IconButton(onClick = { editing = picked }) { Icon(Icons.Rounded.Edit, "Edit ${picked.name}", Modifier.size(20.dp)) }
        else if (current.isNotEmpty()) TextButton(onClick = { saving = true }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Text(" Save as a group")
        }
    }
    if (saving) GroupDialog(null, current) { saving = false }
    editing?.let { g -> GroupDialog(g, current) { editing = null } }
}

/** Name a group, change its screens, make it the default, or delete it. */
@Composable
private fun GroupDialog(g: Groups.Group?, current: List<Party.Member>, close: () -> Unit) {
    var name by remember { mutableStateOf(g?.name ?: Groups.suggest(current)) }
    val choices = remember {
        ((g?.members ?: current) + current + Party.view.value.members + DlnaFinder.renderers.map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) } +
            SpeakerFinder.found.map { it.member } + Groups.all.flatMap { it.members }).distinctBy { it.key }
    }
    var inIt by remember { mutableStateOf((g?.members ?: current).map { it.key }.toSet()) }
    var default by remember { mutableStateOf(g?.default ?: Groups.all.isEmpty()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (g == null) "Save a group" else "Edit group") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                for (m in choices) CheckLine(m.name.ifBlank { m.host }, m.key in inIt) { inIt = if (it) inIt + m.key else inIt - m.key }
                Spacer(Modifier.padding(4.dp))
                CheckLine("Default: every party starts with it", default) { default = it }
                if (g != null) TextButton(onClick = { Groups.delete(g.id); close() }) { Text("Delete this group", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = inIt.isNotEmpty(), onClick = {
                val id = g?.id ?: java.util.UUID.randomUUID().toString()
                Groups.save(name, choices.filter { it.key in inIt }, id)
                if ((Groups.default?.id == id) != default) Groups.makeDefault(id)
                close()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun CheckLine(text: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, null)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Where the party's sound is: tap a room as you walk into it. [add]: speakers picked here join. */
@Composable
fun SoundCard(party: Party.View, add: ((Party.Member) -> Unit)? = null) {
    if (!party.active || (party.tvs.size < 2 && add == null)) return
    var settings by remember { mutableStateOf(false) }
    var speakers by remember { mutableStateOf(false) }
    val alone = party.tvs.size < 2
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sound: " + (party.soundIn ?: if (alone) "on the TV" else "everywhere"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = { settings = true }) { Icon(Icons.Rounded.Settings, "Sound settings", Modifier.size(20.dp)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(end = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!alone) for (tv in party.tvs) FilterChip(
                    selected = tv.sound && party.soundIn != null, onClick = { Party.tapSound(tv.key) }, shape = CircleShape,
                    label = { Text(tv.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 10.dp)) },
                    leadingIcon = { Icon(if (tv.sound || !tv.soundOk) AppIcons.VolumeUp else AppIcons.VolumeOff, if (tv.sound) "On" else "Off", Modifier.size(20.dp)) },
                )
                if (party.soundIn != null) FilterChip(
                    selected = false, onClick = { Party.soundEverywhere() }, shape = CircleShape,
                    label = { Text("Everywhere", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 10.dp)) },
                )
                if (add != null && party.tvs.none { it.speaker && it.tone != Party.Tone.Bad }) FilterChip(
                    selected = false, onClick = { speakers = true }, shape = CircleShape,
                    label = { Text("Google speakers", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 10.dp)) },
                    leadingIcon = { Icon(AppIcons.Speaker, null, Modifier.size(20.dp)) },
                )
            }
            for (tv in party.tvs) if (tv.speaker && tv.tone != Party.Tone.Bad) Timing(tv)
        }
    }
    if (settings) SoundSettings(party) { settings = false }
    if (speakers && add != null) SpeakerSheet(onDismiss = { speakers = false }) { speakers = false; add(it) }
}

/** Speakers say where they are, not when you hear it: the rest is set by ear, once, and kept. */
@Composable
private fun Timing(tv: Party.TvView) {
    val ms = SoundPrefs.late[tv.key] ?: 0
    Column(Modifier.padding(top = 4.dp, end = 16.dp)) {
        Text("Lips and voices apart? ${tv.name}" + if (ms == 0) "" else if (ms > 0) ": $ms ms sooner" else ": ${-ms} ms later", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { SoundPrefs.late(tv.key, ms - 50) }) { Text("Sound later") }
            TextButton(onClick = { SoundPrefs.late(tv.key, ms + 50) }) { Text("Sound sooner") }
            if (ms != 0) TextButton(onClick = { SoundPrefs.late(tv.key, 0) }) { Text("Reset") }
        }
    }
}

/** The speaker groups and speakers on the Wi-Fi. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeakerSheet(onDismiss: () -> Unit, speakers: List<SpeakerFinder.Speaker>? = null, onPick: (Party.Member) -> Unit) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { if (speakers == null) SpeakerFinder.search() }
    val list = speakers ?: SpeakerFinder.found
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sound on Google speakers", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (list.isEmpty()) Hint(if (SpeakerFinder.searching) "Looking for speakers and groups…" else "None found. Is the phone on the same Wi-Fi as the speakers?")
            for (s in list) SpeakerRow(s.name, if (s.group) "Speaker group" else s.model.ifBlank { "Speaker" }) { onPick(s.member) }
            if (!SpeakerFinder.searching) TextButton(onClick = { scope.launch { SpeakerFinder.search() } }) { Text("Search again") }
            Hint("The TV goes quiet and they play its sound. It comes through this phone, so keep it on the Wi-Fi. Groups are made in the Google Home app.")
        }
    }
}

@Composable
internal fun SpeakerRow(name: String, under: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Speaker, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(under, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoundSettings(party: Party.View, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Sound", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Choice("Tapping a room", listOf("Moves the sound there" to true, "Switches that room" to false), SoundPrefs.tapMoves) { SoundPrefs.tapMoves(it) }
            Choice("The other rooms", listOf("Silent" to 0, "Quiet (15%)" to 15, "Lower (40%)" to 40), SoundPrefs.others) { SoundPrefs.others(it) }
            if (SoundPrefs.others > 0) Hint("Android TV boxes can only be silent, so they are.")
            Choice("A party starts with sound", listOf("Everywhere" to null) + party.tvs.map { "In ${it.name}" to it.key }, SoundPrefs.start) { SoundPrefs.start(it) }
            val smart = DlnaFinder.renderers.filter { !it.isOwn }
            LaunchedEffect(Unit) { if (DlnaFinder.renderers.isEmpty()) DlnaFinder.search() }
            for (tv in party.tvs) {
                Text(tv.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (!tv.soundOk) Text("Didn't take it last time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                CheckLine("Always has sound", tv.key in SoundPrefs.always) { SoundPrefs.always(tv.key, it) }
                CheckLine("Part of the \"next room\" round", tv.key !in SoundPrefs.skipped) { SoundPrefs.skip(tv.key, !it) }
                if (!tv.speaker && smart.none { it.host == tv.host } && smart.isNotEmpty() && party.members.none { it.key == tv.key && it.screenId != null }) Choice(
                    "Its sound is controlled on", listOf("Itself" to null) + smart.map { it.name to it.host }, SoundPrefs.via[tv.key]?.host,
                ) { h -> SoundPrefs.via(tv.key, smart.firstOrNull { it.host == h }?.let { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) }) }
            }
            Hint(
                "Quicker still: the \"Party sound\" tile in Quick Settings and the Sound button in the notification go to the next room. On an iPad, " +
                    "tablet or PC in the party, tap \"Sound here\". The phone's volume keys turn the room that has the sound.",
            )
        }
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<String, T>>, now: T, set: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, v) in options) FilterChip(selected = v == now, onClick = { set(v) }, label = { Text(label) }, shape = CircleShape)
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
