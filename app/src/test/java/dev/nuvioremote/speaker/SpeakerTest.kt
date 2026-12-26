package dev.nuvioremote.speaker

import dev.nuvioremote.party.Groups
import dev.nuvioremote.party.Party
import dev.nuvioremote.sync.Clock
import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.Step
import dev.nuvioremote.sync.Sync
import dev.nuvioremote.sync.Track
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ShortBuffer

class SpeakerTest {
    @Test
    fun messagesGoThereAndBack() {
        val m = CastMessage("sender-0", "receiver-0", CastMessage.MEDIA, """{"type":"LOAD","title":"${"é".repeat(300)}"}""")
        val input = ByteArrayInputStream(m.bytes() + m.bytes())
        assertEquals(m, CastMessage.read(input))
        assertEquals(m, CastMessage.read(input))
        // As a speaker writes one, byte for byte.
        val ping = byteArrayOf(8, 0, 18, 1, 'a'.code.toByte(), 26, 1, 'b'.code.toByte(), 34, 1, 'c'.code.toByte(), 40, 0, 50, 2, '{'.code.toByte(), '}'.code.toByte())
        assertEquals(CastMessage("a", "b", "c", "{}"), CastMessage.parse(ping))
        assertArrayEquals(byteArrayOf(0, 0, 0, ping.size.toByte()) + ping, CastMessage("a", "b", "c", "{}").bytes())
        assertNull(CastMessage.parse(byteArrayOf(8, 0, 40, 1, 58, 1, 0)))       // bytes, not text
    }

    private fun sound(from: Int, frames: Int) = ByteArray(frames * 4) { i -> ((from + i / 4) and 0x7F).toByte() }

    @Test
    fun theTapeKeepsEveryFrameInItsPlace() {
        val t = SoundTape(100, behind = 10)
        val out = ByteArray(400)
        t.rewind(1000)
        assertTrue(t.put(990, sound(990, 40)))                      // begins a little before: that part is left out
        assertEquals(30, t.get(1000, out, 0))
        assertArrayEquals(sound(1000, 30), out.copyOf(120))
        assertTrue(t.put(1040, sound(1040, 20)))                    // a hole is silence
        assertEquals(30, t.get(1030, out, 0))
        assertArrayEquals(ByteArray(40) + sound(1040, 20), out.copyOf(120))
        assertFalse(t.put(1060, sound(1060, 90)))                   // full until more is heard
        assertEquals(SoundTape.WAIT, t.get(1060, out, 0))
        assertTrue(t.put(1060, sound(1060, 90)))
        assertEquals(90, t.get(1060, out, 0))
        assertArrayEquals(sound(1060, 90), out.copyOf(360))         // across the end of the ring
        assertEquals(100, t.get(1050, out, 0))                      // the last bit once more
        assertEquals(SoundTape.ELSEWHERE, t.get(1000, out, 0))
        assertEquals(SoundTape.ELSEWHERE, t.get(5000, out, 0))
        t.finish()
        assertEquals(SoundTape.OVER, t.get(1150, out, 0))
        // A hole longer than the tape gets through bit by bit.
        t.rewind(0)
        var at = 0L
        while (!t.put(250, sound(250, 10))) { val n = t.get(at, out, 0); assertTrue(n >= 0); assertTrue(out.take(n * 4).all { it.toInt() == 0 }); at += n }
        while (at < 260) at += t.get(at, out, 0)
        assertEquals(260, at)
    }

