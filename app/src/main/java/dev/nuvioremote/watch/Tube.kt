package dev.nuvioremote.watch

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube on the phone, no sign-in (as OneTube on the TV): search, what's trending and live, through NewPipe's
 * extractor. A video goes to the TV's own YouTube app when it has one (SmartTube, YouTube, the LG's over DIAL), or as
 * a plain video link to any player.
 */
object Tube {
    data class Video(
        val id: String,
        val url: String,
        val title: String,
        val channel: String,
        val thumb: String?,
        val seconds: Long,
        val live: Boolean,
        val views: Long,
        val ago: String?,
        /** How much of it you watched (your YouTube history), 0 to 1. */
        val progress: Float = 0f,
    )

    data class Shelf(val id: String, val label: String)

    /** The kiosks YouTube has now (trending was split into these). */
    val shelves = listOf(
        Shelf("live", "Live now"),
        Shelf("trending_music", "Music"),
        Shelf("trending_gaming", "Gaming"),
        Shelf("trending_movies_and_shows", "Movies & trailers"),
        Shelf("trending_podcasts_episodes", "Podcasts"),
    )

    @Volatile private var ready = false

    private fun init() {
        if (ready) return
        synchronized(this) {
            if (!ready) {
                NewPipe.init(Http, Localization("en", "US"), ContentCountry("US"))
                ready = true
            }
        }
    }

    suspend fun search(query: String): List<Video> = withContext(Dispatchers.IO) {
        init()
        val yt = ServiceList.YouTube
        val q = yt.searchQHFactory.fromQuery(query, listOf("videos"), "")
        SearchInfo.getInfo(yt, q).relatedItems.mapNotNull(::video)
    }

    suspend fun shelf(id: String): List<Video> = withContext(Dispatchers.IO) {
        init()
        val ex = ServiceList.YouTube.kioskList.getExtractorById(id, null)
        ex.fetchPage()
        KioskInfo.getInfo(ex).relatedItems.mapNotNull(::video)
    }

    private fun video(i: InfoItem): Video? {
        val s = i as? StreamInfoItem ?: return null
        val id = Regex("""[?&]v=([\w-]{11})""").find(s.url)?.groupValues?.get(1)
            ?: Regex("""youtu\.be/([\w-]{11})|/shorts/([\w-]{11})|/live/([\w-]{11})""").find(s.url)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?: return null
        return Video(
            id = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = s.name,
            channel = s.uploaderName.orEmpty(),
            thumb = s.thumbnails.maxByOrNull { it.height }?.url ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            seconds = s.duration.coerceAtLeast(0),
            live = s.streamType == StreamType.LIVE_STREAM,
            views = s.viewCount,
            ago = runCatching { s.textualUploadDate }.getOrNull(),
        )
    }

    /** A YouTube link or id in what was pasted or shared. */
    fun idIn(text: String): String? =
        Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/)([\w-]{11})""").find(text)?.groupValues?.get(1)

    /** What a player says it is when it asks YouTube for the links below: the app they were given to. */
    val headers: Map<String, String> by lazy {
        mapOf("User-Agent" to org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent(Localization("en", "US")))
    }

    /** One video's links for other screens: the playlist with every quality, and the single file (up to 360p or 720p), where there is one. */
    data class Links(val hls: String?, val file: String?, val live: Boolean)

    suspend fun sources(v: Video): Links = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, v.url)
        val live = info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM
        val file = info.videoStreams
            .filter { it.isUrl && !it.isVideoOnly && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height }?.content
        Links(info.hlsUrl?.trimEnd('?')?.takeIf { it.isNotBlank() }, file.takeIf { !live }, live)
    }

    /**
     * For playing on this phone: the playlist, whose quality follows the connection; then the best picture up to 1080p
     * with the best sound beside it (YouTube keeps those apart), then the single file.
     */
    suspend fun links(v: Video): List<dev.nuvioremote.screen.OnPhone.Link> = withContext(Dispatchers.IO) {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, v.url)
        fun link(url: String, audio: String? = null, hls: Boolean = false) = dev.nuvioremote.screen.OnPhone.Link(url, headers, audioUrl = audio, hls = hls)
        val live = info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM
        val hls = info.hlsUrl?.trimEnd('?')?.takeIf { it.isNotBlank() }?.let { link(it, hls = true) }
        if (live) return@withContext listOfNotNull(hls)
        fun plain(s: org.schabi.newpipe.extractor.stream.Stream) = s.isUrl && s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        val sound = info.audioStreams.filter(::plain).maxByOrNull { it.averageBitrate }?.content
        val picture = info.videoOnlyStreams.filter { plain(it) && it.height in 1..1080 }
            // H.264 plays on every phone; at the same size it goes first.
            .maxWithOrNull(compareBy({ it.height }, { if (it.codec.orEmpty().startsWith("avc")) 1 else 0 }))?.content
        val single = info.videoStreams.filter { plain(it) && !it.isVideoOnly }.maxByOrNull { it.height }?.content
        listOfNotNull(hls, if (picture != null && sound != null) link(picture, sound) else null, single?.let { link(it) })
    }

    fun duration(seconds: Long): String {
        if (seconds <= 0) return ""
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun views(n: Long): String = when {
        n < 0 -> ""
        n >= 1_000_000_000 -> "%.1fB views".format(n / 1e9)
        n >= 1_000_000 -> "%.1fM views".format(n / 1e6)
        n >= 1_000 -> "%.0fK views".format(n / 1e3)
        else -> "$n views"
    }

    /** NewPipe's way out to the internet. */
    private object Http : Downloader() {
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        override fun execute(request: Request): Response {
            val c = URL(request.url()).openConnection() as HttpURLConnection
            try {
                c.requestMethod = request.httpMethod()
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", UA)
                for ((k, vs) in request.headers()) {
                    c.setRequestProperty(k, vs.joinToString(", "))
                }
                request.dataToSend()?.let { body ->
                    c.doOutput = true
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                if (code == 429) throw ReCaptchaException("YouTube asked for a captcha", request.url())
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val text = stream?.bufferedReader()?.use { it.readText() }
                val headers: Map<String, List<String>> = c.headerFields.entries.filter { it.key != null }.associate { it.key!! to it.value }
                return Response(code, c.responseMessage, headers, text, c.url.toString())
            } finally {
                c.disconnect()
            }
        }
    }
}
