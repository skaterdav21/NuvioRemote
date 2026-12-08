package dev.nuvioremote.watch

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.party.DlnaFinder
import dev.nuvioremote.party.Party
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// MARK: Picking the TV

/** The TVs to send to: the last one used, your TV, then everything seen on this Wi-Fi. */
@Composable
private fun targets(remote: Remote): Pair<List<Party.Member>, Set<String>> {
    val boxes = remote.tvs.filter { it.ready }.map { Party.Member(it.host, it.name) }
    val players = DlnaFinder.renderers.filter { r -> boxes.none { it.host == r.host } }
        .map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) }
    val found = players + boxes
    val mine = remote.smartTv ?: remote.host.takeIf { it.isNotBlank() }?.let { Party.Member(it, remote.tvName) }
    val rows = (listOfNotNull(remote.lastCast, mine).map { m -> found.firstOrNull { it.host == m.host } ?: m } + found).distinctBy { it.host }
    return rows to found.map { it.host }.toSet()
}

private fun rememberTarget(context: Context, m: Party.Member) {
    context.getSharedPreferences("cast", Context.MODE_PRIVATE).edit()
        .putString("host", m.host).putString("name", m.name)
        .putString("kind", m.kind.name).putString("location", m.location ?: "").apply()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendToSheet(remote: Remote, title: String, subtitle: String, note: String, onDismiss: () -> Unit, onPick: (Party.Member) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        Party.init(context)
        remote.searchTvs()
        DlnaFinder.search()
    }
    val (rows, seen) = targets(remote)
    val last = remote.lastCast
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Play on…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (DlnaFinder.searching || remote.lookingForTvs) LoadingIndicator(Modifier.size(28.dp))
                else TextButton(onClick = { scope.launch { remote.searchTvs(); DlnaFinder.search() } }) { Text("Search again") }
            }
            if (rows.isEmpty()) {
                Text(
                    "No TV on this Wi-Fi yet. Is it on, and the phone on the same Wi-Fi?",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            for (m in rows) {
                Surface(
                    onClick = { rememberTarget(context, m); onPick(m) },
                    shape = RoundedCornerShape(24.dp),
                    color = if (m.host == last?.host) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                            Icon(if (m.kind == Party.Kind.Tv) AppIcons.Cast else AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    if (m.host == last?.host) "Last used" else null,
                                    if (m.kind == Party.Kind.Tv) "Smart TV" else "Android TV box",
                                    if (m.host in seen) null else "not seen right now",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

// MARK: Shared bits

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TopBar(title: String, back: () -> Unit, busy: Boolean, onRefresh: (() -> Unit)?) {
    Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (busy) LoadingIndicator(Modifier.size(28.dp))
        else if (onRefresh != null) IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "Reload") }
    }
}

@Composable
private fun Field(value: String, onValue: (String) -> Unit, hint: String) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onValue("") }) { Icon(Icons.Rounded.Close, "Clear") } },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun Chips(labels: List<String>, selected: String, onSelect: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(labels, key = { it }) { l ->
            FilterChip(
                selected = l == selected, onClick = { onSelect(l) }, label = { Text(l, maxLines = 1) }, shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}

@Composable
private fun Note(text: String?, modifier: Modifier) {
    if (text == null) return
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.inverseSurface, modifier = modifier) {
        Text(text, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
    }
}

@Composable
private fun Empty(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

// MARK: Live TV

private const val FAVORITES = "★ Favorites"
private const val ALL = "All"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiveTvScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lineup by remember { mutableStateOf<LiveTv.Lineup?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<LiveTv.Channel?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { if (lineup == null) lineup = LiveTv.cached(context) }
    LaunchedEffect(reload, remote.account.signedIn) {
        if (!remote.account.signedIn) return@LaunchedEffect
        busy = true
        problem = null
        try {
            val data = remote.account.liveTvSetup()
            if (data == null) problem = "No Live TV setup saved for your Nuvio account yet. In Nuvio Launcher on the TV, turn on Setup Sync in the Live TV settings, then reload."
            else lineup = LiveTv.load(context, data).also { if (it.playlists.isEmpty()) problem = "Your saved setup has no playlists." }
        } catch (e: NuvioAccount.SignedOut) {
            problem = e.message
        } catch (e: Exception) {
            problem = "Couldn't load Live TV: ${e.message ?: e.javaClass.simpleName}"
        }
        busy = false
    }
    LaunchedEffect(note) { if (note != null) { delay(4_000); note = null } }

    val l = lineup
    val favs = remember(l) { l?.favorites?.toSet().orEmpty() }
    val groups = remember(l) {
        listOfNotNull(FAVORITES.takeIf { l?.channels?.any { it.key in favs } == true }, ALL) +
            l?.channels?.map { it.group }?.distinct().orEmpty()
    }
    val chosen = group ?: if (FAVORITES in groups) FAVORITES else ALL
    val shown = remember(l, chosen, query) {
        val all = l?.channels.orEmpty()
        val q = query.trim()
        when {
            q.isNotEmpty() -> all.filter { it.name.contains(q, true) || it.group.contains(q, true) }
            chosen == FAVORITES -> favs.mapNotNull { k -> all.firstOrNull { it.key == k } }
            chosen == ALL -> all
            else -> all.filter { it.group == chosen }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopBar("Live TV", back, busy, onRefresh = { reload++ })
                if (!remote.account.signedIn) {
                    Empty("Live TV comes from Nuvio Launcher's setup on your Nuvio account. Sign in with the same account as the TV.", "Sign in") { remote.accountSheet = true }
                    return@Column
                }
                Field(query, { query = it }, "Search channels")
                if (groups.size > 1) Chips(groups, chosen) { group = it }
                LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    problem?.let { p -> item { Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(4.dp)) } }
                    l?.problems?.takeIf { it.isNotEmpty() }?.let { ps ->
                        item { Text(ps.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
                    }
                    if (l == null && busy) item { Empty("Loading your channels…") }
                    else if (l != null && shown.isEmpty()) item { Empty(if (query.isBlank()) "No channels here." else "No channel matches “${query.trim()}”.") }
                    items(shown, key = { it.key }) { c ->
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = { picking = c }),
                        ) {
                            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(width = 64.dp, height = 40.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                                    if (c.logo != null) AsyncImage(c.logo, null, Modifier.padding(4.dp).fillMaxSize(), contentScale = ContentScale.Fit)
                                    else Icon(AppIcons.LiveTv, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        (c.number?.let { "$it  " } ?: "") + c.name,
                                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        listOf(c.group, c.playlist).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (c.key in favs) Icon(AppIcons.Star, "Favorite", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            Note(note, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
        }
    }

    picking?.let { c ->
        SendToSheet(
            remote, c.name, listOf(c.group, c.playlist).distinct().joinToString(" · "),
            "On a box with Nuvio Launcher the channel opens in its Live TV. Anywhere else it plays in the TV's player, passed along by the phone when needed.",
            onDismiss = { picking = null },
        ) { tv ->
            picking = null
            note = "Sending to ${tv.name.ifBlank { tv.host }}…"
            scope.launch {
                note = runCatching { Beam.channel(context, c, tv) }.getOrElse { "Couldn't play it: ${it.message}" }
            }
        }
    }
}

// MARK: YouTube

@Composable
fun TubeScreen(remote: Remote, initial: String, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable(initial) { mutableStateOf(initial) }
    var shelf by rememberSaveable { mutableStateOf(Tube.shelves.first().label) }
    var videos by remember { mutableStateOf<List<Tube.Video>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var picking by remember { mutableStateOf<Tube.Video?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val pasted = Tube.idIn(query)

    LaunchedEffect(query, shelf, reload) {
        val q = query.trim()
        if (pasted != null) return@LaunchedEffect
        if (q.isNotEmpty()) delay(450)
        busy = true
        problem = null
        videos = runCatching {
            if (q.isNotEmpty()) Tube.search(q) else Tube.shelfOrSearch(shelf)
        }.onFailure { problem = "YouTube didn't answer: ${it.message ?: it.javaClass.simpleName}" }.getOrNull() ?: videos
        busy = false
    }
    LaunchedEffect(note) { if (note != null) { delay(4_000); note = null } }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopBar("YouTube", back, busy, onRefresh = { reload++ })
                Field(query, { query = it }, "Search YouTube or paste a link")
                if (query.isBlank()) Chips(Tube.shelves.map { it.label }, shelf) { shelf = it }
                LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (pasted != null) item {
                        val v = Tube.Video(pasted, "https://www.youtube.com/watch?v=$pasted", "YouTube video $pasted", "", "https://i.ytimg.com/vi/$pasted/hqdefault.jpg", 0, false, -1, null)
                        VideoCard(v) { picking = v }
                    }
                    problem?.let { p -> item { Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } }
                    if (pasted == null) {
                        val list = videos
                        if (list == null && busy) item { Empty("Loading…") }
                        else if (list != null && list.isEmpty()) item { Empty("Nothing here.") }
                        items(list.orEmpty(), key = { it.id }) { v -> VideoCard(v) { picking = v } }
                    }
                }
            }
            Note(note, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
        }
    }

    picking?.let { v ->
        SendToSheet(
            remote, v.title, v.channel,
            "Boxes open it in SmartTube or YouTube, smart TVs in their own YouTube app. Without either, it plays in the TV's player (YouTube gives up to 720p that way).",
            onDismiss = { picking = null },
        ) { tv ->
            picking = null
            note = "Sending to ${tv.name.ifBlank { tv.host }}…"
            scope.launch {
                note = runCatching { Beam.video(context, v, tv) }.getOrElse { "Couldn't play it: ${it.message}" }
            }
        }
    }
}

/** The shelf by its label (search when the label isn't a shelf). */
private suspend fun Tube.shelfOrSearch(label: String): List<Tube.Video> =
    shelves.firstOrNull { it.label == label }?.let { shelf(it.id) } ?: search(label)

@Composable
private fun VideoCard(v: Tube.Video, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                AsyncImage(v.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                val badge = if (v.live) "LIVE" else Tube.duration(v.seconds)
                if (badge.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (v.live) Color(0xFFE53935) else Color.Black.copy(alpha = 0.75f),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    ) { Text(badge, color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) }
                }
            }
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(v.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    listOf(v.channel, Tube.views(v.views), v.ago.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
