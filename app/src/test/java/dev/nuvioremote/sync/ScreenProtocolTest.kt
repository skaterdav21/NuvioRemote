package dev.nuvioremote.sync

import dev.nuvioremote.party.Dlna
import dev.nuvioremote.screen.ScreenProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the party's phone sends ([Dlna]) against what a party screen answers. */
class ScreenProtocolTest {
    private val calls = mutableListOf<String>()
    private var state = ScreenProtocol.State("PLAYING", positionMs = 62_000L, durationMs = 120_500L, speed = 1.05f, url = "http://a/b.mkv")
    private val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val p = ScreenProtocol(id, "Tab & Co", { "Kitchen <tablet>" }, object : ScreenProtocol.Player {
        override fun open(url: String, title: String, headers: Map<String, String>) { calls += "open $url $title $headers" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun stop() { calls += "stop" }
        override fun seek(positionMs: Long) { calls += "seek $positionMs" }
        override fun speed(rate: Float) { calls += "speed $rate" }
        override fun level(percent: Int) { calls += "level $percent" }
        override fun volume(step: Int) { calls += "volume $step" }
        override fun dim(on: Boolean) { calls += "dim $on" }
        override fun state(forState: Boolean) = state
    })

    private fun send(action: String, vararg args: Pair<String, String>) =
        p.answer("POST", "/nuvio/$id/av/control", "\"${Dlna.AV_TRANSPORT}#$action\"", Dlna.envelope(action, args.toList()))

    @Test
    fun thePhoneRecognisesIt() {
        val r = Dlna.parseDescription(p.answer("GET", "/nuvio/description.xml", "", "").body, "http://10.0.0.7:7272/nuvio/description.xml")!!
        assertTrue(r.isOwn)
        assertEquals("Kitchen <tablet>", r.name)
        assertEquals(id, Dlna.ownId(Dlna.ownLocation(r)))
        assertEquals("http://10.0.0.7:7272/nuvio/$id/av/control", r.avTransport)
    }

    @Test
    fun opensWhatThePhoneHandsOver() {
        val url = "https://x.y/a.mkv?t=1&u=2"
        send("SetAVTransportURI", "CurrentURI" to url, "CurrentURIMetaData" to Dlna.metadata(url, "Tom & Jerry", "video/x-matroska", "{\"Referer\":\"a, b\"}"))
        assertEquals("open $url Tom & Jerry {Referer=a, b}", calls.last())
        assertEquals(500, send("SetAVTransportURI", "CurrentURI" to "file:///etc/hosts").code)
        assertEquals(1, calls.size)
    }

    @Test
    fun commandsAndReadings() {
        send("Play", "Speed" to "1"); send("Pause"); send("Seek", "Target" to Dlna.formatTime(60_500, withMs = true)); send("X_SetSpeed", "Speed" to "0.95")
        assertEquals(listOf("play", "pause", "seek 60500", "speed 0.95"), calls)
        val t = send("GetTransportInfo").body
        assertEquals("PLAYING", Dlna.value(t, "CurrentTransportState"))
        assertEquals(1.05f, Dlna.value(t, "CurrentSpeed")!!.toFloat(), 0.001f)
        // One off a round second, so the phone knows the time is exact.
        assertEquals(62_001L, Dlna.parseTime(Dlna.value(send("GetPositionInfo").body, "RelTime")))
        assertEquals(500, send("Nonsense").code)
        assertEquals(404, p.answer("GET", "/", "", "").code)
    }
}
