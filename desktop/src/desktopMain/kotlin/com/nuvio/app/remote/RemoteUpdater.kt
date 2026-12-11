package com.nuvio.app.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.Desktop
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Updates for this build of Nuvio Desktop (with Nuvio Remote's receiver), from the NuvioRemote repo's
 * "desktop-latest" release: each installer there has a version-<platform>.txt beside it holding its build number.
 * Checked shortly after start and every 6 hours; a banner offers it, and Update installs it in place and reopens Nuvio.
 * (The official updater is switched off by patch.py: its builds don't have the receiver.)
 */
object RemoteUpdater {
    private const val BASE = "https://github.com/skaterdav21/NuvioRemote/releases/download/desktop-latest/"

    sealed interface State {
        data object Idle : State
        data class Available(val build: Int) : State
        data class Downloading(val build: Int, val percent: Int) : State
        data class Failed(val build: Int, val why: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val os = System.getProperty("os.name", "").lowercase()
    private val mac = os.contains("mac")
    private val windows = os.contains("win")

    /** "macOS-x86_64", "macOS-arm64", "Windows-x64", or null where there's no installer. */
    private val platform: String? = run {
        val arch = System.getProperty("os.arch", "").lowercase()
        when {
            mac && (arch == "aarch64" || arch == "arm64") -> "macOS-arm64"
            mac -> "macOS-x86_64"
            windows -> "Windows-x64"
            else -> null
        }
    }
    private val installer get() = "Nuvio-Desktop-Remote-$platform." + if (mac) "dmg" else "msi"

    @Volatile private var started = false
    @Volatile private var later = 0

    fun start() {
        if (started || platform == null || RemoteBuild.NUMBER <= 0) return
        started = true
        thread(name = "nuvio-remote-updater", isDaemon = true) {
            Thread.sleep(15_000)
            while (true) {
                runCatching { check() }
                Thread.sleep(6 * 60 * 60 * 1000L)
            }
        }
    }

    /** The newest build there is (0: unknown), and shows the banner when it's newer than this one. */
    fun check(): Int {
        val p = platform ?: return 0
        val latest = get(BASE + "version-$p.txt").trim().toIntOrNull() ?: return 0
        if (latest > RemoteBuild.NUMBER && latest != later && _state.value !is State.Downloading) {
            _state.value = State.Available(latest)
        }
        return latest
    }

    /** For the phone app: the build waiting, or 0. */
    val waiting: Int
        get() = when (val s = _state.value) {
            is State.Available -> s.build
            is State.Downloading -> s.build
            is State.Failed -> s.build
            State.Idle -> 0
        }

    fun later() {
        later = waiting
        _state.value = State.Idle
    }

    /** Downloads the installer, then quits Nuvio, puts the new one in place and opens it again. */
    fun install() {
        val build = waiting.takeIf { it > 0 } ?: return
        if (_state.value is State.Downloading) return
        _state.value = State.Downloading(build, 0)
        thread(name = "nuvio-remote-update", isDaemon = true) {
            runCatching {
                val dir = File(System.getProperty("java.io.tmpdir"), "nuvio-remote-update").apply { deleteRecursively(); mkdirs() }
                val file = File(dir, installer)
                download(BASE + installer, file) { _state.value = State.Downloading(build, it) }
                if (mac) installMac(file) else installWindows(file)
                Thread.sleep(400)
                exitProcess(0)
            }.onFailure { _state.value = State.Failed(build, it.message ?: "Download failed") }
        }
    }

    /** Opens the release page: for when installing here fails. */
    fun openDownload() {
        runCatching { Desktop.getDesktop().browse(URI(BASE.removeSuffix("download/desktop-latest/") + "tag/desktop-latest")) }
    }

    private fun appPath(): String? = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }

    private fun installMac(dmg: File) {
        val app = appPath()?.let { p -> p.substring(0, p.indexOf(".app/").takeIf { it > 0 }?.plus(4) ?: return@let null) }
            ?: "/Applications/Nuvio.app"
        val script = File(dmg.parentFile, "install.sh")
        script.writeText(
            """
            #!/bin/sh
            PID="$1"; DMG="$2"; APP="$3"
            while kill -0 "${'$'}PID" 2>/dev/null; do sleep 0.5; done
            MNT=${'$'}(mktemp -d /tmp/nuvio-update.XXXXXX)
            if ! hdiutil attach -nobrowse -quiet -mountpoint "${'$'}MNT" "${'$'}DMG"; then open "${'$'}DMG"; exit 1; fi
            SRC=${'$'}(ls -d "${'$'}MNT"/*.app | head -1)
            rm -rf "${'$'}APP.old"
            if mv "${'$'}APP" "${'$'}APP.old" && ditto "${'$'}SRC" "${'$'}APP"; then
              rm -rf "${'$'}APP.old"
            else
              rm -rf "${'$'}APP"; mv "${'$'}APP.old" "${'$'}APP"
              hdiutil detach -quiet "${'$'}MNT"; open "${'$'}DMG"; exit 1
            fi
            xattr -dr com.apple.quarantine "${'$'}APP" 2>/dev/null
            hdiutil detach -quiet "${'$'}MNT"
            rm -f "${'$'}DMG"
            open "${'$'}APP"
            """.trimIndent() + "\n",
        )
        ProcessBuilder("/usr/bin/nohup", "/bin/sh", script.absolutePath, ProcessHandle.current().pid().toString(), dmg.absolutePath, app)
            .redirectOutput(File(dmg.parentFile, "install.log")).redirectErrorStream(true).start()
    }

    private fun installWindows(msi: File) {
        val exe = appPath() ?: ""
        val script = File(msi.parentFile, "install.cmd")
        script.writeText(
            """
            @echo off
            :wait
            tasklist /FI "PID eq %1" 2>nul | find "%1" >nul && (timeout /t 1 /nobreak >nul & goto wait)
            msiexec /i "%~2" /passive /norestart
            if errorlevel 1 (start "" "%~2" & exit /b)
            if not "%~3"=="" start "" "%~3"
            """.trimIndent().replace("\n", "\r\n") + "\r\n",
        )
        ProcessBuilder("cmd", "/c", script.absolutePath, ProcessHandle.current().pid().toString(), msi.absolutePath, exe)
            .redirectOutput(File(msi.parentFile, "install.log")).redirectErrorStream(true).start()
    }

    private fun open(url: String): HttpURLConnection {
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "NuvioDesktopRemote")
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(URL(u), c.getHeaderField("Location")).toString()
                c.disconnect()
            } else {
                if (code !in 200..299) error("HTTP $code")
                return c
            }
        }
        error("Too many redirects")
    }

    private fun get(url: String): String = open(url).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }

    private fun download(url: String, to: File, progress: (Int) -> Unit) {
        val c = open(url)
        val total = c.contentLengthLong
        c.inputStream.use { input ->
            to.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                var done = 0L
                var shown = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != shown) { shown = pct; progress(pct) }
                }
            }
        }
        if (total > 0 && to.length() != total) error("Download incomplete")
    }
}

