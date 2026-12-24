package dev.nuvioremote.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    @Test
    fun parsesTheHelpersState() {
        val r = Wire.parseState("st com.nuvio.tv 3 123456 1.05 5400000 The+Fellowship+of+the+Ring", at = 99)!!
        assertEquals("com.nuvio.tv", r.pkg)
        assertEquals(Play.Playing, r.play)
        assertEquals(123_456, r.positionMs)
        assertEquals(1.05f, r.speed, 0.0001f)
        assertEquals(5_400_000, r.durationMs)
        assertEquals("The Fellowship of the Ring", r.title)
        assertEquals(99, r.at)
        assertNull(Wire.parseState("none"))
        assertNull(Wire.parseState("err SecurityException: nope"))
    }

    @Test
    fun parsesAnEmptyTitle() {
        val r = Wire.parseState("st org.videolan.vlc 2 5000 0.0 0 ")!!
        assertEquals(Play.Paused, r.play)
        assertEquals("", r.title)
    }

    @Test
    fun parsesDumpsysOnNewerAndOlderAndroid() {
        val out = """
            1000.50 2000.00
            MEDIA SESSION SERVICE (dumpsys media_session)
            Sessions Stack - have 3 sessions:
                Other com.other.app/x (userId=0)
                  package=com.other.app
                  state=PlaybackState {state=PLAYING(3), position=5, buffered position=0, speed=1.0, updated=1000000, actions=0}
                MediaSessionCompat com.nuvio.tv/androidx.media3.session.id. (userId=0)
                  package=com.nuvio.tv
                  active=true
                  state=PlaybackState {state=PLAYING(3), position=60000, buffered position=90000, speed=1.0, updated=999500, actions=3669967, custom actions=[], active item id=0, error=null}
                  metadata: size=7, description=Agent Kim Reactivated, S1 E4, null
                Old com.nuvio.tv/stale (userId=0)
                  package=com.nuvio.tv
                  state=PlaybackState {state=2, position=1000, buffered position=0, speed=0.0, updated=10, actions=0}
        """.trimIndent()
        val r = Wire.parseDumpsys(out, "com.nuvio.tv", at = 7)!!
        assertEquals(Play.Playing, r.play)
        assertEquals(61_000, r.positionMs)        // 60 s, plus the second since it was set
        assertEquals("Agent Kim Reactivated", r.title)
        assertEquals(7, r.at)
        assertNull(Wire.parseDumpsys(out, "com.missing"))
        // Anyone's: the playing session updated last.
        val any = Wire.parseDumpsys(out, "*")!!
        assertEquals("com.other.app", any.pkg)
        assertEquals(Play.Playing, any.play)
    }

    @Test
    fun packages() {
        val set = Wire.parsePackages("package:com.nuvio.tv\npackage:org.videolan.vlc\n\nnoise")
        assertEquals(setOf("com.nuvio.tv", "org.videolan.vlc"), set)
    }

    @Test
    fun opensALinkInAPlayer() {
        val vlc = Wire.urlPlayers.first { it.pkg == "org.videolan.vlc" }
        val cmd = Wire.urlCommand(vlc, "https://x.example/a b's.mkv", "Bob's Movie", mapOf("Referer" to "https://y,z"))
        assertTrue(cmd.startsWith("am start -n org.videolan.vlc/.gui.video.VideoPlayerActivity -a android.intent.action.VIEW"))
        assertTrue(cmd.contains("-t 'video/*' -d 'https://x.example/a b'\\''s.mkv'"))
        assertTrue(cmd.contains("--es title 'Bob'\\''s Movie'"))
        assertTrue(cmd.contains("--ez from_start true"))
        assertFalse(cmd.contains("headers"))      // VLC takes none from a link
        val mx = Wire.urlPlayers.first { it.component == null }
        assertTrue(Wire.urlCommand(mx, "https://a/b", "").startsWith("am start -p ${mx.pkg} "))
        val mxCmd = Wire.urlCommand(mx, "https://a/b", "", mapOf("Referer" to "https://y,z"), startMs = 90_000)
        assertTrue(mxCmd.contains("--esa headers 'Referer,https://y\\,z'"))
        assertTrue(mxCmd.contains("--ei position 90000"))
        assertFalse(mxCmd.contains("from_start"))
    }

    @Test
    fun playerForHeaders() {
        val both = setOf("com.brouken.player", "com.mxtech.videoplayer.ad")
        assertEquals("com.brouken.player", Wire.playerFor(both, needsHeaders = false)?.pkg)
        assertEquals("com.mxtech.videoplayer.ad", Wire.playerFor(both, needsHeaders = true)?.pkg)
        assertEquals("com.brouken.player", Wire.playerFor(setOf("com.brouken.player"), needsHeaders = true)?.pkg)
        assertEquals(null, Wire.playerFor(emptySet(), needsHeaders = false))
    }

    @Test
    fun nuvioWhicheverBuild() {
        // The Play Store build is com.nuvio.app; the GitHub one com.nuvio.tv (preferred when both are there).
        assertEquals("com.nuvio.app", Wire.nuvioIn(Wire.parsePackages("package:com.nuvio.app\npackage:org.videolan.vlc")))
        assertEquals("com.nuvio.tv", Wire.nuvioIn(setOf("com.nuvio.app", "com.nuvio.tv")))
        assertEquals("com.nuviodebug.com", Wire.nuvioIn(setOf("com.nuviodebug.com")))
        assertEquals(null, Wire.nuvioIn(setOf("com.stremio.one")))
        assertEquals("com.nuvio.tv.launcher", Wire.nuvioIn(setOf("com.nuvio.tv", "com.nuvio.tv.launcher")))
        assertEquals(4, Wire.nuvioSessionAt("x\n  package=com.nuvio.tv.launcher\n"))
        val dump = "x package=com.nuvio.appdebug\n  y\n  package=com.nuvio.app\n  state=PlaybackState {state=3}"
        assertEquals(dump.indexOf("package=com.nuvio.appdebug"), Wire.nuvioSessionAt(dump))
        val playStore = dump.replace("com.nuvio.appdebug", "com.other")
        assertEquals(playStore.indexOf("package=com.nuvio.app\n"), Wire.nuvioSessionAt(playStore))
        assertEquals(-1, Wire.nuvioSessionAt("package=com.nuvio.application\n"))
    }

    @Test
    fun whatNuvioIsPlaying() {
        val r = Wire.parseState(
            "st com.nuvio.app 3 60000 1.0 1560000 The+Flintstones S1%3AE2+%E2%80%93+Hot+Lips+Hannigan " +
                "https%3A%2F%2Fimages.metahub.space%2Fposter%2Fmedium%2Ftt0053502%2Fimg",
        )!!
        assertEquals("S1:E2 – Hot Lips Hannigan", r.subtitle)
        val s = Wire.showing(r)!!
        assertEquals(Showing("The Flintstones", 1, 2, "Hot Lips Hannigan", null, "tt0053502"), s)
        assertTrue(s.sameAs("tt0053502", "x", series = true, season = 1, episode = 2))
        assertFalse(s.sameAs("tt0053502", "x", series = true, season = 1, episode = 3))
        // A movie, no poster id: by name and year.
        val movie = Wire.showing(Wire.parseState("st com.nuvio.tv 2 5000 0.0 0 Heat 1995 -")!!)!!
        assertEquals(Showing("Heat", year = "1995"), movie)
        assertTrue(movie.sameAs("tt0113277", "heat", series = false, season = 0, episode = 0))
        // Not Nuvio, or nothing said.
        assertEquals(null, Wire.showing(Wire.parseState("st org.videolan.vlc 3 0 1.0 0 Heat - -")!!))
        assertEquals(null, Wire.showing(Wire.parseState("st com.nuvio.tv 3 0 1.0 0 - - -")!!))
        // dumpsys gives the subtitle too.
        val d = Wire.parseDumpsys(
            "1.0 1.0\n package=com.nuvio.tv\n state=PlaybackState {state=2, position=5}\n metadata: size=3, description=Heat, 1995, null",
            "*",
        )!!
        assertEquals("1995", d.subtitle)
    }

    @Test
    fun shareableLinks() {
        assertTrue(Wire.isShareable("https://real-debrid.example/d/abc/file.mkv"))
        assertFalse(Wire.isShareable("http://127.0.0.1:11470/abc/0"))
        assertFalse(Wire.isShareable("magnet:?xt=urn:btih:abc"))
    }

    @Test
    fun states() {
        assertEquals(Play.Buffering, Play.of(6))
        assertEquals(Play.Buffering, Play.of(8))
        assertEquals(Play.Other, Play.of(4))
    }

    @Test
    fun theNuvioThatOpens() {
        val gone = "Starting: Intent { flg=0x14000000 cmp=com.nuvio.tv.notflixlauncher/com.nuvio.tv.MainActivity (has extras) }\nError type 3\nError: Activity class {com.nuvio.tv.notflixlauncher/com.nuvio.tv.MainActivity} does not exist."
        fun go(apps: Set<String>, off: Set<String> = emptySet(), answers: Map<String, String> = emptyMap()) = runCatching {
            kotlinx.coroutines.runBlocking { dev.nuvioremote.TvLink.start(apps, { off }, { answers[it] ?: "Starting: Intent { }" }) { it } }
        }
        val both = setOf("com.nuvio.tv.notflixlauncher", "com.nuvio.tv.launcher", "com.nuvioremote.x")
        assertEquals("com.nuvio.tv.notflixlauncher", go(both).getOrThrow().first)
        // The first one won't open: the next.
        assertEquals("com.nuvio.tv.launcher", go(both, answers = mapOf("com.nuvio.tv.notflixlauncher" to gone)).getOrThrow().first)
        val said = go(setOf("com.nuvio.tv.notflixlauncher"), answers = mapOf("com.nuvio.tv.notflixlauncher" to gone)).exceptionOrNull()!!.message!!
        assertEquals(true, said.startsWith("Notflix Launcher didn't open") && "Intent" !in said)
        assertEquals("Notflix Launcher is turned off on that TV. Turn it back on under Apps, Disabled.", go(emptySet(), off = setOf("com.nuvio.tv.notflixlauncher")).exceptionOrNull()!!.message)
        assertEquals("Nuvio isn't installed on that TV.", go(setOf("com.stremio.one")).exceptionOrNull()!!.message)
        assertEquals("Nuvio didn't open: too busy", dev.nuvioremote.TvLink.why("Starting: Intent { }\nError: too busy", "Nuvio"))
    }
}
