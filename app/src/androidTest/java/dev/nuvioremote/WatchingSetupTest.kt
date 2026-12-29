package dev.nuvioremote

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.watch.NowWatching
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Now watching, set up against a pretend Nuvio account and a pretend service: above all, no other addon gets lost. */
@RunWith(AndroidJUnit4::class)
class WatchingSetupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val first = """[{"url":"https://torrentio.x/a|b=c/manifest.json","name":"Mine ✓","enabled":true,"sort_order":0},{"url":"https://two.x/m?k=v&z=1","name":null,"enabled":false,"sort_order":1}]"""
    @Volatile private var kept = JSONArray(first)
    @Volatile private var ownerFails = false
    @Volatile private var losesOne = false
    private val pushes = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
    @Volatile private var asked = ""

    private val nuvio = FakeServer { path, body ->
        when {
            path.endsWith("get_sync_owner") -> if (ownerFails) 500 to "{}" else 200 to "\"owner-1\""
            path.contains("/rest/v1/addons?") -> { asked = path; 200 to kept.toString() }
            path.endsWith("sync_push_addons") -> {
                val o = JSONObject(body); pushes += o
                val a = o.getJSONArray("p_addons")
                kept = if (losesOne) JSONArray().put(a.getJSONObject(0)).also { losesOne = false } else a
                200 to ""
            }
            else -> 200 to "[]"
        }
    }
    private val service = FakeServer { path, _ ->
        if (path == "/now") 200 to """{"v":1,"now":[{"profile":2,"device":"d","app":"Nuvio TV","type":"series","video":"tt14452776:2:4","state":"playing","position":1112000,"duration":2050000,"ago":1000}],"recent":[]}"""
        else 404 to "{}"
    }
    private lateinit var account: NuvioAccount

    @Before
    fun signIn() {
        NuvioAccount.server = nuvio.url
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit()
            .putString("email", "me@example.com").putString("userId", "u").putString("access", "a").putString("refresh", "r")
            .putLong("expiresAt", System.currentTimeMillis() + 3_600_000).commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        account = NuvioAccount.get(context)
        runBlocking { NowWatching.connect(context, service.url) }
    }

    @After
    fun tidy() {
        nuvio.close(); service.close()
        NowWatching.disconnect(context)
        NuvioAccount.server = "https://api.nuvio.tv"
        for (n in listOf("account", "watching")) context.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    private fun turn(on: Boolean) = runBlocking { account.editAddons(2) { NowWatching.withLink(it, NowWatching.link(context, 2), on) } }
    private fun urls() = (0 until kept.length()).map { kept.getJSONObject(it).getString("url") }

    @Test
    fun connectsAndReadsWhatsPlaying() {
        val s = NowWatching.feed!!.now.single()
        assertEquals(2, s.profile)
        assertEquals(NowWatching.Title("tt14452776", true, 2, 4), s.title)
        assertTrue(s.positionAt(android.os.SystemClock.elapsedRealtime()) in 1_113_000..1_143_000)
    }

    @Test
    fun onAndOffLeaveTheOthersExactlyAsTheyWere() {
        turn(true)
        assertTrue(asked, "user_id=eq.owner-1" in asked && "profile_id=eq.2" in asked)
        assertEquals(3, kept.length())
        assertTrue(urls().last().startsWith(service.url + "/p/"))
        assertEquals("Mine ✓", kept.getJSONObject(0).getString("name"))
        assertFalse(kept.getJSONObject(1).getBoolean("enabled"))
        assertEquals(2, pushes.single().getInt("p_profile_id"))
        turn(true)
        assertEquals("already on: nothing sent", 1, pushes.size)
        turn(false)
        assertEquals(listOf("https://torrentio.x/a|b=c/manifest.json", "https://two.x/m?k=v&z=1"), urls())
    }

    @Test
    fun nothingIsSavedWhenTheListCantBeReadForSure() {
        ownerFails = true
        try { turn(true); fail("saved without knowing the owner") } catch (e: java.io.IOException) { }
        ownerFails = false
        kept = JSONArray()
        try { turn(true); fail("saved over an empty list") } catch (e: java.io.IOException) { }
        assertTrue(pushes.isEmpty())
    }

    @Test
    fun aListThatCameBackShortIsPutBack() {
        losesOne = true
        try { turn(true); fail("didn't notice") } catch (e: java.io.IOException) { }
        assertEquals(listOf("https://torrentio.x/a|b=c/manifest.json", "https://two.x/m?k=v&z=1"), urls())
    }
}
