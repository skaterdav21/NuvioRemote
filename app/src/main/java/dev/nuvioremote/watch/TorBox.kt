package dev.nuvioremote.watch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Your TorBox cloud library: everything in it (torrents, Usenet and web downloads), and deleting items one by one or
 * all at once. Uses your TorBox API key, kept on the phone (found in your addons' links when one has it).
 */
object TorBox {
    enum class Kind(val label: String, val list: String, val control: String, val idField: String) {
        TORRENT("Torrent", "torrents/mylist", "torrents/controltorrent", "torrent_id"),
        USENET("Usenet", "usenet/mylist", "usenet/controlusenetdownload", "usenet_id"),
        WEB("Web", "webdl/mylist", "webdl/controlwebdownload", "webdl_id"),
    }

    data class Item(
        val kind: Kind,
        val id: Long,
        val name: String,
        val size: Long,
        val state: String,
        val progress: Float,
        val createdAt: String,
        val files: Int,
        val cached: Boolean,
    )

    private const val API = "https://api.torbox.app/v1/api"
    private val keyShape = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")

    fun key(context: Context): String? =
        context.getSharedPreferences("torbox", Context.MODE_PRIVATE).getString("key", null)?.takeIf { it.isNotBlank() }

    fun setKey(context: Context, key: String?) {
        context.getSharedPreferences("torbox", Context.MODE_PRIVATE).edit().putString("key", key?.trim()).apply()
    }

    /** A TorBox key inside your addons' links (Torrentio, Comet and friends carry it in their config), if any. */
    fun keyFromAddons(urls: List<String>): String? = urls.asSequence()
        .filter { it.contains("torbox", ignoreCase = true) }
        .mapNotNull { u ->
            val decoded = runCatching { java.net.URLDecoder.decode(u, "UTF-8") }.getOrDefault(u)
            Regex("""torbox[^0-9a-fA-F]{0,24}(""" + keyShape.pattern + ")", RegexOption.IGNORE_CASE).find(decoded)?.groupValues?.get(1)
                ?: decodeBase64Config(decoded)
        }.firstOrNull()

    /** Some addons keep their config as base64 JSON in the link. */
    private fun decodeBase64Config(url: String): String? = url.split('/').asSequence()
        .filter { it.length > 40 }
        .mapNotNull { part ->
            runCatching { String(java.util.Base64.getUrlDecoder().decode(part.trimEnd('='))) }.getOrNull()
                ?: runCatching { String(java.util.Base64.getDecoder().decode(part)) }.getOrNull()
        }
        .filter { it.contains("torbox", ignoreCase = true) }
        .mapNotNull { Regex("""torbox[^0-9a-fA-F]{0,24}(""" + keyShape.pattern + ")", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        .firstOrNull()

    /** Everything in the library, newest first. */
    suspend fun library(key: String): List<Item> = coroutineScope {
        Kind.entries.map { k -> async(Dispatchers.IO) { runCatching { list(key, k) }.getOrDefault(emptyList()) } }
            .awaitAll().flatten().sortedByDescending { it.createdAt }
    }

    private fun list(key: String, kind: Kind): List<Item> {
        val o = request("GET", "$API/${kind.list}?bypass_cache=true&limit=1000", key, null)
        if (!o.optBoolean("success", true)) error(o.optString("detail").ifBlank { o.optString("error") })
        return parseList(o.optJSONArray("data") ?: JSONArray(), kind)
    }

    internal fun parseList(arr: JSONArray, kind: Kind): List<Item> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        Item(
            kind = kind,
            id = o.optLong("id"),
            name = o.optString("name").ifBlank { "Untitled" },
            size = o.optLong("size"),
            state = o.optString("download_state"),
            progress = o.optDouble("progress", 0.0).toFloat(),
            createdAt = o.optString("created_at"),
            files = o.optJSONArray("files")?.length() ?: 0,
            cached = o.optBoolean("cached"),
        )
    }

    /** Deletes one item from the library (and TorBox), for good. */
    suspend fun delete(key: String, item: Item) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("operation", "delete").put(item.kind.idField, item.id)
        val o = request("POST", "$API/${item.kind.control}", key, body)
        if (!o.optBoolean("success", false)) error(o.optString("detail").ifBlank { "TorBox didn't delete it" })
    }

    /** Clears the whole library: every torrent, Usenet and web download. Returns the kinds that failed. */
    suspend fun deleteAll(key: String): List<String> = coroutineScope {
        Kind.entries.map { k ->
            async(Dispatchers.IO) {
                val o = runCatching { request("POST", "$API/${k.control}", key, JSONObject().put("operation", "delete").put("all", true)) }.getOrNull()
                if (o?.optBoolean("success", false) == true) null else k.label
            }
        }.awaitAll().filterNotNull()
    }

    /** Checks a key: true when TorBox accepts it. */
    suspend fun check(key: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { request("GET", "$API/user/me", key, null).optBoolean("success", false) }.getOrDefault(false)
    }

    private fun request(method: String, url: String, key: String, body: JSONObject?): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "NuvioRemote")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 401 || code == 403) error("TorBox didn't accept the API key")
            if (code == 429) error("TorBox says slow down; try again in a minute")
            return runCatching { JSONObject(text) }.getOrElse { if (code in 200..299) JSONObject() else error("TorBox answered $code") }
        } finally {
            c.disconnect()
        }
    }

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 40 -> "%.1f TB".format(bytes / (1L shl 40).toDouble())
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
        else -> "${bytes / 1024} KB"
    }
}