    private fun frame(b: ByteArray, i: Int) = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).let { it.getShort(i * 4).toInt() to it.getShort(i * 4 + 2).toInt() }

    @Test
    fun anyLayoutBecomesStereo() {
        assertEquals(500 to 500, frame(Wav.stereo(ShortBuffer.wrap(shortArrayOf(500)), 1), 0))
        assertEquals(500 to -7, frame(Wav.stereo(ShortBuffer.wrap(shortArrayOf(500, -7)), 2), 0))
        // Speech in the center comes out of both, as loud as the front.
        val (l, r) = frame(Wav.stereo(ShortBuffer.wrap(shortArrayOf(0, 0, 10000, 0, 0, 0)), 6), 0)
        assertEquals(6000 to 6000, l to r)
        assertEquals(32767 to 32767, frame(Wav.stereo(ShortBuffer.wrap(ShortArray(8) { 32767 }), 8), 0))
        assertEquals(3500 to 0, frame(Wav.stereo(ShortBuffer.wrap(shortArrayOf(0, 0, 0, 0, 10000, 0)), 6), 0))
        assertEquals(2500 to 2500, frame(Wav.stereo(ShortBuffer.wrap(shortArrayOf(0, 0, 0, 0, 10000, 0, 0)), 7), 0))
        val half = Wav.stereo(ShortBuffer.wrap(shortArrayOf(10, 20, 30, 40)), 2, every = 2)
        assertEquals(4, half.size)
        assertEquals(20 to 30, frame(half, 0))
        assertEquals(listOf(1, 1, 2, 4), listOf(44_100, 48_000, 96_000, 192_000).map(Wav::divider))
    }

    @Test
    fun rangesAndTheHeader() {
        assertEquals(0L to 99L, FilmSound.bytes(null, 100))
        assertEquals(10L to 99L, FilmSound.bytes("bytes=10-", 100))
        assertEquals(10L to 20L, FilmSound.bytes("bytes=10-20", 100))
        assertEquals(90L to 99L, FilmSound.bytes("bytes=-10", 100))
        assertNull(FilmSound.bytes("bytes=100-", 100))
        val h = java.nio.ByteBuffer.wrap(Wav.header(48_000, 3L * 3600 * 48_000)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, h.capacity())
        assertEquals(192_000, h.getInt(28))
        assertEquals(3L * 3600 * 192_000, h.getInt(40).toLong() and 0xFFFF_FFFFL)
    }

    @Test
    fun speakersAreToldFromScreens() {
        assertTrue(SpeakerFinder.makesSound("Google Cast Group", 199204))
        assertTrue(SpeakerFinder.makesSound("Google Home Mini", 199172))
        assertTrue(SpeakerFinder.makesSound("Google Nest Hub", 231941))
        assertFalse(SpeakerFinder.makesSound("Chromecast", 201221))
        assertFalse(SpeakerFinder.makesSound("SHIELD Android TV", 463365))
        assertTrue(SpeakerFinder.makesSound("Google Home", null))
        val g = Groups.Group("1", "Sofa", listOf(Party.Member("10.0.0.2", "TV"), Party.Member("speaker:ab", "Living room", Party.Kind.Speaker)))
        assertEquals(listOf(g), Groups.parse(Groups.json(listOf(g))))
    }

    /** Without speed changes, speakers are put right by a short pause or a jump: at once when far off, then seldom. */
    @Test
    fun speakersThatTakeNoSpeed() {
        val c = Clock(false, 0, 0)
        val t = Track().apply { exact = true; lips = true; speedOk = false; joined = true }
        fun at(now: Long, drift: Long) = Sync.decide(c, Reading("s", Play.Playing, now + drift, 1f, 0, "", now), t, now, true).also { t.forgetDrift() }
        assertEquals(Step.Wait, at(10_000, 100))
        assertEquals(Step.Hold(200), at(10_000, 200))
        assertEquals(Step.Seek(10_600), at(10_000, -200))
        Sync.fixed(t, 10_000)
        assertEquals(Step.Wait, at(17_000, -200))
        assertEquals(Step.Seek(18_600), at(18_000, -200))
        Sync.fixed(t, 18_000)
        assertEquals(Step.Wait, at(33_000, -200))
        // Set by ear: right away, and small steps count.
        t.tighten = true; t.nextFix = 0
        assertEquals(Step.Hold(50), at(33_000, 50))
        // With speed changes there's no need for any of that.
        t.speedOk = null
        assertEquals(Step.Speed(0.95f), at(33_000, 50))
    }
}
