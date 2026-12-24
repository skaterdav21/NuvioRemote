package dev.nuvioremote.watch

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.BottomRoom
import dev.nuvioremote.Remote
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Notflix's hub colours: glassy dark cards, red LIVE, gold accents. */
private object Hub {
    val Card = Color(0xFF1E212C)
    val CardRaised = Color(0xFF282C3A)
    val Dim = Color(0xFF8B90A0)
    val Live = Color(0xFFE53935)
    val Flash = Color(0xFFFFD54A)
    val Bg = Brush.verticalGradient(listOf(Color(0xFF14161E), Color(0xFF0B0C10)))
}

private const val PREFS = "sports"

private fun savedLeagues(context: Context): List<String> =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("leagues", null)?.split(',')?.filter { it.isNotBlank() }
        ?: listOf("football/nfl", "football/college-football", "basketball/nba", "hockey/nhl", "baseball/mlb", "soccer/eng.1", "soccer/uefa.champions", "soccer/usa.1")

/**
 * The sports hub, read and matched like Nuvio Launcher's and laid out for a phone: a strip of days, what's live on top,
 * then each league. A game says how many of your channels carry it; tap it to play one on any screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SportsScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val followed = remember { mutableStateListOf<String>().apply { addAll(savedLeagues(context)) } }
    var filter by remember { mutableStateOf<String?>(null) }
    /** Days from today: -1 is yesterday. */
    var offset by remember { mutableStateOf(0) }
    /** What's loaded, by day and league: kept, so going back to a day shows it at once. */
    val loaded = remember { mutableStateMapOf<Pair<String, String>, Sports.Loaded>() }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var pickedId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var channels by remember { mutableStateOf<SportsChannels?>(null) }

    LaunchedEffect(remote.account.signedIn) {
        val l = LiveTv.lineup(context, remote.account)
        channels = withContext(Dispatchers.Default) { SportsChannels(l?.channels.orEmpty()) }
    }

    val leagues = Sports.LEAGUES.filter { it.id in followed }
    val day = Sports.day(dayMs(offset))
    LaunchedEffect(reload, offset, followed.toList()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("leagues", followed.joinToString(",")).apply()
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
    val shown = games.filter { filter == null || it.league.id == filter }
    val live = shown.filter { it.state == Sports.State.LIVE }
    val problems = parts.mapNotNull { it.problem }
    var onYours by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    LaunchedEffect(channels, games.map { it.id to it.state }) {
        val c = channels ?: return@LaunchedEffect
        onYours = withContext(Dispatchers.Default) { games.associate { it.id to c.find(it).size } }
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
                    items(leagues, key = { it.id }) { l ->
                        val mine = loaded[day to l.id]?.games.orEmpty()
                        val n = mine.count { it.state == Sports.State.LIVE }
                        HubChip(l.short + when { n > 0 -> " · $n live"; mine.isNotEmpty() -> " · ${mine.size}"; else -> "" }, filter == l.id) { filter = if (filter == l.id) null else l.id }
                    }
                    item { HubChip("+ Leagues", false) { editing = true } }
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
                val rest = shown.filter { it.league.id == l.id && it.state != Sports.State.LIVE }
                if (rest.isEmpty()) continue
                item(key = "h" + l.id) { SectionHead(l.name) }
                items(rest, key = { it.id }) { g -> GameCard(g, onYours[g.id], Modifier.gameSpace()) { pickedId = g.id } }
            }
            item { BottomRoom() }
        }
    }

    games.firstOrNull { it.id == pickedId }?.let { g -> GameSheet(remote, g, channels) { pickedId = null } }

    if (editing) {
        ModalBottomSheet(onDismissRequest = { editing = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
                Text("Leagues you follow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                for ((sport, ls) in Sports.LEAGUES.groupBy { it.sport }) {
                    Text(sport, color = Hub.Dim, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in ls) HubChip(l.name, l.id in followed) {
                            if (l.id in followed) { if (followed.size > 1) { followed.remove(l.id); if (filter == l.id) filter = null } } else followed.add(l.id)
                        }
                    }
                }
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
private fun HubChip(label: String, on: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = on, onClick = onClick, shape = CircleShape,
        label = { Text(label, maxLines = 1, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Hub.Card, labelColor = Color.White,
            selectedContainerColor = Color.White, selectedLabelColor = Color.Black,
        ),
        border = null,
    )
}

@Composable
private fun SectionHead(label: String, live: Boolean = false) {
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (live) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Hub.Live))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
    }
}

