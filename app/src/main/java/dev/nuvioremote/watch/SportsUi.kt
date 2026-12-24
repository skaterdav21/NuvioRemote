package dev.nuvioremote.watch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.collectAsState
import dev.nuvioremote.MainActivity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import dev.nuvioremote.BottomRoom
import dev.nuvioremote.Remote
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Notflix's hub colours: glassy dark cards, red LIVE, gold accents. */
internal object Hub {
    val Card = Color(0xFF1E212C)
    val CardRaised = Color(0xFF282C3A)
    val Dim = Color(0xFF8B90A0)
    val Live = Color(0xFFE53935)
    val On = Color(0xFF7ED957)
    val Flash = Color(0xFFFFD54A)
    val Bg = Brush.verticalGradient(listOf(Color(0xFF14161E), Color(0xFF0B0C10)))
}

/**
 * The sports hub, read and matched like Nuvio Launcher's and laid out for a phone: a strip of days, what's live on top,
 * then each league. A game says how many of your channels carry it; tap it to play one on any screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SportsScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val my = remember { MySports(context) }
    val followed = remember { mutableStateListOf<String>().apply { addAll(my.leagues) } }
    var teams by remember { mutableStateOf(my.teams) }
    var fixes by remember { mutableStateOf(my.fixes) }
    /** A league's id, or [MINE]. */
    var filter by remember { mutableStateOf<String?>(null) }
    /** Days from today: -1 is yesterday. */
    var offset by remember { mutableStateOf(0) }
    /** What's loaded, by day and league: kept, so going back to a day shows it at once. */
    val loaded = remember { mutableStateMapOf<Pair<String, String>, Sports.Loaded>() }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var pickedId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var editingTeams by remember { mutableStateOf(false) }
    var tableOf by remember { mutableStateOf<Sports.League?>(null) }
    var channels by remember { mutableStateOf<SportsChannels?>(null) }
    var lineup by remember { mutableStateOf<LiveTv.Lineup?>(null) }
    val guide by GuideStore.guide.collectAsState()
    val guideState by GuideStore.state.collectAsState()
    val nextUp = remember { mutableStateMapOf<String, NextGame.Next>() }

    LaunchedEffect(remote.account.signedIn) {
        val l = LiveTv.lineup(context, remote.account)
        channels = withContext(Dispatchers.Default) { SportsChannels(l?.channels.orEmpty()) }
        lineup = l
        l?.let { GuideStore.refresh(context, it) }
        // Teams and channel picks made on the TV.
        if (remote.account.signedIn) {
            val setup = try { remote.account.liveTvSetup() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            if (setup != null && my.import(setup)) {
                teams = my.teams
                fixes = my.fixes
                my.leagues.filter { it !in followed }.let { followed.addAll(it) }
            }
        }
    }
    LaunchedEffect(Unit) { GameAlarm.refresh(context) }
    LaunchedEffect(teams) {
        // One at a time: a page each, and nothing waits for them.
        for (t in teams) if (t.key !in nextUp) try {
            withContext(Dispatchers.IO) { NextGame.load(t) }?.let { nextUp[t.key] = it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // no page for it: its games still show on their day
        }
    }
    // Opened from a game's reminder.
    LaunchedEffect(MainActivity.pendingGame) {
        MainActivity.pendingGame?.let { offset = 0; pickedId = it; MainActivity.pendingGame = null }
    }

    val leagues = Sports.LEAGUES.filter { it.id in followed }
    val day = Sports.day(dayMs(offset))
    LaunchedEffect(reload, offset, followed.toList()) {
        my.leagues = followed.toList()
        var round = 0
        while (true) {
            val d = Sports.day(dayMs(offset))
            // Every league at first and every 5 minutes; in between only those with something on.
            val now = System.currentTimeMillis()
            val due = if (round % 10 == 0) leagues else leagues.filter { l -> loaded[d to l.id].let { it == null || it.problem != null || it.games.any { g -> Sports.busy(g, now) } } }
            if (due.isNotEmpty()) {
                busy = round == 0
                try {
                    for (got in Sports.load(due, d)) {
                        // A round that fails keeps the games there were.
                        if (got.problem != null && loaded[d to got.league.id]?.games?.isNotEmpty() == true) continue
                        loaded[d to got.league.id] = got
                    }
                } finally {
                    busy = false
                }
            }
            round++
            delay(30_000)
        }
    }

    val parts = leagues.mapNotNull { loaded[day to it.id] }
    val games = parts.flatMap { it.games }.sortedWith(Sports.order)
    val mineToday = games.filter { MySports.isMine(it, teams) }
    val shown = games.filter { filter == null || it.league.id == filter || filter == MINE && it in mineToday }
    // Your teams' games go first, in a section of their own.
    val first = if (filter == null || filter == MINE) mineToday else emptyList()
    val live = shown.filter { it.state == Sports.State.LIVE && it !in first }
    val problems = parts.mapNotNull { it.problem }
    /** By game: how many channels show it, and how many may. */
    var onYours by remember { mutableStateOf<Map<String, Pair<Int, Int>>>(emptyMap()) }
    LaunchedEffect(channels, guide, fixes, games.map { it.id to it.state }) {
        val c = channels ?: return@LaunchedEffect
        val now = guide
        onYours = withContext(Dispatchers.Default) {
            games.associate { g -> g.id to c.find(g, fixes = fixes, guide = now).let { m -> m.count { it.sure } to m.count { !it.sure } } }
        }
    }

    Box(Modifier.fillMaxSize().background(Hub.Bg)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                    Text("Sports", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.weight(1f))
                    if (busy) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 3.dp, color = Hub.Flash)
                    else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload", tint = Color.White) }
                }
            }
            item {
                val days = rememberLazyListState(initialFirstVisibleItemIndex = 1)
                LazyRow(state = days, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items((-1..7).toList()) { o -> DayTile(o, o == offset) { offset = o } }
                }
            }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { HubChip("All", filter == null) { filter = null } }
                    if (teams.isNotEmpty()) item { HubChip("★ My teams" + if (mineToday.isEmpty()) "" else " · ${mineToday.size}", filter == MINE) { filter = if (filter == MINE) null else MINE } }
                    items(leagues, key = { it.id }) { l ->
                        val mine = loaded[day to l.id]?.games.orEmpty()
                        val n = mine.count { it.state == Sports.State.LIVE }
                        HubChip(l.short + when { n > 0 -> " · $n live"; mine.isNotEmpty() -> " · ${mine.size}"; else -> "" }, filter == l.id) { filter = if (filter == l.id) null else l.id }
                    }
                    item { HubChip("+ Leagues", false) { editing = true } }
                    item { HubChip(if (teams.isEmpty()) "+ My teams" else "+ Teams", false) { editingTeams = true } }
                }
            }
            if (problems.isNotEmpty()) item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Text("Couldn't load " + problems.joinToString(", "), color = Color(0xFFFF8A80), fontSize = 12.sp)
                    Text("Trying again by itself.", color = Hub.Dim, fontSize = 12.sp)
                }
            }
            if (parts.any { it.stale }) item {
                Text("ESPN isn't answering for some leagues: their scores may be an hour or two behind.", color = Hub.Dim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            if (channels?.size != 0) item { GuideLine(guideState) { lineup?.let { GuideStore.refresh(context, it, asked = true) } } }
            if (first.isNotEmpty() || (filter == null || filter == MINE) && offset == 0 && teams.any { it.key in nextUp }) {
                item(key = "mine") { SectionHead("My teams") }
                items(first, key = { "m" + it.id }) { g -> GameCard(g, onYours[g.id], Modifier.gameSpace()) { pickedId = g.id } }
                // When the others play next.
                val later = if (offset != 0) emptyList() else teams.filter { t -> t.key in nextUp && first.none { MySports.isMine(it, listOf(t)) } }.sortedBy { nextUp[it.key]?.startMs }
                if (later.isNotEmpty()) item(key = "later") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(later, key = { it.key }) { t ->
                            val n = nextUp.getValue(t.key)
                            NextCard(t, n) { daysTo(n.startMs).let { if (it in -1..7) offset = it } }
                        }
                    }
                }
            }
            if (!busy && parts.size == leagues.size && problems.isEmpty() && shown.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("No games ${dayName(offset).let { if (offset in -1..1) it.lowercase() else "on $it" }}.", color = Color.White, fontWeight = FontWeight.Bold)
                    if (offset < 7) Button(onClick = { offset++ }) { Text("See ${dayName(offset + 1).let { if (offset + 1 in -1..1) it.lowercase() else it }}") }
                }
            }
            if (live.isNotEmpty()) {
                item(key = "live") { SectionHead("Live now", live = true) }
                items(live, key = { "l" + it.id }) { g -> GameCard(g, onYours[g.id], Modifier.gameSpace()) { pickedId = g.id } }
            }
            for (l in leagues) {
                val rest = shown.filter { it.league.id == l.id && it.state != Sports.State.LIVE && it !in first }
                if (rest.isEmpty()) continue
                item(key = "h" + l.id) { SectionHead(l.name, table = if (Table.has(l)) ({ tableOf = l }) else null) }
                items(rest, key = { it.id }) { g -> GameCard(g, onYours[g.id], Modifier.gameSpace()) { pickedId = g.id } }
            }
            item { BottomRoom() }
        }
    }

    games.firstOrNull { it.id == pickedId }?.let { g ->
        GameSheet(remote, g, channels, fixes, { my.fixes = it; fixes = it }) { pickedId = null }
    }
    tableOf?.let { l -> TableSheet(l, teams) { tableOf = null } }
    if (editing) LeagueSheet(
        followed, fixes.hidden.size, { my.fixes = fixes.copy(hidden = emptySet()); fixes = my.fixes },
        toggle = { id -> if (id in followed) { if (followed.size > 1) { followed.remove(id); if (filter == id) filter = null } } else followed.add(id) },
    ) { editing = false }
    if (editingTeams) TeamsSheet(teams, leagues.ifEmpty { Sports.MAIN }, change = { now ->
        // The league comes along, or its games wouldn't be looked up.
        now.map { it.league }.filter { it !in followed }.distinct().let { followed.addAll(it) }
        my.leagues = followed.toList()
        my.teams = now
        teams = now
        if (now.isEmpty() && filter == MINE) filter = null
        GameAlarm.changed(context)
    }) { editingTeams = false }
}

