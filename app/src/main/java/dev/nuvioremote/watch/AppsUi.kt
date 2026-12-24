package dev.nuvioremote.watch

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dadb.Dadb
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.TvLink
import dev.nuvioremote.party.PartyLink
import dev.nuvioremote.sync.Wire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipInputStream

/** One app on the TV, as its helper describes it. */
private data class TvApp(val pkg: String, val label: String, val version: String, val system: Boolean, val banner: Boolean, val picture: ImageBitmap?)

private fun parseApp(pkg: String, reply: String?): TvApp? {
    val w = reply?.split(' ') ?: return null
    if (w.size < 6 || w[0] != "app") return null
    fun word(s: String) = if (s == "-") "" else runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    val pic = w[5].takeIf { it != "-" }?.let { b ->
        runCatching { Base64.decode(b, Base64.NO_WRAP).let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }.getOrNull()
    }
    return TvApp(pkg, word(w[3]).ifBlank { pkg }, word(w[4]), w[2] == "1", w[1] == "b", pic)
}

/** A friendlier name than the package while the real one loads: "com.google.android.youtube.tv" → "Youtube". */
private fun guessName(pkg: String): String {
    val parts = pkg.split('.').filter { it !in setOf("com", "org", "net", "tv", "android", "app", "google", "apps", "mobile", "beta") }
    return (parts.lastOrNull() ?: pkg).replaceFirstChar { it.uppercase() }
}

