package dev.nuvioremote.party

import android.content.Context
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Finds the TVs on the Wi-Fi that have a built-in player for links (DLNA media renderers: LG webOS, most Samsung
 * and Sony TVs). An SSDP search, sent twice since UDP gets lost, then each TV's description for its name and its
 * AVTransport address. [renderers] is what the party's TV list shows.
 */
object DlnaFinder {
    var renderers by mutableStateOf<List<Dlna.Renderer>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set

    private lateinit var app: Context
    private val lock = Mutex()

    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    /** Searches for about 3 s; keeps TVs found before that didn't answer this time only if asked to. */
    suspend fun search(): List<Dlna.Renderer> = lock.withLock {
        searching = true
        try {
            val locations = withContext(Dispatchers.IO) { ssdp() }
            val found = coroutineScope {
                locations.map { loc -> async(Dispatchers.IO) { describe(loc) } }.awaitAll()
            }.filterNotNull().distinctBy { it.udn.ifBlank { it.location } }
            renderers = found.sortedWith(compareByDescending<Dlna.Renderer> { it.isLg }.thenBy { it.name })
            renderers
        } finally {
            searching = false
        }
    }

    /** The TV player at [host] (searching if it isn't known yet). */
    suspend fun find(host: String): Dlna.Renderer? =
        renderers.firstOrNull { it.host == host } ?: search().firstOrNull { it.host == host }

    private fun ssdp(): Set<String> {
        val lockWifi = runCatching {
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("nuvio-remote-dlna").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val out = linkedSetOf<String>()
        try {
            MulticastSocket(null as java.net.SocketAddress?).use { s ->
                s.reuseAddress = true
                s.bind(java.net.InetSocketAddress(0))
                s.soTimeout = 400
                s.timeToLive = 4
                val group = InetAddress.getByName(Dlna.SSDP_HOST)
                val msg = Dlna.searchRequest(2).toByteArray()
                val packet = DatagramPacket(msg, msg.size, group, Dlna.SSDP_PORT)
                val end = System.currentTimeMillis() + 3_200
                var sent = 0
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    if (sent < 3 && System.currentTimeMillis() > end - 3_200 + sent * 900L) {
                        runCatching { s.send(packet) }
                        sent++
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        Dlna.location(String(p.data, 0, p.length, Charsets.ISO_8859_1))?.let { out += it }
                    } catch (e: SocketTimeoutException) {
                        // keep listening until the end
                    }
                }
            }
        } catch (e: Exception) {
            // No Wi-Fi, multicast blocked: nothing found.
        } finally {
            runCatching { lockWifi?.release() }
        }
        return out
    }

    private fun describe(location: String): Dlna.Renderer? = runCatching {
        val c = URL(location).openConnection() as HttpURLConnection
        c.connectTimeout = 2_500
        c.readTimeout = 4_000
        try {
            Dlna.parseDescription(c.inputStream.bufferedReader().readText(), location)
        } finally {
            c.disconnect()
        }
    }.getOrNull()
}
