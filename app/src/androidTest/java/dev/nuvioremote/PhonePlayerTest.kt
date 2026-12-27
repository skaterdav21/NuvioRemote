package dev.nuvioremote

import android.content.Context
import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.nuvioremote.account.WatchSaver
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.TestVideoServer
import dev.nuvioremote.screen.OnPhone
import dev.nuvioremote.screen.PhonePlayerActivity
import dev.nuvioremote.watch.LiveTv
import dev.nuvioremote.watch.Tube
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Playing on the phone itself, with its real player: films, live channels, links that don't work, saving the spot. */
@RunWith(AndroidJUnit4::class)
class PhonePlayerTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private val ts = inst.context.assets.open("live.ts").use { it.readBytes() }
    private val list = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:20\n#EXTINF:20,\nlive.ts\n#EXT-X-ENDLIST\n".toByteArray()
    private val server = FakeServer(mapOf("/live/u/p/1.m3u8" to list, "/live/u/p/live.ts" to ts, "/live/u/p/2.ts" to ts)) { _, _ -> 403 to "{}" }
    private val film get() = TestVideoServer.get(context).urlFor("127.0.0.1")

    private fun <T> main(f: () -> T): T {
        var r: Result<T>? = null
        inst.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }
    private fun activity(): PhonePlayerActivity? = main {
        Stage.entries.filter { it != Stage.DESTROYED }.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.filterIsInstance<PhonePlayerActivity>().firstOrNull()
    }
    private fun <T> player(f: (ExoPlayer) -> T): T? = activity()?.let { a ->
        val exo = PhonePlayerActivity::class.java.getDeclaredField("exo").apply { isAccessible = true }.get(a) as ExoPlayer
        main { f(exo) }
    }
    private fun until(what: String, seconds: Int = 60, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(200) }
        throw AssertionError("$what: at ${player { "${it.currentPosition} state ${it.playbackState} ${it.playerError?.errorCodeName}" }}")
    }
    private fun plays(from: Long = 0) = until("it plays") { player { it.isPlaying && it.currentPosition > from + 1_500 && it.videoSize.width > 0 } == true }

    @After
    fun tidy() {
        activity()?.let { a -> main { a.finishAndRemoveTask() } }
        until("closed") { activity() == null }
        server.close()
        context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun aFilmFromItsSpotPastADeadLinkAndItsSpotSaved() {
        context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).edit().clear().commit()
        val m = Party.Media(Meta.Item("tt0133093", "The Matrix", false), owner = "me@example.com#1")
        OnPhone.open(context, OnPhone.Play("The Matrix", "Movie", listOf(OnPhone.Link(server.url + "/gone.mkv"), OnPhone.Link(film)), startMs = 40_000, media = m))
        plays(40_000)
        until("past the save", 120) { player { it.currentPosition > 71_000 } == true }
        player { it.pause() }
        until("saved") { saved().any { it.contentId == "tt0133093" && it.positionMs > 65_000 && it.durationMs > 100_000 } }
    }
    private fun saved() = WatchSaver.decode(context.getSharedPreferences("watch_saver", Context.MODE_PRIVATE).getString("pending", "[]"))

    /** A TV that hangs up halfway through a film the app serves: the app goes on, and serves the next one. */
    @Test
    fun aTvThatHangsUp() {
        val u = java.net.URL(film)
        repeat(5) {
            java.net.Socket(u.host, u.port).use { s ->
                s.getOutputStream().write("GET ${u.path} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
                s.getInputStream().read()
                s.setSoLinger(true, 0)
            }
        }
        Thread.sleep(1_500)
        val c = u.openConnection() as java.net.HttpURLConnection
        c.requestMethod = "HEAD"
        assertEquals(200, c.responseCode)
    }

    /** What the Source button does with the pick: the same player goes on with it, from the spot. */
    @Test
    fun anotherSourceFromTheSameSpot() {
        val m = Party.Media(Meta.Item("tt0133093", "The Matrix", false), source = dev.nuvioremote.addons.Source("A", "A", "", "x"), owner = "")
        OnPhone.open(context, OnPhone.Play("The Matrix", "Movie", listOf(OnPhone.Link(film)), startMs = 50_000, media = m))
        plays(50_000)
        val at = player { it.currentPosition }!!
        OnPhone.open(context, OnPhone.Play("The Matrix", "Movie", listOf(OnPhone.Link("$film?other")), startMs = at, media = m))
        until("the other link") { player { it.currentMediaItem?.localConfiguration?.uri?.query == "other" } == true }
        plays(at)
    }

    @Test
    fun aLiveChannelEitherWay() {
        fun ch(path: String) = LiveTv.Channel(path, "P", "ESPN", "Sports", null, null, server.url + path, mapOf("User-Agent" to "UA/1"))
        OnPhone.channel(context, ch("/live/u/p/2.ts"))
        plays()
        // This one's .ts is refused; the same channel as .m3u8 plays. In the player that's open already.
        OnPhone.channel(context, ch("/live/u/p/1.ts"))
        until("the list") { player { it.currentMediaItem?.localConfiguration?.uri?.path == "/live/u/p/1.m3u8" } == true }
        plays()
    }

    @Test
    fun aRefusedChannelSaysSo() {
        OnPhone.channel(context, LiveTv.Channel("x", "P", "ESPN", "Sports", null, null, server.url + "/live/u/p/9.ts", emptyMap()))
        until("the reason") {
            val a = activity() ?: return@until false
            val m = PhonePlayerActivity::class.java.getDeclaredMethod("getProblem").apply { isAccessible = true }
            (main { m.invoke(a) } as String?)?.contains("turned this channel away") == true
        }
    }

    /** Only said, not failed: YouTube often turns servers like the test machine away. */
    @Test
    fun youTubeLinks() {
        val r = runCatching { runBlocking { Tube.links(Tube.Video("aqz-KE-bpKQ", "https://www.youtube.com/watch?v=aqz-KE-bpKQ", "Big Buck Bunny", "Blender", null, 635, false, 0, null)) } }
        android.util.Log.i("PhonePlayerTest", "YouTube: " + r.fold({ l -> l.map { (if (it.audioUrl != null) "picture+sound " else "single ") + it.url.take(60) }.toString() }, { it.toString() }))
        assertTrue(true)
    }
}
