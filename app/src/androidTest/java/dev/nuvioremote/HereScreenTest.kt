package dev.nuvioremote

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.TestVideoServer
import dev.nuvioremote.screen.HereScreen
import dev.nuvioremote.screen.PartyScreenActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** This phone in the party it runs: the real engine, the real screen with its real player, and a pretend TV. */
@RunWith(AndroidJUnit4::class)
class HereScreenTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private val tv = TestScreen("127.0.0.31", "TV")
    private val movie get() = Party.Media(
        Meta.Item("tt0000001", "Test", false),
        source = Source("Test", "Test", "", TestVideoServer.get(context).urlFor("127.0.0.1"), filename = "movie.mp4"),
    )

    private fun <T> main(f: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun shell(cmd: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }
    private fun activity(): PartyScreenActivity? = main {
        Stage.entries.filter { it != Stage.DESTROYED }.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.filterIsInstance<PartyScreenActivity>().firstOrNull()
    }
    private fun <T> phone(f: (ExoPlayer) -> T): T? = activity()?.let { a ->
        val p = PartyScreenActivity::class.java.getDeclaredField("player").apply { isAccessible = true }.get(a) as dev.nuvioremote.screen.ScreenPlayer
        main { f(p.exo) }
    }
    private fun until(what: String, seconds: Int = 45, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what: phone ${phone { "${it.currentPosition} ${it.isPlaying}" }} tv ${tv.position()}\n${Party.view.value.tvs}\n${Party.logText()}")
    }
    /** Within a second: the test machine's pretend sound card runs slow, so the phone is forever catching up. */
    private fun together() = tv.on && phone { it.isPlaying && abs(it.currentPosition - tv.position()) < 1_000 } == true

    @Before
    fun start() {
        Party.init(context)
        // The app is in use, as it is when someone taps Join.
        TestHostActivity.content = {}
        context.startActivity(Intent(context, TestHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Thread.sleep(1_500)
    }

    @After
    fun tidy() {
        Party.stopAll()
        until("the end") { !Party.view.value.active }
        until("the picture closes with the party") { activity() == null }
        tv.close()
    }

    @Test
    fun joinsWhatPlaysFollowsAndLeaves() {
        Party.cast(context, movie, tv.member)
        until("the TV plays") { Party.view.value.phase == Party.Phase.Playing && tv.on }
        Party.seekTo(40_000)
        Party.addTv(HereScreen.member(context))
        until("in step") { together() && tv.position() > 40_000 }
        Party.togglePause()
        until("both paused") { !tv.on && phone { !it.isPlaying && it.currentPosition > 40_000 } == true }
        Party.togglePause()
        until("both play") { together() }
        // Home: it carries on, small, and the party doesn't notice.
        shell("input keyevent KEYCODE_HOME")
        Thread.sleep(3_000)
        val a = activity()!!
        assertTrue("small window", main { a.isInPictureInPictureMode })
        until("still in step") { together() }
        // Out: the TV plays on.
        Party.removeTv(HereScreen.HOST, stop = true)
        until("the picture closes") { activity() == null }
        assertTrue(tv.on && Party.view.value.active)
    }

    /** What YouTube gives: many qualities, sound apart. Through the phone's relay, on the party screen a tablet has too. */
    @Test
    fun aYouTubeStream() {
        val own = inst.context.assets
        val files = own.list("yt")!!.associate { "/$it" to own.open("yt/$it").use { f -> f.readBytes() } }
        val master = buildString {
            append("#EXTM3U\n#EXT-X-MEDIA:URI=\"/a.m3u8\",TYPE=AUDIO,GROUP-ID=\"234\",NAME=\"English\",DEFAULT=YES,AUTOSELECT=YES\n")
            for ((h, codec) in listOf(144 to "avc1.64001f", 720 to "avc1.64001f", 1080 to "vp09.00.40.08")) append("#EXT-X-STREAM-INF:BANDWIDTH=${h * 1000},CODECS=\"$codec,mp4a.40.2\",RESOLUTION=${h * 16 / 9}x$h,AUDIO=\"234\"\n${if (h == 720) "/v.m3u8" else "/none.m3u8"}\n")
        }
        val youtube = FakeServer(files + ("/index.m3u8" to master.toByteArray())) { _, _ -> 404 to "{}" }
        try {
            val url = TestVideoServer.get(context).streamFor("127.0.0.1", youtube.url + "/index.m3u8", mapOf("User-Agent" to "x"))
            val m = Party.Media(Meta.Item("yt:abc", "A video", false), source = Source("YouTube", "A video", "", url, filename = "abc.m3u8"))
            Party.group(context, m, listOf(tv.member, HereScreen.member(context)))
            until("it plays with sound and picture") { together() && phone { it.videoSize.width > 0 && it.audioFormat != null } == true }
        } finally {
            youtube.close()
        }
    }

    @Test
    fun startsWithTheTvs() {
        Party.group(context, movie, listOf(tv.member, HereScreen.member(context)))
        until("in step") { Party.view.value.phase == Party.Phase.Playing && together() }
        // The phone's own controls take the TV along.
        Thread.sleep(3_000)
        phone { it.pause() }
        until("the TV pauses") { !tv.on && Party.view.value.paused }
        Thread.sleep(3_000)
        phone { it.seekTo(70_000) }
        until("the TV jumps too") { abs(tv.position() - 70_000) < 1_000 }
        phone { it.play() }
        until("both go on") { tv.position() > 71_000 && together() }
    }
}
