package dev.nuvioremote

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nuvioremote.party.DlnaFinder
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.Power
import kotlinx.coroutines.launch

/**
 * The quick panel, from the notification's TVs button, the widget and the Quick Settings tile: what's playing with its
 * controls, the next episode, and every TV on the Wi-Fi to switch to, add to or drop from what's playing, or turn
 * on and off. A bottom card over whatever is on screen.
 */
class QuickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Look.init(this)
        Party.init(this)
        Power.init(this)
        TvKeys.init(this)
        setContent { AppTheme { QuickPanel(close = ::finish) } }
    }
}

private val Context.remotePrefs get() = getSharedPreferences("remote", Context.MODE_PRIVATE)

@Composable
private fun QuickPanel(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val party by Party.view.collectAsState()
    var boxes by remember { mutableStateOf<List<TvFinder.Tv>>(emptyList()) }
    val finder = remember { TvFinder(context) { boxes = it } }
    DisposableEffect(Unit) {
        finder.start()
        onDispose { finder.stop() }
    }
    LaunchedEffect(Unit) { DlnaFinder.search() }
    var note by remember { mutableStateOf<String?>(null) }
    val prefs = context.remotePrefs
    var yourBox by remember { mutableStateOf(prefs.getString("host", "").orEmpty()) }
    var yourSmart by remember { mutableStateOf(prefs.getString("smartTv.host", null)) }

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = close),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NowPlayingCard(party, context)
                // What Nuvio plays on its own needs a source picked for the speakers: that's in the app.
                SoundCard(party, add = if (party.media?.inNuvio == false) ({ Party.addTv(it) }) else null)
                UpNext(party)
                if (party.fromCast && party.canQueueNext) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Binge mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "The next episode plays by itself",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        androidx.compose.material3.Switch(checked = party.binge, onCheckedChange = { Party.setBinge(it) })
                    }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

                // Every screen: boxes (ADB), smart TVs (their own player), and the party's TVs not seen now.
                val ready = boxes.filter { it.ready }.map { Party.Member(it.host, it.name) }
                val smart = DlnaFinder.renderers.filter { r -> ready.none { it.host == r.host } }
                    .map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) }
                // Computers with Nuvio Desktop: can be your TV when nothing is cast or partying.
                dev.nuvioremote.watch.Computers.init(context)
                val pcs = if (party.active) emptyList() else dev.nuvioremote.watch.Computers.found.map {
                    Party.Member(dev.nuvioremote.watch.Computers.hostOf(it), it.name)
                }
                val rows = (ready + smart + party.members.filterNot { it.isSpeaker } + pcs).distinctBy { it.host }
                val playingOn = party.tvs.map { it.host }.toSet()
                val casting = party.castingTo != null

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("TVs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { finder.start(); scope.launch { DlnaFinder.search() } }) { Text("Search again") }
                }
                Text(
                    when {
                        !party.active -> "Tap a TV to make it yours; Move takes what's playing there."
                        casting -> "Tap a TV to move what's playing to it, from the same spot. Add keeps both going."
                        else -> "Tap a TV to add it to the party or take it out."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (dev.nuvioremote.party.Groups.all.isNotEmpty()) GroupChips(if (party.active) party.playingOn else party.members) { Party.useGroup(it) }
                for (m in rows) {
                    val playing = m.host in playingOn
                    val mine = if (m.kind == Party.Kind.Tv) yourSmart == m.host else yourSmart == null && yourBox == m.host
                    val seen = ready.any { it.host == m.host } || smart.any { it.host == m.host }
                    TvRow(
                        m = m,
                        status = when {
                            playing && casting -> "Playing here"
                            playing -> "In the party"
                            !party.active && mine -> "Your TV"
                            dev.nuvioremote.watch.Computers.isComputer(m.host) -> "Computer · Nuvio Desktop"
                            !seen -> "Not seen right now"
                            m.kind == Party.Kind.Tv -> "TV's own player"
                            else -> "Android TV box"
                        },
                        highlight = playing || (!party.active && mine),
                        onTap = {
                            when {
                                casting && !playing -> {
                                    Party.moveTo(m)
                                    note = "Moving to ${m.name.ifBlank { m.host }}…"
                                }
                                party.active && !casting -> {
                                    if (playing) Party.removeTv(m.host, stop = true) else Party.addTv(m)
                                    note = (if (playing) "Stopping " else "Adding ") + m.name.ifBlank { m.host } + "…"
                                }
                                !party.active -> {
                                    setYourTv(context, m)
                                    yourBox = prefs.getString("host", "").orEmpty()
                                    yourSmart = prefs.getString("smartTv.host", null)
                                    note = "${m.name.ifBlank { m.host }} is your TV"
                                }
                            }
                        },
                        add = if (casting && !playing) {
                            {
                                Party.addTv(m)
                                note = "Adding ${m.name.ifBlank { m.host }}…"
                            }
                        } else null,
                        moveHere = if (!party.active && m.kind == Party.Kind.Box && !mine && yourSmart == null && yourBox.isNotBlank()) {
                            {
                                // What's on the old box: pause it there (Nuvio saves the spot to your account),
                                // make this one yours, and open the same title here.
                                TvKeys.press(context, yourBox, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                                setYourTv(context, m)
                                MainActivity.playLastOnOpen = true
                                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                close()
                            }
                        } else null,
                        stop = {
                            note = "Stopping ${m.name.ifBlank { m.host }}…"
                            scope.launch { note = m.name.ifBlank { m.host } + if (Party.stopDevice(m)) ": stopped" else ": didn't answer" }
                        },
                        // A PC turns its own monitors off.
                        dim = if (m.screenId != null && DlnaFinder.renderers.none { it.host == m.host && it.model == "Windows PC" }) ({ on ->
                            scope.launch {
                                note = m.name.ifBlank { m.host } + when {
                                    !Party.dimDevice(m, on) -> ": can't dim it from here (update the app there)"
                                    on -> ": screen dimmed"
                                    else -> ": screen back on"
                                }
                            }
                        }) else null,
                        power = { on ->
                            scope.launch {
                                val ok = when {
                                    m.kind == Party.Kind.Tv && on -> Power.wakeTv(m.host)
                                    m.kind == Party.Kind.Tv -> false
                                    on -> Power.wakeBox(m.host)
                                    else -> Power.sleepBox(m.host)
                                }
                                if (!on && playing) Party.removeTv(m.host, pause = false)
                                note = m.name.ifBlank { m.host } + when {
                                    ok && on -> ": turning on…"
                                    ok -> ": turning off"
                                    m.kind == Party.Kind.Tv && !on -> ": turn smart TVs off with their remote"
                                    else -> ": couldn't reach it"
                                }
                            }
                        },
                    )
                }

                androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_REMOTE, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        close()
                    }) {
                        Icon(painterResource(R.drawable.ic_stat_remote), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Remote")
                    }
                    TextButton(onClick = {
                        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        close()
                    }) { Text("Open app") }
                    if (party.active) {
                        TextButton(onClick = { Party.stopAll() }) {
                            Text(if (casting) "Stop" else "Stop all", color = MaterialTheme.colorScheme.error)
                        }
                    } else if (ready.size > 1) {
                        // Bedtime: every box asleep at once (paused first, so Nuvio keeps the spot).
                        TextButton(onClick = {
                            scope.launch {
                                for (b in ready) {
                                    TvKeys.press(context, b.host, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                                }
                                kotlinx.coroutines.delay(1_500)
                                val off = ready.count { Power.sleepBox(it.host) }
                                note = "$off of ${ready.size} boxes turned off"
                            }
                        }) { Text("All off") }
                    }
                }
            }
        }
    }
}

