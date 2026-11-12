package dev.nuvioremote.addons

import dev.nuvioremote.sync.Wire
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * A Stremio addon that gives streams (the same addons Nuvio and Stremio use: Torrentio, Comet, MediaFusion, … set up
 * with a debrid service), by its manifest link. [types] and [idPrefixes] are what its stream resource says it serves
 * (empty: anything).
 */
data class Addon(
    val manifestUrl: String,
    val name: String,
    val logo: String? = null,
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
) {
    val base: String get() = manifestUrl.removeSuffix("/manifest.json").trimEnd('/')

    fun serves(type: String, id: String): Boolean =
        (types.isEmpty() || type in types) && (idPrefixes.isEmpty() || idPrefixes.any { id.startsWith(it) })

    /** `…/stream/series/tt0944947:1:2.json`, as Stremio asks it. */
    fun streamsUrl(type: String, videoId: String): String = "$base/stream/$type/$videoId.json"
}

/** One stream an addon offers for a title: a link the TVs can open, or a torrent (needs a debrid service). */
data class Source(
    val addon: String,
    val name: String,
    val description: String,
    val url: String?,
    val headers: Map<String, String> = emptyMap(),
    val filename: String? = null,
    val sizeBytes: Long? = null,
    val infoHash: String? = null,
    val quality: String? = null,
    val tags: List<String> = emptyList(),
) {
    /** A link a TV can open by itself (not a torrent, not a stream server on this phone). */
    val playable: Boolean get() = url != null && Wire.isShareable(url)

    /** One line for the player's title and the party card. */
    val label: String get() = listOfNotNull(quality, filename ?: name.lines().firstOrNull()).joinToString(" · ")
}

/** Reading addon manifests and stream lists (JSON), and the quality / size an addon writes in its text. */
object AddonParse {
    /**
     * The manifest link in what was pasted: `https://…/manifest.json`, a `stremio://` install link, or the addon's
     * address (its configure page, or with no path) to which `/manifest.json` is added. Null when there's no link.
     */
    fun manifestUrl(raw: String): String? {
        val token = raw.trim().split(Regex("\\s+")).firstOrNull { it.contains("://") } ?: return null
        var url = token.trim().trim('"', '\'', '<', '>')
        if (url.startsWith("stremio://", ignoreCase = true)) url = "https://" + url.substring("stremio://".length)
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return null
        url = url.substringBefore('#').substringBefore('?').trimEnd('/')
        if (url.endsWith("/configure")) url = url.removeSuffix("/configure")
        if (!url.endsWith("/manifest.json")) url = "$url/manifest.json"
        val host = url.substringAfter("://").substringBefore('/')
        return if (host.isBlank()) null else url
    }

    /** The addon, when it gives streams; null for catalog-only addons (Cinemeta, …). */
    fun manifest(json: JSONObject, manifestUrl: String): Addon? {
        val resources = json.optJSONArray("resources") ?: return null
        var found = false
        var types = json.optJSONArray("types").strings()
        var prefixes = json.optJSONArray("idPrefixes").strings()
        for (i in 0 until resources.length()) {
            when (val r = resources.opt(i)) {
                is String -> if (r == "stream") found = true
                is JSONObject -> if (r.optString("name") == "stream") {
                    found = true
                    r.optJSONArray("types")?.strings()?.takeIf { it.isNotEmpty() }?.let { types = it }
                    r.optJSONArray("idPrefixes")?.strings()?.takeIf { it.isNotEmpty() }?.let { prefixes = it }
                }
            }
        }
        if (!found) return null
        val name = json.optString("name").ifBlank { manifestUrl.substringAfter("://").substringBefore('/') }
        val logo = json.optString("logo").takeIf { it.startsWith("http") }
        return Addon(manifestUrl, name, logo, types, prefixes)
    }

    /** An addon's answer for one title. Streams with neither a link nor a torrent (YouTube, web pages) are left out. */
    fun streams(json: JSONObject, addon: String): List<Source> {
        val list = json.optJSONArray("streams") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val s = list.optJSONObject(i) ?: return@mapNotNull null
            val url = s.text("url")
            val hash = s.text("infoHash")
            if (url == null && hash == null) return@mapNotNull null
            val hints = s.optJSONObject("behaviorHints")
            val name = s.text("name").orEmpty()
            val description = s.text("description") ?: s.text("title") ?: ""
            val all = "$name\n$description"
            val headers = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { h ->
                h.keys().asSequence().associateWith { h.optString(it) }.filterValues { it.isNotEmpty() }
            }.orEmpty()
            Source(
                addon = addon,
                name = name.ifBlank { addon },
                description = description,
                url = url,
                headers = headers,
                filename = hints?.text("filename"),
                sizeBytes = hints?.optLong("videoSize", 0L)?.takeIf { it > 0L } ?: size(all),
                infoHash = hash,
                quality = quality(all),
                tags = tags(all),
            )
        }
    }

    /** "4K", "1080p", … from an addon's label ("Torrentio\n4k DV | HDR", "…2160p.WEB-DL…"). */
    fun quality(text: String): String? {
        val t = text.lowercase(Locale.ROOT)
        return when {
            Regex("""\b(2160p|4k|uhd)\b""").containsMatchIn(t) -> "4K"
            Regex("""\b1440p\b""").containsMatchIn(t) -> "1440p"
            Regex("""\b(1080p|fhd)\b""").containsMatchIn(t) -> "1080p"
            Regex("""\b720p\b""").containsMatchIn(t) -> "720p"
            Regex("""\b(576p|480p|sd)\b""").containsMatchIn(t) -> "SD"
            else -> null
        }
    }

    /** HDR, Dolby Vision, remux, HEVC, Atmos: what's worth a badge. */
    fun tags(text: String): List<String> {
        val t = text.lowercase(Locale.ROOT)
        return buildList {
            if (Regex("""\b(dv|dovi|dolby ?vision)\b""").containsMatchIn(t)) add("DV")
            if (Regex("""\bhdr(10\+?)?\b""").containsMatchIn(t)) add("HDR")
            if (Regex("""\bremux\b""").containsMatchIn(t)) add("Remux")
            if (Regex("""\b(hevc|x265|h\.?265)\b""").containsMatchIn(t)) add("HEVC")
            if (Regex("""\batmos\b""").containsMatchIn(t)) add("Atmos")
        }
    }

    /** "💾 4.21 GB", "1.4 GiB", "700 MB": in bytes. */
    fun size(text: String): Long? {
        val m = Regex("""(\d+(?:[.,]\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB)\b""", RegexOption.IGNORE_CASE).find(text) ?: return null
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "tb", "tib" -> 1L shl 40
            "gb", "gib" -> 1L shl 30
            else -> 1L shl 20
        }
        return (n * unit).toLong()
    }

    fun sizeLabel(bytes: Long): String =
        if (bytes >= 1L shl 30) String.format(Locale.ROOT, "%.1f GB", bytes / (1L shl 30).toDouble())
        else String.format(Locale.ROOT, "%d MB", bytes / (1L shl 20))

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
}
