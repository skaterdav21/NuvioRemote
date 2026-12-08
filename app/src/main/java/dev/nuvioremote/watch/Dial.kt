package dev.nuvioremote.watch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * DIAL, the "cast from the phone's YouTube" protocol smart TVs (LG webOS, Samsung, Roku, many others) answer: asks the
 * TV for its apps address over SSDP, then starts its YouTube app on a video. The TV must be on.
 */
object Dial {
    private const val ST = "urn:dial-multiscreen-org:service:dial:1"
    private val apps = ConcurrentHashMap<String, String>()

    /** The TV's DIAL apps address ("http://ip:port/apps/"), or null if it doesn't do DIAL. */
    suspend fun appsUrl(host: String): String? = withContext(Dispatchers.IO) {
        apps[host]?.let { return@withContext it }
        val location = search(host) ?: return@withContext null
        val c = URL(location).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4_000
            c.readTimeout = 4_000
            c.setRequestProperty("User-Agent", "NuvioRemote/DIAL")
            c.responseCode
            val url = c.getHeaderField("Application-URL")?.trim()?.let { if (it.endsWith("/")) it else "$it/" }
            url?.also { apps[host] = it }
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    /** SSDP search, straight to the TV and to the group, keeping the TV's answer. */
    private fun search(host: String): String? {
        val msg = (
            "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $ST\r\n\r\n"
            ).toByteArray()
        DatagramSocket().use { s ->
            s.soTimeout = 800
            val target = InetAddress.getByName(host)
            val group = InetAddress.getByName("239.255.255.250")
            val deadline = System.currentTimeMillis() + 4_000
            var sent = 0
            while (System.currentTimeMillis() < deadline) {
                if (sent < 3) {
                    runCatching { s.send(DatagramPacket(msg, msg.size, target, 1900)) }
                    runCatching { s.send(DatagramPacket(msg, msg.size, group, 1900)) }
                    sent++
                }
                val buf = ByteArray(2048)
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                if (p.address.hostAddress != target.hostAddress) continue
                val text = String(p.data, 0, p.length)
                if (!text.contains(ST, ignoreCase = true)) continue
                Regex("""(?im)^location:\s*(\S+)""").find(text)?.groupValues?.get(1)?.let { return it }
            }
        }
        return null
    }

    /** Starts YouTube on the TV at [videoId]. True when the TV took it. */
    suspend fun youTube(host: String, videoId: String): Boolean = withContext(Dispatchers.IO) {
        val base = appsUrl(host) ?: return@withContext false
        val c = URL(base + "YouTube").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 5_000
            c.readTimeout = 15_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain; charset=\"utf-8\"")
            c.outputStream.use { it.write("v=$videoId".toByteArray()) }
            c.responseCode in 200..299
        } catch (e: Exception) {
            false
        } finally {
            c.disconnect()
        }
    }
}
