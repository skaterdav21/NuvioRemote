package dev.nuvioremote.watch

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Remote
import kotlinx.coroutines.delay

/**
 * One game: your channels that carry it, best first, then every screen in the house (or this phone) to play it on; and
 * how it's going: the scoring, the numbers and the league's table. [change]: a channel picked or hidden by hand.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GameSheet(remote: Remote, g: Sports.Game, channels: SportsChannels?, fixes: Fixes = Fixes(), change: (Fixes) -> Unit = {}, close: () -> Unit) {
    val context = LocalContext.current
    val guide by GuideStore.guide.collectAsState()
    var query by remember { mutableStateOf("") }
    var play by remember { mutableStateOf<LiveTv.Channel?>(null) }
    var fixing by remember { mutableStateOf<LiveTv.Channel?>(null) }
    val name = GameAlarm.name(g)
    val over = g.state == Sports.State.FINAL || g.state == Sports.State.OFF
    val tabs = buildList {
        if (!over) add(GameTab.Watch)
        if (g.state != Sports.State.OFF) { if (!g.league.event && g.state != Sports.State.PRE) { add(GameTab.Plays); add(GameTab.Stats) } }
        if (Table.has(g.league)) add(GameTab.Table)
    }
    var tab by remember(g.id) { mutableStateOf(tabs.firstOrNull()) }
    if (tab !in tabs) tab = tabs.firstOrNull()

    val found = remember(channels, g.id, g.state, g.startMs, fixes, guide) { channels?.find(g, 20, fixes, guide) }
    /** What the provider says is on those channels: asked once, for the ones the guide said nothing about. */
    var answers by remember(g.id) { mutableStateOf<Map<String, Pair<Int, String>>>(emptyMap()) }
    var asking by remember(g.id) { mutableStateOf(false) }
    LaunchedEffect(g.id, channels) {
        asking = true
        try { found?.let { answers = GuideStore.ask(g, it) } } finally { asking = false }
    }
    val matches = remember(found, answers) { if (channels == null) emptyList() else channels.checked(found.orEmpty(), answers) }
    val searched = remember(channels, query) { channels?.search(query).orEmpty() }

    val c = play
    if (c != null) {
        val app = context.applicationContext
        fun send(tvs: List<dev.nuvioremote.party.Party.Member>) {
            Toast.makeText(context, "Starting ${c.name}…", Toast.LENGTH_LONG).show()
            LiveLocal.played(app, c.key)
            // Goes on after this sheet is closed.
            beaming.launch { runCatching { if (tvs.size == 1) Beam.channel(app, c, tvs[0]) else Beam.channel(app, c, tvs) }.onFailure { Toast.makeText(app, "Couldn't play it: ${it.message}", Toast.LENGTH_LONG).show() } }
            close()
        }
        SendToSheet(
            remote, name, c.name,
            "On a box with Nuvio Launcher or Notflix Launcher the channel opens in its Live TV. Anywhere else it plays in the TV's player.",
            onDismiss = { play = null }, onGroup = { tvs, _ -> send(tvs) },
            // The sheet stays: closed, the picture leaves you where you were, with the next channel a tap away.
            onHere = { LiveLocal.played(app, c.key); play = null; dev.nuvioremote.screen.OnPhone.channel(context, c) },
        ) { send(listOf(it)) }
        return
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GameCard(g, null, Modifier.fillMaxWidth()) {}
            if (g.state == Sports.State.PRE && g.startMs > System.currentTimeMillis()) RemindRow(g)
            if (tabs.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in tabs) HubChip(t.label, tab == t) { tab = t }
            }
            when (tab) {
                GameTab.Watch -> {
                    when {
                        channels == null -> Text("Looking through your channels…", color = Hub.Dim)
                        channels.size == 0 -> Text("No channels on this phone yet. They come from Nuvio Launcher's Setup Sync: open the Live TV tab once while signed in.", color = Hub.Dim)
                        matches.isEmpty() -> Text(
                            if (g.broadcasts.isEmpty()) "None found, and the schedule doesn't say who shows it. Look a channel up below."
                            else "None of yours match ${g.broadcasts.joinToString(", ")}. Look a channel up below.",
                            color = Hub.Dim,
                        )
                    }
                    val (sure, maybe) = matches.partition { it.sure }
                    if (sure.isNotEmpty()) {
                        TabHead(if (g.state == Sports.State.LIVE) "Showing it" else "Will show it")
                        for (m in sure) ChannelRow(m.channel, m.why, sure = true, fix = { fixing = m.channel }) { play = m.channel }
                    }
                    if (maybe.isNotEmpty()) {
                        TabHead(if (asking) "Maybe · checking what's on…" else "Maybe")
                        for (m in maybe) ChannelRow(m.channel, m.why, fix = { fixing = m.channel }) { play = m.channel }
                    }
                    if (channels != null && channels.size > 0) {
                        OutlinedTextField(
                            query, { query = it }, singleLine = true, shape = CircleShape, modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Another channel", maxLines = 1) },
                        )
                        for (x in searched) ChannelRow(x, listOf(x.group, x.playlist).filter { it.isNotBlank() }.distinct().joinToString(" · "), fix = { fixing = x }) { play = x }
                        Text("Wrong channel? Tap the pin on the right one and it's used from now on.", color = Hub.Dim, fontSize = 12.sp)
                    }
                }
                GameTab.Plays, GameTab.Stats -> Info(g, plays = tab == GameTab.Plays)
                GameTab.Table -> Tables(g.league, setOfNotNull(g.away?.id, g.home?.id), only = true)
                null -> {}
            }
        }
    }
    fixing?.let { x -> FixDialog(g, x, fixes, change) { fixing = null } }
}

