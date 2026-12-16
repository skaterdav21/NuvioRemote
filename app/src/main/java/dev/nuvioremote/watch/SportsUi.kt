package dev.nuvioremote.watch

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.BottomRoom
import dev.nuvioremote.Remote
import dev.nuvioremote.TvKeys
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
 * The sports hub, like Notflix Launcher's: live games first, then what's coming up and today's finals, for the leagues
 * you follow. Tap a game to watch it on a TV: Notflix plays the channel carrying it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SportsScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val followed = remember { mutableStateListOf<String>().apply { addAll(savedLeagues(context)) } }
    var filter by remember { mutableStateOf<String?>(null) }
    var games by remember { mutableStateOf<List<Sports.Game>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var picked by remember { mutableStateOf<Sports.Game?>(null) }
    var editing by remember { mutableStateOf(false) }

    LaunchedEffect(reload, followed.toList()) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("leagues", followed.joinToString(",")).apply()
        while (true) {
            val leagues = Sports.LEAGUES.filter { it.id in followed }
            val got = runCatching { Sports.load(leagues) }
            got.onSuccess { games = it; problem = null }.onFailure { problem = "Couldn't load games: ${it.message}" }
            // Scores move while something is live; otherwise a refresh every few minutes is plenty.
            delay(if (games.orEmpty().any { it.state == Sports.State.LIVE }) 30_000 else 300_000)
        }
    }

    val shown = games.orEmpty().filter { filter == null || it.league.id == filter }
    val live = shown.filter { it.state == Sports.State.LIVE }
    val next = shown.filter { it.state == Sports.State.PRE }
    val done = shown.filter { it.state == Sports.State.FINAL || it.state == Sports.State.OFF }

    Box(Modifier.fillMaxSize().background(Hub.Bg)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                    Text("Sports", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.weight(1f))
                    if (games == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp, color = Hub.Flash)
                    else IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, "Reload", tint = Color.White) }
                }
            }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { HubChip("All", filter == null) { filter = null } }
                    items(Sports.LEAGUES.filter { it.id in followed }, key = { it.id }) { l ->
                        val n = games.orEmpty().count { it.league.id == l.id && it.state == Sports.State.LIVE }
                        HubChip(l.short + if (n > 0) " · $n live" else "", filter == l.id) { filter = if (filter == l.id) null else l.id }
                    }
                    item { HubChip("+ Leagues", false) { editing = true } }
                }
            }
            problem?.let { p -> item { Text(p, color = Hub.Live, modifier = Modifier.padding(20.dp)) } }
            if (games != null && shown.isEmpty()) item {
                Text("No games in the next couple of days for these leagues.", color = Hub.Dim, modifier = Modifier.padding(24.dp))
            }
            if (live.isNotEmpty()) {
                item { SectionHead("Live now", live = true) }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(live, key = { it.id }) { g -> GameCard(g, Modifier.width(300.dp)) { picked = g } }
                    }
                }
            }
            for ((label, list) in groupByDay(next)) {
                item(key = "h-$label") { SectionHead(label) }
                items(list, key = { it.id }) { g -> GameCard(g, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) { picked = g } }
            }
            if (done.isNotEmpty()) {
                item { SectionHead("Final") }
                items(done, key = { it.id }) { g -> GameCard(g, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) { picked = g } }
            }
            item { BottomRoom() }
        }
    }

    picked?.let { g -> WatchSheet(remote, g) { picked = null } }

    if (editing) {
        ModalBottomSheet(onDismissRequest = { editing = false }, containerColor = Hub.CardRaised) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
                Text("Leagues you follow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.height(10.dp))
                for ((sport, ls) in Sports.LEAGUES.groupBy { it.sport }) {
                    Text(sport, color = Hub.Dim, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(ls, key = { it.id }) { l ->
                                HubChip(l.name, l.id in followed) {
                                    if (l.id in followed) { if (followed.size > 1) followed.remove(l.id) } else followed.add(l.id)
                                }
                            }
                        }
                    }
                }
            }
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