/** Makes [m] "your TV" (what Play sends to): a box, or a smart TV's own player. */
private fun setYourTv(context: Context, m: Party.Member) {
    val e = context.remotePrefs.edit()
    if (m.kind == Party.Kind.Tv) {
        e.putString("smartTv.host", m.host).putString("smartTv.name", m.name).putString("smartTv.location", m.location ?: "")
    } else {
        e.remove("smartTv.host").remove("smartTv.name").remove("smartTv.location")
            .putString("host", m.host).putString("tvName", m.name)
    }
    e.apply()
}

@Composable
private fun NowPlayingCard(party: Party.View, context: Context) {
    val m = party.media
    val prefs = context.remotePrefs
    val host = prefs.getString("host", "").orEmpty()
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                m?.item?.name ?: "Nuvio Remote",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(m?.subtitle?.takeIf { it.isNotBlank() }, party.takeIf { it.active }?.let { it.castingTo?.let { c -> "On $c" } ?: it.summary })
                    .joinToString(" · ").ifEmpty {
                        "On " + (prefs.getString("smartTv.name", null) ?: prefs.getString("tvName", "").orEmpty().ifEmpty { host.ifEmpty { "your TV" } })
                    },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (party.active) Party.seekBy(-10_000) else TvKeys.press(context, host, TvKeys.REWIND) }) {
                    Icon(painterResource(R.drawable.ic_n_replay10), "Back 10 seconds")
                }
                Box(
                    Modifier.size(60.dp).clip(CircleShape).background(GlowBrush)
                        .clickable { if (party.active) Party.togglePause() else TvKeys.press(context, host, TvKeys.PLAY_PAUSE) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(if (party.active && !party.paused) R.drawable.ic_n_pause else R.drawable.ic_n_play),
                        "Play or pause", tint = Color.White, modifier = Modifier.size(30.dp),
                    )
                }
                IconButton(onClick = { if (party.active) Party.seekBy(30_000) else TvKeys.press(context, host, TvKeys.FAST_FORWARD) }) {
                    Icon(painterResource(R.drawable.ic_n_forward30), "Ahead 30 seconds")
                }
            }
        }
    }
}

