package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvTest {
    private val pl = LiveTv.Playlist("p1", "Home", "http://x/list.m3u", true, "UA/1", "", "", "", "auto", true, false)

    @Test
    fun m3uChannelsKeyedLikeTheLauncher() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cnn.us" tvg-logo="http://l/cnn.png" group-title="News" tvg-chno="5",CNN
            #EXTVLCOPT:http-referrer=http://ref/
            http://s/cnn.ts
            #EXTINF:-1 group-title="News",CNN
            http://s/cnn2.ts
            #EXTINF:-1 group-title="News",CNN
            http://s/cnn3.ts
            #EXTINF:-1 group-title="Movies",Some Film
            http://s/movie/123.mkv
            #EXTINF:-1,Plain
            http://s/plain.ts
        """.trimIndent()
        val c = LiveTv.parseM3u(text.lineSequence(), pl)
        assertEquals(listOf("p1|cnn.us|CNN", "p1||CNN", "p1||CNN#2", "p1||Plain"), c.map { it.key })
        assertEquals("News", c[0].group)
        assertEquals(5, c[0].number)
        assertEquals("http://l/cnn.png", c[0].logo)
        assertEquals("http://ref/", c[0].headers["Referer"])
        assertEquals("UA/1", c[0].headers["User-Agent"])
        assertEquals("Uncategorized", c[3].group)
        assertNull(c[3].number)
    }

    @Test
    fun setupPlaylistsAndFavorites() {
        val lists = JSONArray()
            .put(JSONObject().put("id", "a").put("name", "IPTV").put("xtreamServer", "host:8080").put("xtreamUsername", "u").put("xtreamPassword", "p"))
            .put(JSONObject().put("id", "b").put("name", "Portal").put("sourceType", "stalker"))
        val data = JSONObject()
            .put("playlists", JSONObject().put("v", lists.toString()))
            .put("favorites", JSONObject().put("v", JSONArray().put("a||One").toString()))
            .put("favorites_p2", JSONObject().put("v", JSONArray().put("a||Two").put("a||One").toString()))
        val p = LiveTv.playlists(data)
        assertEquals(2, p.size)
        assertTrue(p[0].xtream)
        assertTrue(p[1].stalker)
        assertEquals(listOf("a||One", "a||Two"), LiveTv.favorites(data))
    }
}
