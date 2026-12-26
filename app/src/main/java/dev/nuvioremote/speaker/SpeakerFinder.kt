package dev.nuvioremote.speaker

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.nuvioremote.party.Party
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/**
 * Google speakers on the Wi-Fi, and the speaker groups made in the Google Home app. A group announces itself like a
 * speaker, at the address of whichever of its speakers leads it and on a port of its own; both change now and then, so
 * a group is known by its lasting id and looked up each time.
 */
object SpeakerFinder {
    data class Speaker(val id: String, val name: String, val model: String, val host: String, val port: Int) {
        val group: Boolean get() = model == GROUP
        val member: Party.Member get() = Party.Member(PREFIX + id, name, Party.Kind.Speaker)
    }

    var found by mutableStateOf<List<Speaker>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    private lateinit var app: Context
    private val lock = Mutex()

    fun init(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    fun of(m: Party.Member): Speaker? = found.firstOrNull { PREFIX + it.id == m.host }

    /** Known without a search (the checks have a pretend one). */
    internal fun add(s: Speaker) { found = found.filter { it.id != s.id } + s }

    /** Looks for [timeoutMs], or until [wanted] (an id) is there. Those not seen this time leave the list. */
    suspend fun search(timeoutMs: Long = 5_000, wanted: String? = null): List<Speaker> = lock.withLock {
        val nsd = app.getSystemService(NsdManager::class.java) ?: return found
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { seen.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { seen.close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        val now = linkedMapOf<String, Speaker>()
        searching = true
        try {
            nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(timeoutMs) {
                for (info in seen) {
                    val s = resolve(nsd, info)?.let(::speaker) ?: continue
                    now[s.id] = s
                    add(s)
                    if (s.id == wanted) break
                }
            }
            if (wanted == null) found = now.values.sortedWith(compareByDescending<Speaker> { it.group }.thenBy { it.name.lowercase() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Party.log(null, "speaker search failed: ${e.message}")
        } finally {
            searching = false
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        found
    }

    /** Where the speaker with this id is now. */
    suspend fun locate(host: String): Speaker? {
        val id = host.removePrefix(PREFIX)
        val known = found.firstOrNull { it.id == id }
        if (known != null && known.host.startsWith("127.")) return known
        search(6_000, wanted = id)
        return found.firstOrNull { it.id == id }
    }

    @Suppress("DEPRECATION")
    private fun speaker(r: NsdServiceInfo): Speaker? {
        val a = r.attributes.mapValues { (_, v) -> v?.let { String(it) }.orEmpty() }
        val address = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses.firstOrNull { it is Inet4Address } else r.host
        val host = (address as? Inet4Address)?.hostAddress ?: return null
        val model = a["md"].orEmpty()
        if (!makesSound(model, a["ca"]?.toIntOrNull())) return null
        val id = a["id"]?.ifBlank { null } ?: r.serviceName
        return Speaker(id, a["fn"]?.ifBlank { null } ?: r.serviceName, model, host, r.port)
    }

    /** NsdManager resolves one service at a time, for the whole app: busy means try again shortly. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        repeat(8) {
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
            if (r != null) return r
            if (!busy) return null
            delay(200)
        }
        return null
    }

    const val PREFIX = "speaker:"
    const val GROUP = "Google Cast Group"

    /** Speakers, groups and smart displays; not the TVs and boxes, which are screens. [abilities]: bit 1 is a picture. */
    fun makesSound(model: String, abilities: Int?): Boolean = when {
        model == GROUP -> true
        listOf("Nest Hub", "Home Hub").any { it in model } -> true
        abilities != null -> abilities and 1 == 0 && abilities and 4 != 0
        else -> listOf("Google Home", "Nest", "Chromecast Audio").any { it in model }
    }
}
