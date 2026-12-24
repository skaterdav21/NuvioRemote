package dev.nuvioremote

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A small web server on this device: [answer] gets the path and the body, and gives a status and JSON. */
class FakeServer(
    /** Files to give as they are, by path. */
    private val files: Map<String, ByteArray> = emptyMap(),
    private val answer: (path: String, body: String) -> Pair<Int, String>,
) {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) {
                    runCatching {
                        c.use {
                            val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            val path = r.readLine().split(' ')[1]
                            var n = 0
                            while (true) {
                                val l = r.readLine()
                                if (l.isNullOrEmpty()) break
                                if (l.startsWith("content-length:", true)) n = l.substringAfter(':').trim().toInt()
                            }
                            val b = CharArray(n)
                            var got = 0
                            while (got < n) got += r.read(b, got, n - got).also { x -> check(x > 0) }
                            files[path]?.let { file ->
                                it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${file.size}\r\nConnection: close\r\n\r\n".toByteArray() + file)
                                return@runCatching
                            }
                            val (code, text) = answer(path, String(String(b).toByteArray(Charsets.ISO_8859_1)))
                            val out = text.toByteArray()
                            it.getOutputStream().write(
                                "HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray() + out,
                            )
                        }
                    }
                }
            }
        }
    }

    fun close() = server.close()
}
