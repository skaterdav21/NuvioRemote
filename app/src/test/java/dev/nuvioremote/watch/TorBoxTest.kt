package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorBoxTest {
    private val key = "1a2b3c4d-1111-2222-3333-444455556666"

    @Test
    fun findsTheKeyInAddonLinks() {
        assertEquals(key, TorBox.keyFromAddons(listOf("https://torrentio.strem.fun/torbox=$key|qualityfilter=4k/manifest.json")))
        val cfg = java.util.Base64.getUrlEncoder().encodeToString("""{"debridService":"torbox","debridApiKey":"$key"}""".toByteArray())
        assertEquals(key, TorBox.keyFromAddons(listOf("https://comet.example/$cfg/manifest.json")))
        assertNull(TorBox.keyFromAddons(listOf("https://v3-cinemeta.strem.io/manifest.json")))
    }

    @Test
    fun readsTheLibrary() {
        val arr = JSONArray().put(
            JSONObject().put("id", 42).put("name", "Show S01").put("size", 1_073_741_824L).put("download_state", "completed")
                .put("progress", 1.0).put("created_at", "2026-12-01T10:00:00Z").put("files", JSONArray().put(JSONObject()).put(JSONObject())),
        )
        val i = TorBox.parseList(arr, TorBox.Kind.TORRENT).single()
        assertEquals(42L, i.id)
        assertEquals(2, i.files)
        assertEquals("1.0 GB", TorBox.size(i.size))
    }
}
