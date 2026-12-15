package dev.nuvioremote

import dev.nuvioremote.sync.Play
import dev.nuvioremote.sync.Reading
import dev.nuvioremote.sync.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalShowingTest {
    private fun r(pkg: String, title: String) = Reading(pkg, Play.Playing, 1000, 1f, 9000, title)

    @Test fun showNameAsIs() {
        val s = Wire.showingExternal(r("com.brouken.player", "Saturn"))!!
        assertEquals("Saturn", s.name); assertEquals(0, s.season)
    }

    @Test fun fileNameEpisode() {
        val s = Wire.showingExternal(r("is.xyz.mpv", "2.Broke.Girls.S03E07.1080p.WEB.mkv"))!!
        assertEquals("2 Broke Girls", s.name); assertEquals(3, s.season); assertEquals(7, s.episode)
    }

    @Test fun fileNameMovieYear() {
        val s = Wire.showingExternal(r("com.brouken.player", "You.Can.See.Everything.2026.2160p.mkv"))!!
        assertEquals("You Can See Everything", s.name); assertEquals("2026", s.year)
    }

    @Test fun otherAppsIgnored() {
        assertNull(Wire.showingExternal(r("com.google.android.youtube.tv", "Some video")))
        assertNull(Wire.showingExternal(r("com.brouken.player", "https://x/y.mkv")))
    }
}
