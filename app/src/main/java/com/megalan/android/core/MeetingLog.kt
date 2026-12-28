package com.megalan.android.core

import java.util.concurrent.CopyOnWriteArrayList

/** Signed, hash-chained meeting control log. Mirrors Windows meeting_state.py (MEGALAN/1). */
class MeetingLog {
    companion object {
        private val ZERO = ByteArray(32)
        private val fields = setOf("mid", "seq", "prev", "kind", "args", "actor", "ts", "sig")
        private val caps = setOf("INVITE", "MUTE", "REMOVE", "LOCK", "POLICY")
        private val policyValues = mapOf(
            "speak" to setOf("EVERYONE", "HOSTS"), "camera" to setOf("EVERYONE", "HOSTS"),
            "share" to setOf("HOST_ONLY", "HOST_AND_CO_HOST", "ALL_PARTICIPANTS", "DISABLED"),
            "chat" to setOf("EVERYONE", "HOSTS", "OFF"), "waiting_room" to setOf("on", "off"),
            "record" to setOf("HOST_ONLY", "HOST_AND_CO_HOST", "DISABLED")
        )
        private fun signingBytes(op: Map<String, Any?>): ByteArray = "MEGALAN/1 meeting-op".toByteArray() + Codec.encode(op.filterKeys { it != "sig" })
        fun deriveId(publicKey: ByteArray, nonce: ByteArray): String = sha256("MEGALAN/1 meeting".toByteArray(), publicKey, nonce).hex().take(32)
    }

    data class Member(val publicKey: ByteArray, val name: String)
    data class Snapshot(
        val id: String?, val title: String?, val kind: String?, val host: String?,
        val coHosts: List<String>, val members: Map<String, Member>, val banned: Set<String>,
        val muted: Set<String>, val policy: Map<String, String>, val caps: Set<String>,
        val locked: Boolean, val ended: Boolean, val sequence: Int, val head: ByteArray
    )

    private var id: String? = null; private var title: String? = null; private var kind: String? = null; private var host: String? = null
    private val coHosts = mutableListOf<String>(); private val members = linkedMapOf<String, Member>()
    private val banned = mutableSetOf<String>(); private val muted = mutableSetOf<String>()
    private val policy = linkedMapOf("speak" to "EVERYONE", "camera" to "EVERYONE", "share" to "HOST_AND_CO_HOST", "chat" to "EVERYONE", "waiting_room" to "off", "record" to "HOST_ONLY")
    private var capabilities = caps.toMutableSet(); private var locked = false; private var ended = false
    private var sequence = -1; private var head = ZERO.copyOf()
    private val accepted = CopyOnWriteArrayList<ByteArray>()

    @Synchronized fun snapshot() = Snapshot(id, title, kind, host, coHosts.toList(), members.toMap(), banned.toSet(), muted.toSet(), policy.toMap(), capabilities.toSet(), locked, ended, sequence, head.copyOf())
    fun history(): List<ByteArray> = accepted.map { it.copyOf() }

    @Synchronized fun create(identity: Identity, meetingTitle: String, meetingKind: String, nonce: ByteArray = Protocol.randomBytes(16), timestamp: Long = System.currentTimeMillis()): ByteArray {
        check(sequence == -1) { "meeting already created" }
        require(meetingKind == "CALL" || meetingKind == "MEETING")
        require(meetingTitle.length <= 64 && nonce.size == 16)
        val mid = deriveId(identity.signPublic, nonce)
        return make(identity, "CREATE", mapOf("title" to meetingTitle, "nonce" to nonce, "pub" to identity.signPublic, "kind" to meetingKind), mid, timestamp)
    }

    @Synchronized fun invite(identity: Identity, publicKey: ByteArray, name: String, timestamp: Long = System.currentTimeMillis()): ByteArray {
        require(publicKey.size == 32 && name.length <= 64)
        val member = peerIdOf(publicKey)
        return make(identity, "INVITE", mapOf("member" to member, "pub" to publicKey, "name" to name), timestamp = timestamp)
    }

    @Synchronized fun setPolicy(identity: Identity, key: String, value: String, timestamp: Long = System.currentTimeMillis()) =
        make(identity, "SET_POLICY", mapOf("key" to key, "value" to value), timestamp = timestamp)
    @Synchronized fun setMuted(identity: Identity, member: String, muted: Boolean, timestamp: Long = System.currentTimeMillis()) =
        make(identity, "MUTE", mapOf("member" to member, "on" to if (muted) 1L else 0L), timestamp = timestamp)
    @Synchronized fun lock(identity: Identity, value: Boolean, timestamp: Long = System.currentTimeMillis()) =
        make(identity, "LOCK", mapOf("on" to if (value) 1L else 0L), timestamp = timestamp)
    @Synchronized fun end(identity: Identity, timestamp: Long = System.currentTimeMillis()) = make(identity, "END", emptyMap(), timestamp = timestamp)

