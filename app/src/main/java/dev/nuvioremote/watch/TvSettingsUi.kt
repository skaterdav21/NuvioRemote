package dev.nuvioremote.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.party.PartyLink
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.launch

/**
 * The TV app's settings on the phone, grouped like its own Settings and saved in one go. Nuvio Launcher's go through its
 * Setup Sync ([LauncherSettings]: the account's copy, for every TV that syncs), Nuvio Prime's and Notflix Launcher's straight to the box
 * ([TvSettings]). Nuvio itself keeps its settings sealed inside the app, so it gets a note.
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
    if (host.isEmpty() && boxes.isNotEmpty()) host = boxes.first().first
    val link = remember(host) { if (host.isBlank()) null else PartyLink(context, host) }
    DisposableEffect(link) { onDispose { link?.close() } }

    var pkg by remember(host) { mutableStateOf<String?>(null) }
    var apps by remember(host) { mutableStateOf(emptyList<String>()) }
    var wanted by remember(host) { mutableStateOf<String?>(null) }
    val synced = pkg in LauncherSettings.PACKAGES
    val appName = pkg?.let(Wire::nuvioName) ?: "the launcher"
    val signedIn = remote.account.signedIn
    var closedApps by remember(host) { mutableStateOf(emptyList<String>()) }
    var settings by remember(host) { mutableStateOf<List<TvSettings.Setting>?>(null) }
    val edits = remember(host) { mutableStateMapOf<String, Any>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var group by remember(host) { mutableStateOf<String?>(null) }

    LaunchedEffect(link, reload, wanted, signedIn) {
        val l = link ?: return@LaunchedEffect
        problem = null
        settings = null
        edits.clear()
        try {
            val installed = Wire.parsePackages(l.shell(Wire.LIST_APPS, 20_000))
            closedApps = TvSettings.CLOSED.filterKeys { it in installed }.values.toList()
            apps = (LauncherSettings.PACKAGES + TvSettings.SUPPORTED).filter { it in installed }.sortedByDescending { it.startsWith(HomeSetup.PRIME) }
            val p = wanted?.takeIf { it in apps } ?: apps.firstOrNull()
            pkg = p
            if (p == null) { settings = emptyList(); return@LaunchedEffect }
            if (p in LauncherSettings.PACKAGES) {
                val version = LauncherSettings.version(l.shell(LauncherSettings.versionCommand(p), 20_000))
                if (LauncherSettings.tooOld(version)) throw Told("This box has Nuvio Launcher $version. Editing its settings from the phone needs 1.2.5 or newer: update it on the TV, then try again.")
                if (!signedIn) throw Told("Sign in to Nuvio in this app first, with the account the TV uses. Nuvio Launcher's settings are read from the copy it saves for that account.")
                val setup = try {
                    remote.account.launcherSetup()
                } catch (e: java.io.IOException) {
                    throw Told("Couldn't read the settings Nuvio Launcher saves for your account: ${e.message ?: "no answer"}")
                }
                if (setup == null || !LauncherSettings.hasSetup(setup.data)) throw Told("Nuvio Launcher hasn't saved its setup for this account yet. On the TV, turn on Setup Sync (Settings, Live TV, Setup Sync), signed in to the same Nuvio account, and give it a minute.")
                settings = LauncherSettings.read(setup.data)
            } else {
                val out = l.shell(TvSettings.exportCommand(p), 40_000)
                val why = TvSettings.problem(out)
                if (why != null) { problem = why; settings = emptyList() } else settings = TvSettings.parse(out)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Told) {
            problem = e.message
            settings = emptyList()
        } catch (e: Exception) {
            problem = dev.nuvioremote.plainly(e, "the box")
            settings = emptyList()
        }
    }

    fun save(restart: Boolean) {
        val l = link ?: return
        val p = pkg ?: return
        val name = appName
        val wantedEdits = edits.toMap()
        busy = true
        problem = null
        status = "Saving ${wantedEdits.size} change${if (wantedEdits.size == 1) "" else "s"}…"
        scope.launch {
            val n = try {
                if (p in LauncherSettings.PACKAGES) remote.account.editLauncherSetup { LauncherSettings.patch(it, wantedEdits) }
                else {
                    val out = l.shell(TvSettings.applyCommand(p, wantedEdits), 60_000)
                    Regex("""changed=(\d+)""").find(out)?.groupValues?.get(1)?.toInt()
                        ?: throw java.io.IOException(out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(200) ?: "no answer")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status = null
                problem = "Not saved: ${e.message ?: e.javaClass.simpleName}"
                busy = false
                return@launch
            }
            val saved = "Saved $n change${if (n == 1) "" else "s"}" + if (n < wantedEdits.size) " (${wantedEdits.size - n} couldn't be changed)." else "."
            status = saved
            if (restart) {
                status = "$saved Restarting $name…"
                val ok = runCatching { l.shell(TvSettings.restartCommand(p), 20_000) }.isSuccess
                status = when {
                    !ok -> "$saved The box didn't answer the restart."
                    p in LauncherSettings.PACKAGES -> "$saved $name restarted and picks them up in about a minute."
                    else -> "$saved $name restarted."
                }
            } else if (p in LauncherSettings.PACKAGES) status = "$saved Your TVs pick them up within about 15 minutes."
            reload++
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
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 260.dp)) {
                item {
                    val waiting = (settings == null && link != null) || busy
                    dev.nuvioremote.ScreenBar("Launcher settings", back = back, busy = waiting) {
                        if (!waiting && link != null) IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
                    }
                }
                if (boxes.isEmpty()) {
                    item { dev.nuvioremote.Blank(AppIcons.Tv, NO_BOX, "Pick a TV") { remote.tvSheet = true } }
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
                if (apps.size > 1) item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(apps, key = { it }) { a ->
                            FilterChip(selected = a == pkg, onClick = { if (!busy) wanted = a }, shape = CircleShape, label = { Text(Wire.nuvioName(a), maxLines = 1) })
                        }
                    }
                }
                if (synced && settings?.isNotEmpty() == true) item {
                    Text(
                        "These are Nuvio Launcher's settings for your Nuvio account, so a change reaches every TV that has Setup Sync on. " +
                            "A part you've switched off in a TV's Setup Sync keeps that TV's own settings.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                if (settings != null && pkg == null && problem == null) item {
                    Text("Nuvio Launcher isn't on this box. Its settings are the ones the phone can edit.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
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
                                " settings sealed inside the app, where nothing outside it can read or change them, so they're set on the TV itself.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
            if (edits.isNotEmpty()) {
                // On a card of its own: the list runs under it.
                Surface(
                    shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 12.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 88.dp).fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${edits.size} change${if (edits.size == 1) "" else "s"} not saved yet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        androidx.compose.material3.Button(onClick = { save(restart = true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Save and restart $appName") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { save(restart = false) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Only save") }
                            OutlinedButton(onClick = { edits.clear() }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Discard") }
                        }
                    }
                }
            }
        }
    }
}

/** Something to tell in its own words, rather than as a failed connection. */
private class Told(message: String) : Exception(message)

@Composable
internal fun SettingRow(s: TvSettings.Setting, value: Any, changed: Boolean, enabled: Boolean, onChange: (Any) -> Unit) {
    val color = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    when (s.type) {
        TvSettings.Type.BOOL -> Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!(value as? Boolean ?: false)) }.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, color = color, fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(checked = value as? Boolean ?: false, onCheckedChange = { onChange(it) }, enabled = enabled)
        }
        TvSettings.Type.CHOICE -> {
            var open by remember(s.key) { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clickable(enabled = enabled) { open = true }.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.label, color = color, fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(0.8f), contentAlignment = Alignment.CenterEnd) {
                    Text(s.options.firstOrNull { it.first == value }?.second ?: value.toString(), color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.End)
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        s.options.forEach { (v, name) ->
                            DropdownMenuItem(
                                text = { Text(name, fontWeight = if (v == value) FontWeight.Bold else FontWeight.Normal) },
                                onClick = { open = false; onChange(v) },
                            )
                        }
                    }
                }
            }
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
