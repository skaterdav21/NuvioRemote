package dev.nuvioremote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nuvioremote.party.DlnaFinder
import dev.nuvioremote.party.Party
import kotlinx.coroutines.launch

/**
 * "Cast to…": every screen on this Wi-Fi the phone can play to (smart TVs' own players, LG and Samsung and the
 * like, and Android TV boxes with USB debugging), the last one first. Picking one goes on to the source, then it
 * plays there the way a party does, with the remote's controls. Works on any Wi-Fi, a friend's included.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CastSheet(remote: Remote, pick: PartyPick) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        Party.init(context)
        remote.searchTvs()
        DlnaFinder.search()
    }
    val boxes = remote.tvs.filter { it.ready }.map { Party.Member(it.host, it.name) }
    val players = DlnaFinder.renderers.filter { r -> boxes.none { it.host == r.host } }
        .map { Party.Member(it.host, it.name, Party.Kind.Tv, it.location) }
    val found = players + boxes
    val last = remote.lastCast
    val rows = (listOfNotNull(last?.let { l -> found.firstOrNull { it.host == l.host } ?: l }) + found).distinctBy { it.host }
    fun pickTv(m: Party.Member) {
        remote.castFor = null
        remote.partyPick = pick.copy(castTo = m)
    }
    ModalBottomSheet(
        onDismissRequest = { remote.castFor = null },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Play on…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        pick.item.name + if (pick.item.series) " · S${pick.season} E${pick.episode}" else "",
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (DlnaFinder.searching || remote.lookingForTvs) LoadingIndicator(Modifier.size(28.dp))
                else TextButton(onClick = { scope.launch { remote.searchTvs(); DlnaFinder.search() } }) { Text("Search again") }
            }
            dev.nuvioremote.watch.PhoneRow("Plays right here") { pickTv(dev.nuvioremote.screen.OnPhone.member) }
            if (rows.isEmpty()) {
                Text(
                    if (DlnaFinder.searching) "Looking for screens on this Wi-Fi…"
                    else "Nothing to cast to on this Wi-Fi. Is the TV on, and the phone on the same Wi-Fi?",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            for (m in rows) {
                val seen = found.any { it.host == m.host }
                val renderer = DlnaFinder.renderers.firstOrNull { it.host == m.host }
                Surface(
                    onClick = { pickTv(m) },
                    shape = RoundedCornerShape(24.dp),
                    color = if (m.host == last?.host) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (m.kind == Party.Kind.Tv) AppIcons.Cast else AppIcons.Tv, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name.ifBlank { m.host }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(
                                    if (m.host == last?.host) "Last used" else null,
                                    if (m.kind == Party.Kind.Tv) {
                                        if (m.screenId != null) renderer?.model ?: "Tablet"
                                        else "TV's own player" + (renderer?.let { r -> " · ${r.manufacturer.ifBlank { "DLNA" }}" } ?: "")
                                    } else {
                                        "Android TV box"
                                    },
                                    if (seen) null else "not seen right now",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                "Smart TVs play a source picked on the phone in their own player; the phone passes the video along when " +
                    "the TV can't open the link itself, so keep it on Wi-Fi with the app open.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
