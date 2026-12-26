package dev.nuvioremote.speaker

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.nuvioremote.screen.ScreenPlayer
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A film's sound as a WAV file that isn't there: the speakers read it like any file, from any byte, and what they ask
 * for is decoded as they ask. Google's speakers can't open an MKV or decode Dolby and DTS; this phone can (the party
 * screen's player, without the picture). In a WAV a byte is an exact moment, so a jump lands exactly where the TVs are.
 */
@OptIn(UnstableApi::class)
class FilmSound(context: Context, url: String, headers: Map<String, String>, private val startMs: Long, private val log: (String) -> Unit) {
    private val thread = HandlerThread("film-sound").apply { start() }
    private val handler = Handler(thread.looper)
    private val ready = CountDownLatch(1)
    private lateinit var exo: ExoPlayer
    @Volatile private var tape: SoundTape? = null
    /** Frames a second of the file; 0 until the sound is known. */
    @Volatile var rate = 0
        private set
    @Volatile var durationMs = 0L
        private set
    @Volatile var problem: String? = null
        private set
    @Volatile var closed = false
        private set
    /** Winds asked for and not begun yet: what the decoder still had from before one is thrown away. */
    private val winding = AtomicInteger()
    @Volatile private var target = 0L
    private val turn = AtomicInteger()
    private var firstLook = startMs > 5_000L
    private var retries = 0

    private val frames: Long get() = durationMs * rate / 1000
    private val size: Long get() = Wav.HEADER + frames * Wav.FRAME

    init {
        handler.post {
            val factory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = Sink()
            }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true)
            val http = ScreenPlayer.httpFactory().setDefaultRequestProperties(headers)
            exo = ExoPlayer.Builder(context, factory).setLooper(thread.looper)
                .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                // The picture comes along in the same file: room for some seconds of it, and no more.
                .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(48 shl 20).setBufferDurationsMs(10_000, 30_000, 100, 100).build())
                .setSeekParameters(SeekParameters.EXACT)
                .build()
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setPreferredAudioLanguages("en")
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    // A dropped link: again from where it was.
                    if (rate > 0 && e.errorCode in 2000..2999 && retries++ < 5) {
                        handler.postDelayed({ if (!closed) exo.prepare() }, 1_000L * retries)
                        return
                    }
                    fail("couldn't read the sound of this source (${e.errorCodeName.lowercase().replace('_', ' ')})")
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY || state == Player.STATE_ENDED) known(open = true)
                }

                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    if (!tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) fail("no sound in this source the phone can decode")
                }
            })
            try {
                exo.setMediaItem(MediaItem.fromUri(url), startMs)
                exo.playWhenReady = true
                exo.prepare()
            } catch (e: RuntimeException) {
                fail("that kind of source has no sound for speakers")
            }
        }
    }

    private fun fail(why: String) {
        if (problem == null) log(why)
        problem = why
        ready.countDown()
        tape?.finish()
    }

    private fun known(open: Boolean = false) {
        if (durationMs == 0L) {
            if (exo.isCurrentMediaItemLive || (open && exo.duration == C.TIME_UNSET)) return fail(LIVE)
            if (exo.duration != C.TIME_UNSET) durationMs = exo.duration
        }
        if (durationMs > 0L && rate > 0) ready.countDown()
    }

    /** Waits until there's sound. Throws, saying why, when there won't be. */
    fun await(seconds: Long = 45) {
        val inTime = ready.await(seconds, TimeUnit.SECONDS)
        problem?.let { throw IOException(it) }
        if (!inTime) throw IOException("the source took too long")
    }

    /** Decodes from [frame] on. */
    private fun wind(frame: Long) {
        val t = tape ?: return
        winding.incrementAndGet()
        target = frame
        t.rewind(frame)
        handler.post {
            if (closed) return@post
            retries = 0
            exo.seekTo(frame * 1000 / rate)
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        }
    }

    /** Answers a request for the file; [range] as the speaker sent it. Goes on until the speaker has enough or asks again. */
    fun answer(head: Boolean, range: String?, out: OutputStream, used: () -> Unit) {
        val mine = if (head) turn.get() else turn.incrementAndGet()
        val total = size
        val (from, to) = bytes(range, total) ?: run {
            out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        out.write(buildString {
            append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: ${to - from + 1}\r\n")
            if (range != null) append("Content-Range: bytes $from-$to/$total\r\n")
            append("Access-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
        }.toByteArray())
        if (head) return out.flush()
        var at = from
        if (at < Wav.HEADER) {
            val n = minOf(Wav.HEADER - at, to - at + 1).toInt()
            out.write(Wav.header(rate, frames), at.toInt(), n)
            out.flush()
            at += n
        }
        // A player opens a file at its start, whatever spot it was told to play from, and jumps once it knows what it
        // is. Winding the film back for that would cost seconds: that first look gets a moment of silence.
        if (firstLook) {
            firstLook = false
            if (from < Wav.HEADER) {
                val n = minOf(PEEK, to - at + 1).coerceAtLeast(0L).toInt()
                out.write(ByteArray(n))
                out.flush()
                at += n
                val until = System.nanoTime() + 6_000_000_000L
                while (at <= to && mine == turn.get() && !closed && System.nanoTime() < until) Thread.sleep(50)
            }
        }
        val buf = ByteArray(16 * 1024)
        while (at <= to && !closed && mine == turn.get()) {
            val frame = (at - Wav.HEADER) / Wav.FRAME
            val skip = ((at - Wav.HEADER) % Wav.FRAME).toInt()
            var n = tape!!.get(frame, buf, 500) * Wav.FRAME
            when (n) {
                SoundTape.WAIT * Wav.FRAME -> continue
                SoundTape.ELSEWHERE * Wav.FRAME -> { wind(frame); continue }
                SoundTape.OVER * Wav.FRAME -> {
                    if (problem != null) return
                    buf.fill(0)         // the sound ends before the picture: silence to the end
                    n = buf.size
                }
            }
            val give = minOf((n - skip).toLong(), to - at + 1).toInt()
            out.write(buf, skip, give)
            out.flush()
            at += give
            used()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        turn.incrementAndGet()
        tape?.finish()
        handler.post {
            exo.release()
            thread.quitSafely()
        }
    }

    /** Where the player puts the sound: on the tape instead of out of this phone. Called on the player's own thread. */
    private inner class Sink : AudioSink {
        private var channels = 2
        private var map: IntArray? = null
        private var every = 1
        private var inRate = 48_000
        private var offsetUs = 0L
        private var writtenUs = AudioSink.CURRENT_POSITION_NOT_SET
        private var atEnd = false
        private var parameters = PlaybackParameters.DEFAULT
        /** Made from the buffer that didn't fit last time. */
        private var waiting: ByteArray? = null

        override fun setListener(listener: AudioSink.Listener) {}
        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getFormatSupport(format: Format) =
            if (format.sampleMimeType == MimeTypes.AUDIO_RAW && format.pcmEncoding == C.ENCODING_PCM_16BIT) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getCurrentPositionUs(sourceEnded: Boolean) = writtenUs
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offsetUs = outputStreamOffsetUs }

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            channels = inputFormat.channelCount
            map = outputChannels
            inRate = inputFormat.sampleRate
            every = Wav.divider(inRate)
            if (rate == 0) {
                rate = inRate / every
                tape = SoundTape(rate * 20).also { it.rewind(startMs * rate / 1000) }
                log("sound: $inRate Hz, $channels channels")
                handler.post { if (!closed) known() }
            } else if (inRate / every != rate) {
                throw AudioSink.ConfigurationException("the sound changes from $rate to $inRate Hz halfway", inputFormat)
            }
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val at = Math.round((presentationTimeUs - offsetUs) * rate / 1e6)
            val length = buffer.remaining() / 2 / channels * 1_000_000L / inRate
            if (winding.get() > 0 && kotlin.math.abs(at - target) < rate / 2) winding.set(0)
            if (winding.get() == 0) {
                val data = waiting ?: convert(buffer)
                if (!tape!!.put(at, data)) { waiting = data; return false }
            }
            waiting = null
            buffer.position(buffer.limit())
            writtenUs = presentationTimeUs + length
            retries = 0
            return true
        }

        private fun convert(buffer: ByteBuffer): ByteArray {
            val s = buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            val m = map ?: return Wav.stereo(s, channels, every)
            // Some decoders put out more channels than the film has: only these count.
            val kept = java.nio.ShortBuffer.allocate(s.remaining() / channels * m.size)
            for (f in 0 until s.remaining() / channels) for (c in m) kept.put(s.get(s.position() + f * channels + c))
            kept.flip()
            return Wav.stereo(kept, m.size, every)
        }

        override fun flush() {
            waiting = null
            writtenUs = AudioSink.CURRENT_POSITION_NOT_SET
            atEnd = false
            tape?.more()
            winding.updateAndGet { (it - 1).coerceAtLeast(0) }
        }

        override fun playToEndOfStream() {
            if (atEnd) return
            atEnd = true
            if (winding.get() == 0) tape?.finish()
        }

        override fun isEnded() = atEnd
        override fun hasPendingData() = writtenUs != AudioSink.CURRENT_POSITION_NOT_SET && !atEnd
        override fun reset() = flush()
        override fun play() {}
        override fun pause() {}
        override fun handleDiscontinuity() {}
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { parameters = playbackParameters }
        override fun getPlaybackParameters() = parameters
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
        override fun getSkipSilenceEnabled() = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
        override fun getAudioAttributes(): AudioAttributes? = null
        override fun setAudioSessionId(audioSessionId: Int) {}
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {}
        override fun getAudioTrackBufferSizeUs() = C.TIME_UNSET
        override fun enableTunnelingV21() {}
        override fun disableTunneling() {}
        override fun setVolume(volume: Float) {}
    }

    companion object {
        private const val PEEK = 64 * 1024L
        const val LIVE = "live channels can't go to speakers: there's no spot to keep in step"

        /** "bytes=a-b", "bytes=a-", "bytes=-n" of a file of [size]; null when it's past the end. */
        fun bytes(range: String?, size: Long): Pair<Long, Long>? {
            val r = range?.takeIf { it.startsWith("bytes=") }?.removePrefix("bytes=")?.substringBefore(',') ?: return 0L to size - 1
            val a = r.substringBefore('-').trim().toLongOrNull()
            val b = r.substringAfter('-', "").trim().toLongOrNull()
            val from = a ?: (size - (b ?: 0L)).coerceAtLeast(0L)
            val to = if (a != null && b != null) minOf(b, size - 1) else size - 1
            return if (from > to) null else from to to
        }
    }
}
