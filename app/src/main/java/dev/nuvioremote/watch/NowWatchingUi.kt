package dev.nuvioremote.watch

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import dev.nuvioremote.AppIcons
import dev.nuvioremote.Blank
import dev.nuvioremote.BottomRoom
import dev.nuvioremote.Group
import dev.nuvioremote.Look
import dev.nuvioremote.Meta
import dev.nuvioremote.R
import dev.nuvioremote.Remote
import dev.nuvioremote.RowHeader
import dev.nuvioremote.ScreenBar
import dev.nuvioremote.SwitchRow
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.party.Watching
import dev.nuvioremote.rememberNow
import dev.nuvioremote.sync.Sync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Asks again every [everyMs] while the app is on screen; never in the background. */
@Composable
private fun KeepUp(everyMs: Long) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, everyMs, NowWatching.server) {
        NowWatching.load(context)
        if (NowWatching.server != null) owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                NowWatching.refresh(context)
                delay(everyMs)
            }
        }
    }
}

/** On Home: who's watching, in a line. Nothing when nobody is, or it isn't set up. */
@Composable
fun WatchingLine(remote: Remote, modifier: Modifier = Modifier) {
    if (remote.watch == null) KeepUp(20_000)
    val now = NowWatching.feed?.now.orEmpty()
    if (NowWatching.server == null || now.isEmpty()) return
    val names = now.map { NowWatching.who(it.profile, remote.account.profiles) }.distinct()
    Surface(onClick = { remote.watch = "watching" }, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Screen, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (now.size == 1) "1 watching now" else "${now.size} watching now", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(names.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Every profile that's watching, as Plex's dashboard shows it, and what was watched before. */
@Composable
fun NowWatchingScreen(remote: Remote, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    var profiles by remember { mutableStateOf(false) }
    remember { NowWatching.load(context) }
    KeepUp(5_000)
    val boxes by Watching.state.collectAsState()
    val server = NowWatching.server
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            ScreenBar("Now watching", back = back, busy = server != null && NowWatching.feed == null && NowWatching.problem == null) {
                if (server != null) IconButton(onClick = { profiles = true }) { Icon(Icons.Rounded.Settings, "Who shows up here") }
            }
            when {
                !remote.account.signedIn -> Blank(AppIcons.Screen, "Sign in to your Nuvio account to see what its profiles are watching.", "Sign in") { remote.accountSheet = true }
                server == null -> ConnectWatching { profiles = true }
                else -> WatchingList(remote, NowWatching.feed, boxes) { profiles = true }
            }
        }
    }
    if (profiles) WhoSheet(remote) { profiles = false }
}

@Composable
private fun WatchingList(remote: Remote, feed: NowWatching.Feed?, boxes: List<Watching.OnTv>, choose: () -> Unit) {
    val names = remote.account.profiles
    val at = android.os.SystemClock.elapsedRealtime()
    val live = feed?.now.orEmpty().map { it to NowWatching.boxFor(it, boxes, at) }
    // Boxes at home that didn't report: an outside player, a profile that's off, or an older Nuvio.
    val alone = boxes.filter { b -> live.none { it.second?.host == b.host } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        NowWatching.problem?.let { item(key = "problem") { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp)) } }
        items(live, key = { it.first.key }) { (s, box) -> ReportedCard(s, box, names) }
        items(alone, key = { "box:" + it.host }) { b ->
            val s = b.showing
            WatchingCard(
                null, null, b.name, b.item?.name ?: s.name, if (s.series) "S${s.season} E${s.episode}" + (s.episodeName?.let { " · $it" } ?: "") else if (b.tube != null) "YouTube" else s.year ?: "Movie",
                still = b.tube?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" } ?: b.item?.background, poster = b.item?.poster, playing = b.playing, durationMs = b.durationMs,
            ) { b.positionAt(it) }
        }
        if (feed != null && live.isEmpty() && alone.isEmpty()) item(key = "nobody") { Blank(AppIcons.Screen, "Nobody is watching right now.", "Choose who shows up here", choose) }
        val recent = feed?.recent.orEmpty()
        if (recent.isNotEmpty()) {
            item(key = "recently") { RowHeader("Recently watched") }
            item(key = "recent") { Group(null) { for (s in recent.take(30)) RecentRow(s, names) } }
        }
        item { BottomRoom() }
    }
}