/**
 * The TV's apps, with their banners: open, force stop, disable or enable, clear data or uninstall them, and install APKs from the phone
 * (a single .apk, or a split set as .apks / .xapk / .apkm), all over the same ADB the remote uses.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppsScreen(remote: Remote, back: () -> Unit, onHomeSetup: () -> Unit = {}, onSettings: () -> Unit = {}) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val boxes = remote.tvs.filter { it.ready }.map { it.host to it.name }.let { found ->
        val mine = remote.host.trim().takeIf { it.isNotEmpty() }?.let { it to remote.tvName.ifBlank { it } }
        (listOfNotNull(mine) + found).distinctBy { it.first }
    }
    var host by remember { mutableStateOf(remote.host.trim()) }
    if (host.isEmpty() && boxes.isNotEmpty()) host = boxes.first().first
    var showSystem by remember { mutableStateOf(false) }
    var showDisabled by remember { mutableStateOf(false) }
    var disabled by remember(host) { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember { mutableStateOf("") }
    var list by remember(host, showSystem, showDisabled) { mutableStateOf<List<String>?>(null) }
    val info = remember(host) { mutableStateMapOf<String, TvApp>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var helper by remember(host) { mutableStateOf(false) }
    var picked by remember { mutableStateOf<TvApp?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val link = remember(host) { if (host.isBlank()) null else PartyLink(context, host) }
    DisposableEffect(link) { onDispose { link?.close() } }

    LaunchedEffect(link, showSystem, showDisabled, reload) {
        val l = link ?: return@LaunchedEffect
        problem = null
        list = null
        try {
            // Disabled apps (system ones too, so a disabled launcher or Play Store can be brought back from here).
            disabled = Wire.parsePackages(l.shell("pm list packages -d", 20_000))
            val out = if (showDisabled) null else l.shell(if (showSystem) "pm list packages -s" else "pm list packages -3", 20_000)
            list = (out?.let { Wire.parsePackages(it) } ?: disabled).sorted()
            helper = l.startHelper()
        } catch (e: Exception) {
            problem = "Couldn't reach the TV: ${e.message ?: e.javaClass.simpleName}"
            list = emptyList()
        }
    }

    fun shell(label: String, cmd: String, after: () -> Unit = {}) {
        val l = link ?: return
        busy = label
        scope.launch {
            val out = runCatching { l.shell(cmd, 60_000).trim() }.getOrElse { "Error: ${it.message}" }
            busy = null
            problem = out.takeIf { it.contains("Failure") || it.contains("Error") || it.contains("Exception") }
            after()
        }
    }

    val installer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty() || host.isBlank()) return@rememberLauncherForActivityResult
        scope.launch {
            for ((i, uri) in uris.withIndex()) {
                busy = "Installing ${i + 1} of ${uris.size}…"
                problem = runCatching { install(context, host, uri) { busy = it } }.exceptionOrNull()?.let { "Install failed: ${it.message}" }
                if (problem != null) break
            }
            busy = null
            reload++
        }
    }

    val shown = list.orEmpty().filter { p ->
        val q = query.trim()
        q.isEmpty() || p.contains(q, true) || info[p]?.label?.contains(q, true) == true
    }.sortedBy { (info[it]?.label ?: guessName(it)).lowercase() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text("Apps", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (boxes.isNotEmpty()) {
                        IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "TV app settings") }
                        IconButton(onClick = onHomeSetup) { Icon(Icons.Rounded.Home, "Home & speed") }
                    }
                    if (list == null && link != null) LoadingIndicator(Modifier.size(28.dp))
                    else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
                }
                if (boxes.isEmpty()) {
                    Text(
                        "No Android TV box on this Wi-Fi lets this phone in yet. Pick your TV on Home first.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp),
                    )
                    return@Column
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(boxes, key = { it.first }) { (h, n) ->
                        FilterChip(
                            selected = h == host, onClick = { host = h }, shape = CircleShape,
                            leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) },
                            label = { Text(n.ifBlank { h }, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true, shape = CircleShape,
                        placeholder = { Text("Search apps") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = showSystem, onClick = { showSystem = !showSystem; showDisabled = false }, label = { Text("System") }, shape = CircleShape)
                    FilterChip(
                        selected = showDisabled, onClick = { showDisabled = !showDisabled },
                        label = { Text(if (disabled.isEmpty()) "Disabled" else "Disabled ${disabled.size}") }, shape = CircleShape,
                    )
                    }
                }
                busy?.let { b ->
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                        Text(b, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 140.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (list != null && shown.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(if (showDisabled) "Nothing is disabled on this TV." else "No apps here.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                        }
                    }
                    items(shown, key = { it }) { pkg ->
                        val app = info[pkg]
                        LaunchedEffect(link, pkg, helper) {
                            if (helper && info[pkg] == null) link?.appInfo(pkg)?.let { parseApp(pkg, it) }?.let { info[pkg] = it }
                        }
                        AppTile(pkg, app, off = pkg in disabled) { picked = app ?: TvApp(pkg, guessName(pkg), "", showSystem, false, null) }
                    }
                }
            }
            if (boxes.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { installer.launch(arrayOf("application/vnd.android.package-archive", "application/zip", "application/octet-stream")) },
                    icon = { Icon(Icons.Rounded.Add, null) },
                    text = { Text("Install APK") },
                    modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = 96.dp),
                )
            }
        }
    }

    picked?.let { a ->
        ModalBottomSheet(onDismissRequest = { picked = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppPicture(a, Modifier.width(112.dp).aspectRatio(16f / 9f))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(a.version, a.pkg).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (a.pkg in disabled) Text("Disabled", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    }
                }
                val isOff = a.pkg in disabled
                if (isOff) ActionRow("Enable", AppIcons.Power) {
                    picked = null
                    shell("Enabling ${a.label}…", "pm enable ${a.pkg}") { reload++ }
                } else ActionRow("Open on the TV", Icons.Rounded.PlayArrow) {
                    picked = null
                    shell("Opening ${a.label}…", "monkey -p ${a.pkg} -c android.intent.category.LEANBACK_LAUNCHER 1 || monkey -p ${a.pkg} -c android.intent.category.LAUNCHER 1")
                }
                ActionRow("Force stop", AppIcons.Pause) {
                    picked = null
                    shell("Stopping ${a.label}…", "am force-stop ${a.pkg}")
                }
                if (!isOff) ActionRow("Disable", AppIcons.Power, danger = a.system) {
                    val go = { shell("Disabling ${a.label}…", "am force-stop ${a.pkg}; pm disable-user --user 0 ${a.pkg}") { reload++ } }
                    confirm = (if (a.system) "Disable ${a.label}? It's part of the system, so the TV can act up without it. It stays installed: turn on the Disabled filter here to enable it again."
                    else "Disable ${a.label}? It stays installed but won't run or show on the home screen until you enable it again (Disabled filter here).") to go
                    picked = null
                }
                ActionRow("Clear data", AppIcons.Sync) {
                    confirm = "Clear all of ${a.label}'s data? Its sign-ins and settings go too." to { shell("Clearing ${a.label}…", "pm clear ${a.pkg}") }
                    picked = null
                }
                ActionRow(if (a.system) "Uninstall for this user" else "Uninstall", Icons.Rounded.Delete, danger = true) {
                    val cmd = if (a.system) "pm uninstall --user 0 ${a.pkg}" else "pm uninstall ${a.pkg}"
                    confirm = (if (a.system) "Remove ${a.label} for the TV's user? It's part of the system: it can come back with a factory reset or `cmd package install-existing ${a.pkg}`."
                    else "Uninstall ${a.label} from the TV?") to { shell("Uninstalling ${a.label}…", cmd) { reload++ } }
                    picked = null
                }
            }
        }
    }

    confirm?.let { (text, go) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { confirm = null; go() }) { Text("Yes", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ActionRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, danger: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun AppPicture(a: TvApp?, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2A2150), Color(0xFF15121F)))),
        contentAlignment = Alignment.Center,
    ) {
        val pic = a?.picture
        when {
            pic != null && a.banner -> Image(pic, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            pic != null -> Image(pic, null, Modifier.fillMaxSize(0.55f), contentScale = ContentScale.Fit)
            else -> Text(
                (a?.label ?: "?").take(1).uppercase(), style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Black, color = Color.White.copy(alpha = 0.6f),
            )
        }
    }
}

@Composable
private fun AppTile(pkg: String, a: TvApp?, off: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Box {
                AppPicture(a, Modifier.fillMaxWidth().aspectRatio(16f / 9f).then(if (off) Modifier.alpha(0.35f) else Modifier))
                if (off) Text(
                    "Disabled", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error).padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(a?.label ?: guessName(pkg), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    a?.version?.takeIf { it.isNotBlank() }?.let { "v$it" } ?: pkg,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Copies the picked file here, then installs it on the TV: one APK, or every APK inside a split set. */
