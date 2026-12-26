package dev.nuvioremote

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import dev.nuvioremote.party.SoundPrefs
import dev.nuvioremote.party.TestVideoServer
import dev.nuvioremote.speaker.FilmSound
import dev.nuvioremote.speaker.SpeakerFinder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The sound on a Google speaker group: the real decoder, server and party engine, against a pretend TV and group. */
@RunWith(AndroidJUnit4::class)
class SpeakersTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    /** 40 s with Dolby 5.1, whose tone climbs all the way: any moment is known by its pitch. */
    private val files = FakeServer(mapOf("/film.mkv" to inst.context.assets.open("speaker/film.mkv").use { it.readBytes() })) { _, _ -> 404 to "{}" }
    private val screens = mutableListOf<TestScreen>()
    private val speakers = mutableListOf<TestSpeaker>()
    /** Two minutes, long enough for the engine: the app's own test film. */
    private val film get() = Party.Media(Meta.Item("tt0000001", "Test", false), source = Source("Test", "Test", "", TestVideoServer.get(context).urlFor("127.0.0.1"), filename = "test.mp4"))

    private fun screen(n: Int, name: String) = TestScreen("127.0.0.$n", name).also { screens += it }
    private fun speaker(name: String, takesSpeed: Boolean = true) = TestSpeaker(inst.context, name, takesSpeed).also { speakers += it; SpeakerFinder.add(it.found) }

    private fun until(what: String, seconds: Int = 60, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what: ${Party.view.value.tvs} ${Party.view.value.message}\n${speakers.map { it.name to it.asked.toList() }}\n${Party.logText()}")
    }

    private fun gap(tv: TestScreen, s: TestSpeaker): Long { val now = SystemClock.elapsedRealtime(); return s.position(now) - tv.position(now) }
    private fun inStep(tv: TestScreen, s: TestSpeaker, off: Long = 0) = tv.on && s.on && abs(gap(tv, s) - off) < 130

    @After
    fun tidy() {
        Party.end()
        until("the end") { !Party.view.value.active }
        for (s in speakers) SoundPrefs.late(s.member.host, 0)
        screens.forEach { it.close() }
        speakers.forEach { it.close() }
        files.close()
    }

    /** The left channel's phase against the film's own tone around [second]: how far off the sound is, in ms. */
    private fun offBy(pcm: ByteArray, second: Double, hz: Int): Double {
        val s = java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val n = minOf(s.remaining() / 2, hz / 5)
        fun match(shift: Double): Double {
            var a = 0.0; var b = 0.0; var e = 0.0
            for (i in 0 until n) {
                val t = second + shift + i.toDouble() / hz
                val p = 2 * PI * (200 * t + 20 * t * t)
                val x = s.get(i * 2).toDouble()
                a += x * sin(p); b += x * cos(p); e += x * x
            }
            return sqrt(a * a + b * b) / sqrt(e * n / 2 + 1)
        }
        val best = (-400..400).map { it / 1000.0 }.maxBy(::match)
        assertTrue("it's the film's tone at $second s: ${match(best)}", match(best) > 0.9)
        return best * 1000
    }

    @Test
    fun dolbySoundLandsOnTheSpotFromAnywhere() {
        val sound = FilmSound(context, files.url + "/film.mkv", emptyMap(), 20_000) { Party.log(null, it) }
        try {
            sound.await()
            assertEquals(48_000, sound.rate)
            assertTrue("${sound.durationMs}", sound.durationMs in 39_500..40_500)
            val url = TestVideoServer.get(context).soundFor("127.0.0.1", sound)
            // The first look at the start costs nothing.
            TestSpeaker.read(url, 0, 1_000)
            for (second in listOf(20.0, 20.5, 33.3, 5.0, 0.5, 12.345, 38.0)) {
                val off = offBy(TestSpeaker.read(url, (second * 48_000).toLong(), 24_000), second, 48_000)
                assertTrue("at $second s it's off by $off ms", abs(off) <= 25)
            }
            // In one go across several seconds, nothing lost or doubled on the way.
            val long = TestSpeaker.read(url, 10L * 48_000, 12 * 48_000)
            for (k in 0..11) assertTrue(abs(offBy(long.copyOfRange(k * 192_000, (k + 1) * 192_000), 10.0 + k, 48_000)) <= 25)
        } finally {
            sound.close()
        }
    }

    @Test
    fun theGroupPlaysTheTvsSound() {
        val tv = screen(20, "TV"); val group = speaker("Living room group")
        Party.cast(context, film, tv.member)
        until("cast") { Party.view.value.phase == Party.Phase.Playing && tv.on }
        Party.seekTo(30_000)
        until("jump") { tv.position() > 31_000 }
        assertEquals(100, tv.level)
        Party.addTv(group.member)
        until("the group has the sound, in step") { inStep(tv, group) && tv.level == 0 && !group.muted }
        until("it really got sound") { group.got?.any { it.toInt() != 0 } == true }
        assertEquals("Living room group", Party.view.value.soundIn)
        assertEquals("TV", Party.view.value.castingTo)
        assertEquals(1, tv.opened.size)
        Thread.sleep(6_000)
        assertTrue("stays in step: ${gap(tv, group)}", inStep(tv, group))

        // Set by ear: heard 300 ms late, so it plays 300 ms ahead.
        SoundPrefs.late(group.member.host, 300)
        until("sooner") { inStep(tv, group, 300) }
        SoundPrefs.late(group.member.host, 0)
        until("and back") { inStep(tv, group) }

        Party.togglePause()
        until("both pause") { !tv.on && !group.on }
        Party.togglePause()
        until("both go on") { inStep(tv, group) }
        Party.seekTo(70_000)
        until("both jump") { inStep(tv, group) && tv.position() > 70_000 }
        Thread.sleep(4_000)
        // "Hey Google, pause".
        group.pauseHere()
        until("the TV pauses too") { !tv.on }
        Party.togglePause()
        until("on again") { inStep(tv, group) }
        // Its Wi-Fi drops for a moment.
        group.hangUp()
        Thread.sleep(3_000)
        until("found again, same session") { inStep(tv, group) && Party.view.value.tvs.all { it.tone == Party.Tone.Good } }
        assertEquals(1, group.asked.count { it == "LOAD" })

        // Something else is cast to the group: the TV gets its sound back and never stops.
        group.takenOver()
        until("the sound is back") { tv.level == 100 && tv.on && Party.view.value.soundIn == null }
        assertEquals(1, tv.opened.size)
    }

    @Test
    fun startedTogetherWithoutSpeedAndTheNextFilmKeepsIt() {
        val tv = screen(21, "TV"); val group = speaker("Old group", takesSpeed = false)
        Party.group(context, film, listOf(group.member, tv.member))
        until("in step") { Party.view.value.phase == Party.Phase.Playing && inStep(tv, group) && tv.level == 0 }
        Party.start(context, film.copy(item = Meta.Item("tt0000002", "Next", false)))
        until("the next film, both") { tv.opened.size == 2 && group.asked.count { it == "LOAD" } == 2 && inStep(tv, group) && tv.level == 0 }
        // Taken out by hand: closed there, sound on the TV.
        Party.removeTv(group.member.host, stop = true)
        until("out") { !group.on && "STOP" in group.asked && tv.level == 100 && tv.on }
        // And in again, until the end.
        Party.addTv(group.member)
        until("in again") { inStep(tv, group) && tv.level == 0 }
        Party.end()
        until("ended: the group stops, the TV plays on with its sound") { !group.on && tv.on && tv.level == 100 }
    }

    @Test
    fun aGroupThatIsntThereDoesntHoldUpTheTv() {
        val tv = screen(22, "TV")
        val gone = Party.Member("speaker:nowhere", "Gone group", Party.Kind.Speaker)
        Party.group(context, film, listOf(tv.member, gone))
        until("the TV plays, with sound") { Party.view.value.phase == Party.Phase.Playing && tv.on && tv.level == 100 }
        until("and it's said") { Party.view.value.tvs.any { it.name == "Gone group" && it.tone == Party.Tone.Bad } }
    }

    @Test
    fun aSourceWithoutAPlaceToStandIsRefused() {
        val tv = screen(23, "TV"); val group = speaker("Group")
        Party.group(context, film.copy(item = Meta.Item("live:1", "Channel", false)), listOf(tv.member, group.member))
        until("said, and the TV has sound") { Party.view.value.tvs.any { it.speaker && it.tone == Party.Tone.Bad } && tv.on && tv.level == 100 }
    }
}
