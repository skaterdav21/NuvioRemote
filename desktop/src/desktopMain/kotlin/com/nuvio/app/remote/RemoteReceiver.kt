package com.nuvio.app.remote

import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.player.PlayerCommand
import com.nuvio.app.features.player.PlayerControllerBridge
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.awt.Desktop
import java.awt.Frame
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Nuvio Remote's receiver: lets the Nuvio Remote phone app find this computer on the Wi-Fi and drive Nuvio on it,
 * like it drives Nuvio on a TV box.
 *
 *   GET  /nuvio-remote        who this is (the phone's search sweeps the network for it)
 *   GET  /state               what Nuvio shows: the player's title, episode, poster, playing, position and length
 *   POST /open    nuvio://…   a title's page (nuvio://meta?type=movie&id=tt…), a Watch Together code
 *                             (nuvio://party/CODE), an addon (stremio://host/manifest.json)
 *   POST /update              installs the waiting update (see RemoteUpdater): Nuvio quits and reopens
 *   POST /command <name>      play_pause, seek_back, seek_forward, volume_up, volume_down, back, subtitles,
 *                             audio, episodes, sources, chrome: the player's own keyboard commands
 *
 * Only answers devices on the local network (private and loopback addresses).
 */
object RemoteReceiver {
    const val PORT = 7171

    @Volatile private var server: HttpServer? = null

    fun start() {
        if (server != null) return
        Thread({
            for (port in listOf(PORT, PORT + 1, PORT + 2)) {
                val s = runCatching { HttpServer.create(InetSocketAddress(port), 8) }.getOrNull() ?: continue
                s.executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "nuvio-remote-receiver").apply { isDaemon = true } }
                s.createContext("/") { ex -> runCatching { handle(ex) }.onFailure { runCatching { reply(ex, 500, "error") } } }
                s.start()
                server = s
                RemoteUpdater.start()
                return@Thread
            }
        }, "nuvio-remote-start").apply { isDaemon = true }.start()
    }

    private fun local(a: InetAddress?): Boolean =
        a != null && (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress)

    private fun handle(ex: HttpExchange) {
        if (!local(ex.remoteAddress?.address)) return reply(ex, 403, "local network only")
        val body = ex.requestBody.use { it.readBytes() }.toString(Charsets.UTF_8).trim()
        when (ex.requestURI.path) {
            "/nuvio-remote" -> reply(ex, 200, info(), "application/json")
            "/state" -> reply(ex, 200, state(), "application/json")
            "/update" -> {
                if (RemoteUpdater.waiting == 0) runCatching { RemoteUpdater.check() }
                if (RemoteUpdater.waiting == 0) return reply(ex, 200, "up to date")
                RemoteUpdater.install()
                reply(ex, 200, "ok")
            }
            "/open" -> {
                val url = body.ifEmpty { ex.requestURI.query?.substringAfter("url=").orEmpty() }
                if (!url.startsWith("nuvio://", true) && !url.startsWith("stremio://", true)) return reply(ex, 400, "not a nuvio link")
                front()
                handleAppUrl(url)
                reply(ex, 200, "ok")
            }
            "/command" -> {
                val cmd = when (body.lowercase()) {
                    "play_pause" -> PlayerCommand.TogglePlayback
                    "pause" -> if (RemotePlayer.now?.playing == false) return reply(ex, 200, "ok") else PlayerCommand.TogglePlayback
                    "play" -> if (RemotePlayer.now?.playing == true) return reply(ex, 200, "ok") else PlayerCommand.TogglePlayback
                    "seek_back", "rewind" -> PlayerCommand.SeekBack
                    "seek_forward", "fast_forward" -> PlayerCommand.SeekForward
                    "volume_up" -> PlayerCommand.VolumeUp
                    "volume_down" -> PlayerCommand.VolumeDown
                    "back" -> PlayerCommand.Back
                    "subtitles" -> PlayerCommand.Subtitles
                    "audio" -> PlayerCommand.Audio
                    "episodes" -> PlayerCommand.Episodes
                    "sources" -> PlayerCommand.Sources
                    "chrome" -> PlayerCommand.ToggleChrome
                    else -> return reply(ex, 400, "unknown command")
                }
                reply(ex, 200, if (PlayerControllerBridge.dispatch(cmd)) "ok" else "no player")
            }
            else -> reply(ex, 404, "not found")
        }
    }

    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun state(): String {
        val n = RemotePlayer.now
        val p = AppPresenceState.current.value
        if (n != null) {
            return "{\"screen\":\"player\",\"title\":${q(n.title)},\"episode\":${q((p as? PresenceSnapshot.Player)?.episodeLabel.orEmpty())}," +
                "\"poster\":${q((p as? PresenceSnapshot.Player)?.posterUrl.orEmpty())},\"playing\":${n.playing}," +
                "\"positionMs\":${n.positionNow()},\"durationMs\":${n.durationMs},\"metaId\":${q(n.metaId)},\"type\":${q(n.type)}," +
                "\"videoId\":${q(n.videoId.orEmpty())},\"season\":${n.season ?: -1},\"episode_number\":${n.episode ?: -1}}"
        }
        return when (p) {
            is PresenceSnapshot.Player -> "{\"screen\":\"player\",\"title\":${q(p.title)},\"episode\":${q(p.episodeLabel.orEmpty())}," +
                "\"poster\":${q(p.posterUrl.orEmpty())},\"playing\":${p.isPlaying},\"positionMs\":${p.positionMs},\"durationMs\":${p.durationMs}}"
            is PresenceSnapshot.Details -> "{\"screen\":\"details\",\"title\":${q(p.title)}}"
            else -> "{\"screen\":\"browse\"}"
        }
    }

    private fun info(): String {
        val os = System.getProperty("os.name", "").lowercase()
        val kind = when {
            os.contains("mac") -> "macOS"
            os.contains("win") -> "Windows"
            else -> "Linux"
        }
        val name = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()
            ?.removeSuffix(".local")?.takeIf { it.isNotBlank() } ?: "Nuvio Desktop"
        return "{\"app\":\"Nuvio Desktop\",\"name\":${q(name)},\"os\":${q(kind)},\"receiver\":1,\"build\":${RemoteBuild.NUMBER},\"update\":${RemoteUpdater.waiting}}"
    }

    /** Brings Nuvio's window forward, so what the phone opened is seen. */
    private fun front() {
        runCatching {
            java.awt.EventQueue.invokeLater {
                for (f in Frame.getFrames()) if (f.isVisible) {
                    if (f.state == Frame.ICONIFIED) f.state = Frame.NORMAL
                    f.toFront()
                    f.requestFocus()
                }
                runCatching { if (Desktop.isDesktopSupported()) Desktop.getDesktop().requestForeground(true) }
            }
        }
    }

    private fun reply(ex: HttpExchange, code: Int, text: String, type: String = "text/plain") {
        val bytes = text.toByteArray()
        ex.responseHeaders.add("Content-Type", "$type; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
