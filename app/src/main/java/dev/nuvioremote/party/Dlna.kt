package dev.nuvioremote.party

import java.net.URI
import java.util.Locale

/**
 * DLNA (UPnP AV) for TVs with a built-in player that the phone can hand a link to: LG webOS, and most Samsung and
 * Sony TVs. Only the pure parts live here (messages in, messages out), so they can be tested without a TV:
 * discovery answers, the TV's description, the SOAP envelopes for AVTransport, and the times it speaks
 * ("0:42:07" and "0:42:07.250").
 */
object Dlna {
    const val SSDP_HOST = "239.255.255.250"
    const val SSDP_PORT = 1900
    const val RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    const val RENDERING = "urn:schemas-upnp-org:service:RenderingControl:1"

    /** What the iPad app calls itself, the state it gives while it's closed or left, and how it's announced. */
    const val OWN_MAKER = "NuvioRemote"
    const val OWN_AWAY = "X_AWAY"
    const val OWN_SERVICE = "_nuvioscreen._tcp"

    /** The iPad's lasting id in its address ("http://…:7272/nuvio/<id>/description.xml"); null for any other TV. */
    fun ownId(location: String?): String? =
        location?.let { Regex("/nuvio/([0-9a-f-]{36})/").find(it)?.groupValues?.get(1) }

    /** An iPad's address with its id in it, however it was found. */
    fun ownLocation(r: Renderer): String {
        val u = URI(r.location)
        return "http://${u.host}:${u.port}/nuvio/${r.udn.removePrefix("uuid:")}/description.xml"
    }

    /** A TV's player: where to send AVTransport actions, from its description. */
    data class Renderer(
        val host: String,
        val name: String,
        val manufacturer: String,
        val model: String,
        val location: String,
        val avTransport: String,     // absolute control URL
        val udn: String,
        /** Where its volume is set (RenderingControl), when it can be. */
        val rendering: String? = null,
    ) {
        val isLg: Boolean get() = manufacturer.contains("LG", ignoreCase = true)
        /** An iPad, or an Android phone or tablet, with Nuvio Remote open as a party screen, playing the party in the app's own player. */
        val isOwn: Boolean get() = manufacturer == OWN_MAKER
    }

    fun searchRequest(mx: Int = 2, st: String = RENDERER): String =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_HOST:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: $mx\r\n" +
            "ST: $st\r\n" +
            "USER-AGENT: Android UPnP/1.0 NuvioRemote/1.0\r\n\r\n"

    /** The LOCATION of a discovery answer (HTTP/1.1 200 OK with headers in any case), or null. */
    fun location(answer: String): String? {
        val first = answer.lineSequence().firstOrNull().orEmpty()
        if (!(first.startsWith("HTTP/") && first.contains(" 200")) && !first.startsWith("NOTIFY")) return null
        return answer.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
            ?.takeIf { it.startsWith("http") }
    }

    /** A header of a discovery answer (SERVER, ST…), any case. */
    fun header(answer: String, name: String): String? =
        answer.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()

    private fun tag(xml: String, name: String): String? =
        Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>(.*?)</(?:\\w+:)?$name>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()

    /** A TV's description XML into a [Renderer]; null when it has no AVTransport (not a player). */
    fun parseDescription(xml: String, location: String): Renderer? {
        val services = Regex("<(?:\\w+:)?service>(.*?)</(?:\\w+:)?service>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.groupValues[1] }.toList()
        val av = services.firstOrNull { tag(it, "serviceType")?.startsWith("urn:schemas-upnp-org:service:AVTransport:") == true }
            ?: return null
        val control = tag(av, "controlURL") ?: return null
        val base = tag(xml, "URLBase")?.takeIf { it.startsWith("http") } ?: location
        val host = runCatching { URI(location).host }.getOrNull() ?: return null
        return Renderer(
            host = host,
            name = tag(xml, "friendlyName").orEmpty().ifBlank { host },
            manufacturer = tag(xml, "manufacturer").orEmpty(),
            model = tag(xml, "modelName").orEmpty(),
            location = location,
            avTransport = resolve(base, control),
            udn = tag(xml, "UDN").orEmpty(),
            rendering = services.firstOrNull { tag(it, "serviceType")?.startsWith("urn:schemas-upnp-org:service:RenderingControl:") == true }
                ?.let { tag(it, "controlURL") }?.let { resolve(base, it) },
        )
    }

    fun resolve(base: String, path: String): String =
        if (path.startsWith("http")) path else runCatching { URI(base).resolve(path).toString() }.getOrDefault(path)

    // MARK: SOAP

    fun envelope(action: String, args: List<Pair<String, String>>, service: String = AV_TRANSPORT): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
        append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
        append("<u:$action xmlns:u=\"$service\">")
        for ((k, v) in args) append("<$k>").append(escape(v)).append("</$k>")
        append("</u:$action></s:Body></s:Envelope>")
    }

