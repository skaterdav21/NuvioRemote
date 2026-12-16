package dev.nuvioremote.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.party.PartyLink
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.launch

/**
 * Notflix Launcher's settings on the phone: every plain choice it has (toggles, numbers, short text), grouped like its
 * Settings, saved to the TV in one go. Nuvio and Nuvio Launcher keep theirs sealed inside the app, so they get a note.
 */
@Composable
fun TvSettingsScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val boxes = remote.tvs.filter { it.ready }.map { it.host to it.name }.let { found ->
        val mine = remote.host.trim().takeIf { it.isNotEmpty() && !Computers.isComputer(it) }?.let { it to remote.tvName.ifBlank { it } }
        (listOfNotNull(mine) + found).distinctBy { it.first }
    }
    var host by remember { mutableStateOf(boxes.firstOrNull()?.first.orEmpty()) }
    val link = remember(host) { if (host.isBlank()) null else PartyLink(context, host) }
    DisposableEffect(link) { onDispose { link?.close() } }

    var pkg by remember(host) { mutableStateOf<String?>(null) }
    var closedApps by remember(host) { mutableStateOf(emptyList<String>()) }
    var settings by remember(host) { mutableStateOf<List<TvSettings.Setting>?>(null) }
    val edits = remember(host) { mutableStateMapOf<String, Any>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var group by remember(host) { mutableStateOf<String?>(null) }

    LaunchedEffect(link, reload) {
        val l = link ?: return@LaunchedEffect
        problem = null
        settings = null
        edits.clear()
        try {
            val installed = Wire.parsePackages(l.shell("pm list packages", 20_000))
            closedApps = TvSettings.CLOSED.filterKeys { it in installed }.values.toList()
            val p = TvSettings.SUPPORTED.firstOrNull { it in installed }
            pkg = p
            if (p == null) { settings = emptyList(); return@LaunchedEffect }
            val out = l.shell(TvSettings.exportCommand(p), 40_000)
            val why = TvSettings.problem(out)
            if (why != null) { problem = why; settings = emptyList() } else settings = TvSettings.parse(out)
        } catch (e: Exception) {
            problem = "Couldn't reach the box: ${e.message ?: e.javaClass.simpleName}"
            settings = emptyList()
        }
    }

    fun save(restart: Boolean) {
        val l = link ?: return
        val p = pkg ?: return
        busy = true
        status = "Saving ${edits.size} change${if (edits.size == 1) "" else "s"}…"
        scope.launch {
            val out = runCatching { l.shell(TvSettings.applyCommand(p, edits.toMap()), 60_000) }.getOrElse { "Error: ${it.message}" }
            val n = Regex("""changed=(\d+)""").find(out)?.groupValues?.get(1)
            if (n == null) {
                status = null
                problem = "The TV didn't take it: " + (out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(200) ?: "no answer")
            } else {
                status = "Saved $n change${if (n == "1") "" else "s"} on the TV."
                if (restart) {
                    status = "Saved. Restarting Notflix…"
                    runCatching { l.shell(TvSettings.restartCommand(p), 20_000) }
                    status = "Saved and restarted Notflix."
                }
                reload++
            }
            busy = false
        }
    }

    val all = settings.orEmpty()
    val groups = all.map { it.group }.distinct()
    val shown = all.filter { s ->
        (group == null || s.group == group) &&
            (query.isBlank() || s.label.contains(query, true) || s.group.contains(query, true))
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 180.dp)) {
                item {
                    Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                        Text("TV app settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (settings == null || busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
                    }
                }
                if (boxes.isEmpty()) {
                    item { Text("No Android TV box on this Wi-Fi lets this phone in yet. Pick your TV on Home first.", Modifier.padding(24.dp)) }
                    return@LazyColumn
                }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(boxes, key = { it.first }) { (h, n) ->
                            FilterChip(selected = h == host, onClick = { if (!busy) host = h }, shape = CircleShape,
                                leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) }, label = { Text(n.ifBlank { h }, maxLines = 1) })
                        }
                    }
                }
                problem?.let { p -> item { Text(p, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) } }
                status?.let { s -> item { Text(s, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) } }
                if (settings != null && pkg == null && problem == null) item {
                    Text("Notflix Launcher isn't on this box. Its settings are the ones the phone can edit.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                }
                if (all.isNotEmpty()) {
                    item {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true, shape = CircleShape,
                            placeholder = { Text("Search ${all.size} settings") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { FilterChip(selected = group == null, onClick = { group = null }, label = { Text("All") }, shape = CircleShape) }
                            items(groups, key = { it }) { g -> FilterChip(selected = group == g, onClick = { group = if (group == g) null else g }, label = { Text(g, maxLines = 1) }, shape = CircleShape) }
                        }
                    }
                    var last: String? = null
                    for (s in shown) {
                        if (s.group != last) {
                            last = s.group
                            item(key = "g-${s.group}") {
                                Text(s.group, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp))
                            }
                        }
                        item(key = s.key) {
                            SettingRow(s, edits[s.key] ?: s.value, changed = s.key in edits, enabled = !busy) { v ->
                                if (v == s.value) edits.remove(s.key) else edits[s.key] = v
                            }
                        }
                    }
                }
                if (closedApps.isNotEmpty()) item {
                    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            closedApps.joinToString(" and ") + (if (closedApps.size == 1) " keeps its" else " keep their") +
                                " settings sealed inside the app, where nothing outside it can read or change them, so they're set on the TV itself. " +
                                "Notflix Launcher has a phone hook because it's your own build.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
            if (edits.isNotEmpty()) {
                Column(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 96.dp),
                    horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { edits.clear() }, enabled = !busy) { Text("Discard") }
                        OutlinedButton(onClick = { save(restart = false) }, enabled = !busy) { Text("Save") }
                    }
                    ExtendedFloatingActionButton(
                        onClick = { if (!busy) save(restart = true) },
                        icon = { Icon(Icons.Rounded.Refresh, null) },
                        text = { Text("Save ${edits.size} and restart Notflix") },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingRow(s: TvSettings.Setting, value: Any, changed: Boolean, enabled: Boolean, onChange: (Any) -> Unit) {
    val color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    when (s.type) {
        TvSettings.Type.BOOL -> Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, color = color, fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(checked = value as? Boolean ?: false, onCheckedChange = { onChange(it) }, enabled = enabled)
        }
        TvSettings.Type.NUMBER -> {
            var text by remember(s.key, value) { mutableStateOf(value.toString()) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.label, color = color, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(
                    value = text, enabled = enabled, singleLine = true, modifier = Modifier.width(110.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    onValueChange = { t -> text = t; t.toLongOrNull()?.let { n -> onChange(if (s.value is Int) n.toInt() else n) } },
                )
            }
        }
        TvSettings.Type.TEXT -> {
            var text by remember(s.key, value) { mutableStateOf(value.toString()) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                Text(s.label, color = color)
                OutlinedTextField(
                    value = text, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    onValueChange = { t -> if (t.length <= 80) { text = t; onChange(t) } },
                )
            }
        }
    }
}
