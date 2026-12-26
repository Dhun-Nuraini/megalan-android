package com.megalan.android.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

class CodecError(message: String) : Exception(message)

/** Byte-for-byte port of networking/codec.py: fixed-width types, sorted map keys. */
object Codec {
    private const val MAX_DEPTH = 8
    private const val MAX_ITEMS = 4096

    fun encode(value: Any?): ByteArray {
        val bytes = ByteArrayOutputStream()
        write(value, DataOutputStream(bytes), 0)
        return bytes.toByteArray()
    }

    private fun write(v: Any?, out: DataOutputStream, depth: Int) {
        if (depth > MAX_DEPTH) throw CodecError("too deep")
        when (v) {
            null -> out.writeByte(0xC0)
            is Boolean -> out.writeByte(if (v) 0xC3 else 0xC2)
            is Int -> write(v.toLong(), out, depth)
            is Long -> { out.writeByte(0xD3); out.writeLong(v) }
            is String -> { val b = v.toByteArray(Charsets.UTF_8); out.writeByte(0xDB); out.writeInt(b.size); out.write(b) }
            is ByteArray -> { out.writeByte(0xC6); out.writeInt(v.size); out.write(v) }
            is List<*> -> { out.writeByte(0xDD); out.writeInt(v.size); v.forEach { write(it, out, depth + 1) } }
            is Map<*, *> -> {
                out.writeByte(0xDF); out.writeInt(v.size)
                val keys = v.keys.map { it as? String ?: throw CodecError("map keys must be str") }.sorted()
                for (k in keys) { write(k, out, depth + 1); write(v[k], out, depth + 1) }
            }
            else -> throw CodecError("unsupported type")
        }
    }

    fun decode(data: ByteArray): Any? {
        val r = Reader(ByteBuffer.wrap(data))
        val v = r.value(0)
        if (r.buf.hasRemaining()) throw CodecError("trailing bytes")
        return v
    }

    private class Reader(val buf: ByteBuffer) {
        private var items = 0

        private fun need(n: Long) { if (n < 0 || n > buf.remaining()) throw CodecError("truncated") }
        private fun take(n: Long): ByteArray { need(n); return ByteArray(n.toInt()).also { buf.get(it) } }
        private fun uint(width: Int): Long = take(width.toLong()).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

        private fun text(n: Long): String = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(take(n))).toString()
        } catch (e: CharacterCodingException) { throw CodecError("bad utf-8") }

        private fun list(n: Long, depth: Int): List<Any?> {
            if (n > MAX_ITEMS) throw CodecError("too many items")
            return List(n.toInt()) { value(depth + 1) }
        }

        private fun map(n: Long, depth: Int): Map<String, Any?> {
            if (n > MAX_ITEMS) throw CodecError("too many items")
            val m = LinkedHashMap<String, Any?>()
            repeat(n.toInt()) {
                val k = value(depth + 1) as? String ?: throw CodecError("map keys must be str")
                if (k in m) throw CodecError("duplicate key")
                m[k] = value(depth + 1)
            }
            return m
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH || ++items > MAX_ITEMS * 4) throw CodecError("too deep or too large")
            val t = uint(1).toInt()
            return when {
                t <= 0x7F -> t.toLong()
                t >= 0xE0 -> (t - 256).toLong()
                t in 0x80..0x8F -> map((t and 0x0F).toLong(), depth)
                t in 0x90..0x9F -> list((t and 0x0F).toLong(), depth)
                t in 0xA0..0xBF -> text((t and 0x1F).toLong())
                else -> when (t) {
                    0xC0 -> null
                    0xC2 -> false
                    0xC3 -> true
                    0xC4 -> take(uint(1))
                    0xC5 -> take(uint(2))
                    0xC6 -> take(uint(4))
                    0xCC -> uint(1)
                    0xCD -> uint(2)
                    0xCE -> uint(4)
                    0xCF -> uint(8).also { if (it < 0) throw CodecError("int out of range") }
                    0xD0 -> uint(1).toByte().toLong()
                    0xD1 -> uint(2).toShort().toLong()
                    0xD2 -> uint(4).toInt().toLong()
                    0xD3 -> uint(8)
                    0xD9 -> text(uint(1))
                    0xDA -> text(uint(2))
                    0xDB -> text(uint(4))
                    0xDC -> list(uint(2), depth)
                    0xDD -> list(uint(4), depth)
                    0xDE -> map(uint(2), depth)
                    0xDF -> map(uint(4), depth)
                    else -> throw CodecError("unsupported type byte $t")
                }
            }
        }
    }
}
