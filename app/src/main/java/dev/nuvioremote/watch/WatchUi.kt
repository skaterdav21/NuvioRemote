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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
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

private const val FAVORITES = "Favorites"
private const val RECENT = "Recent"
private const val ALL = "All channels"

private enum class Sort(val label: String) { PROVIDER("Provider order"), NAME("Name A–Z"), NUMBER("Channel number") }

/** This phone's Live TV extras: favorites added here, and the channels played lately (newest first). */
private object LiveLocal {
    private fun p(c: Context) = c.getSharedPreferences("livetv", Context.MODE_PRIVATE)
    fun favorites(c: Context): Set<String> = p(c).getStringSet("fav", emptySet()).orEmpty()
    fun toggle(c: Context, key: String): Set<String> {
        val now = favorites(c).toMutableSet().apply { if (!add(key)) remove(key) }
        p(c).edit().putStringSet("fav", now).apply()
        return now
    }
    fun recent(c: Context): List<String> = p(c).getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() }
    fun played(c: Context, key: String): List<String> {
        val now = (listOf(key) + recent(c).filter { it != key }).take(25)
        p(c).edit().putString("recent", now.joinToString("\n")).apply()
        return now
    }
    fun sort(c: Context): Sort = Sort.entries.firstOrNull { it.name == p(c).getString("sort", null) } ?: Sort.PROVIDER
    fun setSort(c: Context, s: Sort) = p(c).edit().putString("sort", s.name).apply()
}

