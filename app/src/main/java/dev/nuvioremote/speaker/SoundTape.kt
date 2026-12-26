package dev.nuvioremote.speaker

/** Sound as the speakers get it: stereo, 16 bits, little endian, in a WAV file. There a byte is an exact moment. */
object Wav {
    const val HEADER = 44
    const val FRAME = 4

    fun header(rate: Int, frames: Long): ByteArray {
        val data = (frames * FRAME).coerceAtMost(0xFFFF_FFFFL - HEADER)
        val h = java.nio.ByteBuffer.allocate(HEADER).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((data + HEADER - 8).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * FRAME).putShort(FRAME.toShort()).putShort(16)
        h.put("data".toByteArray()).putInt(data.toInt())
        return h.array()
    }

    /** Speakers take up to 48 kHz here: a whole fraction of what came in. */
    fun divider(rate: Int): Int { var d = 1; while (rate / d > 48_000) d++; return d }

    /**
     * [input] (16-bit samples, [channels] of them a frame, Android's order: left, right, center, bass, back or side pairs)
     * as stereo. Speech sits in the center channel: it's kept strong, and what's too loud together is capped.
     * [every]: takes the average of that many frames as one.
     */
    fun stereo(input: java.nio.ShortBuffer, channels: Int, every: Int = 1): ByteArray {
        val frames = input.remaining() / channels / every
        val out = ByteArray(frames * FRAME)
        val s = FloatArray(channels)
        val center = channels == 3 || channels >= 5
        val bass = channels >= 6
        val firstBack = 2 + (if (center) 1 else 0) + (if (bass) 1 else 0)
        for (f in 0 until frames) {
            s.fill(0f)
            repeat(every) { for (c in 0 until channels) s[c] += input.get() }
            var l: Float
            var r: Float
            if (channels == 1) { l = s[0]; r = s[0] }
            else if (channels == 2) { l = s[0]; r = s[1] }
            else {
                l = s[0] * 0.6f
                r = s[1] * 0.6f
                if (center) { l += s[2] * 0.6f; r += s[2] * 0.6f }
                if (bass) { l += s[3] * 0.2f; r += s[3] * 0.2f }
                var c = firstBack
                if (channels - firstBack and 1 == 1) { l += s[c] * 0.25f; r += s[c] * 0.25f; c++ }      // one in the back's middle
                while (c + 1 < channels) { l += s[c] * 0.35f; r += s[c + 1] * 0.35f; c += 2 }
            }
            put(out, f * FRAME, l / every)
            put(out, f * FRAME + 2, r / every)
        }
        return out
    }

    private fun put(out: ByteArray, at: Int, v: Float) {
        val x = Math.round(v).coerceIn(-32768, 32767)
        out[at] = x.toByte()
        out[at + 1] = (x shr 8).toByte()
    }
}

/**
 * The stretch of sound between the decoder and the speaker: the decoder fills it and waits when it's full, the speaker
 * empties it and waits when it's empty. Every frame has its number in the whole film, so a hole becomes silence and
 * the rest stays on time.
 */
class SoundTape(private val capacity: Int, private val behind: Int = capacity / 4) {
    private val buf = ByteArray(capacity * Wav.FRAME)
    private var start = 0L
    private var end = 0L
    private var over = false
    private val lock = Object()

    /** What's on it (or right after it): this frame can be read without winding. */
    fun holds(frame: Long): Boolean = synchronized(lock) { frame in start..end }

    fun rewind(to: Long) = synchronized(lock) { start = to; end = to; over = false; lock.notifyAll() }

    /** Nothing comes after this. */
    fun finish() = synchronized(lock) { over = true; lock.notifyAll() }
    fun more() = synchronized(lock) { over = false }

    /** Puts [data] at frame [at]. False: no room yet, the same again later. */
    fun put(at: Long, data: ByteArray): Boolean = synchronized(lock) {
        val frames = data.size / Wav.FRAME
        val skip = (end - at).coerceAtLeast(0L)
        if (skip >= frames) return true
        val hole = (at - end).coerceAtLeast(0L)
        val room = capacity - (end - start)
        if (hole + frames - skip > room) {
            silence(minOf(hole, room))
            return false
        }
        silence(hole)
        copyIn(data, (skip * Wav.FRAME).toInt())
        end += frames - skip
        lock.notifyAll()
        true
    }

    private fun silence(frames: Long) {
        var left = frames
        while (left > 0) {
            val i = ((end % capacity) * Wav.FRAME).toInt()
            val n = minOf(left * Wav.FRAME, (buf.size - i).toLong()).toInt()
            buf.fill(0, i, i + n)
            end += n / Wav.FRAME
            left -= n / Wav.FRAME
        }
        if (frames > 0) lock.notifyAll()
    }

    private fun copyIn(data: ByteArray, from: Int) {
        var i = ((end % capacity) * Wav.FRAME).toInt()
        var p = from
        while (p < data.size) {
            val n = minOf(data.size - p, buf.size - i)
            System.arraycopy(data, p, buf, i, n)
            p += n
            i = 0
        }
    }

    /** Up to [out]'s size from frame [at], and makes room behind it. Frames read; [WAIT] after [waitMs] with nothing; [OVER]; [ELSEWHERE]. */
    fun get(at: Long, out: ByteArray, waitMs: Long): Int = synchronized(lock) {
        if (at !in start..end) return ELSEWHERE
        // What was heard already goes; a little stays, for a speaker that asks for the last bit again.
        start = maxOf(start, at - behind)
        if (at == end && !over && waitMs > 0) lock.wait(waitMs)
        if (at !in start..end) return ELSEWHERE
        if (at == end) return if (over) OVER else WAIT
        val n = minOf(end - at, (out.size / Wav.FRAME).toLong()).toInt() * Wav.FRAME
        val i = ((at % capacity) * Wav.FRAME).toInt()
        val first = minOf(n, buf.size - i)
        System.arraycopy(buf, i, out, 0, first)
        System.arraycopy(buf, 0, out, first, n - first)
        n / Wav.FRAME
    }

    companion object {
        const val WAIT = 0
        const val OVER = -1
        const val ELSEWHERE = -2
    }
}