@Composable
private fun rememberDetails(t: NowWatching.Title): Meta.Details? {
    val d by produceState(NowWatching.known(t), t) { if (value == null) value = NowWatching.details(t) }
    return d
}

/** A title no catalog here knows (TMDB and Kitsu ids) still says what kind of thing it is. */
private fun nameOf(t: NowWatching.Title, d: Meta.Details?) = d?.item?.name ?: if (t.series) "A show" else "A movie"
private fun lineOf(t: NowWatching.Title, d: Meta.Details?): String {
    val e = d?.episodes?.firstOrNull { it.season == t.season && it.episode == t.episode }
    return if (t.series && t.episode > 0) "S${t.season} E${t.episode}" + (e?.name?.let { " · $it" } ?: "") else d?.item?.year ?: if (t.series) "Show" else "Movie"
}

@Composable
private fun ReportedCard(s: NowWatching.Session, box: Watching.OnTv?, names: List<NuvioAccount.Profile>) {
    val t = s.title
    val d = rememberDetails(t)
    val still = d?.episodes?.firstOrNull { it.season == t.season && it.episode == t.episode }?.thumbnail ?: d?.item?.background
    WatchingCard(
        NowWatching.who(s.profile, names), names.firstOrNull { it.index == s.profile }?.color, box?.name ?: s.app,
        nameOf(t, d), lineOf(t, d), still, d?.item?.poster,
        playing = box?.playing ?: (s.state == NowWatching.Session.State.Playing), durationMs = (box?.durationMs ?: 0L).takeIf { it > 0L } ?: s.durationMs,
    ) { box?.positionAt(it) ?: s.positionAt(it) }
}

