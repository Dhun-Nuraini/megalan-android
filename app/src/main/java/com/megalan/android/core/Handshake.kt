package com.megalan.android.core

import java.io.DataInputStream
import java.io.DataOutputStream

class AuthError(message: String) : Exception(message)

class AuthResult(val peerId: String, val signPub: ByteArray, val name: String, val session: Session, val mediaSecret: ByteArray)

private val INVISIBLE = Regex("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2064\\u2066-\\u2069\\ufeff\\u00ad\\u061c\\u180e]")
private val CONTROL = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f-\\x9f]")

/** Port of security/text.clean_name: names from other people are untrusted. */
fun cleanName(raw: String): String {
    val s = raw.replace(INVISIBLE, "").replace(CONTROL, "").replace('<', '\u2039').replace('>', '\u203a')
        .replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replace(Regex(" {2,}"), " ").trim()
    return if (s.codePointCount(0, s.length) <= 64) s else s.substring(0, s.offsetByCodePoints(0, 64))
}

/** Port of networking/authentication.py */
object Handshake {
    class Keys(val aToB: ByteArray, val bToA: ByteArray, val media: ByteArray)

    fun transcript(a: Map<String, Any?>, b: Map<String, Any?>): ByteArray =
        sha256("MEGALAN/1 transcript".toByteArray(), Codec.encode(a - "sig"), Codec.encode(b - "sig"))

    fun keys(myEph: ByteArray, peerEph: ByteArray, th: ByteArray): Keys {
        val shared = try { x25519Shared(myEph, peerEph) }
            catch (e: IllegalStateException) { throw AuthError("bad ephemeral key") }
        val okm = hkdf(shared, th, "MEGALAN/1 keys", 64)
        return Keys(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64), hkdf(shared, th, "MEGALAN/1 media export", 32))
    }

    private fun hello(identity: Identity, eph: ByteArray, name: String): Map<String, Any?> = mapOf(
        "proto" to Protocol.VERSION, "peer_id" to identity.peerId, "sign_pub" to identity.signPublic,
        "eph_pub" to x25519Public(eph), "nonce" to Protocol.randomBytes(16), "name" to name)

    private fun receive(input: DataInputStream, expect: String): Map<String, Any?> {
        val env = Protocol.unpack(input.readFrame(Protocol.MAX_PREAUTH), Protocol.MAX_PREAUTH)
        if (env.type != expect) throw AuthError("expected $expect, got ${env.type}")
        return env.body
    }

    private fun checkPeer(body: Map<String, Any?>, expected: String?) {
        if (body["proto"] != Protocol.VERSION) throw AuthError("protocol version mismatch")
        if (body["peer_id"] != peerIdOf(body["sign_pub"] as ByteArray)) throw AuthError("peer id does not match key")
        if (expected != null && body["peer_id"] != expected) throw AuthError("identity mismatch")
    }

    private fun verify(pub: ByteArray, sig: Any?, msg: ByteArray) {
        if (!verifySignature(pub, sig as ByteArray, msg)) throw AuthError("bad signature")
    }

    private fun result(body: Map<String, Any?>, session: Session, media: ByteArray) = AuthResult(
        body["peer_id"] as String, body["sign_pub"] as ByteArray,
        cleanName(body["name"] as? String ?: ""), session, media)

    fun initiate(input: DataInputStream, output: DataOutputStream, identity: Identity, name: String,
                 expected: String? = null): AuthResult {
        val eph = Protocol.randomBytes(32)
        val a = hello(identity, eph, name)
        output.writeFrame(Protocol.pack("HELLO", a))
        val b = receive(input, "HELLO_ACK")
        checkPeer(b, expected)
        val th = transcript(a, b)
        verify(b["sign_pub"] as ByteArray, b["sig"], "MEGALAN/1 resp".toByteArray() + th)
        output.writeFrame(Protocol.pack("AUTH", mapOf("sig" to identity.sign("MEGALAN/1 init".toByteArray() + th))))
        val k = keys(eph, b["eph_pub"] as ByteArray, th)
        return result(b, Session(k.aToB, k.bToA), k.media)
    }

    fun respond(input: DataInputStream, output: DataOutputStream, identity: Identity, name: String): AuthResult {
        val a = receive(input, "HELLO")
        checkPeer(a, null)
        val eph = Protocol.randomBytes(32)
        val b = hello(identity, eph, name)
        val th = transcript(a, b)
        output.writeFrame(Protocol.pack("HELLO_ACK", b + ("sig" to identity.sign("MEGALAN/1 resp".toByteArray() + th))))
        val c = receive(input, "AUTH")
        verify(a["sign_pub"] as ByteArray, c["sig"], "MEGALAN/1 init".toByteArray() + th)
        val k = keys(eph, a["eph_pub"] as ByteArray, th)
        return result(a, Session(k.bToA, k.aToB), k.media)
    }
}
