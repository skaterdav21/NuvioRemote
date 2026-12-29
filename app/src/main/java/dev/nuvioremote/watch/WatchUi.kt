package dev.nuvioremote.watch

import dev.nuvioremote.ScreenBar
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
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.party.DlnaFinder
import dev.nuvioremote.party.Party
import dev.nuvioremote.screen.HereScreen
import dev.nuvioremote.speaker.SpeakerFinder
import dev.nuvioremote.screen.HereScreen.isHere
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
fun SendToSheet(
    remote: Remote, title: String, subtitle: String, note: String, onDismiss: () -> Unit,
    /** Offers "Several screens": the ones ticked, and whether to keep them in step (asked when [stepNote] is given). */
    onGroup: ((List<Party.Member>, Boolean) -> Unit)? = null,
    stepNote: String? = null,
    /** Moving what plays: computers with Nuvio Desktop are targets too. */
    withComputers: Boolean = false,
    /** Adding to what plays: the screens it's on already are left out, and the pick isn't "last used". */
    adding: Set<String>? = null,
    /** Playing it on this phone, offered first. */
    onHere: (() -> Unit)? = null,
    /** These screens rather than the ones found on the Wi-Fi (the checks give a long list). */
    screens: List<Party.Member>? = null,
    onPick: (Party.Member) -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        Party.init(context)
        remote.searchTvs()
        DlnaFinder.search()
    }
    // Speakers only join in: they play the sound of a screen.
    LaunchedEffect(Unit) { if (screens == null && (adding != null || onGroup != null)) { Party.init(context); SpeakerFinder.search() } }
    val speakers = if (screens == null) SpeakerFinder.found.map { it.member } else emptyList()
    val (tvRows, tvSeen) = screens?.let { s -> s to s.map { it.host }.toSet() } ?: targets(remote)
    val pcs = if (withComputers) Computers.found.map { Party.Member(Computers.hostOf(it), it.name) } else emptyList()
    val here = remember { HereScreen.member(context) }
    val others = (tvRows.filterNot { Computers.isComputer(it.host) } + pcs).filterNot { adding != null && it.host in adding }
    val seen = tvSeen + pcs.map { it.host } + here.host + speakers.map { it.host }
    // The list picked last time is ticked again; screens not on the Wi-Fi now stay in it for next time.
    val prefs = remember { context.getSharedPreferences("cast", Context.MODE_PRIVATE) }
    var several by remember { mutableStateOf(onGroup != null && prefs.getBoolean("several", false)) }
    // With several, this phone is one of them.
    val rows = if (several) listOf(here) + others + speakers else if (adding != null) others + speakers.filterNot { it.host in adding } else others
    val seenRows = rows.filter { it.host in seen }
    val last = remote.lastCast
    var ticked by remember { mutableStateOf(prefs.getStringSet("group", emptySet()).orEmpty().toSet()) }
    var inStep by remember { mutableStateOf(prefs.getBoolean("inStep", true)) }
    fun key(m: Party.Member) = m.screenId ?: m.host
    fun tick(set: Set<String>) {
        ticked = set
        prefs.edit().putStringSet("group", set).apply()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        // The list scrolls; the button for several screens stays under it, always in sight.
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (adding != null) "Add a device" else "Play on…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (DlnaFinder.searching || remote.lookingForTvs) LoadingIndicator(Modifier.size(28.dp))
                else TextButton(onClick = {
                    scope.launch { remote.searchTvs(); DlnaFinder.search() }
                    if (adding != null || onGroup != null) scope.launch { SpeakerFinder.search() }
                }) { Text("Search again") }
            }
            if (onHere != null && !several) PhoneRow("Plays right here", onHere)
            if (adding != null && here.host !in adding) PhoneRow("Plays right here, in step with the others") { onPick(here) }
            if (others.isEmpty()) {
                Text(
                    "No TV on this Wi-Fi yet. Is it on, and the phone on the same Wi-Fi?",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (onGroup != null) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    for ((label, on) in listOf("One screen" to false, "Several screens" to true)) {
                        FilterChip(
                            selected = several == on, shape = CircleShape, label = { Text(label) },
                            onClick = { several = on; prefs.edit().putBoolean("several", on).apply() },
                        )
                    }
                    if (several && seenRows.isNotEmpty()) {
                        val all = seenRows.all { key(it) in ticked }
                        TextButton(onClick = {
                            val keys = seenRows.map(::key).toSet()
                            tick(if (all) ticked - keys else ticked + keys)
                        }) { Text(if (all) "None" else "All") }
                    }
                }
            }
            if (several) dev.nuvioremote.GroupChips(rows.filter { key(it) in ticked }) { g -> tick(g.members.map { key(it) }.toSet()) }
            if (several && onGroup != null) {
                if (stepNote != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                            .clickable { inStep = !inStep; prefs.edit().putBoolean("inStep", inStep).apply() }.padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Watch party: keep them in sync", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(stepNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(12.dp))
                        androidx.compose.material3.Switch(checked = inStep, onCheckedChange = null)
                    }
                }
            }
            for (m in rows) {
                Surface(
                    onClick = {
                        if (several) tick(if (key(m) in ticked) ticked - key(m) else ticked + key(m))
                        else { if (adding == null) rememberTarget(context, m); onPick(m) }
                    },
                    shape = RoundedCornerShape(24.dp),
                    color = if (if (several) key(m) in ticked else m.host == last?.host) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            Icon(if (m.isHere) AppIcons.Phone else if (m.isSpeaker) AppIcons.Speaker else if (m.kind == Party.Kind.Tv) AppIcons.Cast else AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onSurface)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    if (!several && m.host == last?.host) "Last used" else null,
                                    if (m.isHere) "Plays right here" else if (m.isSpeaker) "Google speaker · the sound only" else if (m.screenId != null) "iPad, tablet or PC" else if (m.kind == Party.Kind.Tv) "Smart TV" else "Android TV box",
                                    if (m.host in seen) null else "not seen right now",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (several) androidx.compose.material3.Checkbox(checked = key(m) in ticked, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    }
                }
            }
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            }
            if (several && onGroup != null) {
                val go = seenRows.filter { key(it) in ticked }.takeIf { l -> l.any { !it.isSpeaker } }.orEmpty()
                dev.nuvioremote.GlowButton(
                    when (go.size) { 0 -> if (rows.any { key(it) in ticked }) "Those screens aren't on the Wi-Fi now" else "Tick the screens to play on"; 1 -> "Play on ${go[0].name.ifBlank { go[0].host }}"; else -> "Play on ${go.size} screens" },
                    onClick = { onGroup(go, inStep) }, enabled = go.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** "This phone" among the screens. */
@Composable
internal fun PhoneRow(under: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                Icon(AppIcons.Phone, null, tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("This phone", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(under, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// MARK: Shared bits

@Composable
private fun Field(value: String, onValue: (String) -> Unit, hint: String) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
private fun Empty(text: String, action: String? = null, onAction: () -> Unit = {}) = dev.nuvioremote.Blank(AppIcons.LiveTv, text, action, onAction)

// MARK: Live TV

private const val FAVORITES = "Favorites"
private const val RECENT = "Recent"
private const val ALL = "All channels"

internal enum class Sort(val label: String) { PROVIDER("Provider order"), NAME("Name A–Z"), NUMBER("Channel number") }

/** This phone's Live TV extras: favorites added here, and the channels played lately (newest first). */
internal object LiveLocal {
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
                ScreenBar(if (group != null && q.isEmpty()) group!! else "Live TV", back = if (group != null) ({ group = null }) else null, busy = busy) {
                    if (!busy && remote.account.signedIn) IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload") }
                }
                if (!remote.account.signedIn) {
                    Empty("Your channels come from Nuvio Launcher's setup. Sign in with the Nuvio account your TV uses.", "Sign in") { remote.accountSheet = true }
                    return@Column
                }
                Field(query, { query = it }, "Search channels or groups")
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
        // Now and next from the provider's guide, when it has one.
        var guide by remember(c.key) { mutableStateOf<String?>(null) }
        LaunchedEffect(c.key) {
            val p = LiveTv.nowNext(c)
            val now = System.currentTimeMillis()
            val fmt = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
            val cur = p.firstOrNull { now in it.startMs until it.endMs }
            val next = p.firstOrNull { it.startMs >= (cur?.endMs ?: now) }
            guide = listOfNotNull(
                cur?.let { "Now: ${it.title} (until ${fmt.format(java.util.Date(it.endMs))})" },
                next?.let { "Next: ${it.title} at ${fmt.format(java.util.Date(it.startMs))}" },
            ).joinToString(" · ").ifBlank { null }
        }
        SendToSheet(
            remote, c.name, guide ?: listOf(c.group, c.playlist).distinct().joinToString(" · "),
            "On a box with Nuvio Launcher or Notflix Launcher the channel opens in its Live TV. Anywhere else it plays in the TV's player, passed along by the phone when needed.",
            onDismiss = { picking = null },
            onHere = {
                picking = null
                recent = LiveLocal.played(context, c.key)
                dev.nuvioremote.screen.OnPhone.channel(context, c)
            },
            onGroup = { tvs, _ ->
                picking = null
                recent = LiveLocal.played(context, c.key)
                note = "Sending to ${tvs.size} screens…"
                scope.launch { note = runCatching { Beam.channel(context, c, tvs) }.getOrElse { "Couldn't play it: ${it.message}" } }
            },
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

private const val CONTINUE = "Continue"

/**
 * YouTube: with your account, Continue watching (your history's unfinished videos), Home, History, Watch later,
 * Playlists (opened right here), Subscriptions and Liked; without it, search and YouTube's public shelves.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TubeScreen(remote: Remote, initial: String, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { TubeAccount.init(context) }
    val signedIn = TubeAccount.signedIn
    var query by rememberSaveable(initial) { mutableStateOf(initial) }
    val labels = (if (signedIn) listOf(CONTINUE) + TubeAccount.pages.map { it.second } else emptyList()) + Tube.shelves.map { it.label }
    var shelf by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = shelf?.takeIf { it in labels } ?: labels.first()
    var rows by remember { mutableStateOf<List<TubeAccount.Shelf>?>(null) }
    /** The next part of the page shown (history, a playlist, a feed), when there's more. */
    var moreToken by remember { mutableStateOf<String?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    /** A playlist opened from Playlists: its id and title. */
    var list by remember { mutableStateOf<Pair<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var picking by remember { mutableStateOf<Tube.Video?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var signingIn by remember { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }
    val pasted = Tube.idIn(query)
    BackHandler { if (list != null) list = null else if (query.isNotEmpty()) query = "" else back() }

    LaunchedEffect(query, chosen, list, reload, signedIn) {
        val q = query.trim()
        if (pasted != null) return@LaunchedEffect
        if (q.isNotEmpty()) delay(450)
        busy = true
        problem = null
        moreToken = null
        rows = runCatching {
            val open = list
            val browse = open?.first ?: TubeAccount.pages.firstOrNull { it.second == chosen }?.first
            when {
                q.isNotEmpty() -> listOf(TubeAccount.Shelf("", Tube.search(q), emptyList()))
                chosen == CONTINUE && open == null -> listOf(TubeAccount.Shelf("", TubeAccount.continueWatching(), emptyList()))
                browse != null -> TubeAccount.pageWithMore(browse).let { (shelves, token) -> moreToken = token; shelves }
                else -> listOf(TubeAccount.Shelf("", Tube.shelfOrSearch(chosen), emptyList()))
            }
        }.map { shelves -> shelves.map { sh -> sh.copy(videos = sh.videos.distinctBy { it.id }, playlists = sh.playlists.distinctBy { it.id }) } }
            .onFailure { problem = "YouTube didn't answer: ${it.message ?: it.javaClass.simpleName}" }.getOrNull() ?: rows
        busy = false
    }
    LaunchedEffect(note) { if (note != null) { delay(4_000); note = null } }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                ScreenBar(list?.second ?: "YouTube", back = if (list != null) ({ list = null }) else null, busy = busy) {
                    Box {
                        if (signedIn) {
                            TextButton(onClick = { accountMenu = true }) { Text(TubeAccount.name ?: "Account", maxLines = 1) }
                            androidx.compose.material3.DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Reload") }, onClick = { accountMenu = false; reload++ })
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Sign out of YouTube") }, onClick = { accountMenu = false; TubeAccount.signOut(); shelf = null })
                            }
                        } else TextButton(onClick = { signingIn = true }) { Text("Sign in", fontWeight = FontWeight.Bold) }
                    }
                }
                if (list == null) {
                    Field(query, { query = it }, "Search or paste a link")
                    if (query.isBlank()) Chips(labels, chosen) { shelf = it }
                }
                // A playlist or a search, whole, in nuTube on your TV.
                val open = list
                val toTv = when {
                    remote.smartTv != null || Computers.isComputer(remote.host) || pasted != null -> null
                    open != null -> "Play all in nuTube on ${remote.tvLabel}" to NuTube.playlist(open.first)
                    query.isNotBlank() -> "Show this search in nuTube on ${remote.tvLabel}" to NuTube.search(query)
                    else -> null
                }
                LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (toTv != null) item(key = "nutube") {
                        Surface(
                            onClick = {
                                if (remote.host.isBlank()) remote.tvSheet = true
                                else {
                                    note = "Opening nuTube on ${remote.tvLabel}…"
                                    scope.launch { note = Beam.inNuTube(context, remote.host, toTv.second) ?: "Opened in nuTube on ${remote.tvLabel}" }
                                }
                            },
                            shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(Modifier.width(12.dp))
                                Text(toTv.first, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    if (!signedIn && list == null && query.isBlank()) item {
                        Surface(onClick = { signingIn = true }, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.Tube, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Sign in to YouTube", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Text("Your history, Continue watching, Watch later, playlists and subscriptions here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                                }
                            }
                        }
                    }
                    if (pasted != null) item {
                        val v = Tube.Video(pasted, "https://www.youtube.com/watch?v=$pasted", "YouTube video $pasted", "", "https://i.ytimg.com/vi/$pasted/hqdefault.jpg", 0, false, -1, null)
                        VideoCard(v) { picking = v }
                    }
                    problem?.let { p -> item { Text(p, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) } }
                    if (pasted == null) {
                        val all = rows
                        if (all == null && busy) item { dev.nuvioremote.Blank(AppIcons.Tube, "Loading…") }
                        else if (all != null && all.all { it.videos.isEmpty() && it.playlists.isEmpty() }) item {
                            dev.nuvioremote.Blank(AppIcons.Tube, if (chosen == CONTINUE && query.isBlank() && list == null) "Nothing half-watched in your history." else "Nothing here.")
                        }
                        all.orEmpty().forEachIndexed { si, sh ->
                            if (sh.title.isNotBlank() && (sh.videos.isNotEmpty() || sh.playlists.isNotEmpty())) item(key = "t$si") {
                                Text(sh.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                            }
                            if (sh.playlists.isNotEmpty()) items(sh.playlists, key = { "p$si" + it.id }) { pl ->
                                Surface(onClick = { list = pl.id to pl.title }, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black)) {
                                            if (pl.thumb != null) AsyncImage(pl.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(pl.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            if (pl.line.isNotBlank()) Text(pl.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            items(sh.videos, key = { "v$si" + it.id }) { v -> VideoCard(v) { picking = v } }
                        }
                        moreToken?.let { token ->
                            item(key = "more") {
                                TextButton(
                                    enabled = !loadingMore,
                                    onClick = {
                                        loadingMore = true
                                        scope.launch {
                                            runCatching { TubeAccount.more(token) }.onSuccess { (more, next) ->
                                                // Added to the last row, without repeats (keys must stay unique).
                                                val cur = rows.orEmpty()
                                                val seenV = cur.flatMap { it.videos }.map { it.id }.toSet()
                                                val seenP = cur.flatMap { it.playlists }.map { it.id }.toSet()
                                                val v = more.flatMap { it.videos }.filter { it.id !in seenV }.distinctBy { it.id }
                                                val p = more.flatMap { it.playlists }.filter { it.id !in seenP }.distinctBy { it.id }
                                                rows = if (cur.isEmpty()) listOf(TubeAccount.Shelf("", v, p))
                                                else cur.dropLast(1) + cur.last().let { it.copy(videos = it.videos + v, playlists = it.playlists + p) }
                                                moreToken = next.takeIf { it != token && (v.isNotEmpty() || p.isNotEmpty()) }
                                            }.onFailure { problem = "Couldn't load more: ${it.message}" }
                                            loadingMore = false
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(if (loadingMore) "Loading…" else "Load more") }
                            }
                        }
                    }
                }
            }
            Note(note, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp, start = 16.dp, end = 16.dp))
        }
    }

    if (signingIn) TubeSignIn { signingIn = false; reload++ }

    picking?.let { v ->
        SendToSheet(
            remote, v.title, v.channel,
            "Boxes open it in Nuvio Launcher's nuTube, else SmartTube or YouTube; smart TVs in their own YouTube app. Without either, it plays in the TV's player (YouTube gives up to 720p that way).",
            onDismiss = { picking = null },
            onHere = {
                picking = null
                note = "Getting ${v.title}…"
                scope.launch { note = runCatching { dev.nuvioremote.screen.OnPhone.video(context, v); null }.getOrElse { "Couldn't play it: ${it.message}" } }
            },
            stepNote = "On: every screen plays the same second, up to 720p, with the party's controls. Off: each opens nuTube or its own YouTube app, in full quality, on its own.",
            onGroup = { tvs, together ->
                picking = null
                note = "Sending to ${tvs.size} screens…"
                scope.launch {
                    note = runCatching { Beam.video(context, v, tvs, together) }
                        .onSuccess { if (together) remote.partySheet = true }
                        .getOrElse { "Couldn't play it: ${it.message}" }
                }
            },
        ) { tv ->
            picking = null
            note = "Sending to ${tv.name.ifBlank { tv.host }}…"
            scope.launch {
                note = runCatching { Beam.video(context, v, tv) }.getOrElse { "Couldn't play it: ${it.message}" }
            }
        }
    }
}

/** Signing in like a TV: a code to enter at youtube.com/activate (opened here, the code copied), then it's done. */
@Composable
private fun TubeSignIn(done: () -> Unit) {
    val context = LocalContext.current
    var code by remember { mutableStateOf<TubeAccount.Code?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            val c = TubeAccount.startSignIn()
            code = c
            while (System.currentTimeMillis() < c.expiresAt) {
                delay(c.intervalMs)
                if (TubeAccount.poll(c)) return@LaunchedEffect done()
            }
            problem = "The code expired. Try again."
        } catch (e: Exception) {
            problem = "Couldn't sign in: ${e.message ?: e.javaClass.simpleName}"
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = done,
        title = { Text("Sign in to YouTube") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val c = code
                when {
                    problem != null -> Text(problem!!, color = MaterialTheme.colorScheme.error)
                    c == null -> Text("Getting a code…")
                    else -> {
                        Text("Open ${c.url.removePrefix("https://").removePrefix("www.")}, sign in with your Google account and enter:", style = MaterialTheme.typography.bodyMedium)
                        Text(c.userCode, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text("This page waits and finishes by itself.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            val c = code
            if (c != null && problem == null) TextButton(onClick = {
                val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                clip?.setPrimaryClip(android.content.ClipData.newPlainText("YouTube code", c.userCode))
                runCatching {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(c.url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("Copy code and open") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Close") } },
    )
}

/** The shelf by its label (search when the label isn't a shelf). */
suspend fun Tube.shelfOrSearch(label: String): List<Tube.Video> =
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
                if (v.progress > 0f) {
                    // How far you got, like YouTube's red line.
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f))) {
                        Box(Modifier.fillMaxWidth(v.progress.coerceIn(0f, 1f)).height(4.dp).background(MaterialTheme.colorScheme.primary))
                    }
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
