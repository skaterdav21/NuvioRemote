package dev.nuvioremote

import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The real party engine with a pretend TV and a pretend Nuvio server: what's watched reaches Continue Watching. */
@RunWith(AndroidJUnit4::class)
class WatchSaveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val progress = CopyOnWriteArrayList<JSONObject>()
    private val watched = CopyOnWriteArrayList<JSONObject>()
    private val calls = CopyOnWriteArrayList<JSONObject>()
    @Volatile private var down = false
    private val server = FakeServer { path, body ->
        when {
            down -> 503 to "{}"
            path.endsWith("/sync_push_watch_progress") -> {
                val o = JSONObject(body); calls += o
                o.getJSONArray("p_entries").let { a -> for (i in 0 until a.length()) progress += a.getJSONObject(i) }
                200 to ""
            }
            path.endsWith("/sync_push_watched_items") -> {
                JSONObject(body).getJSONArray("p_items").let { a -> for (i in 0 until a.length()) watched += a.getJSONObject(i) }
                200 to ""
            }
            else -> 200 to "[]"
        }
    }
    private val tv = TestScreen("127.0.0.21", "TV")
    private val second = TestScreen("127.0.0.22", "Second")

    private fun episode(n: Int, owner: String = "me@example.com#2") = Party.Media(
        Meta.Item("tt0903747", "Breaking Bad", true), season = 1, episode = n,
        source = Source("Test", "Test", "", "http://127.0.0.1:9/e$n.mkv", filename = "e$n.mkv"), owner = owner,
    )

    private fun until(what: String, seconds: Int = 60, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what: $progress $watched\n${Party.logText()}")
    }

    @Before
    fun signIn() {
        NuvioAccount.server = server.url
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit()
            .putString("email", "Me@Example.com").putString("userId", "u").putString("access", "a").putString("refresh", "r")
            .putLong("expiresAt", System.currentTimeMillis() + 3_600_000).commit()
        // The app keeps one account object: have it read this sign-in.
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tidy() {
        Party.end()
        until("the end") { !Party.view.value.active }
        tv.close(); second.close(); server.close()
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit().clear().commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        NuvioAccount.server = "https://api.nuvio.tv"
    }

    private fun play(n: Int) {
        Party.group(context, episode(n), listOf(tv.member, second.member))
        until("episode $n plays") { Party.view.value.let { it.phase == Party.Phase.Playing && it.media?.episode == n } && tv.on && second.on }
    }

    @Test
    fun aPartyMovesContinueWatchingAlong() {
        play(1)
        Party.seekTo(600_000)
        Thread.sleep(8_000)
        assertTrue("a few seconds of an episode change nothing", progress.isEmpty())
        until("saved while it plays") { progress.isNotEmpty() }
        val first = progress[0]
        assertEquals("tt0903747_s1e1", first.getString("progress_key"))
        assertEquals("tt0903747:1:1", first.getString("video_id"))
        assertEquals("series", first.getString("content_type"))
        assertTrue("a player may round it", kotlin.math.abs(first.getLong("duration") - 3_600_000) < 1_000)
        assertTrue(first.getLong("position") in 600_000..700_000)
        assertEquals("the profile it was started in", 2, calls[0].getInt("p_profile_id"))

        // Paused on the TV itself: the spot is saved right away.
        Thread.sleep(3_000)     // past the spot just saved
        val n = progress.size
        tv.pause()
        until("saved on a pause", 15) { progress.size > n }
        Party.togglePause()
        assertTrue(watched.isEmpty())

        // To the credits: watched.
        until("plays again") { tv.on && second.on }
        Party.seekTo(3_400_000)
        until("counts as watched") { watched.any { it.getInt("episode") == 1 && it.getString("title") == "Breaking Bad" } }
        assertTrue(progress.last().let { it.getLong("position") >= it.getLong("duration") * 0.9 })

        // The next one, then stopped partway: Continue Watching is on that one now, where it was left.
        play(2)
        Party.seekTo(1_200_000)
        until("episode 2 is saved") { progress.any { it.getInt("episode") == 2 } }
        Thread.sleep(6_000)
        Party.stopAll()
        until("over") { !Party.view.value.active }
        Thread.sleep(3_000)
        val newest = progress.maxBy { it.getLong("last_watched") }
        assertEquals(2, newest.getInt("episode"))
        assertTrue(newest.getLong("position") in 1_200_000..1_300_000)
        assertFalse(watched.any { it.getInt("episode") == 2 })
    }

    @Test
    fun whatCouldntBeSavedGoesLater() {
        down = true
        play(3)
        Party.seekTo(900_000)
        Thread.sleep(36_000)
        Party.end()
        until("over") { !Party.view.value.active }
        Thread.sleep(2_000)
        assertTrue(progress.isEmpty())
        assertTrue(context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).getString("pending", "")!!.contains("tt0903747"))
        down = false
        until("sent once Nuvio answers again", 90) { progress.any { it.getInt("episode") == 3 } }
        until("nothing left waiting", 10) { context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).getString("pending", "") == "[]" }
    }

    @Test
    fun signedOutSavesNothing() {
        Party.group(context, episode(4, owner = ""), listOf(tv.member))
        until("plays") { Party.view.value.phase == Party.Phase.Playing && tv.on }
        Party.seekTo(900_000)
        Thread.sleep(36_000)
        Party.end()
        Thread.sleep(2_000)
        assertTrue(progress.isEmpty())
    }
}