/** The scene (the episode's own picture), who and where, and the time line. */
@Composable
internal fun WatchingCard(
    who: String?, color: String?, where: String, title: String, line: String, still: String?, poster: String?,
    playing: Boolean, durationMs: Long, positionAt: (Long) -> Long,
) {
    val now = rememberNow(running = playing)
    val at = positionAt(now)
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                (still ?: poster)?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f), modifier = Modifier.align(Alignment.Center).size(60.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        if (playing) Icon(Icons.Rounded.PlayArrow, "Playing", Modifier.size(36.dp), tint = Color.White)
                        else Icon(painterResource(R.drawable.ic_n_pause), "Paused", Modifier.size(30.dp), tint = Color.White)
                    }
                }
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(Sync.time(at) + if (durationMs > 0L) " / " + Sync.time(durationMs) else "", color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    if (durationMs > 0L) Text(
                        if (playing) "Ends " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + durationMs - at)) else "Paused",
                        color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                if (durationMs > 0L) Box(Modifier.fillMaxWidth((at.toFloat() / durationMs).coerceIn(0f, 1f)).height(4.dp).background(Look.accent.color))
            }
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (poster != null) {
                    AsyncImage(poster, null, Modifier.width(52.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(14.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (who != null) {
                            Face(who, color)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(listOfNotNull(who, where).joinToString(" · "), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun Face(name: String, color: String?) {
    val c = remember(color) { runCatching { Color(android.graphics.Color.parseColor(color)) }.getOrNull() } ?: MaterialTheme.colorScheme.primary
    Box(Modifier.size(24.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
        // Its size doesn't follow the phone's text size: it's a picture of a letter.
        val size = with(androidx.compose.ui.platform.LocalDensity.current) { 12.dp.toSp() }
        Text(name.take(1).uppercase(), color = Color.White, fontSize = size, lineHeight = size, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun RecentRow(s: NowWatching.Session, names: List<NuvioAccount.Profile>) {
    val t = s.title
    val d = rememberDetails(t)
    val whenMs = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - s.at)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(40.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            d?.item?.poster?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(nameOf(t, d), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(lineOf(t, d), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                NowWatching.who(s.profile, names) + " · " + s.app + " · " + DateUtils.getRelativeTimeSpanString(whenMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) +
                    if (s.durationMs > 0L) " · " + (s.positionMs * 100 / s.durationMs).coerceIn(0, 100) + "%" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Setting it up: the service on your Cloudflare account, then its address here. */
@Composable
internal fun ConnectWatching(connected: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("See what each profile is playing, on any device, at home or away. Nuvio reports it to a small service on your own Cloudflare account.", style = MaterialTheme.typography.bodyLarge)
        Text("1. Put the service on Cloudflare", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Sign in, press Create and deploy, and wait until it's done. The free plan is enough.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(NowWatching.DEPLOY))) } }) { Text("Open Cloudflare") }
        Text("2. Paste its address", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Open the new service with Visit and tap Copy address there.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(address, { address = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Address") }, singleLine = true, shape = RoundedCornerShape(20.dp))
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Button(enabled = address.isNotBlank() && !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    NowWatching.connect(context, address)
                    connected()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.message
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) "Connecting…" else "Connect") }
        BottomRoom()
    }
}

/** Which profiles report: each gets its own addon in the Nuvio account, added and taken out here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WhoSheet(remote: Remote, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val account = remote.account
    val on = remember { mutableStateMapOf<Int, Boolean>() }
    val said = remember { mutableStateMapOf<Int, String>() }
    var working by remember { mutableStateOf<Int?>(null) }
    var asking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { account.reloadProfiles() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = e.message }
        for (p in account.profiles) if (!p.sharesAddons) try {
            on[p.index] = NowWatching.isOn(account.addons(p.index), NowWatching.link(context, p.index))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { said[p.index] = e.message ?: "Couldn't read its addons." }
    }
    fun set(p: NuvioAccount.Profile, to: Boolean) {
        working = p.index
        said.remove(p.index)
        scope.launch {
            try {
                account.editAddons(p.index) { NowWatching.withLink(it, NowWatching.link(context, p.index), to) }
                on[p.index] = to
                said[p.index] = if (to) "On. It starts the next time Nuvio is opened with this profile" else "Off"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                said[p.index] = e.message ?: "That didn't work."
            } finally {
                working = null
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Who shows up here", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
            Text(
                "Turning a profile on adds an addon called Now Watching to it. It offers no titles or sources, so Nuvio never waits for it. Let everyone know it's on.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
            )
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 4.dp)) }
            Group("Profiles") {
                val first = account.profiles.firstOrNull { it.index == 1 }?.name ?: "the first profile"
                for (p in account.profiles) SwitchRow(
                    p.name,
                    when {
                        p.sharesAddons -> "Uses $first's addons, so it's counted with $first"
                        working == p.index -> "Saving…"
                        else -> said[p.index] ?: when (on[p.index]) { true -> "On"; false -> "Off"; null -> "Checking…" }
                    },
                    checked = if (p.sharesAddons) on[1] == true else on[p.index] == true, onChange = { set(p, it) },
                    enabled = !p.sharesAddons && working == null && on[p.index] != null,
                )
            }
            if (NowWatching.feed?.recent?.isNotEmpty() == true) OutlinedButton(onClick = {
                scope.launch { try { NowWatching.forgetHistory(context) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = e.message } }
            }, modifier = Modifier.fillMaxWidth()) { Text("Clear what was watched") }
            if (!asking) TextButton(onClick = { asking = true }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect the service", color = MaterialTheme.colorScheme.error) }
            else Column(Modifier.padding(horizontal = 4.dp)) {
                Text("Turn the profiles off first: their addons stay in Nuvio otherwise.", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { NowWatching.disconnect(context); onDismiss() }) { Text("Disconnect", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}
