package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TubeAccountTest {
    private fun tile(videoId: String?, title: String, percent: Int = 0, playlist: String? = null): JSONObject {
        val overlays = JSONArray()
        if (percent > 0) overlays.put(JSONObject().put("thumbnailOverlayResumePlaybackRenderer", JSONObject().put("percentDurationWatched", percent)))
        overlays.put(JSONObject().put("thumbnailOverlayTimeStatusRenderer", JSONObject().put("text", JSONObject().put("simpleText", "12:34"))))
        val cmd = if (videoId != null) JSONObject().put("watchEndpoint", JSONObject().put("videoId", videoId))
        else JSONObject().put("browseEndpoint", JSONObject().put("browseId", playlist))
        val thumbs = JSONArray().put(JSONObject().put("url", "https://i/x.jpg").put("width", 480))
        val header = JSONObject().put(
            "tileHeaderRenderer",
            JSONObject().put("thumbnail", JSONObject().put("thumbnails", thumbs)).put("thumbnailOverlays", overlays),
        )
        val runs = JSONArray().put(JSONObject().put("text", "Some Channel"))
        val lineItem = JSONObject().put("lineItemRenderer", JSONObject().put("text", JSONObject().put("runs", runs)))
        val line = JSONObject().put("lineRenderer", JSONObject().put("items", JSONArray().put(lineItem)))
        val meta = JSONObject().put(
            "tileMetadataRenderer",
            JSONObject().put("title", JSONObject().put("simpleText", title)).put("lines", JSONArray().put(line)),
        )
        val t = JSONObject().put("onSelectCommand", cmd).put("header", header).put("metadata", meta)
        return JSONObject().put("tileRenderer", t)
    }

    @Test
    fun readsShelvesOfTvTiles() {
        val shelf = JSONObject().put("shelfRenderer", JSONObject()
            .put("headerRenderer", JSONObject().put("shelfHeaderRenderer", JSONObject().put("title", JSONObject().put("simpleText", "Today"))))
            .put("content", JSONObject().put("horizontalListRenderer", JSONObject().put("items", JSONArray()
                .put(tile("abcdefghijk", "First", percent = 40))
                .put(tile("bcdefghijkl", "Second"))
                .put(tile(null, "My list", playlist = "VLPL123"))))))
        val root = JSONObject().put("contents", JSONObject().put("sections", JSONArray().put(shelf)))
        val s = TubeAccount.shelves(root)
        assertEquals(1, s.size)
        assertEquals("Today", s[0].title)
        assertEquals(listOf("abcdefghijk", "bcdefghijkl"), s[0].videos.map { it.id })
        assertEquals(0.4f, s[0].videos[0].progress, 0.001f)
        assertEquals(754L, s[0].videos[0].seconds)
        assertEquals("Some Channel", s[0].videos[0].channel)
        assertEquals("VLPL123", s[0].playlists.single().id)
    }
}