private suspend fun install(context: Context, host: String, uri: Uri, status: (String) -> Unit) = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "install").apply { deleteRecursively(); mkdirs() }
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "app.apk"
    val file = File(dir, name.replace('/', '_'))
    withContext(Dispatchers.Main) { status("Copying $name…") }
    context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: error("can't read $name")
    // A split set (.apks, .xapk, .apkm, .zip): the APKs inside, installed together.
    val zip = file.inputStream().use { s -> ByteArray(4).also { s.read(it) } }.let { it[0] == 'P'.code.toByte() && it[1] == 'K'.code.toByte() } &&
        !name.endsWith(".apk", ignoreCase = true)
    val apks = if (zip) {
        val out = ArrayList<File>()
        ZipInputStream(file.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory && e.name.endsWith(".apk", ignoreCase = true)) {
                    val f = File(dir, "part-${out.size}.apk")
                    f.outputStream().use { z.copyTo(it) }
                    out += f
                }
            }
        }
        out.ifEmpty { error("no APK inside $name") }
    } else listOf(file)
    withContext(Dispatchers.Main) { status("Sending $name to the TV…") }
    Dadb.create(host, TvLink.PORT, TvLink.keyPair(context)).use { d ->
        if (apks.size == 1) d.install(apks[0], "-r", "-d") else d.installMultiple(apks, "-r", "-d")
    }
    dir.deleteRecursively()
}
