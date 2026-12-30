package dev.nuvioremote.party

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale

/**
 * Turning TVs on (and boxes off).
 *
 *  - Android TV boxes: a wake key over ADB. A box in standby stays on the network, and waking it turns its TV on
 *    over HDMI-CEC too.
 *  - LG and other smart TVs: Wake-on-LAN, a "magic packet" with the TV's network (MAC) address. The TV needs it
 *    allowed (LG: "Turn on via Wi-Fi" / "Mobile TV On"). The MAC is learned while the TV is on: a box on the same
 *    network looks the TV's address up in its neighbor table (phone apps can't anymore), or it can be typed in.
 */
object Power {
    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("power", Context.MODE_PRIVATE) }

    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    // MARK: MAC addresses

    fun mac(host: String): String? = prefs.getString("mac.$host", null)

    fun setMac(host: String, mac: String?) {
        val clean = mac?.let(::normalize)
        prefs.edit().apply { if (clean == null) remove("mac.$host") else putString("mac.$host", clean) }.apply()
    }

    /** "a0:b1:C2-d3e4f5" in any of the usual forms to "A0:B1:C2:D3:E4:F5"; null when it isn't one. */
    fun normalize(text: String): String? {
        val hex = text.filter { it.isLetterOrDigit() }.uppercase(Locale.ROOT)
        if (hex.length != 12 || hex.any { it !in "0123456789ABCDEF" } || hex == "000000000000") return null
        return hex.chunked(2).joinToString(":")
    }

    /** The MAC in a neighbor-table line ("192.168.0.27 dev wlan0 lladdr a0:b1:… REACHABLE") or /proc/net/arp. */
    fun parseNeighbor(output: String, host: String): String? =
        output.lineSequence()
            .filter { line -> line.trim().split(Regex("\\s+")).firstOrNull() == host }
            .mapNotNull { line -> Regex("([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})").find(line)?.value?.let(::normalize) }
            .firstOrNull()

    /**
     * Learns the MACs of [tvHosts] that aren't known yet through any of [boxes] (Android TV boxes on the same
     * network, over ADB). A quick ping first, so the box has the TV in its neighbor table.
     */
    suspend fun learn(tvHosts: List<String>, boxes: List<String>) {
        val missing = tvHosts.filter { mac(it) == null }
        if (missing.isEmpty() || boxes.isEmpty()) return
        for (box in boxes) {
            val left = missing.filter { mac(it) == null }
            if (left.isEmpty()) return
            val link = PartyLink(app, box)
            try {
                withTimeoutOrNull(20_000) { link.connect() } ?: continue
                for (tv in left) {
                    runCatching { link.shell("ping -c 1 -W 1 $tv", 5_000) }
                    val out = runCatching { link.shell("ip neigh show $tv; cat /proc/net/arp", 6_000) }.getOrDefault("")
                    val m = parseNeighbor(out, tv)
                    if (m != null) {
                        setMac(tv, m)
                        Party.log(tv, "learned its network address $m through $box")
                    }
                }
            } catch (e: Exception) {
                Party.log(box, "couldn't look up TV addresses: ${e.message}")
            } finally {
                link.close()
            }
        }
    }

    // MARK: On and off

    /** Wakes an Android TV box (and its TV, over HDMI-CEC). */
    suspend fun wakeBox(host: String): Boolean {
        val link = PartyLink(app, host)
        return try {
            withTimeoutOrNull(15_000) { link.connect() } ?: return false
            link.shell("input keyevent KEYCODE_WAKEUP", 8_000)
            Party.log(host, "wake sent")
            true
        } catch (e: Exception) {
            Party.log(host, "wake failed: ${e.message}")
            false
        } finally {
            link.close()
        }
    }

    /** Pauses first, so Nuvio keeps the spot, then sleeps. */
    private const val SLEEP = "input keyevent KEYCODE_MEDIA_PAUSE; sleep 1; input keyevent KEYCODE_SLEEP"

    /** Puts an Android TV box to sleep (its TV follows over HDMI-CEC), pausing what plays. */
    suspend fun sleepBox(host: String): Boolean {
        val link = PartyLink(app, host)
        return try {
            withTimeoutOrNull(15_000) { link.connect() } ?: return false
            link.shell(SLEEP, 10_000)
            true
        } catch (e: Exception) {
            false
        } finally {
            link.close()
        }
    }

    /** Puts every box of [hosts] to sleep at once; how many of them answered. */
    suspend fun sleepAll(hosts: List<String>): Int = coroutineScope {
        hosts.map { async { sleepBox(it) } }.awaitAll().count { it }
    }

    /** One press of a power button: off when the box is on, on when it's asleep. What it did, or null when out of reach. */
    suspend fun toggleBox(host: String): Boolean? {
        val link = PartyLink(app, host)
        return try {
            withTimeoutOrNull(15_000) { link.connect() } ?: return null
            val on = !isAwake(link.shell("dumpsys power | grep -m1 mWakefulness=", 8_000))
            link.shell(if (on) "input keyevent KEYCODE_WAKEUP" else SLEEP, 10_000)
            on
        } catch (e: Exception) {
            Party.log(host, "power failed: ${e.message}")
            null
        } finally {
            link.close()
        }
    }

    /** Whether "mWakefulness=…" says the box is on; a screensaver (Dreaming) is on too, and so is an answer without it. */
    fun isAwake(power: String): Boolean =
        Regex("""mWakefulness=(\w+)""").find(power)?.groupValues?.get(1)?.let { it != "Asleep" && it != "Dozing" } ?: true

    /** Sends Wake-on-LAN to the TV at [host]; false when its MAC isn't known. */
    suspend fun wakeTv(host: String): Boolean {
        val m = mac(host) ?: return false
        withContext(Dispatchers.IO) { magic(m, host) }
        Party.log(host, "Wake-on-LAN sent to $m")
        return true
    }

    /** Turns on every TV in [members]: boxes over ADB, smart TVs over Wake-on-LAN. */
    suspend fun wakeAll(members: List<Party.Member>): Map<String, Boolean> = coroutineScope {
        members.map { m ->
            async { m.host to if (m.screenId != null) (DlnaFinder.ownAt(m.location!!) != null) else if (m.kind == Party.Kind.Tv) wakeTv(m.host) else wakeBox(m.host) }
        }.awaitAll().toMap()
    }

    /** The magic packet (6 × FF, then the MAC 16 times), three times, to every broadcast address that might reach it. */
    private fun magic(mac: String, host: String) {
        val bytes = mac.split(':').map { it.toInt(16).toByte() }.toByteArray()
        val packet = ByteArray(6) { 0xFF.toByte() } + (0 until 16).flatMap { bytes.toList() }
        val targets = linkedSetOf("255.255.255.255", subnetBroadcast() ?: "", host).filter { it.isNotEmpty() }
        val net = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }.getOrNull()
        DatagramSocket().use { s ->
            s.broadcast = true
            runCatching { net?.bindSocket(s) }
            repeat(3) {
                for (t in targets) for (port in intArrayOf(9, 7)) {
                    runCatching { s.send(DatagramPacket(packet, packet.size, InetAddress.getByName(t), port)) }
                }
                Thread.sleep(150)
            }
        }
    }

    private fun subnetBroadcast(): String? = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val net = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        val la = cm.getLinkProperties(net)?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return null
        val ip = la.address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
        val mask = (0xffffffffL shl (32 - la.prefixLength)) and 0xffffffffL
        val b = (ip and mask) or (mask.inv() and 0xffffffffL)
        "${(b shr 24) and 255}.${(b shr 16) and 255}.${(b shr 8) and 255}.${b and 255}"
    }.getOrNull()

    /** After a wake: waits up to [timeoutMs] for the TV's player to answer the search again. */
    suspend fun waitForTv(host: String, timeoutMs: Long = 30_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (DlnaFinder.search().any { it.host == host }) return true
            delay(2_000)
        }
        return false
    }
}
