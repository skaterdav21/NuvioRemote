package dev.nuvioremote.watch

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL

/**
 * Computers running Nuvio Desktop with the remote's receiver (built from this repo's desktop/ folder, for macOS and
 * Windows): found by asking every address on the Wi-Fi, then driven like a TV box (open a title's page, join a
 * Watch Together code, add an addon, and the player's controls).
 */
object Computers {
    data class Computer(val host: String, val port: Int, val name: String, val os: String)

    const val PORT = 7171
    val found = mutableStateListOf<Computer>()
    var searching by mutableStateOf(false)
        private set

    private lateinit var app: Context
    /** When the whole Wi-Fi was last swept (elapsedRealtime); known computers are checked every time. */
    private var lastSweep = 0L

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        // The ones seen before show at once; a search confirms them.
        app.getSharedPreferences("computers", Context.MODE_PRIVATE).getStringSet("seen", emptySet()).orEmpty().mapNotNull { line ->
            val p = line.split('|')
            if (p.size < 4) null else Computer(p[0], p[1].toIntOrNull() ?: PORT, p[2], p[3])
        }.let { found.addAll(it) }
    }

    /** Sweeps the Wi-Fi (its /24) for receivers; a few seconds. */
    suspend fun search(context: Context): List<Computer> {
        init(context)
        if (searching) return found.toList()
        searching = true
        try {
            val base = wifiBase() ?: return found.toList()
            val now = android.os.SystemClock.elapsedRealtime()
            // The ones known answer quickly; the whole network is swept at most every 10 minutes (it's 254 calls).
            val known = coroutineScope { found.toList().map { c -> async(Dispatchers.IO) { probe(c.host) } }.awaitAll().filterNotNull() }
            val hits = if (known.isNotEmpty() && now - lastSweep < 10 * 60_000L) known else {
                lastSweep = now
                val gate = Semaphore(48)
                coroutineScope {
                    (1..254).map { i ->
                        async(Dispatchers.IO) { gate.withPermit { probe("$base.$i") } }
                    }.awaitAll().filterNotNull()
                }
            }
            withContext(Dispatchers.Main) {
                found.clear()
                found.addAll(hits.sortedBy { it.name.lowercase() })
            }
            app.getSharedPreferences("computers", Context.MODE_PRIVATE).edit()
                .putStringSet("seen", hits.map { "${it.host}|${it.port}|${it.name}|${it.os}" }.toSet()).apply()
            return hits
        } finally {
            searching = false
        }
    }

    private fun wifiBase(): String? {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val net = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } ?: return null
        val a = cm.getLinkProperties(net)?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: return null
        return a.substringBeforeLast('.')
    }

    private fun probe(host: String): Computer? {
        for (port in listOf(PORT, PORT + 1)) {
            val c = runCatching { URL("http://$host:$port/nuvio-remote").openConnection() as HttpURLConnection }.getOrNull() ?: continue
            try {
                c.connectTimeout = 450
                c.readTimeout = 1200
                if (c.responseCode != 200) continue
                val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                if (o.optInt("receiver") < 1) continue
                return Computer(host, port, o.optString("name").ifBlank { host }, o.optString("os"))
            } catch (_: Exception) {
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    private suspend fun post(c: Computer, path: String, body: String): String = withContext(Dispatchers.IO) {
        val conn = URL("http://${c.host}:${c.port}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 3_000
            conn.readTimeout = 8_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error(text.ifBlank { "the computer answered $code" })
            text
        } finally {
            conn.disconnect()
        }
    }

    /** A nuvio:// (or stremio://) link in Nuvio on the computer. */
    suspend fun open(c: Computer, uri: String) {
        post(c, "/open", uri)
    }

    /** What Nuvio on the computer shows: the player's title and episode, or a title's page. */
    data class State(val screen: String, val title: String, val episode: String, val playing: Boolean)

    suspend fun state(c: Computer): State? = withContext(Dispatchers.IO) {
        val conn = runCatching { URL("http://${c.host}:${c.port}/state").openConnection() as HttpURLConnection }.getOrNull() ?: return@withContext null
        try {
            conn.connectTimeout = 2_000
            conn.readTimeout = 3_000
            if (conn.responseCode != 200) return@withContext null
            parseState(conn.inputStream.bufferedReader().use { it.readText() })
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseState(text: String): State? = runCatching {
        val o = JSONObject(text)
        State(o.optString("screen"), o.optString("title"), o.optString("episode"), o.optBoolean("playing"))
    }.getOrNull()

    /** One of the player's commands; false when no player is open there. */
    suspend fun command(c: Computer, name: String): Boolean = post(c, "/command", name).trim() == "ok"
}
