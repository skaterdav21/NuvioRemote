package dev.nuvioremote

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates from inside the app: checks the repo's latest-build release (on opening, at most every few hours, or by
 * hand), shows what changed, downloads the APK with progress and hands it to Android's installer.
 */
object Updater {
    private const val REPO = "skaterdav21/NuvioRemote"
    private const val CHECK_EVERY_MS = 4 * 3_600_000L

    data class Update(val build: Long, val version: String, val url: String, val size: Long, val commit: String?, val notes: List<String>)

    /** The update to offer (the popup shows it), or null. */
    var offer by mutableStateOf<Update?>(null)
    var checking by mutableStateOf(false)
        private set
    /** Download progress 0..1 while downloading; null otherwise. */
    var progress by mutableStateOf<Float?>(null)
        private set
    var problem by mutableStateOf<String?>(null)

    fun installedBuild(context: Context): Long =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0L)

    fun installedVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun prefs(c: Context) = c.getSharedPreferences("updater", Context.MODE_PRIVATE)

    /**
     * Looks for a newer build. [manual]: asked from settings (ignores the timer and "Later"); returns a line for
     * the screen. Automatic checks stay quiet unless there is one.
     */
    suspend fun check(context: Context, manual: Boolean = false): String {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (!manual && now - p.getLong("checkedAt", 0) < CHECK_EVERY_MS) return ""
        checking = true
        try {
            val u = withContext(Dispatchers.IO) { latest(context) } ?: return "Couldn't reach GitHub."
            p.edit().putLong("checkedAt", now).apply()
            val mine = installedBuild(context)
            if (u.build <= mine) return "You have the latest (${installedVersion(context)}, build $mine)."
            if (!manual && p.getLong("skipped", 0) == u.build) return ""
            offer = u
            return "Update available: ${u.version} (build ${u.build})."
        } finally {
            checking = false
        }
    }

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "NuvioRemote")
            if (c.responseCode !in 200..299) error("GitHub answered ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun latest(context: Context): Update? = runCatching {
        val r = JSONObject(get("https://api.github.com/repos/$REPO/releases/tags/latest-build"))
        val assets = r.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
            ?: return@runCatching null
        val name = apk.getString("name")
        val m = Regex("""-(\d+(?:\.\d+)*)-build(\d+)\.apk$""").find(name) ?: return@runCatching null
        val commit = Regex("""at ([0-9a-f]{7,40})""").find(r.optString("body"))?.groupValues?.get(1)
        Update(m.groupValues[2].toLong(), m.groupValues[1], apk.getString("browser_download_url"), apk.optLong("size"), commit, notes(context, commit))
    }.getOrNull()

    /** What changed: commit subjects between this build and the new one (when both are known). */
    private fun notes(context: Context, to: String?): List<String> = runCatching {
        val from = context.getString(R.string.build_commit).takeIf { it.isNotBlank() } ?: return@runCatching emptyList()
        if (to == null || from.startsWith(to)) return@runCatching emptyList()
        val o = JSONObject(get("https://api.github.com/repos/$REPO/compare/$from...$to"))
        val commits = o.getJSONArray("commits")
        (0 until commits.length()).map { commits.getJSONObject(it).getJSONObject("commit").getString("message").lineSequence().first().trim() }
            .filter { it.isNotBlank() && !it.matches(Regex("""^(\d+\.\d+|Fix (test|compile).*|Merge .*)$""", RegexOption.IGNORE_CASE)) }
            .reversed().take(15)
    }.getOrDefault(emptyList())

    fun later(context: Context) {
        offer?.let { prefs(context).edit().putLong("skipped", it.build).apply() }
        offer = null
    }

    /** Downloads the APK (with progress), then opens Android's installer. */
    suspend fun install(context: Context, u: Update) {
        problem = null
        // Android asks once whether this app may install apps; send the person there first.
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            problem = "Allow \"Install unknown apps\" for Nuvio Remote, then tap Update again."
            return
        }
        progress = 0f
        try {
            val file = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
                val f = File(dir, "NuvioRemote-${u.build}.apk")
                val c = URL(u.url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "NuvioRemote")
                try {
                    if (c.responseCode !in 200..299) error("GitHub answered ${c.responseCode}")
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: u.size
                    c.inputStream.use { input ->
                        f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) withContext(Dispatchers.Main) { progress = (done.toFloat() / total).coerceIn(0f, 1f) }
                            }
                        }
                    }
                } finally {
                    c.disconnect()
                }
                f
            }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            offer = null
        } catch (e: Exception) {
            problem = "Download failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            progress = null
        }
    }
}

/** The "Update available" popup: what's new, then Update (download with progress, then install) or Later. */
@Composable
fun UpdatePopup() {
    val u = Updater.offer ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloading = Updater.progress != null
    AlertDialog(
        onDismissRequest = { if (!downloading) Updater.later(context) },
        title = { Text("Update available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Nuvio Remote ${u.version} (build ${u.build}). You have ${Updater.installedVersion(context)} (build ${Updater.installedBuild(context)}).",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (u.notes.isNotEmpty()) {
                    Text("What's new", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (n in u.notes) Text("• $n", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Updater.progress?.let { p ->
                    Text("Downloading… ${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
                Updater.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !downloading, onClick = { scope.launch { Updater.install(context, u) } }) { Text("Update") }
        },
        dismissButton = { TextButton(enabled = !downloading, onClick = { Updater.later(context) }) { Text("Later") } },
    )
}

/** For settings: the version, and Check for updates. */
@Composable
fun UpdateRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var line by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("App updates", style = MaterialTheme.typography.titleMedium)
        Text(
            "Nuvio Remote ${Updater.installedVersion(context)} (build ${Updater.installedBuild(context)})",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(enabled = !Updater.checking, onClick = { scope.launch { line = Updater.check(context, manual = true) } }) {
            Text(if (Updater.checking) "Checking…" else "Check for updates")
        }
        line?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
