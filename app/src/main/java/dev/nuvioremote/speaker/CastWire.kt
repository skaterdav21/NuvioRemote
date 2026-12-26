package dev.nuvioremote.speaker

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * One message of Google's Cast protocol, the way it goes over the wire: a four-byte length, then a small protobuf
 * (version, from, to, channel, "it's text", the text). Written out here, as it's six fields and never changes.
 */
data class CastMessage(val from: String, val to: String, val channel: String, val text: String) {
    fun bytes(): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(1 shl 3); b.write(0)                    // protocol version 2.1.0
        field(b, 2, from)
        field(b, 3, to)
        field(b, 4, channel)
        b.write(5 shl 3); b.write(0)                    // payload type: text
        field(b, 6, text)
        val body = b.toByteArray()
        val n = body.size
        return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + body
    }

    companion object {
        const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        const val MEDIA = "urn:x-cast:com.google.cast.media"
        private const val MAX = 1 shl 20

        private fun field(b: ByteArrayOutputStream, number: Int, text: String) {
            val t = text.toByteArray()
            b.write(number shl 3 or 2)
            var n = t.size
            while (n >= 0x80) { b.write(n and 0x7F or 0x80); n = n ushr 7 }
            b.write(n)
            b.write(t)
        }

        /** The next message; null for one that isn't text. Throws when the connection ends. */
        fun read(input: InputStream): CastMessage? {
            val d = input as? DataInputStream ?: DataInputStream(input)
            val n = d.readInt()
            if (n !in 0..MAX) throw IOException("Not a Cast message")
            return parse(ByteArray(n).also { d.readFully(it) })
        }

        fun parse(b: ByteArray): CastMessage? {
            var i = 0
            fun number(): Long {
                var v = 0L
                var shift = 0
                while (true) {
                    if (i >= b.size || shift > 63) throw EOFException()
                    val x = b[i++].toInt()
                    v = v or ((x and 0x7F).toLong() shl shift)
                    if (x and 0x80 == 0) return v
                    shift += 7
                }
            }
            val texts = arrayOfNulls<String>(8)
            var type = 0L
            while (i < b.size) {
                val key = number().toInt()
                when (key and 7) {
                    0 -> number().let { if (key ushr 3 == 5) type = it }
                    1 -> i += 8
                    2 -> {
                        val n = number()
                        if (n < 0 || n > b.size - i) throw EOFException()
                        if (key ushr 3 < texts.size) texts[key ushr 3] = String(b, i, n.toInt())
                        i += n.toInt()
                    }
                    5 -> i += 4
                    else -> throw IOException("Not a Cast message")
                }
            }
            val text = texts[6]
            return if (type != 0L || text == null) null else CastMessage(texts[2].orEmpty(), texts[3].orEmpty(), texts[4].orEmpty(), text)
        }
    }
}
