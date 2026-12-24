package dev.nuvioremote.party

import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Streams that come as a playlist (.m3u8), passed through this phone for the party's screens. YouTube gives most videos
 * only this way: twenty or so qualities, the sound apart, and links that work for the device that asked for them. The
 * screens get one quality with its sound, every link of it through here, so any player opens it, at once.
 */
class HlsRelay(private val used: () -> Unit = {}) {
    private class Stream(val headers: Map<String, String>, val maxHeight: Int) {
        val links = ArrayList<String>()
        val numbers = HashMap<String, Int>()

        @Synchronized fun number(url: String) = numbers.getOrPut(url) { links += url; links.size - 1 }
        @Synchronized fun link(n: Int) = links.getOrNull(n)
    }

    private val streams = ConcurrentHashMap<String, Stream>()

    /** The path to [url]'s playlist here. */
    fun add(url: String, headers: Map<String, String>, maxHeight: Int = 1080): String {
        if (streams.size > 20) streams.keys.first().let { streams.remove(it) }
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        val s = Stream(headers, maxHeight)
        streams[token] = s
        return "$PATH$token/${s.number(url)}.m3u8"
    }

    fun has(path: String) = path.startsWith(PATH)

    /** Answers a request for [path]: a playlist with its links led through here, or a piece of the stream as it is. */
    fun answer(path: String, head: Boolean, range: String?, out: OutputStream) {
        val part = path.removePrefix(PATH).split('/')
        val s = streams[part[0]]
        val url = part.getOrNull(1)?.substringBefore('.')?.toIntOrNull()?.let { s?.link(it) }
        if (s == null || url == null) return none(out, "404 Not Found")
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            for ((k, v) in s.headers) c.setRequestProperty(k, v)
            val list = part[1].endsWith(".m3u8")
            if (range != null && !list) c.setRequestProperty("Range", range)
            val code = c.responseCode
            if (code !in 200..299) return none(out, "$code Upstream")
            val data = c.inputStream.buffered()
            if (list) {
                val text = rewrite(data.reader().readText(), c.url.toString(), s.maxHeight) { link, ext -> "${s.number(link)}.$ext" }.toByteArray()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${text.size}\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n".toByteArray())
                if (!head) out.write(text)
            } else {
                out.write(buildString {
                    append(if (code == 206) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                    append("Content-Type: ${c.contentType ?: "video/mp2t"}\r\nAccept-Ranges: bytes\r\n")
                    c.getHeaderField("Content-Length")?.let { append("Content-Length: $it\r\n") }
                    c.getHeaderField("Content-Range")?.let { append("Content-Range: $it\r\n") }
                    append("Connection: close\r\n\r\n")
                }.toByteArray())
                if (!head) {
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = data.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        used()
                    }
                }
            }
            out.flush()
        } finally {
            c.disconnect()
        }
    }

    private fun none(out: OutputStream, why: String) {
        out.write("HTTP/1.1 $why\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    companion object {
        private const val PATH = "/hls/"
        private val attribute = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")
        private val uri = Regex("""URI="([^"]*)"""")
        private val pieces = setOf("ts", "aac", "mp4", "m4s", "m4a", "m4v", "cmfv", "cmfa", "vtt", "mp3", "ac3", "ec3")

        private fun attributes(line: String) = attribute.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

        /**
         * A playlist with each link given by [to] (the link, its file type). Of one that lists qualities, only the best up
         * to [maxHeight] stays, H.264 where there is any (every screen plays that), with one sound track and no subtitles.
         */
        fun rewrite(text: String, base: String, maxHeight: Int, to: (String, String) -> String): String {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            fun full(link: String) = runCatching { URI(base).resolve(link).toString() }.getOrElse { URL(URL(base), link).toString() }
            if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) return lines.joinToString("\n", postfix = "\n") { l ->
                when {
                    !l.startsWith("#") -> to(full(l), kind(l))
                    l.startsWith("#EXT-X-MAP") -> l.replace(uri) { "URI=\"${to(full(it.groupValues[1]), kind(it.groupValues[1], "mp4"))}\"" }
                    else -> l.replace(uri) { "URI=\"${to(full(it.groupValues[1]), kind(it.groupValues[1], "key"))}\"" }
                }
            }

            class Quality(val line: String, val link: String) {
                val a = attributes(line)
                val height = a["RESOLUTION"]?.substringAfter('x')?.toIntOrNull() ?: 0
                val rate = a["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val h264 = a["CODECS"]?.let { "avc1" in it } ?: true
            }
            val all = lines.mapIndexedNotNull { i, l ->
                if (l.startsWith("#EXT-X-STREAM-INF")) lines.drop(i + 1).firstOrNull { !it.startsWith("#") }?.let { Quality(l, it) } else null
            }
            val best = all.sortedWith(compareByDescending<Quality> { it.height <= maxHeight }.thenByDescending { it.h264 }
                .thenByDescending { if (it.height <= maxHeight) it.height else -it.height }.thenByDescending { it.rate }).first()
            val sounds = best.a["AUDIO"]?.let { g -> lines.filter { it.startsWith("#EXT-X-MEDIA") && attributes(it).let { a -> a["TYPE"] == "AUDIO" && a["GROUP-ID"] == g } } }.orEmpty()
            // A dubbed video has a track for each language: the one YouTube marks as its own.
            val sound = sounds.firstOrNull { attributes(it)["DEFAULT"] == "YES" } ?: sounds.firstOrNull { "original" in it.lowercase() } ?: sounds.firstOrNull()
            return buildString {
                append("#EXTM3U\n")
                lines.firstOrNull { it.startsWith("#EXT-X-VERSION") }?.let { append(it).append('\n') }
                if ("#EXT-X-INDEPENDENT-SEGMENTS" in lines) append("#EXT-X-INDEPENDENT-SEGMENTS\n")
                if (sound != null) {
                    val a = attributes(sound)
                    append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"${a["NAME"] ?: "Sound"}\",DEFAULT=YES,AUTOSELECT=YES")
                    a["LANGUAGE"]?.let { append(",LANGUAGE=\"$it\"") }
                    a["URI"]?.let { append(",URI=\"${to(full(it), "m3u8")}\"") }
                    append('\n')
                }
                append("#EXT-X-STREAM-INF:BANDWIDTH=${best.rate}")
                best.a["CODECS"]?.let { append(",CODECS=\"$it\"") }
                best.a["RESOLUTION"]?.let { append(",RESOLUTION=$it") }
                best.a["FRAME-RATE"]?.let { append(",FRAME-RATE=$it") }
                if (sound != null) append(",AUDIO=\"a\"")
                append('\n').append(to(full(best.link), "m3u8")).append('\n')
            }
        }

        /** The file type in a link: players go by it. */
        private fun kind(link: String, other: String = "ts"): String {
            val path = link.substringBefore('?')
            if (path.endsWith(".m3u8")) return "m3u8"
            return path.substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in pieces } ?: other
        }
    }
}