private enum class GameTab(val label: String) { Watch("Watch"), Plays("Scoring"), Stats("Stats"), Table("Table") }

@Composable
private fun TabHead(text: String) = Text(text, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)

/** Sending a channel goes on when the sheet it was started from is gone. */
private val beaming = CoroutineScope(SupervisorJob() + Dispatchers.Main)

@Composable
internal fun ChannelRow(c: LiveTv.Channel, under: String, sure: Boolean = false, fix: (() -> Unit)? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = Hub.Card, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 52.dp, height = 36.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
                if (c.logo != null) AsyncImage(c.logo, null, Modifier.padding(4.dp).fillMaxSize(), contentScale = ContentScale.Fit)
                else Icon(AppIcons.LiveTv, null, tint = Hub.Dim)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(c.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (under.isNotBlank()) Text(under, color = if (sure) Hub.On else Hub.Dim, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (fix != null) IconButton(onClick = fix) { Icon(AppIcons.Pin, "Use this channel from now on…", Modifier.size(20.dp), tint = Hub.Dim) }
            else Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.PlayArrow, "Play on…", tint = Color.White)
            Spacer(Modifier.width(6.dp))
        }
    }
}

/** Fix Channel: what [c] is the right channel for. Remembered for every game it applies to. */
@Composable
internal fun FixDialog(g: Sports.Game, c: LiveTv.Channel, fixes: Fixes, change: (Fixes) -> Unit, close: () -> Unit) {
    val rows = buildList {
        add("This game" to Fixes.game(g))
        for (s in listOfNotNull(g.away, g.home)) if (s.id.isNotEmpty()) add("Every ${s.name} game" to Fixes.team(g.league.id, s.id))
        for (b in g.broadcasts.filter(SportsChannels::hasChannel).take(4)) add("Every game on $b" to Fixes.network(b))
        if (g.league.event) add("All ${g.league.name}" to Fixes.league(g.league.id))
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        title = { Text("Use ${c.name} for") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for ((label, id) in rows) {
                    val on = fixes.picks[id] == c.key
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            change(fixes.copy(picks = if (on) fixes.picks - id else fixes.picks + (id to c.key), hidden = fixes.hidden - "${g.id}|${c.key}"))
                        }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                        Spacer(Modifier.width(14.dp))
                        Text(label, Modifier.weight(1f))
                    }
                }
                TextButton(onClick = {
                    change(fixes.copy(picks = fixes.picks.filterNot { (k, v) -> k == Fixes.game(g) && v == c.key }, hidden = fixes.hidden + "${g.id}|${c.key}"))
                    close()
                }) { Text("It doesn't show this game") }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

/** Told a quarter of an hour before this game, on or off. Games of a team you follow are on by themselves. */
@Composable
private fun RemindRow(g: Sports.Game) {
    val context = LocalContext.current
    val my = remember { MySports(context) }
    val byTeam = remember(g.id) { my.remindTeams && MySports.isMine(g, my.teams) }
    var on by remember(g.id) { mutableStateOf(if (byTeam) "off:${g.id}" !in my.told else my.reminders.any { it.game == g.id }) }
    val askFirst = rememberNotify()
    Remind(on) {
        on = !on
        if (on) askFirst()
        if (byTeam) my.told = if (on) my.told - "off:${g.id}" else my.told + "off:${g.id}"
        my.reminders = my.reminders.filter { it.game != g.id } + if (on && !byTeam) listOf(GameAlarm.reminder(g)) else emptyList()
        GameAlarm.refresh(context)
    }
}

@Composable
internal fun Remind(on: Boolean, flip: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = flip).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Remind me 15 minutes before", color = Color.White, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        androidx.compose.material3.Switch(on, null)
    }
}