private fun groupByDay(games: List<Sports.Game>): List<Pair<String, List<Sports.Game>>> {
    val cal = Calendar.getInstance()
    fun key(ms: Long): Int { cal.timeInMillis = ms; return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR) }
    val today = key(System.currentTimeMillis())
    val tomorrow = key(System.currentTimeMillis() + 86_400_000L)
    return games.groupBy { key(it.startMs) }.toList().sortedBy { it.first }.map { (k, list) ->
        val label = when (k) {
            today -> "Today"
            tomorrow -> "Tomorrow"
            else -> SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date(list.first().startMs))
        }
        label to list
    }
}

private fun startText(ms: Long) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ms))

@Composable
private fun GameCard(g: Sports.Game, modifier: Modifier, onClick: () -> Unit) {
    val live = g.state == Sports.State.LIVE
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = Hub.Card,
        modifier = modifier.border(1.dp, if (live) Hub.Live.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.06f), RoundedCornerShape(18.dp)),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(g.league.short, color = Hub.Dim, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.sp)
                Spacer(Modifier.weight(1f))
                when (g.state) {
                    Sports.State.LIVE -> Badge("LIVE", Hub.Live, Color.White)
                    Sports.State.PRE -> Text(startText(g.startMs), color = Hub.Flash, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Sports.State.FINAL -> Badge(g.status.uppercase(), Color.White.copy(alpha = 0.12f), Color.White)
                    Sports.State.OFF -> Badge(g.status.uppercase().ifBlank { "POSTPONED" }, Color(0x33FF8A80), Color(0xFFFF8A80))
                }
            }
            if (g.away != null && g.home != null) {
                TeamRow(g.away, g.state, lost = g.state == Sports.State.FINAL && g.home.winner)
                TeamRow(g.home, g.state, lost = g.state == Sports.State.FINAL && g.away.winner)
            } else {
                Text(g.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val foot = listOfNotNull(
                g.status.takeIf { live && it.isNotBlank() },
                g.detail.takeIf { live },
                g.broadcasts.take(3).joinToString(" · ").ifBlank { null },
            ).joinToString("  ·  ")
            if (foot.isNotBlank()) Text(foot, color = Hub.Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            else Text(s.abbr.take(3), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, color = if (lost) Hub.Dim else Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (state == Sports.State.PRE && s.record != null) Text(s.record, color = Hub.Dim, fontSize = 11.sp)
        }
        s.score?.let { Text(it, color = if (lost) Hub.Dim else Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp) }
    }
}

/** Which TV to watch on. Live and upcoming games play the channel; a final one opens the hub at the game. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchSheet(remote: Remote, g: Sports.Game, close: () -> Unit) {
    val context = LocalContext.current
    val boxes = remote.tvs.filter { it.ready }.map { it.host to it.name }.let { found ->
        val mine = remote.host.trim().takeIf { it.isNotEmpty() && !Computers.isComputer(it) }?.let { it to remote.tvName.ifBlank { it } }
        (listOfNotNull(mine) + found).distinctBy { it.first }
    }
    var host by remember { mutableStateOf(boxes.firstOrNull()?.first.orEmpty()) }
    var sending by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GameCard(g, Modifier.fillMaxWidth()) {}
            if (boxes.isEmpty()) {
                Text("No TV box on this Wi-Fi lets this phone in yet. Pick your TV on Home first.", color = Hub.Dim)
                return@Column
            }
            Text("Watch on", color = Hub.Dim, style = MaterialTheme.typography.labelLarge)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(boxes, key = { it.first }) { (h, n) ->
                    FilterChip(
                        selected = h == host, onClick = { host = h }, shape = CircleShape,
                        leadingIcon = { Icon(AppIcons.Tv, null, Modifier.size(18.dp)) },
                        label = { Text(n.ifBlank { h }, maxLines = 1) },
                    )
                }
            }
            Button(
                enabled = host.isNotBlank() && !sending,
                onClick = {
                    sending = true
                    TvKeys.openLink(context, host, g.link) { why ->
                        sending = false
                        Toast.makeText(context, why ?: if (g.state == Sports.State.FINAL) "Opened in the hub on the TV." else "Starting on the TV…", Toast.LENGTH_SHORT).show()
                        if (why == null) close()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                if (sending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (g.state == Sports.State.FINAL) "Open on TV" else "Watch on TV", fontWeight = FontWeight.Bold)
                }
            }
            Text(
                "Needs Notflix Launcher with Live TV channels on that box. It plays the channel carrying the game, or opens its sports hub at the game.",
                color = Hub.Dim, fontSize = 12.sp,
            )
        }
    }
}
