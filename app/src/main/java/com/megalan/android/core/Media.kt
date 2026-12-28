package com.megalan.android.core

import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.util.BitSet

/** Port of communication/media_crypto.py and the fragment format in media_packets.py. */
object Media {
    const val HELLO = 0
    const val PING = 3
    const val FEEDBACK = 4
    const val BYE = 5
    const val VIDEO = 2
    const val SCREEN = 8
    const val AUDIO = 1
    const val MAUDIO = 6          // a meeting speaker: slot, timestamp, codec, samples
    const val FRAME_SAMPLES = 320
    const val FRAME_BYTES = 640
    const val VIDEO_FRAGMENT = 1050
    const val MAX_DATAGRAM = 1200
    private const val HEADER = 16

    /** Hello: role, "I have heard you" in bit 0, capability bits above it (this phone offers none, so the PC sends PCM and MJPEG). */
    fun hello(initiator: Boolean, heard: Boolean, nonce: ByteArray): ByteArray =
        byteArrayOf(if (initiator) 0 else 1, if (heard) 1 else 0) + nonce.copyOf(8)

    /** One 20 ms PCM16 frame: timestamp (samples), codec 0, samples. */
    fun audio(timestamp: Long, pcm: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + pcm.size).putInt(timestamp.toInt()).put(0).put(pcm).array()

    fun feedback(lossPermille: Int, jitterMs: Int): ByteArray =
        ByteBuffer.allocate(4).putShort(minOf(lossPermille, 1000).toShort()).putShort(minOf(jitterMs, 65535).toShort()).array()

    fun ping(pong: Boolean, millis: Long): ByteArray =
        ByteBuffer.allocate(9).put(if (pong) 1 else 0).putLong(millis).array()

    fun fragment(frame: ByteArray, id: Long, timestamp: Long): List<ByteArray> {
        require(frame.isNotEmpty() && frame.size <= 1_500_000) { "frame size out of range" }
        val n = (frame.size + VIDEO_FRAGMENT - 1) / VIDEO_FRAGMENT
        return List(n) { i ->
            ByteBuffer.allocate(12 + minOf(VIDEO_FRAGMENT, frame.size - i * VIDEO_FRAGMENT)).putInt(id.toInt()).putShort(i.toShort())
                .putShort(n.toShort()).putInt(timestamp.toInt())
                .put(frame, i * VIDEO_FRAGMENT, minOf(VIDEO_FRAGMENT, frame.size - i * VIDEO_FRAGMENT)).array()
        }
    }

    /** (send key, receive key) */
    fun keys(secret: ByteArray, cid: String, initiator: Boolean): Pair<ByteArray, ByteArray> {
        val salt = cid.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val okm = hkdf(secret, salt, "MEGALAN/1 call media", 64)
        val a = okm.copyOfRange(0, 32)
        val b = okm.copyOfRange(32, 64)
        return if (initiator) a to b else b to a
    }

    class Protector(private val sendKey: ByteArray, private val recvKey: ByteArray, cid: String) {
        private val cid8 = cid.take(16).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private var seq = 0L
        private var top = -1L
        private val seen = BitSet(4096)   // slot = sequence % 4096

