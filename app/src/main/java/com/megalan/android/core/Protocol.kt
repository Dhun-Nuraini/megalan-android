package com.megalan.android.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom

class ProtocolError(message: String) : Exception(message)

class Envelope(val type: String, val id: ByteArray, val ts: Long, val body: Map<String, Any?>)

object Protocol {
    const val VERSION = "MEGALAN/1"
    const val MAX_PREAUTH = 4096
    const val MAX_FRAME = 1 shl 20
    val PRE_AUTH = setOf("HELLO", "HELLO_ACK", "AUTH", "ANNOUNCE")
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    fun pack(type: String, body: Map<String, Any?> = emptyMap(), id: ByteArray = randomBytes(16),
             ts: Long = System.currentTimeMillis()): ByteArray {
        validate(type, id, body)
        return Codec.encode(mapOf("v" to VERSION, "t" to type, "id" to id, "ts" to ts, "b" to body))
    }

    fun unpack(data: ByteArray, maxLen: Int = MAX_FRAME): Envelope {
        if (data.size > maxLen) throw ProtocolError("message too large")
        val env = try { Codec.decode(data) } catch (e: CodecError) { throw ProtocolError("malformed: ${e.message}") }
        if (env !is Map<*, *> || env.keys != setOf("v", "t", "id", "ts", "b")) throw ProtocolError("bad envelope")
        if (env["v"] != VERSION) throw ProtocolError("unsupported protocol version")
        val type = env["t"] as? String ?: throw ProtocolError("bad type")
        val id = env["id"] as? ByteArray ?: throw ProtocolError("bad message id")
        val ts = env["ts"] as? Long ?: throw ProtocolError("bad timestamp")
        @Suppress("UNCHECKED_CAST")
        val body = env["b"] as? Map<String, Any?> ?: throw ProtocolError("bad body")
        validate(type, id, body)
        return Envelope(type, id, ts, body)
    }

    private fun validate(type: String, id: ByteArray, body: Map<String, Any?>) {
        if (id.size != 16) throw ProtocolError("bad message id")
        val schema = SCHEMAS[type] ?: throw ProtocolError("unknown message type")
        body.keys.firstOrNull { it !in schema }?.let { throw ProtocolError("unexpected field $it") }
        for ((name, f) in schema) {
            if (name !in body) { if (f.required) throw ProtocolError("missing field $name") else continue }
            val v = body[name]
            val ok = when (f.kind) {
                Kind.BYTES -> v is ByteArray && (f.max == null ||
                    if (name in setOf("sign_pub", "eph_pub", "nonce", "sig")) v.size == f.max else v.size <= f.max)
                // Python counts code points, not UTF-16 units
                Kind.STR -> v is String && (f.max == null || v.codePointCount(0, v.length) <= f.max)
                Kind.INT -> v is Long || v is Int
                Kind.BOOL -> v is Boolean
                Kind.LIST -> v is List<*> && (f.max == null || v.size <= f.max)
            }
            if (!ok) throw ProtocolError("bad value for $name")
        }
        if (type == "ANNOUNCE" && (body["port"] as Number).toLong() !in 1L..65535L) throw ProtocolError("bad port")
    }
}

fun DataInputStream.readFrame(maxLen: Int): ByteArray {
    val n = readInt()
    if (n < 0 || n > maxLen) throw ProtocolError("frame too large")
    return ByteArray(n).also { readFully(it) }
}

fun DataOutputStream.writeFrame(data: ByteArray) { writeInt(data.size); write(data); flush() }
