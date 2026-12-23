package dev.nuvioremote.screen

import dev.nuvioremote.party.Dlna
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * What this device answers when it's a screen in another phone's watch party: the player side of [Dlna], the same as
 * the iPad app's. Messages in, messages out, so it can be tested without a player or a network.
 */
class ScreenProtocol(private val id: String, private val model: String, private val name: () -> String, private val player: Player) {
    /** The video player, as the phone running the party sees it. Called off the main thread. */
    interface Player {
        fun open(url: String, title: String, headers: Map<String, String>)
        fun play()
        fun pause()
        fun stop()
        fun seek(positionMs: Long)
        fun speed(rate: Float)
        /** Its part of the party's sound, 0 to 100, on top of its own volume ([volume], in steps of 5). */
        fun level(percent: Int)
        fun volume(step: Int)
        fun dim(on: Boolean)
        /** [forState]: asked for the state, which uses up the one-time "was away" answer. */
        fun state(forState: Boolean): State
    }

    data class State(
        val transport: String,
        val failed: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val speed: Float = 1f,
        val url: String = "",
        /** "Sound here" was tapped: told once. */
        val soundHere: Boolean = false,
    )

    data class Answer(val code: Int, val body: String)

    fun answer(method: String, path: String, soapAction: String, body: String): Answer = when {
        method == "GET" && path.endsWith("/description.xml") -> Answer(200, description())
        method == "POST" && path.endsWith("/control") -> {
            val action = soapAction.trim('"', ' ').substringAfter('#')
            val out = act(action, body)
            if (out.fault != null) Answer(500, fault(out.fault.first, out.fault.second))
            else Answer(
                200,
                HEAD + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                    "<s:Body><u:${action}Response xmlns:u=\"${Dlna.AV_TRANSPORT}\">" +
                    out.values.joinToString("") { (k, v) -> "<$k>${Dlna.escape(v)}</$k>" } +
                    "</u:${action}Response></s:Body></s:Envelope>",
            )
        }
        else -> Answer(404, "")
    }

    private class Out(val values: List<Pair<String, String>> = emptyList(), val fault: Pair<Int, String>? = null)

    private fun act(action: String, body: String): Out {
        when (action) {
            "SetAVTransportURI" -> {
                val url = Dlna.value(body, "CurrentURI").orEmpty()
                val scheme = runCatching { URI(url).scheme?.lowercase(Locale.ROOT) }.getOrNull() ?: url.substringBefore(':')
                if (scheme != "http" && scheme != "https") return Out(fault = 716 to "Resource not found")
                val meta = Dlna.value(body, "CurrentURIMetaData").orEmpty()
                val headers = Dlna.value(meta, "desc")?.let { b64 ->
                    runCatching {
                        val o = JSONObject(String(java.util.Base64.getDecoder().decode(b64)))
                        o.keys().asSequence().associateWith { o.getString(it) }
                    }.getOrNull()
                }.orEmpty()
                player.open(url, Dlna.value(meta, "title") ?: "Watch party", headers)
            }
            "Play" -> player.play()
            "Pause" -> player.pause()
            "Stop" -> player.stop()
            "Seek" -> player.seek(Dlna.parseTime(Dlna.value(body, "Target")) ?: return Out(fault = 711 to "Illegal seek target"))
            "X_SetSpeed" -> player.speed(
                Dlna.value(body, "Speed")?.toFloatOrNull()?.coerceIn(0.5f, 2f) ?: return Out(fault = 717 to "Play speed not supported"),
            )
            "X_SetLevel" -> player.level(Dlna.value(body, "Level")?.toIntOrNull()?.coerceIn(0, 100) ?: return Out(fault = 402 to "Invalid Args"))
            "X_Dim" -> player.dim(Dlna.value(body, "On") == "1")
            "X_Volume" -> player.volume(Dlna.value(body, "Step")?.toIntOrNull()?.coerceIn(-100, 100) ?: return Out(fault = 402 to "Invalid Args"))
            "GetTransportInfo" -> {
                val s = player.state(forState = true)
                return Out(
                    listOf(
                        "CurrentTransportState" to s.transport,
                        "CurrentTransportStatus" to if (s.failed) "ERROR_OCCURRED" else "OK",
                        "CurrentSpeed" to if (s.speed == 1f) "1" else String.format(Locale.ROOT, "%.3f", s.speed),
                        "X_SoundHere" to if (s.soundHere) "1" else "0",
                    ),
                )
            }
            "GetPositionInfo" -> {
                val s = player.state(forState = false)
                val at = time(s.positionMs)
                return Out(
                    listOf(
                        "Track" to "1", "TrackDuration" to time(s.durationMs), "TrackMetaData" to "", "TrackURI" to s.url,
                        "RelTime" to at, "AbsTime" to at, "RelCount" to "2147483647", "AbsCount" to "2147483647",
                    ),
                )
            }
            else -> return Out(fault = 401 to "Invalid Action")
        }
        return Out()
    }

    /** Never a round second: "0:42:07.000" is taken for a TV that only knows whole seconds. */
    private fun time(ms: Long): String = Dlna.formatTime(if (ms > 0L && ms % 1000L == 0L) ms + 1 else ms, withMs = true)

    private fun description() = HEAD + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device>" +
        "<deviceType>${Dlna.RENDERER}</deviceType><friendlyName>${Dlna.escape(name())}</friendlyName>" +
        "<manufacturer>${Dlna.OWN_MAKER}</manufacturer><modelName>${Dlna.escape(model)}</modelName><UDN>uuid:$id</UDN><serviceList><service>" +
        "<serviceType>${Dlna.AV_TRANSPORT}</serviceType><serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>" +
        "<controlURL>/nuvio/$id/av/control</controlURL></service></serviceList></device></root>"

    private fun fault(code: Int, text: String) = HEAD + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault>" +
        "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">" +
        "<errorCode>$code</errorCode><errorDescription>$text</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

    private companion object {
        const val HEAD = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
    }
}
