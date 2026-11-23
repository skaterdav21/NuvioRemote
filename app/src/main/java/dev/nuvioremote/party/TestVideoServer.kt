package dev.nuvioremote.party

import android.content.Context
import java.io.InputStream
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * Serves the 2-minute test video in the app (assets/party-test.mp4) to the TVs on the home network, for "Check the
 * TVs". The check used to play a public sample video; Google took those down, and a check that depends on someone
 * else's server says nothing about your TVs. Range requests are answered, so players can seek.
 *
 * Starts on first use, on a free port, and stops after a few minutes without a request.
 */
class TestVideoServer private constructor(private val context: Context) {
    private var server: ServerSocket? = null
    @Volatile private var lastRequest = 0L
    private val size: Long by lazy { context.assets.openFd(ASSET).use { it.length } }

    /** The URL a TV at [tvHost] can open, through the phone's address on that network. */
    @Synchronized
    fun urlFor(tvHost: String): String {
        val s = server ?: start()
        val ip = DatagramSocket().use { d ->
            d.connect(InetSocketAddress(tvHost, 5555))      // UDP: no packet sent, just picks the route
            (d.localAddress as? Inet4Address)?.hostAddress
        } ?: error("This phone has no address on the TV's network")
        return "http://$ip:${s.localPort}/$NAME"
    }

    private fun start(): ServerSocket {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(0))
        server = s
        lastRequest = System.currentTimeMillis()
        Thread({ accept(s) }, "test-video").apply { isDaemon = true }.start()
        Thread({
            while (!s.isClosed) {
                Thread.sleep(30_000)
                if (System.currentTimeMillis() - lastRequest > IDLE_MS) stop(s)
            }
        }, "test-video-idle").apply { isDaemon = true }.start()
        return s
    }

    @Synchronized
    private fun stop(s: ServerSocket) {
        runCatching { s.close() }
        if (server === s) server = null
    }

    private fun accept(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: SocketException) { return }
            Thread({ serve(c) }, "test-video-client").apply { isDaemon = true }.start()
        }
    }

    private fun serve(c: Socket) = c.use {
        lastRequest = System.currentTimeMillis()
        it.soTimeout = 15_000
        val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = input.readLine() ?: return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        val parts = request.split(' ')
        val out = it.getOutputStream().buffered()
        if (parts.size < 2 || parts[1].substringBefore('?') != "/$NAME") {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        val head = parts[0] == "HEAD"
        // "bytes=a-b", "bytes=a-": one range is all players ask for.
        var from = 0L
        var to = size - 1
        val partial = range?.startsWith("bytes=") == true
        if (partial) {
            val r = range!!.removePrefix("bytes=").substringBefore(',')
            val a = r.substringBefore('-').trim()
            val b = r.substringAfter('-', "").trim()
            if (a.isEmpty() && b.isNotEmpty()) from = (size - b.toLong()).coerceAtLeast(0)   // last n bytes
            else {
                from = a.toLongOrNull() ?: 0L
                if (b.isNotEmpty()) to = minOf(b.toLong(), size - 1)
            }
            if (from >= size) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
        }
        val length = to - from + 1
        val status = if (partial) "206 Partial Content" else "200 OK"
        out.write(
            buildString {
                append("HTTP/1.1 $status\r\n")
                append("Content-Type: video/mp4\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $length\r\n")
                if (partial) append("Content-Range: bytes $from-$to/$size\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(),
        )
        if (!head) {
            context.assets.open(ASSET).use { data -> copy(data, out, from, length) }
        }
        out.flush()
    }

    private fun copy(data: InputStream, out: java.io.OutputStream, from: Long, length: Long) {
        var skip = from
        while (skip > 0) {
            val n = data.skip(skip)
            if (n <= 0) return
            skip -= n
        }
        val buf = ByteArray(64 * 1024)
        var left = length
        while (left > 0) {
            val n = data.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
            lastRequest = System.currentTimeMillis()
        }
    }

    companion object {
        private const val ASSET = "party-test.mp4"
        private const val NAME = "nuvio-remote-test.mp4"
        private const val IDLE_MS = 5 * 60_000L

        /** 2 minutes, so the check's seek to 1:00 lands inside it. */
        const val DURATION_MS = 120_000L

        @Volatile private var instance: TestVideoServer? = null

        fun get(context: Context): TestVideoServer =
            instance ?: synchronized(this) { instance ?: TestVideoServer(context.applicationContext).also { instance = it } }
    }
}
