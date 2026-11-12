package dev.nuvioremote.addons

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The addons whose streams the watch party offers, kept on the phone. Nuvio's addons live on the TV (or in your Nuvio
 * account), out of the phone's reach, so they're added here once by their manifest link.
 */
class AddonStore(context: Context) {
    private val prefs = context.getSharedPreferences("addons", Context.MODE_PRIVATE)

    fun load(): List<Addon> = runCatching {
        val a = JSONArray(prefs.getString(KEY, "[]"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            Addon(
                manifestUrl = url,
                name = o.optString("name").ifBlank { url },
                logo = o.optString("logo").takeIf { it.startsWith("http") },
                types = o.optJSONArray("types").strings(),
                idPrefixes = o.optJSONArray("idPrefixes").strings(),
            )
        }
    }.getOrDefault(emptyList())

    fun add(addon: Addon): List<Addon> = (load().filter { it.manifestUrl != addon.manifestUrl } + addon).also(::save)

    fun remove(manifestUrl: String): List<Addon> = load().filter { it.manifestUrl != manifestUrl }.also(::save)

    private fun save(list: List<Addon>) {
        val a = JSONArray(list.map {
            JSONObject().put("url", it.manifestUrl).put("name", it.name).put("logo", it.logo)
                .put("types", JSONArray(it.types)).put("idPrefixes", JSONArray(it.idPrefixes))
        })
        prefs.edit().putString(KEY, a.toString()).apply()
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

    private companion object {
        const val KEY = "list"
    }
}

/** Talking to addons: their manifest, and their streams for a movie or an episode. */
object AddonClient {
    /** Checks a pasted link: the addon, or an error message to show. */
    suspend fun manifest(raw: String): Result<Addon> {
        val url = AddonParse.manifestUrl(raw) ?: return Result.failure(IOException("That isn't an addon link."))
        return runCatching {
            val json = get(url, readTimeout = 12_000) ?: throw IOException("Couldn't open that addon. Check the link.")
            AddonParse.manifest(json, url) ?: throw IOException("That addon doesn't give streams (only catalogs).")
        }
    }

    /** One addon's answer, or what went wrong. */
    data class Answer(val addon: Addon, val sources: List<Source>, val error: String? = null)

    /** Every addon at once (some are slow); only those that serve this type and id are asked. */
    suspend fun streams(addons: List<Addon>, type: String, videoId: String): List<Answer> = coroutineScope {
        addons.filter { it.serves(type, videoId) }.map { addon -> async { streams(addon, type, videoId) } }.map { it.await() }
    }

    /** One addon's streams for a movie (`tt…`) or an episode (`tt…:season:episode`). */
    suspend fun streams(addon: Addon, type: String, videoId: String): Answer = try {
        val json = get(addon.streamsUrl(type, videoId), readTimeout = 25_000)
        if (json == null) Answer(addon, emptyList(), "Didn't answer") else Answer(addon, AddonParse.streams(json, addon.name))
    } catch (e: Exception) {
        Answer(addon, emptyList(), "Didn't answer")
    }

    private suspend fun get(url: String, readTimeout: Int): JSONObject? = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = readTimeout
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "NuvioRemote/3")
        try {
            if (c.responseCode != 200) return@withContext null
            JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }
}