        private fun crypt(encrypt: Boolean, key: ByteArray, n: Long, header: ByteArray, data: ByteArray): ByteArray {
            val cipher = ChaCha20Poly1305()
            val nonce = ByteBuffer.allocate(12).putInt(0).putLong(n).array()
            cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, header))
            val out = ByteArray(cipher.getOutputSize(data.size))
            val len = cipher.processBytes(data, 0, data.size, out, 0)
            cipher.doFinal(out, len)
            return out
        }

        @Synchronized fun protect(kind: Int, payload: ByteArray): ByteArray {
            check(seq < 0xFFFFFFFFL) { "sequence exhausted" }
            val header = ByteBuffer.allocate(HEADER).put('M'.code.toByte()).put('L'.code.toByte())
                .put(1).put(kind.toByte()).put(cid8).putInt(seq.toInt()).array()
            val out = header + crypt(true, sendKey, seq, header, payload)
            seq++
            return out
        }

        /** Returns (kind, payload), or null for anything forged, replayed or malformed. */
        @Synchronized fun open(data: ByteArray, length: Int = data.size): Pair<Int, ByteArray>? {
            if (length < HEADER + 16 || length > MAX_DATAGRAM) return null
            val header = data.copyOf(HEADER)
            val b = ByteBuffer.wrap(header)
            if (b.get() != 'M'.code.toByte() || b.get() != 'L'.code.toByte() || b.get() != 1.toByte()) return null
            val kind = b.get().toInt() and 0xFF
            val id = ByteArray(8).also { b.get(it) }
            val n = b.int.toLong() and 0xFFFFFFFFL
            if (!id.contentEquals(cid8)) return null
            val payload = try { crypt(false, recvKey, n, header, data.copyOfRange(HEADER, length)) }
                catch (e: Exception) { return null }
            if (!fresh(n)) return null
            return kind to payload
        }

        private fun fresh(n: Long): Boolean {
            if (n > top) {
                if (n - top >= 4096) seen.clear()
                else for (i in top + 1..n) seen.clear((i % 4096).toInt())
                top = n
            } else if (top - n >= 4096 || seen.get((n % 4096).toInt())) return false
            seen.set((n % 4096).toInt())
            return true
        }
    }

    /** Rebuilds JPEG frames; incomplete ones are dropped. */
    class Reassembler {
        private class Frame(val parts: Array<ByteArray?>) { var have = 0; var bytes = 0 }
        private val frames = LinkedHashMap<Long, Frame>()
        private var last = -1L
        var delivered = 0; private set
        var dropped = 0; private set

        fun add(p: ByteArray): ByteArray? {
            if (p.size <= 12 || p.size > 12 + 1050) return null
            val b = ByteBuffer.wrap(p)
            val id = b.int.toLong() and 0xFFFFFFFFL
            val index = b.short.toInt() and 0xFFFF
            val count = b.short.toInt() and 0xFFFF
            if (count == 0 || count > MAX_PARTS || index >= count || (last >= 0 && id <= last)) return null
            val frame = frames.getOrPut(id) { Frame(arrayOfNulls(count)) }
            if (frame.parts.size != count || frame.parts[index] != null) return null
            frame.parts[index] = p.copyOfRange(12, p.size)
            frame.bytes += p.size - 12
            if (frame.bytes > MAX_FRAME_BYTES) { frames.remove(id); dropped++; return null }
            frame.have++
            if (frames.size > 4) { frames.remove(frames.keys.first()); dropped++ }
            if (frame.have < count || frames[id] !== frame) return null
            val out = ByteArray(frame.bytes)
            var at = 0
            for (part in frame.parts) { part!!.copyInto(out, at); at += part.size }
            last = id
            delivered++
            val older = frames.keys.filter { it <= id }
            dropped += older.size - 1
            older.forEach { frames.remove(it) }
            return out
        }

        fun reset() { frames.clear(); last = -1L; delivered = 0; dropped = 0 }

        companion object {
            private const val MAX_FRAME_BYTES = 1_500_000
            private const val MAX_PARTS = (MAX_FRAME_BYTES + VIDEO_FRAGMENT - 1) / VIDEO_FRAGMENT
        }
    }
}

/** Windows virtual-key codes for a US keyboard layout: (key, needs shift). */
object Keys {
    const val BACKSPACE = 8
    const val TAB = 9
    const val ENTER = 13
    const val SHIFT = 16
    const val CTRL = 17
    const val ALT = 18
    const val ESC = 27
    const val LEFT = 37
    const val UP = 38
    const val RIGHT = 39
    const val DOWN = 40
    const val DELETE = 46

    private val plain = mapOf(' ' to 32, '\n' to ENTER, '\t' to TAB, ';' to 186, '=' to 187, ',' to 188,
        '-' to 189, '.' to 190, '/' to 191, '`' to 192, '[' to 219, '\\' to 220, ']' to 221, '\'' to 222)
    private val shifted = mapOf(':' to 186, '+' to 187, '<' to 188, '_' to 189, '>' to 190, '?' to 191,
        '~' to 192, '{' to 219, '|' to 220, '}' to 221, '"' to 222)

    fun of(c: Char): Pair<Int, Boolean>? = when {
        c in 'a'..'z' -> c.uppercaseChar().code to false
        c in 'A'..'Z' -> c.code to true
        c in '0'..'9' -> c.code to false
        c in ")!@#$%^&*(" -> 48 + ")!@#$%^&*(".indexOf(c) to true
        else -> plain[c]?.let { it to false } ?: shifted[c]?.let { it to true }
    }
}
