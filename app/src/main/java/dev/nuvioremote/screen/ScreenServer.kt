package dev.nuvioremote.screen

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.nuvioremote.party.Dlna
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** The party screen's small web server, announced on the Wi-Fi so the phone running the party finds it. */
class ScreenServer(context: Context, private val name: String, private val protocol: ScreenProtocol, private val announce: Boolean = true) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val pool = Executors.newCachedThreadPool { Thread(it, "party-screen").apply { isDaemon = true } }
    private var server: ServerSocket? = null
    private var announced: NsdManager.RegistrationListener? = null

    /** Opens it; the port. The usual one, or the next free one. */
    fun start(): Int {
        val s = (PORT..PORT + 8).firstNotNullOfOrNull { p ->
            val s = ServerSocket()
            runCatching { s.reuseAddress = true; s.bind(InetSocketAddress(p)); s }.getOrElse { runCatching { s.close() }; null }
        } ?: error("No free port")
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: continue
                runCatching { pool.execute { runCatching { serve(c) } } }
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        if (announce) runCatching {
            nsd.registerService(
                NsdServiceInfo().apply { serviceName = name; serviceType = Dlna.OWN_SERVICE; port = s.localPort },
                NsdManager.PROTOCOL_DNS_SD, listener,
            )
            announced = listener
        }
        return s.localPort
    }

    fun stop() {
        announced?.let { runCatching { nsd.unregisterService(it) } }
        announced = null
        runCatching { server?.close() }
        server = null
        pool.shutdown()
    }

    private fun serve(c: Socket): Unit = c.use {
        it.soTimeout = 10_000
        val input = it.getInputStream().buffered()
        val first = line(input)?.split(' ') ?: return
        if (first.size < 2) return
        var length = 0
        var action = ""
        while (true) {
            val l = line(input) ?: return
            if (l.isEmpty()) break
            val value = l.substringAfter(':').trim()
            when (l.substringBefore(':').lowercase()) {
                "content-length" -> length = value.toIntOrNull() ?: 0
                "soapaction" -> action = value
            }
        }
        if (length !in 0..MAX_BODY) return
        val body = ByteArray(length)
        var n = 0
        while (n < length) {
            val r = input.read(body, n, length - n)
            if (r < 0) return
            n += r
        }
        val a = protocol.answer(first[0], first[1], action, String(body))
        val bytes = a.body.toByteArray()
        val status = when (a.code) { 200 -> "200 OK"; 404 -> "404 Not Found"; else -> "500 Internal Server Error" }
        with(it.getOutputStream()) {
            write("HTTP/1.1 $status\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
            flush()
        }
    }

    /** One header line; null at the end or when it's far too long. */
    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (out.length < 8_192) {
            when (val b = input.read()) {
                -1 -> return null
                '\n'.code -> return out.toString().trimEnd('\r')
                else -> out.append(b.toChar())
            }
        }
        return null
    }

    companion object {
        const val PORT = 7272
        private const val MAX_BODY = 262_144
    }
}