    /** The answer's value for [name] (CurrentTransportState, RelTime…), or null. */
    fun value(xml: String, name: String): String? = tag(xml, name)

    /** "errorCode" and "errorDescription" of a SOAP fault, for the log. */
    fun fault(xml: String): String? {
        val code = tag(xml, "errorCode") ?: return null
        return code + (tag(xml, "errorDescription")?.let { " $it" } ?: "")
    }

    /**
     * What goes with the link so the TV knows what it is. The DLNA.ORG flags say the link can be read from any byte
     * (seekable), which some TVs (LG among them) want before they offer seeking.
     */
    fun metadata(url: String, title: String, mime: String, headersJson: String? = null): String {
        val proto = "http-get:*:$mime:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${escape(title.ifBlank { "Video" })}</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"${escape(proto)}\">${escape(url)}</res>" +
            // Only for the iPad app: the request headers some sources want.
            (headersJson?.let {
                "<desc id=\"headers\" nameSpace=\"urn:nuvioremote\">" +
                    java.util.Base64.getEncoder().encodeToString(it.toByteArray()) + "</desc>"
            } ?: "") +
            "</item></DIDL-Lite>"
    }

    /** The video type from a file name or link ("…/Movie.2024.mkv" is Matroska); MKV when nothing says. */
    fun mime(nameOrUrl: String?): String {
        val ext = nameOrUrl.orEmpty().substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
        return when (ext) {
            "mp4", "m4v", "mov" -> "video/mp4"
            "ts", "m2ts", "mts" -> "video/mp2t"
            "avi" -> "video/x-msvideo"
            "webm" -> "video/webm"
            "m3u8" -> "application/vnd.apple.mpegurl"
            else -> "video/x-matroska"
        }
    }

    // MARK: Times

    /** "1:02:03", "01:02:03.500", "0:00:05.25": milliseconds; null for "NOT_IMPLEMENTED" and the like. */
    fun parseTime(text: String?): Long? {
        val t = text?.trim() ?: return null
        val m = Regex("""^(\d+):(\d{1,2}):(\d{1,2})(?:\.(\d+))?$""").find(t) ?: return null
        val (h, min, s, frac) = m.destructured
        val ms = if (frac.isEmpty()) 0L else (frac + "00").take(3).toLong()
        return ((h.toLong() * 60 + min.toLong()) * 60 + s.toLong()) * 1000 + ms
    }

    /** For Seek: "1:02:03" (whole seconds; [withMs] adds ".500", which not every TV takes). */
    fun formatTime(ms: Long, withMs: Boolean = false): String {
        val v = ms.coerceAtLeast(0)
        val s = v / 1000
        val base = String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        return if (withMs) base + String.format(Locale.ROOT, ".%03d", v % 1000) else base
    }

    /**
     * Most TVs say where they are in whole seconds ("0:42:07"). Watching for the moment the second ticks over
     * places the real spot to within half the time between two readings, instead of anywhere in the second.
     * Times with milliseconds are used as they are.
     */
    class Phase {
        private var anchorPos = -1L
        private var anchorAt = 0L
        private var lastSec = -1L
        private var lastAt = 0L

        fun reset() {
            anchorPos = -1L
            lastSec = -1L
        }

        /** The spot at [at] (ms on the phone's clock) for a reported [reportedMs]. */
        fun estimate(reportedMs: Long, at: Long, playing: Boolean): Long {
            if (reportedMs < 0) return reportedMs
            if (reportedMs % 1000 != 0L) {          // the TV gave milliseconds
                anchorPos = reportedMs; anchorAt = at
                lastSec = -1L
                return reportedMs
            }
            val sec = reportedMs / 1000
            if (!playing) {
                anchorPos = -1L
                lastSec = sec; lastAt = at
                return reportedMs
            }
            if (anchorPos >= 0) {
                val predicted = anchorPos + (at - anchorAt)
                if (predicted >= sec * 1000 - 200 && predicted <= sec * 1000 + 1200) {
                    lastSec = sec; lastAt = at
                    return predicted.coerceIn(sec * 1000, sec * 1000 + 999)
                }
                anchorPos = -1L                         // a jump, a stall: start over
            }
            val out = if (lastSec >= 0 && sec == lastSec + 1 && at - lastAt in 1..1_600) {
                anchorPos = sec * 1000
                anchorAt = (lastAt + at) / 2
                anchorPos + (at - anchorAt)
            } else {
                sec * 1000 + 500
            }
            lastSec = sec; lastAt = at
            return out
        }
    }

    fun escape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    fun unescape(s: String): String = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}
