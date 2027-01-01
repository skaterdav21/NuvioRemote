package dev.nuvioremote

import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import dev.nuvioremote.addons.AddonClient
import dev.nuvioremote.addons.AddonParse
import dev.nuvioremote.addons.Source
import dev.nuvioremote.addons.SourceMatch
import dev.nuvioremote.party.DlnaFinder
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import dev.nuvioremote.party.Party
import dev.nuvioremote.screen.HereScreen
import dev.nuvioremote.screen.HereScreen.isHere
import dev.nuvioremote.party.Power
import dev.nuvioremote.speaker.SpeakerFinder
import dev.nuvioremote.party.PartyCheck
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import dev.nuvioremote.sync.Sync
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A title waiting for its source, to start (or move) the watch party. */
data class PartyPick(
    val item: Meta.Item,
    val season: Int,
    val episode: Int,
    val details: Meta.Details?,
    /** Casting to this one TV instead of a party. */
    val castTo: Party.Member? = null,
    /** Where to start (moving what plays from one TV to another); 0 = Continue watching's spot, or the start. */
    val startMs: Long = 0L,
    /** Opened to pick by hand ("Other source"): never auto-picked. */
    val manual: Boolean = false,
    /** [castTo] joins what's already playing, rather than taking it over. */
    val joining: Boolean = false,
    /** ... on this TV, in Nuvio, with no party on yet. */
    val from: dev.nuvioremote.party.Watching.OnTv? = null,
)

private const val AUTO_PICK_SECONDS = 3

private val Good = Color(0xFF4ADE80)
private val Amber = Color(0xFFFBBF24)

@Composable
private fun toneColor(t: Party.Tone): Color = when (t) {
    Party.Tone.Good -> Good
    Party.Tone.Busy -> MaterialTheme.colorScheme.primary
    Party.Tone.Wait -> Amber
    Party.Tone.Bad -> MaterialTheme.colorScheme.error
}

// MARK: Party sheet

/**
 * The watch party: which TVs, party mode on or off, and while one runs, what's on, where, and how each TV is doing
 * (in sync, lining up, waiting for a source…), with play/pause and ±10 s for all of them.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PartySheet(remote: Remote, party: Party.View) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { remote.partySheet = false },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(GlowBrush),
                    contentAlignment = Alignment.Center,
                ) { Icon(AppIcons.Party, null, tint = Color.White) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (party.castingTo != null) "Casting" else "Watch party",
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        party.message ?: party.castingTo?.takeIf { party.phase == Party.Phase.Playing }?.let { "To $it" } ?: party.summary,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (party.active) TextButton(onClick = { Party.stopAll() }) { Text(if (party.castingTo != null) "Stop" else "Stop all", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error) }
            }

            if (!party.active) {
                // A TV already playing something in Nuvio: start the party from there.
                val onTvs by dev.nuvioremote.party.Watching.state.collectAsState()
                for (on in onTvs) PlayingNowCard(remote, on, party, open = null)
            }

            if (party.active) {
                party.media?.let { NowPlaying(remote, it, party) }
                SoundCard(party) { to -> party.media?.let { remote.addToParty(it, to) } }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val context = LocalContext.current
                    for (tv in party.tvs) TvStatusRow(
                        tv, open = if (tv.host == HereScreen.HOST && tv.tone != Party.Tone.Bad) ({ remote.partySheet = false; dev.nuvioremote.screen.PartyScreenActivity.openHere(context) }) else null,
                    ) { Party.removeTv(tv.host, stop = true) }
                    val m = party.media
                    if (m != null && party.tvs.none { it.host == HereScreen.HOST && it.tone != Party.Tone.Bad }) {
                        dev.nuvioremote.watch.PhoneRow("Join in here, in step with the others") {
                            remote.partySheet = false
                            remote.addToParty(m, HereScreen.member(context))
                        }
                    }
                    TextButton(onClick = { Party.end() }) { Text(if (party.castingTo != null) "Let go: it plays on by itself" else "Let go: end the party, screens play on") }
                }
                if (party.canStartNow) {
                    GlowButton(
                        "Start with the TVs that are ready", onClick = { Party.startNow() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (party.active) Expander("Change the screens", "Groups, and every TV on the Wi-Fi") {
                Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GroupChips(party.playingOn) { Party.useGroup(it) }
                    PartyTvPicker(remote, party)
                }
            } else {
                Text("Pick the screens", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                GroupChips(party.members) { Party.useGroup(it) }
                PartyTvPicker(remote, party)
                val enough = party.members.size >= 2
                Group(null) {
                    SwitchRow(
                        "Party mode", if (enough) "Play buttons start on all of these, together" else "Pick at least two screens first",
                        party.on, { Party.setArmed(it) }, enabled = enough,
                    )
                }
            }
            Expander("Options", "Episodes, loading, sources, checks") { PartyOptions(remote, party) }
            if (!party.active) ThisDeviceRow()
            Expander("How it works") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (line in listOf(
                        "Pick a source on the phone and every screen plays it. They're held as they start, lined up, then kept within a fraction of a second.",
                        "Pause, play or skip on any TV's own remote and the others follow. It keeps going with the phone in your pocket.",
                        "On TV boxes it opens in Nuvio itself when you're signed in here and there: the phone invites the box and presses OK for you, so leave its remote alone until it plays.",
                        "If Nuvio doesn't come in, Just Player plays it, so keep that installed. If no screen can open the source, the next most similar one is tried.",
                    )) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** What's set once: how a party deals with episodes and slow TVs, where sources come from, and what to look at when it won't. */
