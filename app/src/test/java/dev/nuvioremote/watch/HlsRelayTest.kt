package dev.nuvioremote.watch

import dev.nuvioremote.party.HlsRelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class HlsRelayTest {
    private val base = "https://manifest.example.com/api/manifest/hls_variant/expire/1/file/index.m3u8"
    /** As YouTube writes them: many qualities in two codecs, the sound apart in several languages, subtitles. */
    private val master = """
        #EXTM3U
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-MEDIA:URI="https://m.example.com/itag/234/lang/es/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Spanish, dubbed",DEFAULT=NO,AUTOSELECT=YES,LANGUAGE="es"
        #EXT-X-MEDIA:URI="https://m.example.com/itag/234/lang/en/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="English original",DEFAULT=YES,AUTOSELECT=YES,LANGUAGE="en"
        #EXT-X-MEDIA:URI="https://m.example.com/itag/233/index.m3u8",TYPE=AUDIO,GROUP-ID="233",NAME="Default",DEFAULT=YES,AUTOSELECT=YES
        #EXT-X-MEDIA:URI="https://m.example.com/subs/index.m3u8",TYPE=SUBTITLES,GROUP-ID="vtt",NAME="English"
        #EXT-X-STREAM-INF:BANDWIDTH=290000,CODECS="avc1.42C00B,mp4a.40.5",RESOLUTION=256x144,FRAME-RATE=30,AUDIO="233",SUBTITLES="vtt",CLOSED-CAPTIONS=NONE
        https://m.example.com/itag/269/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5300000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=30,AUDIO="234",SUBTITLES="vtt"
        https://m.example.com/itag/270/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=6300000,CODECS="vp09.00.40.08,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=30,AUDIO="234"
        https://m.example.com/itag/614/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=22000000,CODECS="vp09.00.50.08,mp4a.40.2",RESOLUTION=3840x2160,FRAME-RATE=30,AUDIO="234"
        https://m.example.com/itag/625/index.m3u8
    """.trimIndent()

    private fun rewrite(text: String, height: Int = 1080): Pair<String, List<String>> {
        val links = ArrayList<String>()
        return HlsRelay.rewrite(text, base, height) { link, ext -> links += link; "${links.size - 1}.$ext" } to links
    }

    @Test fun oneQualityWithItsOwnSound() {
        val (out, links) = rewrite(master)
        assertEquals(
            """
            #EXTM3U
            #EXT-X-INDEPENDENT-SEGMENTS
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English original",DEFAULT=YES,AUTOSELECT=YES,LANGUAGE="en",URI="0.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=5300000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=30,AUDIO="a"
            1.m3u8
            """.trimIndent() + "\n", out,
        )
        assertEquals(listOf("https://m.example.com/itag/234/lang/en/index.m3u8", "https://m.example.com/itag/270/index.m3u8"), links)
        assertTrue("256x144" in rewrite(master, 360).first)
        // Nothing small enough: the smallest there is.
        assertTrue("RESOLUTION=256x144" in rewrite(master, 100).first)
    }

    @Test fun thePiecesGoThroughHereToo() {
        val (out, links) = rewrite("#EXTM3U\n#EXT-X-MAP:URI=\"init?x=1\"\n#EXT-X-KEY:METHOD=AES-128,URI=\"/key\"\n#EXTINF:5.0,\nhttps://r1.example.com/videoplayback/sq/0/goap/a%2Cb/file/seg.ts?a=1\n#EXTINF:5.0,\n../sq/1/part\n#EXT-X-ENDLIST\n")
        assertEquals("#EXTM3U\n#EXT-X-MAP:URI=\"0.mp4\"\n#EXT-X-KEY:METHOD=AES-128,URI=\"1.key\"\n#EXTINF:5.0,\n2.ts\n#EXTINF:5.0,\n3.ts\n#EXT-X-ENDLIST\n", out)
        assertEquals("https://manifest.example.com/api/manifest/hls_variant/expire/1/file/init?x=1", links[0])
        assertEquals("https://manifest.example.com/key", links[1])
        assertEquals("https://r1.example.com/videoplayback/sq/0/goap/a%2Cb/file/seg.ts?a=1", links[2])
        assertEquals("https://manifest.example.com/api/manifest/hls_variant/expire/1/sq/1/part", links[3])
    }

    @Test fun servesItWithTheHeadersAsked() {
        val asked = ArrayList<String>()
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching { server.accept() }.getOrNull()?.use { c ->
                val head = c.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
                asked += head.first().split(' ')[1] + " " + head.first { it.startsWith("User-Agent") }.substringAfter(": ")
                val body = when { "master" in head[0] -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlist.m3u8\n"; "list" in head[0] -> "#EXTM3U\n#EXTINF:5,\nseg0\n"; else -> "DATA" }
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }
        val relay = HlsRelay()
        fun get(path: String) = ByteArrayOutputStream().also { relay.answer(path, false, null, it) }.toString().split("\r\n\r\n", limit = 2)
        val path = relay.add("http://127.0.0.1:${server.localPort}/master.m3u8", mapOf("User-Agent" to "UA/1"))
        val folder = path.substringBeforeLast('/') + "/"
        assertTrue(relay.has(path))
        val list = get(path)[1].lines().first { it.endsWith(".m3u8") }
        val piece = get(folder + list)[1].lines().first { it.endsWith(".ts") }
        assertEquals("DATA", get(folder + piece)[1])
        assertTrue(get(folder + "99.ts")[0].startsWith("HTTP/1.1 404"))
        assertEquals(listOf("/master.m3u8 UA/1", "/list.m3u8 UA/1", "/seg0 UA/1"), asked)
        server.close()
    }
}
