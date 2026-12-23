package dev.nuvioremote

import android.os.SystemClock
import dev.nuvioremote.party.Party
import dev.nuvioremote.screen.ScreenProtocol
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/** Answers like the iPad, tablet and PC apps; its "video" is a clock. Takes 1.5 s to open, 0.3 s to jump. */
class TestScreen(val host: String, val name: String, val refusesDirect: Boolean = false, val refusesAll: Boolean = false) : ScreenProtocol.Player {
    val id: String = UUID.randomUUID().toString()
    val member = Party.Member(host, name, Party.Kind.Tv, "http://$host:7300/nuvio/$id/description.xml")
    val opened = mutableListOf<String>()
    private var url = ""
    private var base = 0.0
    private var at = 0L
    private var rate = 1f
    private var playing = false
    private var readyAt = 0L
    private var failed = false
    @Volatile var level = 100
    @Volatile var askSound = false
    private val protocol = ScreenProtocol(id, "Test", { name }, this)
    private val server = ServerSocket(7300, 50, InetAddress.getByName(host))

    init { thread(isDaemon = true) { while (!server.isClosed) runCatching { server.accept() }.getOrNull()?.let { c -> thread(isDaemon = true) { runCatching { serve(c) } } } } }

    private fun serve(c: Socket) = c.use {
        val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)      // one char a byte, as Content-Length counts
        val first = r.readLine().split(' ')
        var n = 0; var action = ""
        while (true) {
            val l = r.readLine(); if (l.isEmpty()) break
            if (l.startsWith("content-length:", true)) n = l.substringAfter(':').trim().toInt()
            if (l.startsWith("soapaction:", true)) action = l.substringAfter(':').trim()
        }
        val body = CharArray(n); var got = 0
        while (got < n) got += r.read(body, got, n - got)
        val a = protocol.answer(first[0], first[1], action, String(String(body).toByteArray(Charsets.ISO_8859_1)))
        val b = a.body.toByteArray()
        it.getOutputStream().write("HTTP/1.1 ${a.code} X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
    }

    @Synchronized fun position(now: Long = SystemClock.elapsedRealtime()): Long =
        (base + if (playing) (now - at).coerceAtLeast(0L) * rate else 0f).toLong()
    @Synchronized private fun settle(ms: Long = position()) { base = ms.toDouble(); at = maxOf(SystemClock.elapsedRealtime(), readyAt) }
    @Synchronized override fun open(url: String, title: String, headers: Map<String, String>) {
        opened += url; this.url = url; playing = true; rate = 1f
        failed = refusesAll || (refusesDirect && !url.contains("/relay/"))
        readyAt = SystemClock.elapsedRealtime() + 1_500; settle(0)
    }
    @Synchronized override fun play() { settle(); playing = true }
    @Synchronized override fun pause() { settle(); playing = false }
    @Synchronized override fun stop() { url = ""; playing = false; failed = false; settle(0) }
    @Synchronized override fun seek(positionMs: Long) { readyAt = SystemClock.elapsedRealtime() + 300; settle(positionMs) }
    @Synchronized override fun speed(rate: Float) { settle(); this.rate = rate }
    override fun level(percent: Int) { level = percent }
    override fun volume(step: Int) {}
    @Volatile var dimmed = false
    override fun dim(on: Boolean) { dimmed = on }
    val stopped: Boolean @Synchronized get() = url.isEmpty()
    @Synchronized override fun state(forState: Boolean) = ScreenProtocol.State(
        when {
            url.isEmpty() -> "NO_MEDIA_PRESENT"
            failed -> "STOPPED"
            SystemClock.elapsedRealtime() < readyAt -> "TRANSITIONING"
            playing -> "PLAYING"
            else -> "PAUSED_PLAYBACK"
        },
        failed, position(), 3_600_000L, rate, url, (forState && askSound).also { if (it) askSound = false },
    )
    val on: Boolean @Synchronized get() = playing && url.isNotEmpty() && !failed
    fun close() = server.close()
}