/**
 * Live TV: Favorites, Recent and All at the top, every group in a browsable list with its count (searchable), a
 * sort, and search over every channel. Star a channel to keep it in Favorites (with the TV's own favorites).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LiveTvScreen(remote: Remote, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lineup by remember { mutableStateOf<LiveTv.Lineup?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    /** null: the overview (shortcuts and groups); else Favorites, Recent, All, or a group's name. */
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<LiveTv.Channel?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var localFav by remember { mutableStateOf(LiveLocal.favorites(context)) }
    var recent by remember { mutableStateOf(LiveLocal.recent(context)) }
    var sort by remember { mutableStateOf(LiveLocal.sort(context)) }
    var sortMenu by remember { mutableStateOf(false) }
    BackHandler { if (group != null || query.isNotEmpty()) { group = null; query = "" } else back() }

    LaunchedEffect(Unit) { if (lineup == null) lineup = LiveTv.cached(context) }
    LaunchedEffect(reload, remote.account.signedIn) {
        if (!remote.account.signedIn) return@LaunchedEffect
        busy = true
        problem = null
        try {
            val data = remote.account.liveTvSetup()
            if (data == null) problem = "No Live TV setup saved for your Nuvio account yet. In Nuvio Launcher or Notflix Launcher on the TV, turn on Setup Sync in the Live TV settings, then reload."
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
    val all = l?.channels.orEmpty()
    val byKey = remember(l) { all.associateBy { it.key } }
    val favs = remember(l, localFav) { (l?.favorites.orEmpty() + localFav).distinct().filter { it in byKey } }
    val groups = remember(l) { all.groupingBy { it.group }.eachCount().toList() }
    fun sorted(list: List<LiveTv.Channel>) = when (sort) {
        Sort.PROVIDER -> list
        Sort.NAME -> list.sortedBy { it.name.lowercase() }
        Sort.NUMBER -> list.sortedWith(compareBy<LiveTv.Channel> { it.number ?: Int.MAX_VALUE }.thenBy { it.name.lowercase() })
    }
    val q = query.trim()
    val shown: List<LiveTv.Channel>? = remember(l, group, q, sort, favs, recent) {
        when {
            q.isNotEmpty() -> {
                // A number finds that channel number first; words match names, then groups.
                val n = q.toIntOrNull()
                val hits = all.filter { it.name.contains(q, true) || it.group.contains(q, true) || (n != null && it.number == n) }
                hits.sortedBy { if (n != null && it.number == n) 0 else if (it.name.startsWith(q, true)) 1 else if (it.name.contains(q, true)) 2 else 3 }
            }
            group == FAVORITES -> favs.mapNotNull { byKey[it] }
            group == RECENT -> recent.mapNotNull { byKey[it] }
            group == ALL -> sorted(all)
            group != null -> sorted(all.filter { it.group == group })
            else -> null
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                TopBar(if (group != null && q.isEmpty()) group!! else "Live TV", { if (group != null) group = null else back() }, busy, onRefresh = { reload++ })
                if (!remote.account.signedIn) {
                    Empty("Live TV comes from Nuvio Launcher's setup on your Nuvio account. Sign in with the same account as the TV.", "Sign in") { remote.accountSheet = true }
                    return@Column
                }
                Field(query, { query = it }, "Search channels, groups or a number")
                if (shown != null && q.isEmpty()) {
                    Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${shown.size} channels", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        if (group != FAVORITES && group != RECENT) Box {
                            TextButton(onClick = { sortMenu = true }) { Text(sort.label) }
                            androidx.compose.material3.DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                for (s in Sort.entries) androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(s.label) },
                                    onClick = { sort = s; LiveLocal.setSort(context, s); sortMenu = false },
                                )
                            }
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    problem?.let { p -> item { Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(4.dp)) } }
                    l?.problems?.takeIf { it.isNotEmpty() && shown == null }?.let { ps ->
                        item { Text(ps.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
                    }
                    if (l == null && busy) item { Empty("Loading your channels…") }
                    if (shown == null && l != null) {
                        // The overview: shortcuts, then every group.
                        item {
                            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((label, count, icon) in listOf(
                                    Triple(FAVORITES, favs.size, AppIcons.Star),
                                    Triple(RECENT, recent.count { it in byKey }, AppIcons.Sync),
                                    Triple(ALL, all.size, AppIcons.LiveTv),
                                )) {
                                    Surface(onClick = { group = label }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.weight(1f)) {
                                        Column(Modifier.padding(12.dp)) {
                                            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.height(6.dp))
                                            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("$count", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                        // Recent channels inline, for one-tap zapping back.
                        val lately = recent.mapNotNull { byKey[it] }.take(8)
                        if (lately.isNotEmpty()) item {
                            Column {
                                Text("Watched lately", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(4.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(lately, key = { "r" + it.key }) { c ->
                                        Surface(onClick = { picking = c }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                            Column(Modifier.width(112.dp).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Box(Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                                                    if (c.logo != null) AsyncImage(c.logo, null, Modifier.padding(6.dp).fillMaxSize(), contentScale = ContentScale.Fit)
                                                    else Icon(AppIcons.LiveTv, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                Text(c.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item { Text("Groups", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp)) }
                        items(groups, key = { "g" + it.first }) { (name, count) ->
                            Surface(onClick = { group = name }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (shown != null && shown.isEmpty()) item {
                        Empty(
                            when {
                                q.isNotEmpty() -> "No channel matches “$q”."
                                group == FAVORITES -> "No favorites yet. Tap the star on a channel to add it."
                                group == RECENT -> "Channels you play show here."
                                else -> "No channels here."
                            },
                        )
                    }
                    if (shown != null) items(shown, key = { it.key }) { c ->
                        val fav = c.key in favs
                        Surface(
                            onClick = { picking = c },
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(start = 10.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                                IconButton(onClick = { localFav = LiveLocal.toggle(context, c.key) }) {
                                    Icon(
                                        AppIcons.Star, if (fav) "Remove from favorites" else "Add to favorites",
                                        Modifier.size(20.dp),
                                        tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Note(note, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp, start = 16.dp, end = 16.dp))
        }
    }

    picking?.let { c ->
        SendToSheet(
            remote, c.name, listOf(c.group, c.playlist).distinct().joinToString(" · "),
            "On a box with Nuvio Launcher or Notflix Launcher the channel opens in its Live TV. Anywhere else it plays in the TV's player, passed along by the phone when needed.",
            onDismiss = { picking = null },
        ) { tv ->
            picking = null
            recent = LiveLocal.played(context, c.key)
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