@Composable
private fun UpNext(party: Party.View) {
    val countdown = party.upNext
    val offer = party.nextOffer
    when {
        countdown != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(countdown, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { Party.cancelUpNext() }) { Text("Cancel") }
        }
        offer != null -> Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 2.dp)) {
                Text(if (party.nextQueued) "Queued next" else "Up next", style = MaterialTheme.typography.labelMedium)
                Text(offer, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = { Party.playNextNow() }) { Text("Play now", color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold) }
                    TextButton(onClick = { Party.cancelUpNext() }) { Text(if (party.nextQueued) "Unqueue" else "Dismiss", color = MaterialTheme.colorScheme.onPrimaryContainer) }
                }
            }
        }
        party.active && party.canQueueNext -> TextButton(onClick = { Party.queueNext(true) }) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Queue the next episode")
        }
    }
}

@Composable
private fun TvRow(
    m: Party.Member,
    status: String,
    highlight: Boolean,
    onTap: () -> Unit,
    add: (() -> Unit)?,
    moveHere: (() -> Unit)?,
    stop: () -> Unit,
    dim: ((Boolean) -> Unit)?,
    power: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onTap,
        shape = RoundedCornerShape(20.dp),
        color = if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(if (m.kind == Party.Kind.Tv) R.drawable.ic_n_tv else R.drawable.ic_stat_remote), null,
                tint = if (highlight) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (add != null) TextButton(onClick = add) { Text("Add") }
            if (moveHere != null) TextButton(onClick = moveHere) { Text("Move") }
            IconButton(onClick = stop) { Icon(painterResource(R.drawable.ic_n_stop), "Stop ${m.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(AppIcons.Power, "Power", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (dim != null) {
                        DropdownMenuItem(text = { Text("Dim its screen") }, onClick = { menu = false; dim(true) })
                        DropdownMenuItem(text = { Text("Brighten it") }, onClick = { menu = false; dim(false) })
                    } else DropdownMenuItem(text = { Text("Turn on") }, onClick = { menu = false; power(true) })
                    if (m.kind == Party.Kind.Box) DropdownMenuItem(text = { Text("Turn off") }, onClick = { menu = false; power(false) })
                }
            }
        }
    }
}