private fun startText(ms: Long) = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(Date(ms))

/** The teams and scores on the left, when and where on the right, over a hint of the teams' colours. */
@Composable
private fun GameCard(g: Sports.Game, onYours: Int?, modifier: Modifier, onClick: () -> Unit) {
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
                if ((onYours ?: 0) > 0) Text(if (onYours == 1) "▶ 1 channel" else "▶ $onYours channels", color = Color(0xFF7ED957), fontWeight = FontWeight.Bold, fontSize = 12.sp)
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
private fun Badge(text: String, bg: Color, fg: Color) {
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

/**
 * One game: your channels that carry it, best first, then every screen in the house to play it on. A channel can also be
 * looked up by name, for games the schedule names no network for.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GameSheet(remote: Remote, g: Sports.Game, channels: SportsChannels?, close: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var play by remember { mutableStateOf<LiveTv.Channel?>(null) }
    val name = if (g.away != null && g.home != null) "${g.away.name} at ${g.home.name}" else g.title
    val matches = remember(channels, g.id, g.state) { channels?.find(g, 15).orEmpty() }
    val searched = remember(channels, query) { channels?.search(query).orEmpty() }
    fun tell(s: String) = Toast.makeText(context, s, Toast.LENGTH_LONG).show()

    val c = play
    if (c != null) {
        val app = context.applicationContext
        fun send(tvs: List<dev.nuvioremote.party.Party.Member>) {
            tell("Starting ${c.name}…")
            LiveLocal.played(app, c.key)
            // Goes on after this sheet is closed.
            beaming.launch { runCatching { if (tvs.size == 1) Beam.channel(app, c, tvs[0]) else Beam.channel(app, c, tvs) }.onFailure { Toast.makeText(app, "Couldn't play it: ${it.message}", Toast.LENGTH_LONG).show() } }
            close()
        }
        SendToSheet(
            remote, name, c.name,
            "On a box with Nuvio Launcher or Notflix Launcher the channel opens in its Live TV. Anywhere else it plays in the TV's player.",
            onDismiss = { play = null }, onGroup = { tvs, _ -> send(tvs) },
        ) { send(listOf(it)) }
        return
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GameCard(g, null, Modifier.fillMaxWidth()) {}
            if (g.state == Sports.State.FINAL || g.state == Sports.State.OFF) return@Column
            Text("On your channels", color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
            when {
                channels == null -> Text("Looking through your channels…", color = Hub.Dim)
                channels.size == 0 -> Text("No channels on this phone yet. They come from Nuvio Launcher's Setup Sync: open the Live TV tab once while signed in.", color = Hub.Dim)
                matches.isEmpty() -> Text(
                    if (g.broadcasts.isEmpty()) "None found, and the schedule doesn't say who shows it. Look a channel up below."
                    else "None of yours match ${g.broadcasts.joinToString(", ")}. Look a channel up below.",
                    color = Hub.Dim,
                )
            }
            for (m in matches) ChannelRow(m.channel, m.why) { play = m.channel }
            if (channels != null && channels.size > 0) {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, shape = CircleShape, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Another channel", maxLines = 1) },
                )
                for (x in searched) ChannelRow(x, listOf(x.group, x.playlist).filter { it.isNotBlank() }.distinct().joinToString(" · ")) { play = x }
            }
        }
    }
}

/** Sending a channel goes on when the sheet it was started from is gone. */
private val beaming = CoroutineScope(SupervisorJob() + Dispatchers.Main)

@Composable
private fun ChannelRow(c: LiveTv.Channel, under: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = Hub.Card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 56.dp, height = 36.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                if (c.logo != null) AsyncImage(c.logo, null, Modifier.padding(4.dp).fillMaxSize(), contentScale = ContentScale.Fit)
                else Icon(AppIcons.LiveTv, null, tint = Hub.Dim)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(c.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (under.isNotBlank()) Text(under, color = Hub.Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.PlayArrow, "Play on…", tint = Color.White)
        }
    }
}