private const val MINE = "mine"

/** Whole days from today to [ms]. */
private fun daysTo(ms: Long): Int {
    fun noon(c: Calendar) = c.apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    return Math.round((noon(Calendar.getInstance().apply { timeInMillis = ms }) - noon(Calendar.getInstance())) / 86_400_000.0).toInt()
}

/** How the guide is doing, when there's something to say. */
@Composable
internal fun GuideLine(s: GuideStore.State, read: () -> Unit) {
    val (text, button) = when (s) {
        GuideStore.State.Reading -> "Reading your TV guide to see what's on each channel…" to null
        GuideStore.State.Waiting -> "Your TV guide waits for Wi-Fi (it can be large). Without it, channels are matched by name." to "Read it now"
        is GuideStore.State.Failed -> "Couldn't read your TV guide (${s.why}). Channels are matched by name." to "Try again"
        else -> return
    }
    Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Hub.Dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
        if (button != null) androidx.compose.material3.TextButton(onClick = read) { Text(button, color = Hub.Flash) }
    }
}

/** A team of yours with no game today: when it plays next. */
@Composable
internal fun NextCard(t: Team, n: NextGame.Next, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = Hub.Card) {
        Row(Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (t.logo != null) { AsyncImage(t.logo, null, Modifier.size(28.dp), contentScale = ContentScale.Fit); Spacer(Modifier.width(10.dp)) }
            Column {
                Text(t.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(n.name + " · " + SimpleDateFormat("EEE MMM d", Locale.getDefault()).format(Date(n.startMs)) + ", " + startText(n.startMs), color = Hub.Dim, fontSize = 11.sp)
            }
        }
    }
}