/** The update banner, over Nuvio's window (top center). */
@Composable
fun RemoteUpdateBanner() {
    val s by RemoteUpdater.state.collectAsState()
    if (s == RemoteUpdater.State.Idle) return
    Box(Modifier.fillMaxSize().padding(top = 44.dp), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xF2181818))
                .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val text = when (val st = s) {
                is RemoteUpdater.State.Available -> "Nuvio update ready (build ${st.build})"
                is RemoteUpdater.State.Downloading -> "Downloading update… ${st.percent}%"
                is RemoteUpdater.State.Failed -> "Update failed: ${st.why}"
                RemoteUpdater.State.Idle -> ""
            }
            Text(text, color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.width(8.dp))
            when (s) {
                is RemoteUpdater.State.Available -> {
                    BannerButton("Update", Color(0xFFE50914), Color.White) { RemoteUpdater.install() }
                    BannerButton("Later", Color.Transparent, Color(0xFFBBBBBB)) { RemoteUpdater.later() }
                }
                is RemoteUpdater.State.Failed -> {
                    BannerButton("Download", Color(0xFFE50914), Color.White) { RemoteUpdater.openDownload(); RemoteUpdater.later() }
                    BannerButton("Later", Color.Transparent, Color(0xFFBBBBBB)) { RemoteUpdater.later() }
                }
                else -> Spacer(Modifier.width(10.dp))
            }
        }
    }
}

@Composable
private fun BannerButton(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Text(
        label,
        color = fg,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
