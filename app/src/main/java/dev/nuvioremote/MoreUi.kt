package dev.nuvioremote

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nuvioremote.party.Party
import kotlinx.coroutines.launch

/** Everything that isn't watching: the TV itself, your library and sources, and this app's own settings. */
@Composable
fun MoreScreen(remote: Remote, party: Party.View, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf<String?>(null) }
    fun copy(label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            ScreenBar("More")
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                item {
                    Group("Your TV") {
                        LinkRow(if (remote.smartTv != null) AppIcons.Cast else AppIcons.Tv, if (remote.hasTv) remote.tvLabel else "Connect a TV", if (!remote.hasTv) "Find the TVs on your Wi-Fi" else if (remote.tvReady) "Connected. Tap to change it" else "Not answering right now") { remote.tvSheet = true }
                        LinkRow(AppIcons.Apps, "Apps on the TV", "Open, install, turn off or remove them") { remote.watch = "apps" }
                        LinkRow(Icons.Rounded.Settings, "Launcher settings", "Nuvio Launcher's and Notflix's, edited here") { remote.watch = "settings" }
                        LinkRow(Icons.Rounded.Build, "Home screen & speed", "Which launcher Home opens, and a tune-up") { remote.watch = "home" }
                    }
                }
                item {
                    Group("Watching") {
                        LinkRow(AppIcons.Screen, "Now watching", "What each profile is playing, and where it's at") { remote.watch = "watching" }
                        LinkRow(AppIcons.Party, "Watch party", if (party.active) party.summary else "The same thing on several screens, in step") { remote.partySheet = true }
                        LinkRow(AppIcons.Link, "Addons for sources", if (remote.addons.isEmpty()) "None yet" else remote.addons.joinToString(", ") { it.name }) { remote.addonsSheet = true }
                        LinkRow(AppIcons.Cloud, "TorBox library", "Search it and clean it up") { remote.watch = "cloud" }
                    }
                }
                item {
                    Group("This app") {
                        val a = remote.account
                        LinkRow(Icons.Rounded.Person, "Nuvio account", if (a.signedIn) listOfNotNull(a.profileName, a.email).joinToString(" · ") else "Sign in to see your Continue watching") { remote.accountSheet = true }
                        LinkRow(AppIcons.Remote, "Remote & notification", "Volume buttons, lock screen, dimming") { remote.remoteSettings = true }
                        LinkRow(Icons.Rounded.Edit, "Appearance", if (Look.notflix) "Notflix, ${Look.accent.label.lowercase()}" else "Glow") { sheet = "look" }
                        LinkRow(Icons.Rounded.Refresh, if (Updater.checking) "Checking for updates…" else "Check for updates", update ?: "Version ${Updater.installedVersion(context)} (build ${Updater.installedBuild(context)})") {
                            if (!Updater.checking) scope.launch { update = Updater.check(context, manual = true) }
                        }
                    }
                }
                item {
                    Group("When something's wrong") {
                        LinkRow(AppIcons.Sync, "Copy party log", "What casting and parties did, step by step") { copy("Party log", Party.logText().ifEmpty { "(empty)" }) }
                        LinkRow(Icons.Rounded.Warning, "Copy crash report", "If the app closed by itself") { copy("Crash report", CrashLog.report(context)) }
                    }
                }
                item { BottomRoom() }
            }
        }
    }
    if (sheet == "look") AppearanceSheet { sheet = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp)) { LookPicker(LocalContext.current) }
    }
}

/** How the remote behaves outside the app: its notification, the phone's volume buttons, and the screen while it's open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteSettingsSheet(remote: Remote, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val nm = context.getSystemService(android.app.NotificationManager::class.java)
    fun open(vararg pages: String) {
        for (page in pages) if (runCatching {
                context.startActivity(Intent(page).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess) return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Remote & notification", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
            // On, but Android blocks the app's notifications (declined when asked, or turned off): say so.
            if (remote.notifyOn && !nm.areNotificationsEnabled()) Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.errorContainer) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Notifications are turned off for Nuvio Remote, so the remote can't show there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                    TextButton(onClick = { open(Settings.ACTION_APP_NOTIFICATION_SETTINGS) }) { Text("Turn on", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer) }
                }
            }
            Group("Notification") {
                SwitchRow("Remote in notifications", "Controls in your notifications and on the lock screen", remote.notifyOn, remote::changeNotify)
                if (RemoteService.canStayOpen) ChoiceRow(
                    "Its size", "Your phone folds it unless it's a live update. That stays open, with room for three buttons",
                    listOf(false to "Folds, all buttons", true to "Always open, 3 buttons"), remote.notifyOpen, remote::changeNotifyOpen, enabled = remote.notifyOn,
                )
                if (remote.notifyOpen && RemoteService.canStayOpen && Build.VERSION.SDK_INT >= 36 && !nm.canPostPromotedNotifications()) TextButton(
                    onClick = { open("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS", Settings.ACTION_APP_NOTIFICATION_SETTINGS) }, modifier = Modifier.padding(horizontal = 4.dp),
                ) { Text("Your phone has live updates off for this app: turn on") }
                ChoiceRow(
                    "Close it when idle", "With the TV not playing and no button pressed for",
                    listOf(15 to "15 min", 30 to "30 min", 60 to "1 hour", 0 to "Never"), remote.idleMinutes, remote::changeIdle, enabled = remote.notifyOn,
                )
            }
            Group("Phone") {
                ChoiceRow(
                    "Volume buttons turn", "While the remote is in your notifications",
                    listOf(RemoteService.VOLUME_PLAYING to "The TV while it plays", RemoteService.VOLUME_ALWAYS to "Always the TV", RemoteService.VOLUME_OFF to "The phone"),
                    remote.volumeMode, remote::changeVolumeMode, enabled = remote.notifyOn,
                )
                openDim?.let { Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { DimSettings(it, "Keep the app open, and dim it when left alone", "Off") } }
            }
        }
    }
}