@Composable
internal fun PartyOptions(remote: Remote, party: Party.View) {
    var inNuvio by remember { mutableStateOf(Party.nuvioOnBoxes) }
    Column {
        if (!party.fromCast) NextModePicker(party.nextMode)
        SwitchRow("Wait for a TV that's loading", "The others pause at the same spot, and all go on together", party.waitForLoading, { Party.setWaitForLoading(it) })
        SwitchRow("Play in Nuvio on TV boxes", "Off: straight to Just Player, which starts sooner", inNuvio, { inNuvio = it; Party.nuvioOnBoxes = it })
        LinkRow(AppIcons.Link, "Addons for sources", if (remote.addons.isEmpty()) "None yet: add yours to pick sources on the phone" else remote.addons.joinToString(", ") { it.name }) { remote.addonsSheet = true }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { PartyCheckSection(party) }
    }
}

/** A spare phone or tablet joins another phone's party: it plays the video itself. */
@Composable
private fun ThisDeviceRow() {
    val context = LocalContext.current
    Surface(
        onClick = { dev.nuvioremote.screen.PartyScreenActivity.open(context) },
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Party, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Use this device as a screen", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "For a spare tablet or phone: another phone runs the party, and the video plays here with the TVs",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * "Check the TVs": each party TV plays a short test video in its link player and takes pause, seek and speed, and
 * the step that fails is shown. "Copy party log" puts the log of the last party and checks on the clipboard.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PartyCheckSection(party: Party.View) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val results = remember { androidx.compose.runtime.mutableStateMapOf<String, List<PartyCheck.Line>>() }
    var running by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val canCheck = party.members.any { !it.isHere && !it.isSpeaker } && !party.active && !running

    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Surface(
            onClick = {
                running = true
                results.clear()
                scope.launch {
                    party.members.filterNot { it.isHere || it.isSpeaker }.map { m ->
                        async { PartyCheck.run(context, m) { lines -> results[m.host] = lines } }
                    }.awaitAll()
                    running = false
                }
            },
            enabled = canCheck,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.alpha(if (canCheck || running) 1f else 0.5f),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (running) LoadingIndicator(Modifier.size(20.dp)) else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (running) "Checking…" else "Check the TVs", style = MaterialTheme.typography.labelLarge)
            }
        }
        TextButton(onClick = {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Party log", Party.logText().ifEmpty { "(empty)" }))
            copied = true
        }) { Text(if (copied) "Log copied" else "Copy party log") }
    }
    if (results.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (m in party.members) {
                val lines = results[m.host] ?: continue
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    for (l in lines) {
                        val (mark, color) = when (l.result) {
                            PartyCheck.Result.Ok -> "✓" to Color(0xFF4ADE80)
                            PartyCheck.Result.Warn -> "!" to Color(0xFFFBBF24)
                            PartyCheck.Result.Fail -> "✕" to MaterialTheme.colorScheme.error
                            PartyCheck.Result.Running -> "…" to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row {
                            Text(mark, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp))
                            Text(l.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** What's on: art, title, the source, a progress bar, and the controls for every TV at once. */
@Composable
private fun NowPlaying(remote: Remote, m: Party.Media, party: Party.View) {
    var changing by remember { mutableStateOf(false) }
    // Also while it starts: a source that won't open is when it's wanted most.
    val changeSource: @Composable () -> Unit = {
        if (m.item.id.startsWith("tt")) TextButton(onClick = { changing = true }) {
            Icon(AppIcons.Link, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Change source")
        }
    }
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (m.item.poster != null) {
                    AsyncImage(
                        m.item.poster, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(48.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(m.item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(m.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        m.source?.let { "${it.label} · ${it.addon}" } ?: "Source picked in Nuvio on each TV",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (party.phase == Party.Phase.Playing) {
                // Drag along it to move every TV to that time.
                val now = rememberNow(running = !party.paused)
                ScrubBar(party.positionAt(now), party.durationMs, onSeek = { Party.seekTo(it) })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { Party.seekBy(-RemoteService.SEEK_STEP_MS) }) { Icon(AppIcons.FastRewind, "Back 10 seconds") }
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(GlowBrush).clickable { Party.togglePause() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (party.paused) Icons.Rounded.PlayArrow else AppIcons.Pause,
                            if (party.paused) "Play on every TV" else "Pause every TV",
                            Modifier.size(32.dp), tint = Color.White,
                        )
                    }
                    IconButton(onClick = { Party.seekBy(RemoteService.SEEK_STEP_MS) }) { Icon(AppIcons.FastForward, "Ahead 10 seconds") }
                }
                UpNextRow(remote, party)
                if (party.fromCast && party.canQueueNext) BingeSwitch(party)
                AddDevice(remote, m, party)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { Party.resync() }) {
                        Icon(AppIcons.Sync, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Line up again")
                    }
                    NextEpisodeButton(remote, m)
                    changeSource()
                }
            }
            if (party.phase != Party.Phase.Playing) changeSource()
            if (changing) ChangeSourceSheet(m, close = { changing = false }) { s, more -> changing = false; Party.changeSource(s, more) }
        }
    }
}

/** Another screen joins what's on, at the same spot: a TV, a box, or an iPad, tablet or PC with its party screen open. */
@Composable
private fun AddDevice(remote: Remote, m: Party.Media, party: Party.View) {
    var picking by remember { mutableStateOf(false) }
    Surface(
        onClick = { picking = true },
        shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(12.dp))
            Text("Add a device", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
    // One that failed can be tried again; the rest are in already.
    if (picking) dev.nuvioremote.watch.SendToSheet(
        remote, m.item.name, "It joins at the same spot. Nothing stops on the others.", ADD_NOTE,
        onDismiss = { picking = false }, adding = party.tvs.filter { it.tone != Party.Tone.Bad }.map { it.host }.toSet(),
    ) { to -> picking = false; remote.addToParty(m, to) }
}

private const val ADD_NOTE = "On an iPad, tablet or PC, open Nuvio Remote's watch party screen first, then Search again."

/** Casting a series: keep going, or offer the next episode when one ends. */
@Composable
private fun BingeSwitch(party: Party.View) = SwitchRow(
    "Binge mode",
    if (party.binge) "The next episode plays by itself when this one ends" else "The next episode is offered when this one ends",
    party.binge, { Party.setBinge(it) },
)

/** For a series: the next episode, through the source sheet (a new source for the new episode). */
@Composable
private fun NextEpisodeButton(remote: Remote, m: Party.Media) {
    if (!m.item.series) return
    var next by remember(m) { mutableStateOf<Pair<Meta.Episode, Meta.Details>?>(null) }
    LaunchedEffect(m) {
        val d = Meta.details(m.item.id, true) ?: return@LaunchedEffect
        next = d.after(m.season, m.episode)?.let { it to d }
    }
    val (ep, d) = next ?: return
    TextButton(onClick = {
        remote.partySheet = false
        // Casting: on the same TV, not the party's.
        val cast = Party.view.value.castTarget
        remote.partyPick = PartyPick(m.item, ep.season, ep.episode, d, castTo = cast)
    }) {
        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Next · S${ep.season} E${ep.episode}")
    }
}

@Composable
private fun TvStatusRow(tv: Party.TvView, open: (() -> Unit)? = null, stop: () -> Unit) {
    Row(if (open == null) Modifier else Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = open), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(toneColor(tv.tone)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                tv.name + if (tv.player.isNotEmpty()) " · ${tv.player}" else "",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(tv.status, tv.detail).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = if (tv.tone == Party.Tone.Bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = stop) {
            Icon(painterResource(R.drawable.ic_n_stop), "Stop ${tv.name}", Modifier.size(24.dp), tint = MaterialTheme.colorScheme.error)
        }
    }
}

/** The TVs on the Wi-Fi (and those picked before that aren't seen now), each with a tick. */
@Composable
private fun PartyTvPicker(remote: Remote, party: Party.View) {
    val picked = party.members.map { it.host }.toSet()
    // Android TV boxes (ADB), then smart TVs' own players (DLNA: LG and others), then picked TVs not seen now.
    LaunchedEffect(Unit) { if (!party.active) DlnaFinder.search() }
    LaunchedEffect(Unit) { SpeakerFinder.search() }
    val boxes = remote.tvs.filter { it.ready }
    val players = DlnaFinder.renderers.filter { r -> boxes.none { it.host == r.host } }
    val found = boxes.map { Party.Member(it.host, it.name) } +
        players.map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) } + SpeakerFinder.found.map { it.member }
    val here = HereScreen.member(LocalContext.current)
    val others = found + party.members.filter { m -> !m.isHere && found.none { it.host == m.host } }
    val rows = listOf(here) + others
    val scope = rememberCoroutineScope()
    // Smart TVs: how the search went, and a way to look again (a TV just turned on).
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                DlnaFinder.searching -> "Looking for smart TVs, iPads and tablets…"
                players.isEmpty() -> "No smart TVs or tablets found (turn the TVs on; open the watch party screen on iPads and tablets)"
                else -> listOfNotNull(
                    players.count { !it.isOwn }.takeIf { it > 0 }?.let { "$it smart TV player${if (it == 1) "" else "s"}" },
                    players.count { it.isOwn }.takeIf { it > 0 }?.let { "$it iPad${if (it == 1) "" else "s"} or tablet${if (it == 1) "" else "s"}" },
                ).joinToString(" and ") + " found"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
    // Learn the smart TVs' network addresses (for turning them on later) through a box, while they're on.
    val boxHosts = boxes.map { it.host }
    val playerHosts = players.filter { !it.isOwn }.map { it.host }
    LaunchedEffect(boxHosts, playerHosts) { Power.learn(playerHosts, boxHosts) }
    var waking by remember { mutableStateOf(false) }
    var macFor by remember { mutableStateOf<Party.Member?>(null) }
    var powerNote by remember { mutableStateOf<String?>(null) }
    val tvs = party.members.filterNot { it.isHere || it.isSpeaker }
    powerNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.FilledTonalButton(onClick = { scope.launch { DlnaFinder.search() }; scope.launch { SpeakerFinder.search() }; remote.searchTvs() }, enabled = !DlnaFinder.searching) {
            Icon(AppIcons.Sync, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Search again")
        }
        if (tvs.isNotEmpty()) {
            androidx.compose.material3.FilledTonalButton(
                onClick = {
                    waking = true
                    scope.launch {
                        val sent = Power.wakeAll(tvs)
                        val missing = tvs.filter { sent[it.host] != true }
                        powerNote = if (missing.isEmpty()) "Turning on… (smart TVs take about 15 s)"
                        else "Couldn't wake: " + missing.joinToString { it.name.ifBlank { it.host } }
                        kotlinx.coroutines.delay(15_000)
                        DlnaFinder.search()
                        remote.searchTvs()
                        waking = false
                    }
                },
                enabled = !waking,
            ) {
                Icon(AppIcons.Power, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (waking) "Turning on…" else "Turn all on")
            }
        }
    }
    macFor?.let { m -> MacDialog(m, onDone = { macFor = null }) }
    if (others.isEmpty()) {
        Text(
            if (remote.lookingForTvs || DlnaFinder.searching) "Looking for TVs on your Wi-Fi…"
            else "No TVs found on this Wi-Fi: Android TV boxes need USB debugging on, smart TVs need to be on.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (m in rows) {
            val on = m.host in picked
            val seen = m.isHere || found.any { it.host == m.host }
            val renderer = DlnaFinder.renderers.firstOrNull { it.host == m.host }
            Surface(
                onClick = {
                    val list = if (on) party.members.filter { it.host != m.host } else party.members + m
                    Party.setMembers(list)
                },
                shape = RoundedCornerShape(20.dp),
                color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = on, onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary),
                    )
                    Spacer(Modifier.width(10.dp))
                    Icon(if (m.isHere) AppIcons.Phone else if (m.isSpeaker) AppIcons.Speaker else AppIcons.Tv, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (m.isHere) "Plays right here, in step with the others"
                            else if (m.isSpeaker) "Google speaker: plays the sound" + if (seen) "" else " · not seen right now"
                            else listOfNotNull(
                                if (m.screenId != null) {
                                    renderer?.model ?: "Tablet"
                                } else if (m.kind == Party.Kind.Tv) {
                                    "Smart TV" + (renderer?.let { r -> " · ${r.manufacturer.ifBlank { "DLNA" }}" } ?: "")
                                } else {
                                    null
                                },
                                if (m.kind == Party.Kind.Box) "Android TV box" else null,
                                if (seen) null else if (m.screenId != null) "open its watch party screen" else "not seen right now",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Power: a box wakes over ADB; a smart TV over Wake-on-LAN once its address is known.
                    if (m.screenId == null && !m.isSpeaker) IconButton(onClick = {
                        if (m.kind == Party.Kind.Tv && Power.mac(m.host) == null) {
                            macFor = m
                        } else {
                            scope.launch {
                                val ok = if (m.kind == Party.Kind.Tv) Power.wakeTv(m.host) else Power.wakeBox(m.host)
                                powerNote = (m.name.ifBlank { m.host }) + if (ok) ": turning on…" else ": couldn't reach it"
                                if (ok && m.kind == Party.Kind.Tv) {
                                    Power.waitForTv(m.host, 30_000)
                                    powerNote = (m.name.ifBlank { m.host }) +
                                        if (DlnaFinder.renderers.any { it.host == m.host }) ": on" else ": no answer yet (is Turn on via Wi-Fi on?)"
                                }
                            }
                        }
                    }) {
                        Icon(AppIcons.Power, "Turn on", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** A smart TV's network (MAC) address, for turning it on, when no box could look it up. */
@Composable
private fun MacDialog(m: Party.Member, onDone: () -> Unit) {
    var text by remember { mutableStateOf(Power.mac(m.host).orEmpty()) }
    val valid = Power.normalize(text) != null
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Turn on ${m.name.ifBlank { m.host }}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The phone wakes a smart TV with its network (MAC) address. It's usually learned on its own through " +
                        "one of your Android TV boxes while the TV is on. To type it: on the TV, Settings > General > " +
                        "About This TV (or Network > Wi-Fi > Advanced), \"Wi-Fi MAC address\" (wired: \"Ethernet MAC\"). " +
                        "Also turn on \"Turn on via Wi-Fi\" / \"Mobile TV On\".",
                    style = MaterialTheme.typography.bodySmall,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    label = { Text("MAC address") }, placeholder = { Text("A0:B1:C2:D3:E4:F5") },
                    isError = text.isNotBlank() && !valid,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { Power.setMac(m.host, text); onDone() }, enabled = valid) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

// MARK: Party bar

/** While a party runs: what's on and how the TVs are doing, play/pause, tap for the party sheet. */
@Composable
fun PartyBar(party: Party.View, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val m = party.media ?: return
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shadowElevation = 12.dp,
        modifier = modifier.fillMaxWidth().glowBorder(32.dp, active = party.phase == Party.Phase.Starting, idleAlpha = 0.7f),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(GlowBrush), contentAlignment = Alignment.Center) {
                if (m.item.poster != null) AsyncImage(m.item.poster, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                else Icon(AppIcons.Party, null, tint = Color.White)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    party.message ?: listOfNotNull(
                        party.summary,
                        Sync.time(party.positionMs).takeIf { party.phase == Party.Phase.Playing },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (party.phase == Party.Phase.Playing) {
                IconButton(onClick = { Party.togglePause() }) {
                    Icon(if (party.paused) Icons.Rounded.PlayArrow else AppIcons.Pause, if (party.paused) "Play" else "Pause")
                }
            } else {
                IconButton(onClick = onOpen) { Icon(AppIcons.Party, "Watch party") }
            }
        }
    }
}

// MARK: Sources

/**
 * Picking the source for the party: Nuvio's own picker on each TV, or one of the links your addons offer, which then
 * plays on every TV.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SourcesSheet(remote: Remote, pick: PartyPick, party: Party.View) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val type = if (pick.item.series) "series" else "movie"
    val videoId = Title(pick.item.id, pick.item.name, pick.item.series, pick.season, pick.episode).videoId
    val answers = remember(pick, remote.addons) { mutableStateListOf<AddonClient.Answer>() }
    val asking = remote.addons.filter { it.serves(type, videoId) }
    LaunchedEffect(pick, remote.addons) {
        answers.clear()
        for (a in asking) launch { answers += AddonClient.streams(a, type, videoId) }
    }
    val loading = answers.size < asking.size
    val sources = asking.flatMap { a -> answers.firstOrNull { it.addon == a }?.sources.orEmpty() }
        .sortedBy { !it.playable }
    val cast = pick.castTo
    val phone = cast?.host == dev.nuvioremote.screen.OnPhone.HOST
    val tvNames = party.members.joinToString(", ") { it.name.ifBlank { it.host } }
    // A smart TV's own player is among the screens: suggest what it plays best (1080p, no DV/DTS/headers).
    val tvPlayer = cast?.kind == Party.Kind.Tv || (cast == null && party.members.any { it.kind == Party.Kind.Tv })
    val best = SourceMatch.suggest(sources, tvPlayer)
    var quality by remember(pick) { mutableStateOf<String?>(null) }
    var showStuck by remember(pick) { mutableStateOf(false) }
    val qualities = sources.mapNotNull { it.quality }.distinct()
    val shown = sources.filter { quality == null || it.quality == quality }
    fun go(s: Source, from: List<Source> = sources) {
        // Backups, most like this one, in case the TVs can't open it.
        val backups = SourceMatch.rank(s, from).take(3)
        if (cast != null) remote.cast(pick, s, backups) else remote.startParty(pick, s, backups)
    }

    // Auto-pick: once the addons have answered (8 s at most), a short countdown, then the best pick goes.
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE) }
    var autoPick by remember { mutableStateOf(prefs.getBoolean("autoPick", false)) }
    var autoStopped by remember(pick) { mutableStateOf(pick.manual) }
    var autoLeft by remember(pick) { mutableStateOf<Int?>(null) }
    val bestNow by androidx.compose.runtime.rememberUpdatedState(best)
    val loadingNow by androidx.compose.runtime.rememberUpdatedState(loading)
    val sourcesNow by androidx.compose.runtime.rememberUpdatedState(sources)
    LaunchedEffect(pick, autoPick, autoStopped) {
        autoLeft = null
        if (!autoPick || autoStopped) return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(8_000) {
            androidx.compose.runtime.snapshotFlow { loadingNow }.first { !it }
        }
        androidx.compose.runtime.snapshotFlow { bestNow }.first { it != null }
        for (n in AUTO_PICK_SECONDS downTo 1) {
            autoLeft = n
            kotlinx.coroutines.delay(1_000)
        }
        autoLeft = null
        bestNow?.let { go(it, sourcesNow) }
    }
    ModalBottomSheet(
        onDismissRequest = { remote.partyPick = null },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text("Pick a source", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        pick.item.name + if (pick.item.series) " · S${pick.season} E${pick.episode}" else "",
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (phone) "Plays on this phone" else cast?.let { (if (pick.joining) "For " else "Cast to ") + it.name.ifBlank { it.host } } ?: "Watch party on $tvNames",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            best?.let { b ->
                item(key = "best") {
                    Surface(
                        onClick = { go(b) },
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(44.dp).clip(CircleShape).background(GlowBrush), contentAlignment = Alignment.Center) {
                                Icon(if (cast != null && !phone) AppIcons.Cast else Icons.Rounded.PlayArrow, null, tint = Color.White)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    autoLeft?.let { n -> (if (cast != null && !phone) "Casting" else "Playing") + " the best pick in $n…" }
                                        ?: if (cast != null && !phone) "Cast the best pick" else "Play the best pick",
                                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    listOfNotNull(b.quality, b.sizeBytes?.let { AddonParse.sizeLabel(it) }, b.addon).joinToString(" · ") +
                                        if (phone) " · suits a phone" else if (tvPlayer) " · suits TV players" else "",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    (b.filename ?: b.name).replace('\n', ' '),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (autoLeft != null) TextButton(onClick = { autoStopped = true }) { Text("Cancel", color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
            item(key = "auto") {
                Group(null) {
                    SwitchRow("Play the best pick by itself", "${AUTO_PICK_SECONDS} seconds after the sources load, unless you tap another", autoPick, {
                        autoPick = it
                        prefs.edit().putBoolean("autoPick", it).apply()
                        if (it) autoStopped = false
                    })
                }
            }
            if (cast != null && !phone && !pick.joining && pick.item.series) item(key = "binge") { Group(null) { BingeSwitch(party) } }
            // Nuvio picks its own source on a box; a smart TV's own player needs one picked here.
            if (cast == null || cast.kind == Party.Kind.Box) item {
                Surface(
                    onClick = { if (cast != null) remote.cast(pick, null) else remote.startParty(pick, null) },
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
                            Icon(AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Pick it in Nuvio on each TV", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Nuvio opens its source list on every TV: pick the same source on each. They line up once all are playing.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                Row(Modifier.padding(start = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("From your addons", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (loading) LoadingIndicator(Modifier.size(28.dp))
                    else TextButton(onClick = { remote.addonsSheet = true }) { Text("Addons") }
                }
            }
            if (remote.addons.isEmpty()) {
                item {
                    Surface(
                        onClick = { remote.addonsSheet = true },
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Add an addon", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    "Paste the link of a Stremio addon you use (with your debrid service), to pick sources here and play the exact same one on every TV.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    }
                }
            } else if (!loading && sources.isEmpty()) {
                item {
                    Text(
                        if (asking.isEmpty()) "None of your addons has streams for this." else "No sources found.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            if (qualities.size > 1) {
                item(key = "qualities") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = quality == null, onClick = { quality = null }, label = { Text("All ${sources.size}") }, shape = CircleShape)
                        for (q in qualities) {
                            FilterChip(
                                selected = quality == q, onClick = { quality = if (quality == q) null else q },
                                label = { Text("$q ${sources.count { it.quality == q }}") }, shape = CircleShape,
                            )
                        }
                    }
                }
            }
            items(shown.filter { it.playable }) { s -> SourceRow(s, onClick = { go(s) }) }
            val failed = answers.filter { it.error != null }
            if (failed.isNotEmpty()) {
                item {
                    Text(
                        failed.joinToString(" · ") { "${it.addon.name}: ${it.error}" },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            val stuck = shown.filter { !it.playable }
            if (stuck.isNotEmpty()) {
                item(key = "stuck") {
                    Surface(onClick = { showStuck = !showStuck }, shape = RoundedCornerShape(20.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                            Text(if (showStuck) "Hide what can't play" else "${stuck.size} more can't play", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                "Torrents and links a TV can't open by itself. Set the addon up with a debrid service to get links.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (showStuck) items(stuck) { s -> SourceRow(s, onClick = {}) }
            }
        }
    }
}

/** Another source for what's playing, from your addons. It goes on from the same spot. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChangeSourceSheet(m: Party.Media, close: () -> Unit, pick: (Source, List<Source>) -> Unit) {
    val context = LocalContext.current
    val addons = remember { dev.nuvioremote.addons.AddonStore(context).load() }
    val type = if (m.item.series) "series" else "movie"
    val id = Title(m.item.id, m.item.name, m.item.series, m.season, m.episode).videoId
    val asking = addons.filter { it.serves(type, id) }
    val answers = remember { mutableStateListOf<AddonClient.Answer>() }
    LaunchedEffect(Unit) { for (a in asking) launch { answers += AddonClient.streams(a, type, id) } }
    val loading = answers.size < asking.size
    val sources = asking.flatMap { a -> answers.firstOrNull { it.addon == a }?.sources.orEmpty() }.sortedBy { !it.playable }
    var quality by remember { mutableStateOf<String?>(null) }
    val qualities = sources.mapNotNull { it.quality }.distinct()
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Change source", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("It goes on from the same spot.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (loading) LoadingIndicator(Modifier.size(28.dp))
                }
            }
            if (qualities.size > 1) item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = quality == null, onClick = { quality = null }, label = { Text("All ${sources.size}") }, shape = CircleShape)
                    for (q in qualities) FilterChip(
                        selected = quality == q, onClick = { quality = if (quality == q) null else q },
                        label = { Text("$q ${sources.count { it.quality == q }}") }, shape = CircleShape,
                    )
                }
            }
            if (!loading && sources.isEmpty()) item {
                Text(
                    if (addons.isEmpty()) "No addons yet: add yours under More, Addons for sources."
                    else if (answers.any { it.error != null }) "Your addons didn't answer. Try again in a moment." else "None of your addons has a source for this.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            items(sources.filter { quality == null || it.quality == quality }) { s ->
                // The links change each time they're asked for; the file's name stays.
                val current = m.source?.let { it.url == s.url || it.filename != null && it.filename == s.filename && it.addon == s.addon } == true
                SourceRow(s, current) { pick(s, SourceMatch.rank(s, sources).take(3)) }
            }
        }
    }
}

/** A source: quality and badges, its label, the addon's description (file, size), the addon. */
@Composable
private fun SourceRow(s: Source, current: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = s.playable,
        shape = RoundedCornerShape(20.dp),
        color = if (current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().alpha(if (s.playable) 1f else 0.45f),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (current) Pill("Playing now", accent = true)
                s.quality?.let { Pill(it, accent = true) }
                for (t in s.tags.take(3)) Pill(t)
                if (s.headers.isNotEmpty()) Pill("Needs MX Player")
                s.sizeBytes?.let { Pill(AddonParse.sizeLabel(it)) }
                Text(s.addon, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                s.name.replace('\n', ' '), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (s.description.isNotBlank()) {
                Text(
                    s.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
            if (!s.playable) {
                Text(
                    if (s.infoHash != null && s.url == null) "Torrent: needs a debrid service" else "Not a link a TV can open",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// MARK: Addons

/** The addons the sources come from: add one by its link, remove one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AddonsSheet(remote: Remote) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun add() {
        if (link.isBlank() || busy) return
        busy = true
        error = null
        scope.launch {
            AddonClient.manifest(link).fold(
                onSuccess = {
                    remote.addAddon(it)
                    link = ""
                },
                onFailure = { error = it.message ?: "Couldn't add that addon." },
            )
            busy = false
        }
    }
    val shownError = error
    ModalBottomSheet(
        onDismissRequest = { remote.addonsSheet = false },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Addons", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Sources come from Stremio addons, the same ones Nuvio uses. Paste the manifest link of " +
                    "one you use, set up with your debrid service (Torrentio, Comet, MediaFusion…): in Nuvio or Stremio, " +
                    "it's the addon's link, ending in manifest.json.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (a in remote.addons) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (a.logo != null) {
                            AsyncImage(a.logo, null, Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)))
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(a.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                a.manifestUrl.substringAfter("://").substringBefore('/'),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            )
                        }
                        IconButton(onClick = { remote.removeAddon(a.manifestUrl) }) { Icon(Icons.Rounded.Delete, "Remove ${a.name}") }
                    }
                }
            }
            OutlinedTextField(
                value = link,
                onValueChange = {
                    link = it
                    error = null
                },
                label = { Text("Addon link") },
                placeholder = { Text("https://…/manifest.json") },
                singleLine = true,
                isError = shownError != null,
                supportingText = if (shownError != null) ({ Text(shownError) }) else null,
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let {
                        link = it.trim()
                        error = null
                    }
                }) { Text("Paste") }
                Spacer(Modifier.weight(1f))
                AnimatedVisibility(visible = busy) { LoadingIndicator(Modifier.size(28.dp)) }
                TextButton(onClick = { add() }, enabled = link.isNotBlank() && !busy) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * Party mode, front and center on Home: one switch for "Play buttons go to the whole group" versus "just the one TV".
 * Fewer than two screens picked: turning it on opens the party sheet to pick them. While a party or cast runs it shows
 * that instead, and a tap opens the sheet. The card body opens the sheet too (screens, groups, options).
 */
@Composable
fun PartyModeCard(party: Party.View, openSheet: () -> Unit, modifier: Modifier = Modifier) {
    val enough = party.members.size >= 2
    val lit = party.on || party.active
    val names = party.members.map { it.name.ifBlank { it.host } }
    val subtitle = when {
        party.active -> party.message ?: party.summary
        enough -> (if (party.on) "Plays on " else "Off: plays on one TV. On: ") + names.joinToString(", ")
        party.members.size == 1 -> "Pick one more screen to turn it on"
        else -> "Pick at least two screens to turn it on"
    }
    Surface(
        onClick = openSheet,
        shape = RoundedCornerShape(24.dp),
        color = if (lit) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(if (lit) GlowBrush else SolidColor(MaterialTheme.colorScheme.surfaceContainerHighest)),
                contentAlignment = Alignment.Center,
            ) { Icon(AppIcons.Party, null, Modifier.size(18.dp), tint = if (lit) Color.White else MaterialTheme.colorScheme.onSurface) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        party.active && party.castingTo != null -> "Casting"
                        party.active -> "Watch party on"
                        else -> "Party mode"
                    },
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                    color = if (lit) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (lit) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (party.active) {
                TextButton(onClick = openSheet) { Text("Open", fontWeight = FontWeight.Bold) }
            } else {
                androidx.compose.material3.Switch(
                    checked = party.on,
                    onCheckedChange = { on -> if (on && !enough) openSheet() else Party.setArmed(on) },
                    modifier = Modifier.semantics { contentDescription = "Party mode" },
                )
            }
        }
    }
}

/** The header's party button: lit while party mode is on or a party runs. */
@Composable
fun PartyHeaderButton(party: Party.View, onClick: () -> Unit) {
    val lit = party.on || party.active
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (lit) GlowBrush else SolidColor(MaterialTheme.colorScheme.surfaceContainerHigh))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(AppIcons.Party, "Watch party", Modifier.size(20.dp), tint = if (lit) Color.White else MaterialTheme.colorScheme.onSurface)
    }
}

/** Space so a list's end isn't hidden under the party bar. */
@Composable
fun PartyBarRoom() = Spacer(Modifier.height(88.dp))


/** "When an episode ends": nothing, offer the next one (default), or play it after a 10 s countdown. */
@Composable
private fun NextModePicker(mode: Party.NextMode) = ChoiceRow(
    "When an episode ends",
    when (mode) {
        Party.NextMode.Off -> "It stops there. You can still queue the next one while one plays."
        Party.NextMode.Ask -> "The next one is looked up and offered."
        Party.NextMode.Auto -> "The next one plays everywhere after 10 seconds, with a source like this one."
    },
    listOf(Party.NextMode.Off to "Stop", Party.NextMode.Ask to "Offer the next", Party.NextMode.Auto to "Play the next"), mode, { Party.setNextMode(it) },
)

/**
 * The next episode, wherever it stands: counting down (Cancel), offered (Play now, Other source, Dismiss), or not
 * yet (Queue it, so it plays right after this one).
 */
@Composable
private fun UpNextRow(remote: Remote, party: Party.View) {
    val scope = rememberCoroutineScope()
    val countdown = party.upNext
    val offer = party.nextOffer
    when {
        countdown != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(countdown, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { Party.cancelUpNext() }) { Text("Cancel") }
        }
        offer != null -> Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (party.nextQueued) "Queued next" else "Up next",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(offer, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                val light = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    TextButton(colors = light, onClick = { Party.playNextNow() }) { Text("Play now", fontWeight = FontWeight.Bold) }
                    TextButton(colors = light, onClick = {
                        scope.launch {
                            val m = party.media ?: return@launch
                            val (s, e) = Party.nextEpisode() ?: return@launch
                            val cast = party.castTarget
                            remote.partyPick = PartyPick(m.item, s, e, null, castTo = cast, manual = true)
                        }
                    }) { Text("Other source") }
                    TextButton(colors = light, onClick = { Party.cancelUpNext() }) { Text(if (party.nextQueued) "Unqueue" else "Dismiss") }
                }
            }
        }
        party.canQueueNext -> TextButton(onClick = { Party.queueNext(true) }) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Queue the next episode")
        }
    }
}

// MARK: Playing now

/**
 * A TV already playing something in Nuvio: what and where it is, with its remote, and a watch party from it (the
 * party's other TVs open the same episode and join it at its spot; that TV isn't started over).
 */
@Composable
fun PlayingNowCard(
    remote: Remote,
    on: dev.nuvioremote.party.Watching.OnTv,
    party: Party.View,
    open: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val s = on.showing
    val now = rememberNow(running = on.playing)
    val others = party.members.count { it.host != on.host }
    val stopScope = rememberCoroutineScope()
    var moving by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val tube = on.tube
    if (moving && tube != null) {
        val context = LocalContext.current
        dev.nuvioremote.watch.SendToSheet(
            remote, s.name, "Continue on another screen",
            "It pauses on ${on.name}. In nuTube it carries on from the same spot; SmartTube, YouTube, a smart TV or this phone start it their own way.",
            onDismiss = { moving = false },
            onHere = { moving = false; remote.moveTube(on, dev.nuvioremote.screen.HereScreen.member(context)) },
        ) { tv -> moving = false; remote.moveTube(on, tv) }
    }
    if (adding && on.item != null) {
        dev.nuvioremote.watch.SendToSheet(
            remote, on.item.name, "It joins ${on.name}, which plays on. For a screen without Nuvio you pick a source: take the same release if you can, so the times match.",
            ADD_NOTE, onDismiss = { adding = false }, adding = setOf(on.host),
        ) { to -> adding = false; remote.addTo(on, to) }
    }
    if (moving && on.item != null) {
        dev.nuvioremote.watch.SendToSheet(
            remote, on.item.name, "Continue on another TV from ${Sync.time(on.positionAt(now))}",
            "It pauses on ${on.name} and carries on there from the same spot: in Nuvio on a box, or in a smart TV's own player once you pick a source.",
            onDismiss = { moving = false },
            withComputers = true,
            onHere = { moving = false; remote.moveWatch(on, dev.nuvioremote.screen.OnPhone.member) },
        ) { tv -> moving = false; remote.moveWatch(on, tv) }
    }
    Surface(
        onClick = { open?.invoke() },
        enabled = open != null && on.item != null,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().glowBorder(28.dp, active = false, idleAlpha = 0.8f),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val poster = if (tube != null) "https://i.ytimg.com/vi/$tube/hqdefault.jpg" else on.item?.poster
                Box(
                    (if (tube != null) Modifier.width(96.dp).aspectRatio(16f / 9f) else Modifier.width(52.dp).aspectRatio(2f / 3f)).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    if (poster != null) AsyncImage(poster, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    else Icon(AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        (if (on.playing) "PLAYING NOW ON " else "PAUSED ON ") + on.name.uppercase(),
                        style = MaterialTheme.typography.labelSmall, color = Look.label, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        on.item?.name ?: s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (tube != null) "YouTube"
                        else if (s.series) "S${s.season} E${s.episode}" + (s.episodeName?.let { " · $it" } ?: "")
                        else listOfNotNull("Movie", s.year).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val at = on.positionAt(now)
                    Text(
                        Sync.time(at) + if (on.durationMs > 0L) " / " + Sync.time(on.durationMs) else "",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    remote.pick(on.host, on.name, openPending = false)
                    remote.remoteSheet = true
                }) {
                    Icon(AppIcons.Remote, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Remote")
                }
                TextButton(onClick = { moving = true }, enabled = on.item != null || tube != null) {
                    Icon(AppIcons.Cast, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Move")
                }
                if (tube == null && !party.active && !dev.nuvioremote.watch.Computers.isComputer(on.host)) TextButton(onClick = { adding = true }, enabled = on.item != null) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add")
                }
                IconButton(onClick = {
                    stopScope.launch { Party.stopDevice(Party.Member(on.host, on.name)) }
                }) { Icon(painterResource(R.drawable.ic_n_stop), "Stop ${on.name}", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error) }
                // A computer's player can't host a party (it has no sync helper): Move covers it.
                if (tube == null && !dev.nuvioremote.watch.Computers.isComputer(on.host)) TextButton(onClick = { remote.startFrom(on) }, enabled = on.item != null) {
                    Icon(AppIcons.Party, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            on.item == null -> "Looking it up…"
                            others == 0 -> "Party: pick TVs"
                            else -> "Party"
                        },
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}
