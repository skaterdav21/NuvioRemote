package dev.nuvioremote.addons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceMatchTest {
    private fun src(addon: String, name: String, url: String, quality: String?, tags: List<String> = emptyList(), file: String? = null) =
        Source(addon = addon, name = name, description = "", url = url, filename = file, quality = quality, tags = tags)

    private val now = src(
        "AIOStreams", "TB 1080p", "https://a.example/1", "1080p", listOf("HEVC"),
        file = "Show.S01E04.1080p.WEB-DL.DDP5.1.HEVC-NTb.mkv",
    )

    @Test
    fun nextEpisodeKeepsAddonQualityAndRelease() {
        val candidates = listOf(
            src("Torrentio", "RD 1080p", "https://t.example/1", "1080p", listOf("HEVC"), "Show.S01E05.1080p.WEB-DL.DDP5.1.HEVC-NTb.mkv"),
            src("AIOStreams", "TB 4K", "https://a.example/2", "4K", listOf("HDR"), "Show.S01E05.2160p.WEB-DL.HDR-FLUX.mkv"),
            src("AIOStreams", "TB 1080p", "https://a.example/3", "1080p", listOf("HEVC"), "Show.S01E05.1080p.WEB-DL.DDP5.1.HEVC-NTb.mkv"),
            src("AIOStreams", "TB 720p", "https://a.example/4", "720p", file = "Show.S01E05.720p.HDTV.x264-SYN.mkv"),
        )
        val ranked = SourceMatch.rank(now, candidates)
        assertEquals("https://a.example/3", ranked.first().url)
        assertEquals(4, ranked.size)
    }

    @Test
    fun leavesOutItselfAndUnplayable() {
        val torrent = Source(addon = "AIOStreams", name = "P2P", description = "", url = null, infoHash = "abc")
        val ranked = SourceMatch.rank(now, listOf(now, torrent, src("X", "y", "https://x.example/9", null)))
        assertEquals(listOf("https://x.example/9"), ranked.map { it.url })
    }

    @Test
    fun episodeNumbersAreNotReleaseWords() {
        val w = SourceMatch.words(now)
        assertFalse(w.any { it.startsWith("s01") })
        assertTrue("ntb" in w)
        assertTrue("hevc" in w)
    }

    @Test
    fun suggestionFitsTheScreen() {
        val uhdDv = src("A", "TB 4K", "https://a.example/uhd", "4K", file = "Movie.2160p.DV.HDR.mkv")
        val fhd = src("A", "TB 1080p", "https://a.example/fhd", "1080p", file = "Movie.1080p.WEB.x264.mkv")
        val cam = src("A", "CAM", "https://a.example/cam", "1080p", file = "Movie.HDCAM.mkv")
        assertEquals("https://a.example/fhd", SourceMatch.suggest(listOf(uhdDv, cam, fhd), tvPlayer = true)?.url)
        assertEquals("https://a.example/uhd", SourceMatch.suggest(listOf(uhdDv, cam, fhd), tvPlayer = false)?.url)
    }
}
