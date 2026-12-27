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
 * The phone's small web server on the home network. Two jobs:
 *  - /relay/<token>: a source passed through the phone, for TV players that can't open it themselves (an https
 *    link an older TV refuses, a redirect it won't follow, request headers it can't send). Range requests go
 *    through, so the TV can seek.
 *  - the test video below.
 *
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

    private data class Relay(val url: String, val headers: Map<String, String>, val mime: String)

    /** What DLNA TVs (LG among them) look for on a stream: it streams, and it can be read from any byte. */
    private val dlnaHeaders =
        "transferMode.dlna.org: Streaming\r\n" +
            "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n"
    private val relays = java.util.concurrent.ConcurrentHashMap<String, Relay>()

    /** The URL a TV at [tvHost] can open, through the phone's address on that network. */
    @Synchronized
    fun urlFor(tvHost: String): String = base(tvHost) + "/$NAME"

    /** [url] (with [headers]) passed through this phone, for the TV at [tvHost]. [name] keeps the file type visible. */
    @Synchronized
    fun relayFor(tvHost: String, url: String, headers: Map<String, String>, name: String, mime: String = "video/x-matroska"): String {
        val token = java.util.UUID.nameUUIDFromBytes((url + headers).toByteArray()).toString().replace("-", "").take(20)
        relays[token] = Relay(url, headers, mime)
        val safe = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "video.mkv" }
        return base(tvHost) + "/relay/$token/$safe"
    }

    private val hls = HlsRelay { lastRequest = System.currentTimeMillis() }

    /** A stream that comes as a playlist, led through this phone in one quality (see [HlsRelay]). */
    @Synchronized
    fun streamFor(tvHost: String, url: String, headers: Map<String, String>): String {
        streaming = true
        return base(tvHost) + hls.add(url, headers)
    }
    @Volatile private var streaming = false

    private val sounds = java.util.concurrent.ConcurrentHashMap<String, dev.nuvioremote.speaker.FilmSound>()

    /** A film's sound for the speaker at [host], as a file. */
    @Synchronized
    fun soundFor(host: String, sound: dev.nuvioremote.speaker.FilmSound): String {
        streaming = true
        sounds.entries.removeAll { it.value.closed }
        val token = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
        sounds[token] = sound
        return base(host) + "/sound/$token.wav"
    }

    private fun base(tvHost: String): String {
        val s = server ?: start()
        lastRequest = System.currentTimeMillis()
        val ip = DatagramSocket().use { d ->
            d.connect(InetSocketAddress(tvHost, 5555))      // UDP: no packet sent, just picks the route
            (d.localAddress as? Inet4Address)?.hostAddress
        } ?: error("This phone has no address on the TV's network")
        return "http://$ip:${s.localPort}"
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
                // A paused party can sit for a while: keep relayed sources up for hours.
                val idle = if (relays.isEmpty() && !streaming) IDLE_MS else 4 * 3600_000L
                if (System.currentTimeMillis() - lastRequest > idle) {
                    relays.clear()
                    streaming = false
                    stop(s)
                }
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
            // The TV hung up halfway (a jump, or it was turned off): nothing to answer, and nothing to crash over.
            Thread({ runCatching { serve(c) } }, "test-video-client").apply { isDaemon = true }.start()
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
        val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()
        if (hls.has(path)) {
            // The screen closed the connection (a jump), or the source dropped: nothing to answer.
            try { hls.answer(path, parts[0] == "HEAD", range, out) } catch (e: java.io.IOException) { }
            return
        }
        if (path.startsWith("/sound/")) {
            val sound = sounds[path.removePrefix("/sound/").substringBefore('.')]?.takeIf { !it.closed }
            // The speaker closed the connection (a jump, or it was stopped): nothing to answer.
            try {
                if (sound != null) sound.answer(parts[0] == "HEAD", range, out) { lastRequest = System.currentTimeMillis() }
                else { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush() }
            } catch (e: java.io.IOException) { }
            return
        }
        if (path.startsWith("/relay/")) {
            val relay = relays[path.removePrefix("/relay/").substringBefore('/')]
            if (relay == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            relay(relay, parts[0] == "HEAD", range, out)
            return
        }
        if (parts.size < 2 || path != "/$NAME") {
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
                append(dlnaHeaders)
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

    /** Passes one request through to the source, Range included, and its answer back. */
    private fun relay(r: Relay, head: Boolean, range: String?, out: java.io.OutputStream) {
        val c = java.net.URL(r.url).openConnection() as java.net.HttpURLConnection
        try {
            c.instanceFollowRedirects = true
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.requestMethod = if (head) "HEAD" else "GET"
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) NuvioRemote")
            for ((k, v) in r.headers) c.setRequestProperty(k, v)
            if (range != null) c.setRequestProperty("Range", range)
            val code = c.responseCode
            val status = when (code) {
                200 -> "200 OK"; 206 -> "206 Partial Content"; 416 -> "416 Range Not Satisfiable"
                else -> "$code Upstream"
            }
            out.write(
                buildString {
                    append("HTTP/1.1 $status\r\n")
                    // The file type from its name: debrid servers often say application/octet-stream, which TVs refuse.
                    val type = c.contentType?.takeIf { it.startsWith("video/") } ?: r.mime
                    append("Content-Type: $type\r\n")
                    append(dlnaHeaders)
                    append("Accept-Ranges: bytes\r\n")
                    c.getHeaderField("Content-Length")?.let { append("Content-Length: $it\r\n") }
                    c.getHeaderField("Content-Range")?.let { append("Content-Range: $it\r\n") }
                    append("Connection: close\r\n\r\n")
                }.toByteArray(),
            )
            if (!head && code in 200..299) {
                val buf = ByteArray(128 * 1024)
                c.inputStream.use { data ->
                    while (true) {
                        val n = data.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        lastRequest = System.currentTimeMillis()
                    }
                }
            }
            out.flush()
        } catch (e: java.io.IOException) {
            // The TV closed the connection (a seek) or the source dropped: nothing to answer.
        } finally {
            c.disconnect()
        }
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
