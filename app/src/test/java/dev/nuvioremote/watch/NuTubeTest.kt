package dev.nuvioremote.watch

import dev.nuvioremote.sync.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NuTubeTest {
    @Test
    fun links() {
        assertEquals("nuvio://nutube/video/dQw4w9WgXcQ", NuTube.video("dQw4w9WgXcQ"))
        assertEquals("nuvio://nutube/playlist/PLabc-_1", NuTube.playlist("VLPLabc-_1"))
        assertEquals("nuvio://nutube/playlist/LL", NuTube.playlist("VLLL"))
        assertEquals("nuvio://nutube/search?q=r%26b+mix", NuTube.search(" r&b mix "))
    }

    @Test
    fun launchersThatTakeThem() {
        val nuvio = "com.nuvio.tv.launcher"
        for (v in listOf("1.3.0-beta.1", "1.3.0", "1.3", "1.4.2", "2.0.0", "1.3.0-test.500000+beta.1")) assertTrue(v, NuTube.takes(nuvio, v))
        for (v in listOf("1.2.5", "1.2.6-beta.1", "1.2.5-beta.15", "", "unknown")) assertFalse(v, NuTube.takes(nuvio, v))
        assertTrue(NuTube.takes("com.nuvio.tv.notflixlauncher", "1.0.76"))
        assertFalse(NuTube.takes("com.nuvio.tv.notflixlauncher", "1.0.66"))
        assertFalse(NuTube.takes("com.nuvio.tv", "9.9.9"))
        assertTrue(NuTube.takes("com.nuvio.tv.prime", "0.1.3"))
        assertEquals("com.nuvio.tv.prime", Wire.nuvioIn(setOf("com.nuvio.tv.launcher", "com.nuvio.tv.prime")))
        assertEquals("Nuvio Prime", Wire.nuvioName("com.nuvio.tv.prime"))
    }

    /** A video named like a film isn't taken for the film. */
    @Test
    fun aVideoIsNotAFilm() {
        val art = "https%3A%2F%2Fi.ytimg.com%2Fvi%2FdQw4w9WgXcQ%2Fhqdefault.jpg"
        val r = Wire.parseState("st com.nuvio.tv.launcher 3 5000 1.0 600000 Heat - $art")!!
        assertEquals("dQw4w9WgXcQ", NuTube.playing(r))
        assertNull(Wire.showing(r))
        val film = Wire.parseState("st com.nuvio.tv.launcher 3 5000 1.0 600000 Heat 1995 -")!!
        assertNull(NuTube.playing(film))
        assertEquals("Heat", Wire.showing(film)!!.name)
        assertNull(NuTube.playing(Wire.parseState("st org.videolan.vlc 3 5000 1.0 600000 Heat - $art")!!))
    }
}