/** Asks for notifications once they're needed (Android 13 and later). */
@Composable
private fun rememberNotify(): () -> Unit {
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    return {
        if (android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

// MARK: How it's going

@Composable
private fun Info(g: Sports.Game, plays: Boolean) {
    var info by remember(g.id) { mutableStateOf<GameInfo?>(null) }
    var problem by remember(g.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(g.id, g.state) {
        while (true) {
            try {
                info = withContext(Dispatchers.IO) { GameInfo.load(g) }
                problem = null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = "ESPN's page for this game didn't load."
            }
            if (g.state != Sports.State.LIVE && problem == null) break
            delay(30_000)
        }
    }
    val i = info
    when {
        i != null -> if (plays) Plays(i, g) else Stats(i, g)
        problem != null -> Text(problem!!, color = Hub.Dim)
        else -> CircularProgressIndicator(Modifier.padding(16.dp).size(28.dp), strokeWidth = 3.dp, color = Hub.Flash)
    }
}

@Composable
internal fun Plays(i: GameInfo, g: Sports.Game) {
    if (i.plays.isEmpty()) return Text(if (g.state == Sports.State.LIVE) "No score yet." else "ESPN has no scoring list for this game.", color = Hub.Dim)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (p in i.plays) Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(listOf(p.team, listOf(p.period, p.clock).filter { it.isNotBlank() }.joinToString(" ")).filter { it.isNotBlank() }.joinToString(" · "), color = Hub.Flash, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(p.text, color = Color.White, fontSize = 14.sp)
            }
            if (p.score.isNotBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(p.score, color = Color.White, fontWeight = FontWeight.Black, fontSize = 16.sp, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
internal fun Stats(i: GameInfo, g: Sports.Game) {
    if (i.stats.isEmpty() && i.leaders.isEmpty()) return Text("No numbers for this game yet.", color = Hub.Dim)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (i.stats.isNotEmpty()) {
            StatRow(g.away?.abbr.orEmpty(), "", g.home?.abbr.orEmpty(), bold = true)
            for (s in i.stats) StatRow(s.away, s.label, s.home)
        }
        for ((what, all) in i.leaders.groupBy { it.what }) {
            Text(what, color = Hub.Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            for (l in all) Text(buildString { append(l.name); if (l.team.isNotBlank()) append(" (${l.team})"); if (l.value.isNotBlank()) append(" · ${l.value}") }, color = Color.White, fontSize = 14.sp)
        }
        i.venue?.let { Text(it, color = Hub.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)) }
    }
}

@Composable
private fun StatRow(a: String, label: String, b: String, bold: Boolean = false) {
    val w = if (bold) FontWeight.Black else FontWeight.SemiBold
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(a, color = Color.White, fontWeight = w, modifier = Modifier.weight(0.3f))
        Text(label, color = Hub.Dim, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(0.4f))
        Text(b, color = Color.White, fontWeight = w, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(0.3f))
    }
}

// MARK: Tables

/** [l]'s tables, the ones with [teams] in them first ([only]: just those, until you ask for the rest). */
@Composable
private fun Tables(l: Sports.League, teams: Set<String>, only: Boolean) {
    var tables by remember(l.id) { mutableStateOf<List<Table>?>(null) }
    var problem by remember(l.id) { mutableStateOf(false) }
    var all by remember(l.id) { mutableStateOf(!only) }
    LaunchedEffect(l.id) {
        try {
            tables = withContext(Dispatchers.IO) { Table.load(l) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = true
        }
    }
    val t = tables
    when {
        problem || t?.isEmpty() == true -> Text("ESPN has no table for ${l.name} right now.", color = Hub.Dim)
        t == null -> CircularProgressIndicator(Modifier.padding(16.dp).size(28.dp), strokeWidth = 3.dp, color = Hub.Flash)
        else -> {
            val (mine, rest) = t.partition { x -> x.rows.any { it.id in teams } }
            for (x in mine + if (all || mine.isEmpty()) rest else emptyList()) TableView(x, teams)
            if (!all && mine.isNotEmpty() && rest.isNotEmpty()) TextButton(onClick = { all = true }) { Text("All of ${l.name}", color = Hub.Flash) }
        }
    }
}

/** Which columns stay when the phone is narrow or its letters are large. */
private val columnsByUse = listOf("Pts", "W", "L", "Pct", "GP", "P", "GD", "GB", "D", "T", "OTL", "Strk")

@Composable
internal fun TableView(t: Table, mine: Set<String>) {
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(t.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val cell = 42.dp * scale
            val room = ((maxWidth - 150.dp * scale.coerceAtMost(1.3f)) / cell).toInt().coerceIn(1, t.columns.size)
            val keep = t.columns.sortedBy { columnsByUse.indexOf(it) }.take(room).toSet()
            val at = t.columns.indices.filter { t.columns[it] in keep }
            Column {
                @Composable
                fun line(rank: String, r: Table.Row?, cells: List<String>) {
                    val on = r != null && r.id in mine
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Color.White.copy(alpha = 0.10f) else Color.Transparent).padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(rank, color = Hub.Dim, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, softWrap = false, modifier = Modifier.width(26.dp * scale))
                        if (r?.logo != null) { AsyncImage(r.logo, null, Modifier.size(20.dp), contentScale = ContentScale.Fit); Spacer(Modifier.width(8.dp)) }
                        Text(r?.name.orEmpty(), color = Color.White, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        for (c in cells) Text(c, color = if (r == null) Hub.Dim else Color.White, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.width(cell))
                        Spacer(Modifier.width(6.dp))
                    }
                }
                line("", null, at.map { t.columns[it] })
                for (r in t.rows) line(r.rank.toString(), r, at.map { r.cells[it] })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TableSheet(l: Sports.League, teams: List<Team>, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(l.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
            Tables(l, teams.filter { Sports.family(it.league) == Sports.family(l.id) }.map { it.id }.toSet(), only = false)
        }
    }
}

// MARK: What you follow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LeagueSheet(followed: List<String>, hidden: Int, unhide: () -> Unit, toggle: (String) -> Unit, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            item {
                Text("Leagues you follow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                OutlinedTextField(query, { query = it }, singleLine = true, shape = CircleShape, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), placeholder = { Text("Search ${Sports.LEAGUES.size} leagues", maxLines = 1) })
            }
            val q = SportsChannels.norm(query).trim()
            val shown = Sports.LEAGUES.filter { l -> q.isEmpty() || (l.words + l.name + l.sport).any { q in SportsChannels.norm(it) } }
            // The ones you have, on top: a list this long hides them.
            val mine = if (q.isEmpty()) shown.filter { it.id in followed } else emptyList()
            for ((sport, ls) in (if (mine.isEmpty()) emptyMap() else mapOf("Following" to mine)) + shown.filter { it !in mine }.groupBy { it.sport }) item(key = sport) {
                Text(sport, color = Hub.Dim, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (l in ls) HubChip(l.name, l.id in followed) { toggle(l.id) } }
            }
            if (shown.isEmpty()) item { Text("No league by that name.", color = Hub.Dim, modifier = Modifier.padding(top = 14.dp)) }
            if (hidden > 0) item { TextButton(onClick = unhide, modifier = Modifier.padding(top = 10.dp)) { Text("Show the $hidden channels you hid from games again", color = Hub.Flash) } }
        }
    }
}

/** My Sports: the teams you follow, and picking more from a league. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TeamsSheet(teams: List<Team>, leagues: List<Sports.League>, change: (List<Team>) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val my = remember { MySports(context) }
    var remind by remember { mutableStateOf(my.remindTeams) }
    val from = leagues.filter { !it.event }
    var league by remember { mutableStateOf(from.firstOrNull { l -> teams.any { it.league == l.id } } ?: from.firstOrNull()) }
    var list by remember { mutableStateOf<List<Team>?>(null) }
    var problem by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val askFirst = rememberNotify()
    LaunchedEffect(league) {
        list = null
        problem = false
        val l = league ?: return@LaunchedEffect
        try {
            list = withContext(Dispatchers.IO) { LeagueTeams.load(l) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = true
        }
    }
    fun flip(t: Team) {
        val on = teams.any { it.key == t.key }
        if (!on && remind) askFirst()
        change(if (on) teams.filter { it.key != t.key } else teams + t)
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Hub.CardRaised) {
        LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("My teams", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                Text(if (teams.isEmpty()) "Their games go first, and you're told before they start." else "Tap a team to stop following it.", color = Hub.Dim, fontSize = 13.sp)
                if (teams.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (t in teams) HubChip(t.name, true) { flip(t) } }
                if (teams.isNotEmpty()) Remind(remind) { remind = !remind; my.remindTeams = remind; if (remind) askFirst(); GameAlarm.changed(context) }
            }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(from, key = { it.id }) { l -> HubChip(l.name, league == l) { league = l; query = "" } } } }
            item { OutlinedTextField(query, { query = it }, singleLine = true, shape = CircleShape, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Find a team", maxLines = 1) }) }
            val all = list
            if (all == null && !problem) item { CircularProgressIndicator(Modifier.padding(16.dp).size(28.dp), strokeWidth = 3.dp, color = Hub.Flash) }
            if (problem || all?.isEmpty() == true) item { Text("ESPN's team list for ${league?.name} didn't load.", color = Hub.Dim) }
            val q = SportsChannels.norm(query).trim()
            items(all.orEmpty().filter { q.isEmpty() || q in SportsChannels.norm(it.name) }, key = { it.key }) { t -> TeamPick(t, teams.any { it.key == t.key }) { flip(t) } }
            item { Text("More leagues to pick from: + Leagues on the Sports page.", color = Hub.Dim, fontSize = 12.sp) }
        }
    }
}

@Composable
internal fun TeamPick(t: Team, on: Boolean, flip: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Hub.Card).clickable(onClick = flip).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (t.logo != null) { AsyncImage(t.logo, null, Modifier.size(28.dp), contentScale = ContentScale.Fit); Spacer(Modifier.width(12.dp)) }
        Text(t.name, color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Icon(AppIcons.Star, if (on) "Following" else "Follow", Modifier.size(22.dp), tint = if (on) Hub.Flash else Color.White.copy(alpha = 0.25f))
    }
}
