package dev.nuvioremote.watch

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.party.PartyLink
import dev.nuvioremote.watch.HomeSetup.Step
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How a step of a run went. */
private enum class StepState { WAITING, RUNNING, DONE, FAILED, SKIPPED }

private class RunRow(val step: Step) {
    var state by mutableStateOf(StepState.WAITING)
    var note by mutableStateOf("")
}

/**
 * Home & speed: pick which launcher a box uses for Home (Notflix Launcher as the only one, with the stock Google TV /
 * Android TV launcher removed), bring the stock one back, and a tune-up for speed. All over the box's ADB, like Apps.
 */
@Composable
fun HomeSetupScreen(remote: Remote, back: () -> Unit) {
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

    var status by remember(host) { mutableStateOf<HomeSetup.Status?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val run = remember { mutableStateListOf<RunRow>() }
    var runTitle by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    val extrasPicked = remember(host) { mutableStateListOf<String>() }
    var extrasSeeded by remember(host) { mutableStateOf(false) }

    LaunchedEffect(link, reload) {
        val l = link ?: return@LaunchedEffect
        problem = null
        try {
            val s = HomeSetup.parseStatus(l.shell(HomeSetup.STATUS, 25_000))
            status = s
            if (!extrasSeeded) {
                extrasPicked.clear()
                extrasPicked += HomeSetup.EXTRAS.filter { it.suggested && it.pkg in s.enabled }.map { it.pkg }
                extrasSeeded = true
            }
        } catch (e: Exception) {
            problem = "Couldn't reach the box: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /**
     * Runs [steps] in order. A failed critical step stops the run; the rest are skipped. A check ([Step.expect]) is
     * retried for a few seconds. If the stock launcher was already taken out when the run stops, it's put back at once.
     * Returns whether all critical steps passed.
     */
    suspend fun runSteps(title: String, steps: List<Step>): Boolean {
        val l = link ?: return false
        runTitle = title
        run.clear()
        run += steps.map { RunRow(it) }
        var ok = true
        var stockOut = false
        for (row in run.toList()) {
            if (!ok) { row.state = StepState.SKIPPED; continue }
            row.state = StepState.RUNNING
            val want = row.step.expect
            var text = ""
            var bad = true
            for (attempt in 0 until if (want != null) 8 else 1) {
                if (attempt > 0) delay(1_000)
                val out = runCatching { l.shell(row.step.command, row.step.timeoutMs) }
                text = out.getOrElse { "Error: ${it.message}" }.trim()
                bad = out.isFailure || HomeSetup.failed(text) || (want != null && !(
                    if (row.step.command == HomeSetup.canBeHome) HomeSetup.listsHome(text, want) else HomeSetup.verifies(text, want)))
                if (!bad) break
            }
            row.state = if (bad) StepState.FAILED else StepState.DONE
            if (!bad && row.step.removesStock) stockOut = true
            row.note = when {
                !bad -> ""
                row.step.command == HomeSetup.canBeHome -> "The box doesn't list it as a Home app, so the TV's own launcher stays."
                want != null -> "Home still opens ${HomeSetup.resolvedPackage(text.substringAfter("@@resolve", ""))?.let { HomeSetup.labelFor(it) } ?: "something else"}."
                else -> text.lines().firstOrNull { it.isNotBlank() }?.take(160).orEmpty()
            }
            if (bad && row.step.critical) ok = false
            if (bad && row.step.removesStock) stockOut = true
        }
        if (!ok && stockOut) {
            // Never leave a box without a working Home: put the stock launcher back and make it Home.
            val back = RunRow(Step("Put the TV's own launcher back", HomeSetup.restoreStock))
            run += back
            back.state = StepState.RUNNING
            runCatching { l.shell(HomeSetup.restoreStock, 30_000) }
            val stock = runCatching { HomeSetup.parseStatus(l.shell(HomeSetup.STATUS, 25_000)) }.getOrNull()?.launchers?.firstOrNull { it.stock }
            if (stock != null) runCatching { l.shell(HomeSetup.makeHomeCommand(stock) + "; input keyevent KEYCODE_HOME", 20_000) }
            back.state = if (stock != null) StepState.DONE else StepState.FAILED
            back.note = if (stock != null) "${stock.label} is back as Home." else "Couldn't find it again. Use Bring back the TV's launcher."
        }
        return ok
    }

    fun go(block: suspend () -> Unit) {
        if (running) return
        running = true
        scope.launch {
            try { block() } finally {
                running = false
                reload++
            }
        }
    }

    fun restore() = go {
        val l = link ?: return@go
        if (!runSteps("Bring back the TV's own launcher", listOf(HomeSetup.restoreStep))) return@go
        val s = runCatching { HomeSetup.parseStatus(l.shell(HomeSetup.STATUS, 25_000)) }.getOrNull()
        val stock = s?.launchers?.firstOrNull { it.stock }
        val more = if (stock != null) listOf(
            Step("Make ${stock.label} the Home app", HomeSetup.makeHomeCommand(stock), critical = true),
            Step("Go Home", "input keyevent KEYCODE_HOME"),
        ) else emptyList()
        if (more.isNotEmpty()) {
            val done = run.toList()
            runSteps("Bring back the TV's own launcher", more)
            run.addAll(0, done)
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 140.dp)) {
            item {
                Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text("Home & speed", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if ((status == null && link != null && problem == null) || running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
                }
            }
            if (boxes.isEmpty()) {
                item {
                    Text(
                        "No Android TV box on this Wi-Fi lets this phone in yet. Pick your TV on Home first.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                    )
                }
                return@LazyColumn
            }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(boxes, key = { it.first }) { (h, n) ->
                        FilterChip(
                            selected = h == host, onClick = { if (!running) host = h }, shape = CircleShape,
                            leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) },
                            label = { Text(n.ifBlank { h }, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
            }
            problem?.let { p -> item { Text(p, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(20.dp)) } }

            // The last run, step by step.
            if (runTitle != null && run.isNotEmpty()) item { RunCard(runTitle!!, run, running, onClose = { if (!running) { run.clear(); runTitle = null } }) }

            val s = status
            if (s != null) {
                item { HomeCard(s, running, onPick = { l -> ask = Ask.Pick(l) }, onTakeover = { ask = Ask.Takeover }, onRestore = { ask = Ask.Restore }) }
                item {
                    TuneCard(
                        s, extrasPicked, running,
                        onAnim = { a -> go { runSteps("Animations: ${a.label}", listOf(Step("Set animations to ${a.label}", HomeSetup.animCommand(a)))) } },
                        onTune = {
                            val compile = HomeSetup.COMPILE.filter { it in s.enabled }
                            go {
                                runSteps("Tune-up", buildList {
                                    if (extrasPicked.isNotEmpty()) add(Step("Turn off ${extrasPicked.size} background extra${if (extrasPicked.size == 1) "" else "s"}", HomeSetup.disableExtras(extrasPicked)))
                                    if (s.notflixInstalled) add(Step("Keep Notflix running in the background", HomeSetup.keepRunning(HomeSetup.NOTFLIX)))
                                    for (p in compile) add(Step("Compile ${HomeSetup.labelFor(p)} so it starts faster", HomeSetup.compile(p), timeoutMs = 300_000))
                                    add(Step("Close background apps and clear cached files", HomeSetup.FREE_MEMORY, timeoutMs = 60_000))
                                })
                            }
                        },
                        onUndo = { ask = Ask.Undo },
                        onFree = { go { runSteps("Free memory", listOf(Step("Close background apps and clear cached files", HomeSetup.FREE_MEMORY, timeoutMs = 60_000))) } },
                        onCompileAll = { ask = Ask.CompileAll },
                    )
                }
            }
        }
    }

    when (val a = ask) {
        null -> {}
        Ask.Takeover -> {
            var remove by remember { mutableStateOf(true) }
            val s = status
            val notflix = s?.launchers?.firstOrNull { it.pkg == HomeSetup.NOTFLIX }
            AlertDialog(
                onDismissRequest = { ask = null },
                icon = { Icon(Icons.Rounded.Home, null) },
                title = { Text("Notflix as the only launcher") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Notflix becomes Home, gets the permissions it needs to keep itself Home after updates and restarts, " +
                                "stays running in the background and is compiled for a faster start. Then the TV's own launcher goes. " +
                                "Google TV only lets go of Home once its own launcher is off, so that goes next, and only if the box lists Notflix as a Home app. If Home still doesn't open Notflix after that, the TV's launcher is put straight back.",
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Remove it for good", fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (remove) "Uninstalled for the TV's user. Stays gone after restarts (a Chromecast turns a merely disabled one back on)."
                                    else "Just disabled. Some boxes turn it back on at restart.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = remove, onCheckedChange = { remove = it })
                        }
                        Text(
                            "You can bring it back any time with Bring back the TV's launcher on this screen.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = notflix != null, onClick = {
                        ask = null
                        val stockOn = s?.stock?.filterValues { it == HomeSetup.StockState.ON || (remove && it == HomeSetup.StockState.OFF) }?.keys.orEmpty()
                        if (notflix != null) go { runSteps("Notflix as the only launcher", HomeSetup.takeoverSteps(notflix, stockOn, remove)) }
                    }) { Text("Do it") }
                },
                dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
        is Ask.Pick -> {
            var removeStock by remember { mutableStateOf(false) }
            val s = status
            val stockOn = s?.stock?.filterValues { it == HomeSetup.StockState.ON }?.keys.orEmpty()
            AlertDialog(
                onDismissRequest = { ask = null },
                title = { Text("Use ${a.l.label} for Home?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("The Home button on this box opens ${a.l.label} from now on.")
                        if (!a.l.stock && stockOn.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Also turn off the TV's own launcher", Modifier.weight(1f))
                            Switch(checked = removeStock, onCheckedChange = { removeStock = it })
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        ask = null
                        go { runSteps("Home: ${a.l.label}", HomeSetup.switchSteps(a.l, stockOn, removeStock, remove = false)) }
                    }) { Text("Use it") }
                },
                dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } },
            )
        }
        Ask.Restore -> Confirm(
            "Bring back the TV's launcher?",
            "Turns the TV's own launcher back on (Google TV, Android TV Home or Leanback, whichever the box has) and makes it Home again. Notflix stays installed.",
            "Bring it back", onYes = { ask = null; restore() }, onNo = { ask = null },
        )
        Ask.Undo -> Confirm(
            "Undo the tune-up?",
            "Turns the background extras back on and sets animations back to normal. Compiling can't hurt, so it stays.",
            "Undo", onYes = {
                ask = null
                val off = HomeSetup.EXTRAS.map { it.pkg }.filter { it in (status?.installed.orEmpty()) && it !in (status?.enabled.orEmpty()) }
                go {
                    runSteps("Undo tune-up", listOf(
                        Step("Turn the background extras back on", HomeSetup.enableExtras(off.ifEmpty { HomeSetup.EXTRAS.map { it.pkg } })),
                        Step("Normal animations", HomeSetup.animCommand(HomeSetup.Anim.NORMAL)),
                    ))
                }
            }, onNo = { ask = null },
        )
        Ask.CompileAll -> Confirm(
            "Compile every app now?",
            "Android does this by itself when a box sits idle, which TV boxes rarely do. It takes 5 to 15 minutes and the box can feel slow meanwhile. Leave this screen open until it's done.",
            "Start", onYes = {
                ask = null
                go { runSteps("Compile every app", listOf(Step("Compile every app (5 to 15 minutes)", HomeSetup.COMPILE_ALL, timeoutMs = 25 * 60_000L))) }
            }, onNo = { ask = null },
        )
    }
}

private sealed interface Ask {
    data object Takeover : Ask
    data object Restore : Ask
    data object Undo : Ask
    data object CompileAll : Ask
    data class Pick(val l: HomeSetup.Launcher) : Ask
}

@Composable
private fun Confirm(title: String, text: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
        dismissButton = { TextButton(onClick = onNo) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun RunCard(title: String, rows: List<RunRow>, running: Boolean, onClose: () -> Unit) {
    val done = rows.count { it.state == StepState.DONE || it.state == StepState.FAILED || it.state == StepState.SKIPPED }
    val failed = rows.any { it.state == StepState.FAILED && it.step.critical }
    Section(if (running) "$title ($done of ${rows.size})" else if (failed) "$title: stopped" else "$title: done") {
        androidx.compose.material3.LinearProgressIndicator(
            progress = { if (rows.isEmpty()) 0f else done.toFloat() / rows.size },
            modifier = Modifier.fillMaxWidth(),
        )
        for (r in rows) {
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                    when (r.state) {
                        StepState.RUNNING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        StepState.DONE -> Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = Color(0xFF4ADE80))
                        StepState.FAILED -> Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        StepState.SKIPPED, StepState.WAITING -> Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        r.step.label + if (r.state == StepState.SKIPPED) " (skipped)" else "",
                        color = if (r.state == StepState.SKIPPED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    if (r.note.isNotBlank()) Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (!running) TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text("Close") }
    }
}

@Composable
private fun HomeCard(s: HomeSetup.Status, busy: Boolean, onPick: (HomeSetup.Launcher) -> Unit, onTakeover: () -> Unit, onRestore: () -> Unit) {
    Section("Home screen") {
        val homeLabel = s.home?.let { HomeSetup.labelFor(it) } ?: "Not set (Android asks)"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (s.onlyNotflix) Icons.Rounded.CheckCircle else Icons.Rounded.Home, null,
                tint = if (s.onlyNotflix) Color(0xFF4ADE80) else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Home opens $homeLabel", fontWeight = FontWeight.SemiBold)
                val stockLine = s.stockPresent.entries.joinToString(" · ") { (p, st) -> "${HomeSetup.labelFor(p)}: ${st.word}" }
                if (stockLine.isNotEmpty()) Text(stockLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        when {
            !s.notflixInstalled -> Text(
                "Notflix Launcher isn't on this box. Install its APK from Apps → Install APK, then come back here.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            s.onlyNotflix -> Text("Notflix is the only launcher on this box.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Button(onClick = onTakeover, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Home, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Make Notflix the only launcher")
            }
        }

        if (s.launchers.size > 1 || s.launchers.none { it.pkg == s.home }) {
            Text("Launchers on this box", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (l in s.launchers) {
                val current = l.pkg == s.home
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(enabled = !busy && !current) { onPick(l) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = current, onClick = if (busy || current) null else ({ onPick(l) }))
                    Column(Modifier.weight(1f)) {
                        Text(l.label, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                        Text(l.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        val stockGone = s.stockPresent.values.any { it != HomeSetup.StockState.ON } || (s.home != null && s.stockPresent.keys.none { it == s.home })
        AnimatedVisibility(stockGone && s.stockPresent.isNotEmpty()) {
            OutlinedButton(onClick = onRestore, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Bring back the TV's launcher") }
        }
    }
}

@Composable
private fun TuneCard(
    s: HomeSetup.Status,
    picked: MutableList<String>,
    busy: Boolean,
    onAnim: (HomeSetup.Anim) -> Unit,
    onTune: () -> Unit,
    onUndo: () -> Unit,
    onFree: () -> Unit,
    onCompileAll: () -> Unit,
) {
    Section("Tune-up") {
        Text("Animations", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val now = HomeSetup.anim(s.animScale)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in HomeSetup.Anim.entries) {
                FilterChip(selected = now == a, enabled = !busy, onClick = { if (now != a) onAnim(a) }, label = { Text(a.label) }, shape = CircleShape)
            }
        }
        Text(
            "Fast halves every menu transition; Off makes them instant. Applies right away.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val on = HomeSetup.EXTRAS.filter { it.pkg in s.enabled }
        val off = HomeSetup.EXTRAS.filter { it.pkg in s.installed && it.pkg !in s.enabled }
        if (on.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("Background extras to turn off", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (e in on) {
                val checked = e.pkg in picked
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(enabled = !busy) { if (checked) picked.remove(e.pkg) else picked.add(e.pkg) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.label)
                        Text(e.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (off.isNotEmpty()) Text(
            "Already off: " + off.joinToString(", ") { it.label },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        val keeps = if (s.notflixInstalled) (if (HomeSetup.NOTFLIX in s.keptRunning) "Notflix already stays running. " else "Keeps Notflix running in the background. ") else ""
        val compiles = HomeSetup.COMPILE.filter { it in s.enabled }.joinToString(", ") { HomeSetup.labelFor(it) }
        Text(
            keeps + (if (compiles.isNotEmpty()) "Compiles $compiles for a faster start. " else "") + "Then closes background apps and clears cached files.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onTune, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Build, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Run tune-up")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            FilledTonalButton(onClick = onFree, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Free memory") }
            FilledTonalButton(onClick = onCompileAll, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Compile all apps") }
        }
        if (off.isNotEmpty() || now == HomeSetup.Anim.OFF || now == HomeSetup.Anim.FAST) {
            TextButton(onClick = onUndo, enabled = !busy) {
                Icon(Icons.Rounded.Warning, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Undo tune-up")
            }
        }
    }
}
