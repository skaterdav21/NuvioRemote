package dev.nuvioremote.watch

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nuvioremote.Remote
import kotlinx.coroutines.launch

private enum class CloudSort(val label: String) { NEWEST("Newest"), LARGEST("Largest"), NAME("Name") }

/**
 * Your TorBox cloud library on the phone: search it, sort it, delete items one by one (or select several with a
 * long-press), or clear it all. Asks before anything is deleted.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TorBoxScreen(remote: Remote, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(TorBox.key(context)) }
    var items by remember { mutableStateOf<List<TorBox.Item>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<TorBox.Kind?>(null) }
    var sort by remember { mutableStateOf(CloudSort.NEWEST) }
    var sortMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Pair<TorBox.Kind, Long>>()) }
    var confirm by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else back() }

    LaunchedEffect(key, reload) {
        val k = key ?: return@LaunchedEffect
        busy = true
        problem = null
        runCatching { TorBox.library(k) }
            .onSuccess { items = it }
            .onFailure { problem = it.message ?: "Couldn't reach TorBox." }
        busy = false
    }

    val all = items.orEmpty()
    val q = query.trim()
    val shown = all.filter { (kind == null || it.kind == kind) && (q.isEmpty() || it.name.contains(q, true)) }.let { l ->
        when (sort) {
            CloudSort.NEWEST -> l
            CloudSort.LARGEST -> l.sortedByDescending { it.size }
            CloudSort.NAME -> l.sortedBy { it.name.lowercase() }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (selected.isNotEmpty()) selected = emptySet() else back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(
                    if (selected.isNotEmpty()) "${selected.size} selected" else "TorBox library",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                )
                if (busy) LoadingIndicator(Modifier.size(28.dp))
                if (selected.isNotEmpty()) {
                    IconButton(onClick = {
                        val picked = all.filter { (it.kind to it.id) in selected }
                        confirm = "Delete ${picked.size} item${if (picked.size == 1) "" else "s"} (${TorBox.size(picked.sumOf { it.size })}) from TorBox for good?" to {
                            val k = key!!
                            var failed = 0
                            for (i in picked) if (runCatching { TorBox.delete(k, i) }.isFailure) failed++
                            selected = emptySet()
                            note = if (failed == 0) "Deleted ${picked.size}" else "Deleted ${picked.size - failed}, $failed failed"
                            reload++
                        }
                    }) { Icon(Icons.Rounded.Delete, "Delete selected", tint = MaterialTheme.colorScheme.error) }
                } else if (key != null) IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
            }

            if (key == null) {
                KeySetup(remote) { k -> key = k }
                return@Column
            }

            // Summary and Clear all.
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${all.size} items", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "${TorBox.size(all.sumOf { it.size })} · " + TorBox.Kind.entries.joinToString(" · ") { k -> "${all.count { it.kind == k }} ${k.label.lowercase()}" },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        enabled = all.isNotEmpty() && !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        onClick = {
                            confirm = "Clear your whole TorBox library? All ${all.size} items (${TorBox.size(all.sumOf { it.size })}) are deleted for good." to {
                                val failed = TorBox.deleteAll(key!!)
                                note = if (failed.isEmpty()) "Library cleared" else "Cleared, except: ${failed.joinToString()}"
                                reload++
                            }
                        },
                    ) { Text("Clear all") }
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true, shape = CircleShape,
                placeholder = { Text("Search your library") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("All") }, shape = CircleShape) }
                    items(TorBox.Kind.entries) { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }, shape = CircleShape)
                    }
                }
                Box {
                    TextButton(onClick = { sortMenu = true }) { Text(sort.label) }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        for (s in CloudSort.entries) DropdownMenuItem(text = { Text(s.label) }, onClick = { sort = s; sortMenu = false })
                    }
                }
            }
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 20.dp)) }
            problem?.let {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { TorBox.setKey(context, null); key = null; items = null }) { Text("Change API key") }
                }
            }
            LazyColumn(
                Modifier.fillMaxSize().imePadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (items != null && shown.isEmpty()) item {
                    Text(if (all.isEmpty()) "Your TorBox library is empty." else "Nothing matches.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                }
                items(shown, key = { it.kind.name + it.id }) { item ->
                    val id = item.kind to item.id
                    val on = id in selected
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().combinedClickable(
                            onClick = { if (selected.isNotEmpty()) selected = if (on) selected - id else selected + id },
                            onLongClick = { selected = if (on) selected - id else selected + id },
                        ),
                    ) {
                        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (on) {
                                Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        item.kind.label,
                                        TorBox.size(item.size).takeIf { item.size > 0 },
                                        item.files.takeIf { it > 1 }?.let { "$it files" },
                                        item.state.takeIf { it.isNotBlank() && it != "completed" && it != "cached" },
                                        item.createdAt.take(10).takeIf { it.isNotBlank() },
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                if (item.progress in 0.001f..0.999f) {
                                    LinearProgressIndicator(progress = { item.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp))
                                }
                            }
                            if (selected.isEmpty()) IconButton(onClick = {
                                confirm = "Delete “${item.name}” from TorBox for good?" to {
                                    runCatching { TorBox.delete(key!!, item) }
                                        .onSuccess { items = items?.filterNot { it.kind == item.kind && it.id == item.id }; note = "Deleted" }
                                        .onFailure { note = "Couldn't delete it: ${it.message}" }
                                }
                            }) { Icon(Icons.Rounded.Delete, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }

    confirm?.let { (text, go) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch { busy = true; go(); busy = false }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

/** First time: the TorBox API key (found in your addons when one carries it, or pasted from torbox.app). */
@Composable
private fun KeySetup(remote: Remote, saved: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { TorBox.keyFromAddons(remote.addons.map { it.manifestUrl }) }
    var text by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun save(k: String) {
        checking = true
        problem = null
        scope.launch {
            if (TorBox.check(k)) {
                TorBox.setKey(context, k)
                saved(k)
            } else problem = "TorBox didn't accept that key."
            checking = false
        }
    }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Connect your TorBox account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Your API key lets this phone list and delete what's in your TorBox library. It stays on this phone.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (found != null) {
            Button(onClick = { save(found) }, enabled = !checking, modifier = Modifier.fillMaxWidth()) {
                Text("Use the key from your addons (…${found.takeLast(4)})")
            }
        }
        OutlinedTextField(
            value = text, onValueChange = { text = it.trim() }, singleLine = true, label = { Text("API key") },
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { save(text) }, enabled = text.length >= 20 && !checking) { Text(if (checking) "Checking…" else "Save") }
            OutlinedButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://torbox.app/settings")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Find my key") }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