private fun Modifier.gameSpace() = fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)

/** Noon of a day, [offset] days from today. */
private fun dayMs(offset: Int): Long = Calendar.getInstance().apply {
    add(Calendar.DAY_OF_YEAR, offset); set(Calendar.HOUR_OF_DAY, 12)
}.timeInMillis

private fun dayName(offset: Int) = when (offset) {
    -1 -> "Yesterday"; 0 -> "Today"; 1 -> "Tomorrow"
    else -> SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(dayMs(offset)))
}

@Composable
private fun DayTile(offset: Int, on: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = if (on) Color.White else Hub.Card) {
        Column(Modifier.widthIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val d = Date(dayMs(offset))
            Text(
                if (offset in -1..1) dayName(offset) else SimpleDateFormat("EEE", Locale.getDefault()).format(d),
                color = if (on) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, softWrap = false,
            )
            Text(SimpleDateFormat("MMM d", Locale.getDefault()).format(d), color = if (on) Color.DarkGray else Hub.Dim, fontSize = 11.sp, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
internal fun HubChip(label: String, on: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = on, onClick = onClick, shape = CircleShape,
        label = { Text(label, Modifier.padding(vertical = 4.dp), maxLines = 2, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Hub.Card, labelColor = Color.White,
            selectedContainerColor = Color.White, selectedLabelColor = Color.Black,
        ),
        border = null,
    )
}

@Composable
private fun SectionHead(label: String, live: Boolean = false, table: (() -> Unit)? = null) {
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (live) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Hub.Live))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (table != null) Text("Table", color = Hub.Flash, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.clip(CircleShape).clickable(onClick = table).padding(horizontal = 10.dp, vertical = 6.dp))
    }
}

