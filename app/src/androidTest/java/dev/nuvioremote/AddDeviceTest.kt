package dev.nuvioremote

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nuvioremote.addons.Source
import dev.nuvioremote.party.Party
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** The real party engine against pretend screens on this device's own addresses: adding screens while it plays. */
@RunWith(AndroidJUnit4::class)
class AddDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val screens = mutableListOf<TestScreen>()

    private fun screen(n: Int, name: String, refusesDirect: Boolean = false, refusesAll: Boolean = false) =
        TestScreen("127.0.0.$n", name, refusesDirect, refusesAll).also { screens += it }

    private val movie = Party.Media(
        Meta.Item("tt0000001", "Test", false),
        source = Source("Test", "Test", "", "http://127.0.0.1:9/movie.mkv", filename = "movie.mkv"),
    )

    private fun until(what: String, seconds: Int = 40, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1_000
        while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(200) }
        throw AssertionError("$what: ${Party.view.value.tvs} ${Party.view.value.message}\n${Party.logText()}")
    }

    private fun together(vararg s: TestScreen): Boolean {
        val now = SystemClock.elapsedRealtime()
        return s.all { it.on } && s.maxOf { it.position(now) } - s.minOf { it.position(now) } < 250
    }

    @After
    fun tidy() {
        Party.end()
        until("the end") { !Party.view.value.active }
        screens.forEach { it.close() }
    }

    @Test
    fun anotherSourceGoesOnFromTheSameSpot() {
        val a = screen(12, "A"); val b = screen(13, "B")
        Party.group(context, movie, listOf(a.member, b.member))
        until("both play") { Party.view.value.phase == Party.Phase.Playing && together(a, b) }
        Party.seekTo(600_000)
        until("moved") { together(a, b) && a.position() > 600_000 }
        val other = Source("Other", "Other", "", "http://127.0.0.1:9/other.mkv", filename = "other.mkv")
        Party.changeSource(other, emptyList())
        until("the other source, on both, from there") {
            listOf(a, b).all { it.opened.last().endsWith("other.mkv") && it.position() in 595_000..660_000 } && together(a, b) && Party.view.value.phase == Party.Phase.Playing
        }
        assertEquals(other, Party.view.value.media?.source)
        assertEquals(2, Party.view.value.playingOn.size)
    }

    @Test
    fun aCastTakesMoreScreensAndTheFirstNeverStops() {
        val tv = screen(2, "TV"); val ipad = screen(3, "iPad"); val pc = screen(4, "PC")
        Party.cast(context, movie, tv.member)
        until("cast") { Party.view.value.phase == Party.Phase.Playing && tv.on }
        assertEquals("TV", Party.view.value.castingTo)
        Party.seekTo(600_000)
        until("jump") { tv.position() > 601_000 }
        Thread.sleep(4_000)
        val before = tv.position(); val at = SystemClock.elapsedRealtime()

        Party.addTv(ipad.member)
        until("iPad joins at the spot") { together(tv, ipad) && ipad.position() > 600_000 }
        Party.addTv(pc.member)
        until("PC joins too") { together(tv, ipad, pc) }
        // The one that was playing went on at its own pace the whole time: never stopped, reopened or sent back.
        assertEquals(1, tv.opened.size)
        assertTrue(abs((tv.position() - before) - (SystemClock.elapsedRealtime() - at)) < 1_000)
        assertEquals(3, Party.view.value.tvs.size)
        assertEquals(null, Party.view.value.castingTo)      // shown as a party now
        assertTrue(Party.view.value.fromCast)

        Party.togglePause()
        until("all pause") { screens.none { it.on } }
        Party.togglePause()
        until("all go on") { together(tv, ipad, pc) }
        // Paused on the iPad itself: the others follow.
        Thread.sleep(4_000)
        ipad.pause()
        until("the others pause with it") { !tv.on && !pc.on }
        Party.togglePause()
        until("and go on") { together(tv, ipad, pc) }

        // A new title keeps the ones that were added.
        Party.start(context, movie.copy(item = Meta.Item("tt0000002", "Next", false)))
        until("next title on all three", 60) { screens.all { it.opened.size == 2 } && together(tv, ipad, pc) }

        // The TV it began on leaves: the rest go on.
        Party.removeTv(tv.host)
        until("the TV is out") { !tv.on && Party.view.value.tvs.size == 2 }
        assertTrue(together(ipad, pc))
    }

    @Test
    fun screensPickedByHandPlayTogetherAndTheSavedPartyStays() {
        val a = screen(8, "A"); val b = screen(9, "B"); val c = screen(10, "C")
        val saved = Party.view.value.members
        Party.group(context, movie, listOf(a.member, b.member, c.member, a.member))
        until("all three together") { Party.view.value.phase == Party.Phase.Playing && together(a, b, c) }
        assertEquals(3, Party.view.value.tvs.size)
        assertEquals(saved, Party.view.value.members)
        Party.removeTv(b.host)
        until("one paused out by hand") { !b.on && Party.view.value.tvs.size == 2 }
        assertTrue(together(a, c))
        Party.addTv(b.member)
        until("and put back") { together(a, b, c) }
    }

    @Test
    fun theSoundWalksFromRoomToRoomAndGroupsSwitch() {
        val a = screen(11, "Living"); val b = screen(12, "Bedroom"); val c = screen(13, "Kitchen")
        Party.group(context, movie, listOf(a.member, b.member))
        until("both together") { Party.view.value.phase == Party.Phase.Playing && together(a, b) }
        Party.soundOnly(b.id)
        until("sound in the bedroom only") { a.level == 0 && b.level == 100 && Party.view.value.soundIn == "Bedroom" }
        Party.nextSound()
        until("next room") { a.level == 100 && b.level == 0 }
        // Tapped on the bedroom's own screen.
        b.askSound = true
        until("sound here") { a.level == 0 && b.level == 100 }
        // A saved group with another room: it comes in silent, the living room leaves with its sound back.
        Party.useGroup(dev.nuvioremote.party.Groups.Group("g", "Back rooms", listOf(b.member, c.member)))
        until("the group is on") { together(b, c) && !a.on && Party.view.value.tvs.size == 2 }
        until("each with its sound") { a.level == 100 && b.level == 100 && c.level == 0 }
        Party.end()
        until("all get their sound back") { c.level == 100 }
    }

    @Test
    fun stopMeansStopped() {
        val a = screen(14, "A"); val b = screen(15, "B"); val c = screen(16, "C")
        Party.group(context, movie, listOf(a.member, b.member))
        until("both together") { Party.view.value.phase == Party.Phase.Playing && together(a, b) }
        // One alone; the other never notices.
        Party.removeTv(a.host, stop = true)
        until("A stopped") { a.stopped }
        assertTrue(b.on)
        Party.addTv(a.member)
        until("A is back") { together(a, b) }
        Party.stopAll()
        until("everything stopped") { a.stopped && b.stopped && !Party.view.value.active }
        // A screen that isn't in any party, and its dimmer.
        c.open("http://x/y.mkv", "Left playing", emptyMap())
        assertTrue(kotlinx.coroutines.runBlocking { Party.stopDevice(c.member) })
        assertTrue(c.stopped)
        assertTrue(kotlinx.coroutines.runBlocking { Party.dimDevice(c.member, true) })
        assertTrue(c.dimmed)
        // The last one stopped ends the party.
        Party.cast(context, movie, a.member)
        until("cast") { Party.view.value.phase == Party.Phase.Playing && a.on }
        Party.removeTv(a.host, stop = true)
        until("over") { a.stopped && !Party.view.value.active }
    }

    @Test
    fun aScreenThatFailsDoesntTouchTheOthersAndCanTryAgain() {
        val tv = screen(5, "TV"); val picky = screen(6, "Picky", refusesDirect = true); val broken = screen(7, "Broken", refusesAll = true)
        Party.cast(context, movie, tv.member)
        until("cast") { Party.view.value.phase == Party.Phase.Playing && tv.on }

        Party.addTv(picky.member)
        until("gets it through the phone") { together(tv, picky) }
        assertTrue(picky.opened.last().contains("/relay/"))

        Party.addTv(broken.member)
        until("says it failed") { Party.view.value.tvs.any { it.name == "Broken" && it.tone == Party.Tone.Bad } }
        assertTrue(together(tv, picky))
        assertEquals(1, tv.opened.size)
        val tries = broken.opened.size
        Party.addTv(broken.member)
        until("can be tried again") { broken.opened.size > tries }
    }
}
