package dev.nuvioremote

import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.account.NuvioAccount
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.PartyLink
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real engine over real ADB to this very emulator, with the stand-in Nuvio and Just Player installed on it
 * (:standin) and a pretend Watch Together server: the source picked on the phone plays in Nuvio, or in Just Player
 * when Nuvio doesn't come in. Needs the setup in check.yml.
 */
@RunWith(AndroidJUnit4::class)
class NuvioBoxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeWatchTogether(8791)
    private val tv = fake.Tv("box")
    private val lg = TestScreen("127.0.0.31", "LG")
    private val saved = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val box = Party.Member("127.0.0.1", "Shield")

    private fun media(startMs: Long) = Party.Media(
        Meta.Item("tt11691774", "Only Murders in the Building", true), season = 6, episode = 5,
        source = Source("Test", "Test", "", "http://10.0.2.15:9/e5.mkv", filename = "e5.mkv"), startMs = startMs, owner = "me@example.com#1",
    )

    private fun until(what: String, seconds: Int = 90, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what: tv ${tv.where}\n${Party.logText()}")
    }

    private fun shell(c: String) = runBlocking { val l = PartyLink(context, "127.0.0.1"); try { l.shell(c, 20_000) } finally { l.close() } }
    private fun read(pkg: String) = runBlocking { val l = PartyLink(context, "127.0.0.1"); try { l.startHelper(); l.read(pkg) } finally { l.close() } }

    @Before
    fun signIn() {
        fake.other = { path, body ->
            when {
                path == "/tv/invite?code=NEXT" -> JSONObject().put("title", "Only Murders in the Building").put("line", "S6:E6 – The Next One")
                    .put("position", 0).put("length", 2_400_000).put("playing", true).toString()
                path.endsWith("/sync_push_watch_progress") -> { saved += body; "[]" }
                path.startsWith("/tv/invite") -> { tv.invite(path.substringAfter("code=")); "{}" }
                path == "/tv/ok" -> {
                    val was = tv.where
                    tv.ok()
                    if (was == "sources" && tv.where == "player") {
                        Thread.sleep(700)
                        JSONObject().put("title", "Only Murders in the Building").put("line", "S6:E5 – Forced Perspective")
                            .put("position", tv.spot!!.getLong("position_ms")).put("playing", false).toString()
                    } else "{}"
                }
                else -> "[]"
            }
        }
        NuvioAccount.server = fake.url
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit()
            .putString("email", "me@example.com").putString("userId", "u").putString("access", "a").putString("refresh", "r")
            .putLong("expiresAt", System.currentTimeMillis() + 3_600_000).commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        Party.init(context)
        Party.nuvioOnBoxes = true       // also forgets a box that didn't come in
    }

    @After
    fun tidy() {
        Party.end()
        until("the end") { !Party.view.value.active }
        shell("am force-stop com.nuvio.tv.launcher; am force-stop com.brouken.player")
        lg.close(); fake.close()
        context.getSharedPreferences("account", Context.MODE_PRIVATE).edit().clear().commit()
        NuvioAccount::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        NuvioAccount.server = "https://api.nuvio.tv"
    }

    private fun playing() = Party.view.value.phase == Party.Phase.Playing

    @Test
    fun castToOneBoxPlaysInNuvio() {
        Party.cast(context, media(600_000), box)
        until("plays") { playing() }
        assertEquals("Nuvio Launcher", Party.view.value.tvs.single().player)
        assertEquals("http://10.0.2.15:9/e5.mkv", tv.stream!!.getString("url"))
        assertEquals(0, tv.strayOk)
        until("the room is over") { fake.rooms.single().ended }
        Thread.sleep(3_000)
        val x = read("com.nuvio.tv.launcher")!!
        assertEquals(dev.nuvioremote.sync.Play.Playing, x.play)
        assertTrue("at ${x.positionMs}", x.positionMs in 600_000..625_000)
        // Still the phone's to steer.
        Party.togglePause()
        until("pauses", 15) { read("com.nuvio.tv.launcher")!!.play == dev.nuvioremote.sync.Play.Paused }
        Party.seekTo(1_200_000)
        until("jumps", 15) { read("com.nuvio.tv.launcher")!!.positionMs in 1_199_000..1_203_000 }
    }

    /** Nuvio's own autoplay: the phone follows it, and doesn't put the next episode's spot on this one. */
    @Test
    fun nuvioGoesOnToTheNextEpisode() {
        Party.cast(context, media(3_300_000), box)
        until("plays") { playing() }
        Thread.sleep(4_000)
        shell("am start -a android.intent.action.VIEW -d nuvio://party/NEXT com.nuvio.tv.launcher")
        until("follows", 40) { Party.view.value.media?.episode == 6 }
        assertTrue(Party.view.value.media!!.inNuvio)
        until("goes on", 20) { read("com.nuvio.tv.launcher")!!.let { it.play == dev.nuvioremote.sync.Play.Playing && it.positionMs in 1..60_000 } }
        assertTrue("saved: $saved", saved.none { "\"episode\":6" in it || Regex("\"position\":\\d{1,5}[,}]").containsMatchIn(it) })
    }

    @Test
    fun aPartyWithAnotherScreenStartsTogether() {
        Party.group(context, media(600_000), listOf(box, lg.member))
        until("both play") { playing() && lg.on }
        assertEquals(setOf("Nuvio Launcher", "Nuvio Remote"), Party.view.value.tvs.map { it.player }.toSet())
        assertTrue("the other screen didn't run ahead: ${Party.view.value.positionMs}", Party.view.value.positionMs < 612_000)
        Thread.sleep(6_000)
        val apart = kotlin.math.abs(read("com.nuvio.tv.launcher")!!.let { it.positionMs + (SystemClock.elapsedRealtime() - it.at) } - lg.position())
        assertTrue("$apart ms apart\n${Party.logText()}", apart < 1_500)
    }

    @Test
    fun aBoxAddedLaterJoinsInNuvio() {
        Party.group(context, media(600_000), listOf(lg.member))
        until("plays") { playing() && lg.on }
        Party.addTv(box)
        until("the box is in") { Party.view.value.tvs.any { it.host == box.host && it.player == "Nuvio Launcher" && it.status == "In sync" } }
        assertTrue(lg.on)
        assertEquals(0, tv.strayOk)
    }

    private val launcher = "com.nuvio.tv.launcher"
    private val video = dev.nuvioremote.watch.Tube.Video("dQw4w9WgXcQ", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "A video", "", null, 0, false, -1, null)

    /** By the emulator's own address: 127.0.0.1 is this phone as a screen, where a video plays on the phone. */
    private val byAddress = Party.Member("10.0.2.15", "Shield")

    /** A YouTube video opens in nuTube, is known as one, and moving it there lands on the spot. */
    @Test
    fun youTubePlaysInNuTube() {
        val said = runBlocking { dev.nuvioremote.watch.Beam.video(context, video, byAddress) }
        assertEquals("Playing in nuTube", said)
        until("plays", 15) { read(launcher)?.play == dev.nuvioremote.sync.Play.Playing }
        val x = read(launcher)!!
        assertEquals(video.id, dev.nuvioremote.watch.NuTube.playing(x))
        assertEquals(null, dev.nuvioremote.sync.Wire.showing(x))
        // The TV it leaves isn't there: only the arrival counts here.
        val moved = runBlocking { dev.nuvioremote.watch.Beam.move(context, video, "127.0.0.9", byAddress, 300_000) }
        assertTrue(moved, moved.startsWith("Picked up at 5:00"))
        until("on the spot", 10) { read(launcher)!!.positionMs in 299_000..315_000 }
    }

    @Test
    fun playlistsAndSearchesOpenInNuTube() {
        assertEquals(null, runBlocking { dev.nuvioremote.watch.Beam.inNuTube(context, box.host, dev.nuvioremote.watch.NuTube.playlist("VLPLabc-_1")) })
        until("the playlist", 15) { read(launcher)?.title == "nuvio://nutube/playlist/PLabc-_1" }
        assertEquals(null, runBlocking { dev.nuvioremote.watch.Beam.inNuTube(context, box.host, dev.nuvioremote.watch.NuTube.search("it's r&b time")) })
        until("the search", 15) { read(launcher)?.title == "nuvio://nutube/search?q=it%27s+r%26b+time" }
    }

    @Test
    fun justPlayerWhenNuvioDoesNotComeIn() {
        tv.fault = "signedOut"
        Party.cast(context, media(600_000), box)
        until("plays") { playing() }
        assertEquals("Just Player", Party.view.value.tvs.single().player)
        assertTrue(read("com.brouken.player")!!.positionMs in 598_000..640_000)
    }
}