internal fun startText(ms: Long) = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(ms))

/** The teams and scores on the left, when and where on the right, over a hint of the teams' colours. */
@Composable
internal fun GameCard(g: Sports.Game, onYours: Pair<Int, Int>?, modifier: Modifier, onClick: () -> Unit) {
    val live = g.state == Sports.State.LIVE
    fun tint(s: Sports.Side?) = Color(0xFF000000 or (s?.color ?: 0x1E212C).toLong()).copy(alpha = 0.22f)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = Hub.Card,
        modifier = modifier.border(1.dp, if (live) Hub.Live.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.06f), RoundedCornerShape(18.dp)),
    ) {
        Column(Modifier.background(Brush.horizontalGradient(listOf(tint(g.away), Color.Transparent, tint(g.home)))).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                when (g.state) {
                    Sports.State.LIVE -> { Badge("LIVE", Hub.Live, Color.White); Text(g.status, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                    Sports.State.PRE -> Text(startText(g.startMs), color = Hub.Flash, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Sports.State.FINAL -> Badge(g.status.uppercase().ifBlank { "FINAL" }, Color.White.copy(alpha = 0.12f), Color.White)
                    Sports.State.OFF -> Badge(g.status.uppercase().ifBlank { "POSTPONED" }, Color(0x33FF8A80), Color(0xFFFF8A80))
                }
                if (live) Text(g.league.short, color = Hub.Dim, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                val (sure, maybe) = onYours ?: (0 to 0)
                if (sure > 0) Text(if (sure == 1) "▶ On 1 channel" else "▶ On $sure channels", color = Hub.On, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                else if (maybe > 0) Text("Maybe on $maybe", color = Hub.Dim, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            if (g.away != null && g.home != null) {
                TeamRow(g.away, g.state, lost = g.state == Sports.State.FINAL && g.home.winner)
                TeamRow(g.home, g.state, lost = g.state == Sports.State.FINAL && g.away.winner)
            } else {
                Text(g.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            val foot = listOfNotNull(g.detail.takeIf { live }, g.broadcasts.take(3).joinToString(" · ").ifBlank { null }).joinToString("  ·  ")
            if (foot.isNotBlank() && g.state != Sports.State.FINAL) Text(foot, color = Hub.Dim, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun Badge(text: String, bg: Color, fg: Color) {
    Text(
        text, color = fg, fontWeight = FontWeight.Black, fontSize = 10.sp, letterSpacing = 1.sp, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun TeamRow(s: Sports.Side, state: Sports.State, lost: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
            if (s.logo != null) AsyncImage(s.logo, null, Modifier.size(24.dp), contentScale = ContentScale.Fit)
            else dev.nuvioremote.FitText(s.abbr.take(3), MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.sp), Modifier.padding(horizontal = 3.dp), FontWeight.Bold, Color.White)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, color = if (lost) Hub.Dim else Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (state == Sports.State.PRE && s.record != null) Text(s.record, color = Hub.Dim, fontSize = 11.sp)
        }
        s.score?.let { Text(it, color = if (lost) Hub.Dim else Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp) }
    }
}

