package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherSettingsTest {
    private fun e(t: String, v: Any) = JSONObject().put("t", t).put("v", v)
    private fun entries(o: JSONObject) = o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { it.getString("t") to it.get("v").toString() } }
    private val idle = "tv_setting_v1_launcher/launcher_profile_idle/minutes"
    private val shape = "tv_setting_v1_launcher/launcher_app_tile_shape/shape"

    /** A copy like a TV saves: settings between logins, lists and things from other devices. */
    private fun saved() = JSONObject()
        .put("playlists", e("str", """[{"id":"a","url":"http://x/get.php?username=me&password=secret"}]"""))
        .put("vpn_setup", e("str", "sealed"))
        .put("favorites", e("s", JSONArray(listOf("1", "2"))))
        .put("lock_logins", e("b", true))
        .put("mobile_setting_v1_update_channel", e("str", "beta"))
        .put("show_preview", e("b", false))
        .put("show_in_sidebar_p2", e("b", false))
        .put("banner_seconds", e("i", 8))
        .put("recording_keep_days", e("i", 21))
        .put("compact_rows", e("str", "odd"))
        .put("tv_setting_v1_launcher/launcher_apps_row_p3/shown_on_home", e("b", false))
        .put("tv_setting_v1_launcher/youtube_settings/playback_speed", e("f", "1.25"))
        .put("tv_setting_v1_datastore_p1_player_settings.use_libass", e("b", true))
        .put("tv_setting_v1_datastore_p2_player_settings.use_libass", e("b", false))
        .put("tv_setting_v1_datastore_global_torrent.p2p_enabled", e("s", JSONArray()))
        .put("something_new", JSONObject().put("t", "l").put("v", 9_007_199_254_740_993L))

    @Test
    fun showsSavedValuesAndDefaults() {
        val s = LauncherSettings.read(saved()).associateBy { it.key }
        assertEquals(false, s.getValue("show_preview").value)
        assertEquals(8, s.getValue("banner_seconds").value)
        assertEquals("8 seconds", s.getValue("banner_seconds").options.first { it.first == 8 }.second)
        // Never saved by a TV: the launcher's default.
        assertEquals("circle", s.getValue(shape).value)
        assertEquals(15, s.getValue(idle).value)
        // Off the usual list, still shown as chosen.
        assertTrue(s.getValue("recording_keep_days").options.any { it.first == 21 })
        // A profile's own copies.
        assertEquals("Side Menu (Profile 2)", s.getValue("show_in_sidebar_p2").group)
        assertEquals("Home (Profile 3)", s.getValue("tv_setting_v1_launcher/launcher_apps_row_p3/shown_on_home").group)
        assertEquals("Player (Profile 2)", s.getValue("tv_setting_v1_datastore_p2_player_settings.use_libass").group)
        assertEquals("Player", s.getValue("tv_setting_v1_datastore_p1_player_settings.use_libass").group)
        // Saved in another form, or reset: not shown. No default known: only once saved.
        for (k in listOf("compact_rows", "tv_setting_v1_datastore_global_torrent.p2p_enabled", "sports_in_sidebar")) assertFalse(k, k in s)
    }

    @Test
    fun neverShowsPrivateThings() {
        val keys = LauncherSettings.read(saved()).map { it.key }
        for (k in listOf("playlists", "vpn_setup", "favorites", "lock_logins", "something_new", "mobile_setting_v1_update_channel")) assertFalse(k, k in keys)
        assertEquals(keys.size, keys.toSet().size)
        val rows = LauncherSettings.read(JSONObject())
        assertEquals("a name twice in a group", rows.size, rows.map { it.group to it.label }.toSet().size)
        for (r in rows) assertTrue(r.key, LauncherSettings.allows(r.key, r.value))
    }

    @Test
    fun savesOnlyWhatWasEdited() {
        val data = saved()
        val n = LauncherSettings.patch(data, mapOf("show_preview" to true, idle to 30, shape to "pill", "show_in_sidebar_p2" to true))
        assertEquals(4, n)
        val want = saved().put("show_preview", e("b", true)).put(idle, e("i", 30)).put(shape, e("str", "pill")).put("show_in_sidebar_p2", e("b", true))
        assertEquals(entries(want), entries(data))
        // The launcher reads each back as the kind it stores.
        assertEquals(30, data.getJSONObject(idle).get("v"))
    }

    @Test
    fun refusesWhatTheLauncherWouldNot() {
        val data = saved()
        val n = LauncherSettings.patch(
            data,
            mapOf("playlists" to "[]", "lock_logins" to false, "show_preview" to "yes", shape to "star", "banner_seconds" to 900, "compact_rows" to true, "unknown" to true),
        )
        assertEquals(0, n)
        assertEquals(entries(saved()), entries(data))
    }

    @Test
    fun launcherVersions() {
        assertEquals("1.2.4", LauncherSettings.version("    versionName=1.2.4\n"))
        for (v in listOf("1.2.4", "1.1.7", "1.0")) assertTrue(v, LauncherSettings.tooOld(v))
        for (v in listOf("1.2.5", "1.2.6-beta.1", "1.3.0", "2.0", "")) assertFalse(v, LauncherSettings.tooOld(v))
    }

    @Test
    fun restartKeepsTheHomeButtonService() {
        val c = TvSettings.restartCommand("com.nuvio.tv.launcher")
        assertTrue(c.startsWith("a=$(settings get secure enabled_accessibility_services); am force-stop com.nuvio.tv.launcher"))
        assertTrue("""case "${'$'}a" in *com.nuvio.tv.launcher/*)""" in c)
    }
}
