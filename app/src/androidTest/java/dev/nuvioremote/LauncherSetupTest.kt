package dev.nuvioremote

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.watch.LauncherSettings
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Nuvio Launcher's saved setup, read and changed over a pretend sync service that keeps its rules. */
@RunWith(AndroidJUnit4::class)
class LauncherSetupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val new = NuvioAccount.launcherSync
    private val before = NuvioAccount.launcherSyncBefore
    private val first = """{"playlists":{"t":"str","v":"[{\"url\":\"http:\/\/x\/a?b=c&d=é ✓\"}]"},"show_preview":{"t":"b","v":true},"big":{"t":"l","v":9007199254740993}}"""

    @Volatile private var revision = 7
    @Volatile private var data: String? = first
    @Volatile private var refuse = 0
    @Volatile private var tvSaves = false
    @Volatile private var lastPut: JSONObject? = null
    private val service = FakeServer { path, body ->
        when {
            path != "/v1/setup" -> 500 to "{}"
            refuse != 0 -> refuse to "{}"
            body.isEmpty() -> data?.let {
                val answer = 200 to """{"revision":$revision,"data":$it}"""
                // A TV saves between this phone's read and its save.
                if (tvSaves) { tvSaves = false; revision++; data = JSONObject(it).put("compact_rows", JSONObject("""{"t":"b","v":true}""")).toString() }
                answer
            } ?: (404 to "{}")
            else -> {
                val o = JSONObject(body)
                if (o.getInt("baseRevision") != revision) 409 to """{"revision":$revision}"""
                else { lastPut = o; revision++; data = o.getJSONObject("data").toString(); 200 to """{"revision":$revision}""" }
            }
        }
    }
    private val oldService = FakeServer { _, _ -> 200 to """{"revision":1,"data":{"playlists":{"t":"str","v":"old"}}}""" }
    private lateinit var account: NuvioAccount

    @Before
    fun signIn() {
        NuvioAccount.launcherSync = service.url
        NuvioAccount.launcherSyncBefore = oldService.url
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit()
            .putString("email", "me@example.com").putString("userId", "u").putString("access", "a").putString("refresh", "r")
            .putLong("expiresAt", System.currentTimeMillis() + 3_600_000).commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        account = NuvioAccount.get(context)
    }

    @After
    fun tidy() {
        service.close(); oldService.close()
        NuvioAccount.launcherSync = new
        NuvioAccount.launcherSyncBefore = before
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit().clear().commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    private fun save(edits: Map<String, Any>) = runBlocking { account.editLauncherSetup { LauncherSettings.patch(it, edits) } }

    @Test
    fun savesOneSettingAndKeepsTheRest() {
        assertEquals(1, save(mapOf("show_preview" to false)))
        val now = JSONObject(data!!)
        val was = JSONObject(first)
        assertEquals(false, now.getJSONObject("show_preview").getBoolean("v"))
        assertEquals(was.getJSONObject("playlists").getString("v"), now.getJSONObject("playlists").getString("v"))
        assertEquals(9007199254740993L, now.getJSONObject("big").getLong("v"))
        assertEquals(3, now.length())
        assertEquals(36, lastPut!!.getString("deviceId").length)
        assertTrue(lastPut!!.getString("device").startsWith("Nuvio Remote"))
    }

    @Test
    fun aTvSavingAtTheSameTimeLosesNothing() {
        tvSaves = true
        assertEquals(1, save(mapOf("show_preview" to false)))
        val now = JSONObject(data!!)
        assertEquals(false, now.getJSONObject("show_preview").getBoolean("v"))
        assertEquals(true, now.getJSONObject("compact_rows").getBoolean("v"))
    }

    @Test
    fun saysWhyItCouldNotSave() {
        refuse = 429
        try { save(mapOf("show_preview" to false)); fail("saved") } catch (e: java.io.IOException) { assertTrue(e.message!!, "429" in e.message!!) }
        assertEquals(first, data)
    }

    @Test
    fun liveTvReadsTheNewServiceFirst() = runBlocking {
        assertTrue(account.liveTvSetup()!!.has("show_preview"))
        data = null
        assertNull(account.launcherSetup())
        assertEquals("old", account.liveTvSetup()!!.getJSONObject("playlists").getString("v"))
        refuse = 503
        assertEquals("old", account.liveTvSetup()!!.getJSONObject("playlists").getString("v"))
    }
}
