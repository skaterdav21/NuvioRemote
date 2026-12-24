package dev.nuvioremote.party

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import dev.nuvioremote.screen.HereScreen
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL
import kotlin.coroutines.resume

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
            val found = coroutineScope {
                val ipads = async { ownScreens(4_000) }
                val locations = withContext(Dispatchers.IO) { ssdp() }
                locations.map { loc -> async(Dispatchers.IO) { describe(loc) } }.awaitAll() + ipads.await()
            }.filterNotNull().map { if (it.isOwn) it.copy(location = Dlna.ownLocation(it)) else it }.distinctBy { it.udn.ifBlank { it.location } }
            renderers = found.sortedWith(compareByDescending<Dlna.Renderer> { it.isLg }.thenBy { it.name })
            renderers
        } finally {
            searching = false
        }
    }

    /** The iPad at [location], if the app is open there now and it's still the same iPad. */
    suspend fun ownAt(location: String): Dlna.Renderer? = withContext(Dispatchers.IO) {
        describe(location, 1_500)?.takeIf { it.isOwn && it.udn.removePrefix("uuid:") == Dlna.ownId(location) }
    }

    /**
     * iPads with Nuvio Remote open, by what they announce (Bonjour): iOS keeps apps off the TV search's own port.
     * Looks for [timeoutMs], or until all of [wanted] (their ids) are found.
     */
    suspend fun ownScreens(timeoutMs: Long, wanted: Set<String> = emptySet()): List<Dlna.Renderer> {
        val nsd = app.getSystemService(NsdManager::class.java) ?: return emptyList()
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { seen.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { seen.close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        val out = mutableListOf<Dlna.Renderer>()
        try {
            nsd.discoverServices(Dlna.OWN_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(timeoutMs) {
                for (info in seen) {
                    val (host, port) = resolve(nsd, info) ?: continue
                    val r = withContext(Dispatchers.IO) { describe("http://$host:$port/nuvio/description.xml") } ?: continue
                    // Not this phone itself: it's in the lists as "This phone".
                    if (!r.isOwn || r.udn.removePrefix("uuid:") == HereScreen.id(app)) continue
                    out += r.copy(location = Dlna.ownLocation(r))
                    if (wanted.isNotEmpty() && out.mapNotNull { Dlna.ownId(it.location) }.containsAll(wanted)) break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Party.log(null, "iPad search failed: ${e.message}")
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return out
    }

    /** NsdManager resolves one service at a time, for the whole app: busy means try again shortly. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): Pair<String, Int>? {
        repeat(6) {
            var busy = false
            val r = withTimeoutOrNull(2_500) {
                suspendCancellableCoroutine<NsdServiceInfo?> { c ->
                    val l = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                            busy = code == NsdManager.FAILURE_ALREADY_ACTIVE
                            if (c.isActive) c.resume(null)
                        }
                        override fun onServiceResolved(i: NsdServiceInfo) { if (c.isActive) c.resume(i) }
                    }
                    runCatching { nsd.resolveService(info, l) }.onFailure { if (c.isActive) c.resume(null) }
                }
            }
            if (r != null) {
                val a = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses.firstOrNull { it is Inet4Address } else r.host
                return (a as? Inet4Address)?.hostAddress?.let { it to r.port }
            }
            if (!busy) return null
            delay(300)
        }
        return null
    }

    /** The TV player at [host] (searching if it isn't known yet). */
    suspend fun find(host: String): Dlna.Renderer? =
        renderers.firstOrNull { it.host == host } ?: search().firstOrNull { it.host == host }

    /** The phone's Wi-Fi: its network (to bind sockets to), interface name, IPv4 address and prefix length. */
    private data class Wifi(val network: Network?, val iface: NetworkInterface?, val address: Inet4Address?, val prefix: Int)

    private fun wifi(): Wifi {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val net = runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }.getOrNull()
        val lp = net?.let { runCatching { cm.getLinkProperties(it) }.getOrNull() }
        val la = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        val iface = lp?.interfaceName?.let { runCatching { NetworkInterface.getByName(it) }.getOrNull() }
        return Wifi(net, iface, la?.address as? Inet4Address, la?.prefixLength ?: 24)
    }

    /**
     * Discovery answers' locations. Three ways, since home networks lose multicast in different ways:
     *  - multicast M-SEARCH on the Wi-Fi interface (Android otherwise may send it out on mobile data),
     *    for media renderers, AVTransport and every root device;
     *  - the same search sent straight to every address on the Wi-Fi (/24 at most), which reaches TVs behind
     *    routers or mesh points that drop multicast;
     *  - every answer is logged, so a TV that answers but isn't a player shows up in the party log.
     */
    private fun ssdp(): Set<String> {
        val lockWifi = runCatching {
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("nuvio-remote-dlna").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        val out = linkedSetOf<String>()
        val answered = linkedSetOf<String>()
        val w = wifi()
        try {
            MulticastSocket(null as java.net.SocketAddress?).use { s ->
                s.reuseAddress = true
                s.bind(java.net.InetSocketAddress(0))
                runCatching { w.network?.bindSocket(s) }
                runCatching { w.iface?.let { s.networkInterface = it } }
                s.soTimeout = 300
                s.timeToLive = 4
                val group = InetAddress.getByName(Dlna.SSDP_HOST)
                val targets = listOf(Dlna.RENDERER, Dlna.AV_TRANSPORT, "upnp:rootdevice")
                fun send(to: InetAddress, st: String) {
                    val msg = Dlna.searchRequest(2, st).toByteArray()
                    runCatching { s.send(DatagramPacket(msg, msg.size, to, Dlna.SSDP_PORT)) }
                }
                val sweep = sweepHosts(w)
                val start = System.currentTimeMillis()
                val end = start + 4_000
                var round = 0
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    val elapsed = System.currentTimeMillis() - start
                    if (round < 3 && elapsed >= round * 1_000L) {
                        for (st in targets) send(group, st)
                        // Straight to every address, once (renderers only, to keep the answers few).
                        if (round == 0) for (h in sweep) send(h, Dlna.RENDERER)
                        round++
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val text = String(p.data, 0, p.length, Charsets.ISO_8859_1)
                        val from = p.address?.hostAddress.orEmpty()
                        Dlna.location(text)?.let {
                            if (out.add(it)) answered += "$from (${Dlna.header(text, "SERVER").orEmpty().take(60)})"
                        }
                    } catch (e: SocketTimeoutException) {
                        // keep listening until the end
                    }
                }
            }
        } catch (e: Exception) {
            Party.log(null, "TV search failed: ${e.javaClass.simpleName} ${e.message}")
        } finally {
            runCatching { lockWifi?.release() }
        }
        Party.log(
            null,
            "TV search on ${w.iface?.name ?: "?"} ${w.address?.hostAddress ?: "?"}/${w.prefix}: " +
                if (answered.isEmpty()) "no answers" else "answers from ${answered.joinToString()}",
        )
        return out
    }

    /** Every other address on the phone's Wi-Fi subnet (a /24 at most; nothing when the subnet isn't known). */
    private fun sweepHosts(w: Wifi): List<InetAddress> {
        val a = w.address ?: return emptyList()
        val prefix = w.prefix.coerceIn(24, 30)
        val ip = a.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
        val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        val net = ip and mask
        val count = (1L shl (32 - prefix)) - 2
        return (1..count).map { net + it }.filter { it != ip }.mapNotNull { v ->
            runCatching {
                InetAddress.getByAddress(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
            }.getOrNull()
        }
    }

    private fun describe(location: String, connectMs: Int = 2_500): Dlna.Renderer? = runCatching {
        val c = URL(location).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = 4_000
        c.setRequestProperty("User-Agent", "Android/14 UPnP/1.0 NuvioRemote/1.0")
        try {
            val xml = c.inputStream.bufferedReader().readText()
            Dlna.parseDescription(xml, location).also { r ->
                Party.log(
                    null,
                    "TV search: $location is " + (r?.let { "${it.manufacturer} ${it.name}, a player" }
                        ?: "\"${Regex("<friendlyName>(.*?)</friendlyName>").find(xml)?.groupValues?.get(1).orEmpty()}\", not a player"),
                )
            }
        } finally {
            c.disconnect()
        }
    }.onFailure { Party.log(null, "TV search: couldn't read $location: ${it.message}") }.getOrNull()
}
