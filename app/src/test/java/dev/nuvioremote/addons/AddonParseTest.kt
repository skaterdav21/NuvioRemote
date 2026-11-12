package dev.nuvioremote.addons

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonParseTest {
    @Test
    fun manifestLinks() {
        assertEquals("https://a.example/conf/manifest.json", AddonParse.manifestUrl("https://a.example/conf/manifest.json"))
        assertEquals("https://a.example/conf/manifest.json", AddonParse.manifestUrl("stremio://a.example/conf/manifest.json"))
        assertEquals("https://a.example/conf/manifest.json", AddonParse.manifestUrl("  https://a.example/conf/configure "))
        assertEquals("https://a.example/manifest.json", AddonParse.manifestUrl("https://a.example/"))
        assertEquals("https://a.example/x/manifest.json", AddonParse.manifestUrl("Install: https://a.example/x/manifest.json?y=1"))
        assertNull(AddonParse.manifestUrl("not a link"))
        assertNull(AddonParse.manifestUrl("ftp://a.example/manifest.json"))
    }

    @Test
    fun manifestWithStreams() {
        val json = JSONObject(
            """{"id":"x","name":"Torrentio RD","types":["movie","series","anime"],
               "resources":["catalog",{"name":"stream","types":["movie","series"],"idPrefixes":["tt","kitsu"]}]}""",
        )
        val a = AddonParse.manifest(json, "https://t.example/rd/manifest.json")!!
        assertEquals("Torrentio RD", a.name)
        assertEquals(listOf("movie", "series"), a.types)
        assertTrue(a.serves("series", "tt0944947:1:1"))
        assertFalse(a.serves("series", "tmdb:1399"))
        assertFalse(a.serves("tv", "tt0944947"))
        assertEquals("https://t.example/rd/stream/series/tt0944947:1:1.json", a.streamsUrl("series", "tt0944947:1:1"))
        assertNull(AddonParse.manifest(JSONObject("""{"name":"Cinemeta","resources":["catalog","meta"]}"""), "https://c/manifest.json"))
        val plain = AddonParse.manifest(JSONObject("""{"resources":["stream"]}"""), "https://p.example/manifest.json")!!
        assertEquals("p.example", plain.name)
        assertTrue(plain.serves("movie", "tt1"))
    }

    @Test
    fun streams() {
        val json = JSONObject(
            """{"streams":[
                {"name":"[RD+] Torrentio\n4k DV | HDR","title":"Movie.2160p.REMUX.mkv\n👤 12 💾 58.3 GB ⚙️ ThePirateBay",
                 "url":"https://rd.example/d/abc/Movie.mkv","behaviorHints":{"bingeGroup":"x","filename":"Movie.2160p.REMUX.mkv"}},
                {"name":"Torrentio\n1080p","title":"Movie.1080p.x265\n💾 2.1 GB","infoHash":"abcdef","fileIdx":0},
                {"name":"Direct","description":"720p","url":"https://h.example/v.mp4",
                 "behaviorHints":{"videoSize":734003200,"proxyHeaders":{"request":{"Referer":"https://h.example"}}}},
                {"name":"Local","url":"http://127.0.0.1:11470/abc/0"},
                {"name":"Trailer","ytId":"xyz"}
            ]}""",
        )
        val list = AddonParse.streams(json, "Torrentio")
        assertEquals(4, list.size)
        val rd = list[0]
        assertTrue(rd.playable)
        assertEquals("4K", rd.quality)
        assertEquals(listOf("DV", "HDR", "Remux"), rd.tags)
        assertEquals((58.3 * (1L shl 30)).toLong(), rd.sizeBytes)
        assertEquals("4K · Movie.2160p.REMUX.mkv", rd.label)
        val torrent = list[1]
        assertFalse(torrent.playable)
        assertEquals("abcdef", torrent.infoHash)
        assertEquals(listOf("HEVC"), torrent.tags)
        val direct = list[2]
        assertEquals("720p", direct.quality)
        assertEquals(734_003_200L, direct.sizeBytes)
        assertEquals(mapOf("Referer" to "https://h.example"), direct.headers)
        assertFalse(list[3].playable)
    }

    @Test
    fun sizes() {
        assertEquals("1.5 GB", AddonParse.sizeLabel((1.5 * (1L shl 30)).toLong()))
        assertEquals("700 MB", AddonParse.sizeLabel(700L shl 20))
        assertEquals(700L shl 20, AddonParse.size("700 MB"))
        assertNull(AddonParse.size("no size"))
    }
}