    @Synchronized fun accept(raw: ByteArray, hostLost: Boolean = false) {
        require(raw.size in 1..16_384) { "meeting operation size invalid" }
        val op = Codec.decode(raw) as? Map<*, *> ?: error("meeting operation must be a map")
        require(op.keys == fields) { "bad meeting operation fields" }
        val mid = op["mid"] as? String ?: error("bad meeting id")
        val seq = (op["seq"] as? Long)?.toInt() ?: error("bad sequence")
        val prev = op["prev"] as? ByteArray ?: error("bad previous hash")
        val kindOp = op["kind"] as? String ?: error("bad operation kind")
        val actor = op["actor"] as? String ?: error("bad actor")
        val args = op["args"] as? Map<*, *> ?: error("bad arguments")
        val sig = op["sig"] as? ByteArray ?: error("bad signature")
        require(mid.length == 32 && actor.matches(Regex("[0-9a-f]{32}")) && prev.size == 32 && sig.size == 64)
        require(seq == sequence + 1 && prev.contentEquals(head)) { "replayed or out-of-order meeting operation" }
        if (kindOp == "CREATE") {
            require(sequence == -1 && args.keys == setOf("title", "nonce", "pub", "kind"))
            val pub = args["pub"] as? ByteArray ?: error("bad creator key")
            val nonce = args["nonce"] as? ByteArray ?: error("bad nonce")
            val t = args["title"] as? String ?: error("bad title")
            val k = args["kind"] as? String ?: error("bad meeting type")
            require(pub.size == 32 && nonce.size == 16 && t.length <= 64 && k in setOf("CALL", "MEETING"))
            require(peerIdOf(pub) == actor && deriveId(pub, nonce) == mid && verifySignature(pub, sig, signingBytes(op as Map<String, Any?>))) { "invalid meeting creator signature" }
            id = mid; title = t; kind = k; host = actor; members[actor] = Member(pub, "")
        } else {
            require(id == mid) { "unknown meeting" }
            val member = members[actor] ?: error("actor is not a meeting member")
            require(verifySignature(member.publicKey, sig, signingBytes(op as Map<String, Any?>))) { "invalid meeting signature" }
            require(!ended) { "meeting has ended" }
            authorize(kindOp, args, actor, hostLost)
            mutate(kindOp, args, actor)
        }
        sequence = seq; head = sha256(Codec.encode(op)); accepted += raw.copyOf()
    }

    private fun make(identity: Identity, kind: String, args: Map<String, Any?>, mid: String? = id, timestamp: Long): ByteArray {
        val meetingId = mid ?: error("meeting not created")
        val unsigned = linkedMapOf<String, Any?>("mid" to meetingId, "seq" to (sequence + 1).toLong(), "prev" to head.copyOf(), "kind" to kind, "args" to args, "actor" to identity.peerId, "ts" to timestamp)
        val op = unsigned + ("sig" to identity.sign(signingBytes(unsigned)))
        val raw = Codec.encode(op); accept(raw); return raw
    }

    private fun authorize(k: String, a: Map<*, *>, actor: String, hostLost: Boolean) {
        val role = role(actor); val target = a["member"] as? String; val targetRole = target?.let(::role)
        require(k in setOf("INVITE", "PROMOTE", "DEMOTE", "TRANSFER_HOST", "CLAIM_HOST", "SET_POLICY", "SET_CAPS", "MUTE", "REMOVE", "LOCK", "END")) { "unknown meeting operation" }
        if (k in setOf("INVITE", "MUTE", "REMOVE", "LOCK", "SET_POLICY")) require(role == "HOST" || role == "CO_HOST" && k.uppercase() in capabilities) { "not permitted" }
        when (k) {
            "INVITE" -> { require(a.keys == setOf("member", "pub", "name")); val pub=a["pub"] as? ByteArray ?: error("bad invite key"); val m=a["member"] as? String ?: error("bad invite id"); require(pub.size==32 && peerIdOf(pub)==m && m !in members && m !in banned && ((a["name"] as? String)?.length ?: 0) <= 64) }
            "SET_POLICY" -> { val key=a["key"] as? String ?: error("bad policy key"); val value=a["value"] as? String ?: error("bad policy value"); require(policyValues[key]?.contains(value)==true) }
            "MUTE", "REMOVE" -> { require(targetRole != null && targetRole != "HOST" && rank(role) > rank(targetRole)) }
            "LOCK" -> require(a["on"] == 0L || a["on"] == 1L)
            "PROMOTE" -> require(role == "HOST" && targetRole == "PARTICIPANT")
            "DEMOTE" -> require(role == "HOST" && targetRole == "CO_HOST")
            "TRANSFER_HOST" -> require(role == "HOST" && targetRole != null && target != actor)
            "CLAIM_HOST" -> require(hostLost && coHosts.firstOrNull() == actor)
            "SET_CAPS" -> require(role == "HOST" && (a["caps"] as? String ?: "").split(',').filter { it.isNotEmpty() }.all { it in caps })
            "END" -> require(role == "HOST")
        }
    }
    private fun mutate(k: String, a: Map<*, *>, actor: String) { when(k) {
        "INVITE" -> members[a["member"] as String] = Member(a["pub"] as ByteArray, a["name"] as String)
        "SET_POLICY" -> policy[a["key"] as String] = a["value"] as String
        "MUTE" -> if (a["on"] == 1L) muted += a["member"] as String else muted -= a["member"] as String
        "LOCK" -> locked = a["on"] == 1L
        "REMOVE" -> { val p=a["member"] as String; members.remove(p); banned += p; muted -= p; coHosts -= p }
        "PROMOTE" -> coHosts += a["member"] as String
        "DEMOTE" -> coHosts -= a["member"] as String
        "TRANSFER_HOST" -> { val p=a["member"] as String; coHosts -= p; host?.let { coHosts += it }; host=p; muted-=p }
        "CLAIM_HOST" -> { val p=host!!; coHosts -= actor; coHosts += p; host = actor }
        "SET_CAPS" -> capabilities=(a["caps"] as String).split(',').filter { it.isNotEmpty() }.toMutableSet()
        "END" -> ended=true
    } }
    private fun role(peer: String): String? = when(peer) { host -> "HOST"; in coHosts -> "CO_HOST"; in members -> "PARTICIPANT"; else -> null }
    private fun rank(role: String?) = when(role) { "HOST" -> 2; "CO_HOST" -> 1; "PARTICIPANT" -> 0; else -> -1 }
}
