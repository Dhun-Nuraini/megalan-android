package com.megalan.android.core

class Announcement(val peerId: String, val signPub: ByteArray, val name: String, val port: Int, val id: ByteArray, val ts: Long)

object Announcements {
    const val MAX_DATAGRAM = 1024

    private fun signedPart(id: ByteArray, ts: Long, body: Map<String, Any?>) =
        "MEGALAN/1 announce".toByteArray() + Codec.encode(mapOf("id" to id, "ts" to ts, "b" to body - "sig"))

    fun build(identity: Identity, name: String, port: Int): ByteArray {
        val id = Protocol.randomBytes(16)
        val ts = System.currentTimeMillis()
        val body = mapOf<String, Any?>("peer_id" to identity.peerId, "sign_pub" to identity.signPublic,
            "name" to cleanName(name), "port" to port.toLong())
        return Protocol.pack("ANNOUNCE", body + ("sig" to identity.sign(signedPart(id, ts, body))), id, ts)
    }

    fun parse(data: ByteArray): Announcement {
        val env = Protocol.unpack(data, MAX_DATAGRAM)
        if (env.type != "ANNOUNCE") throw ProtocolError("not an announcement")
        val pub = env.body["sign_pub"] as ByteArray
        val peerId = env.body["peer_id"] as String
        if (peerId != peerIdOf(pub)) throw ProtocolError("peer id/key mismatch")
        if (!verifySignature(pub, env.body["sig"] as ByteArray, signedPart(env.id, env.ts, env.body)))
            throw ProtocolError("bad announcement signature")
        return Announcement(peerId, pub, cleanName(env.body["name"] as String),
            (env.body["port"] as Long).toInt(), env.id, env.ts)
    }
}
