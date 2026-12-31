package com.megalan.android.core

class GroupError(message: String) : Exception(message)

class GroupMember(var role: String, val pub: ByteArray, val name: String)

class GroupOp(val map: Map<String, Any?>, val raw: ByteArray) {
    val gid get() = map["gid"] as String
    val seq get() = map["seq"] as Long
    val kind get() = map["kind"] as String
    val actor get() = map["actor"] as String
    @Suppress("UNCHECKED_CAST") val args get() = map["args"] as Map<String, Any?>
}

/** Port of messaging/group_state.py: a hash-chained log of signed operations. Roles come only from replaying it. */
class Group {
    var gid = ""; private set
    var name = ""; private set
    var description = ""; private set
    var icon = ByteArray(0); private set
    var seq = -1L; private set
    private var head = ByteArray(32)
    val members = LinkedHashMap<String, GroupMember>()   // join order matters when the owner leaves
    private val permissions = HashMap(DEFAULT_PERMISSIONS)
    /** PRIVATE or PUBLIC; for public groups [join] says whether newcomers get in at once (OPEN) or an admin must accept them (APPROVAL). */
    var visibility = "PRIVATE"; private set
    var join = "APPROVAL"; private set
    val isPublic get() = visibility == "PUBLIC"
    val isOpen get() = isPublic && join == "OPEN"

    fun role(id: String) = members[id]?.role

    fun can(id: String, permission: String): Boolean {
        val role = role(id) ?: return false
        return RANK.getValue(role) >= RANK.getValue(permissions.getValue(permission))
    }

    /** Admins may remove other people's messages, but never those of someone ranked above them. */
    fun mayModerate(actor: String, author: String): Boolean {
        if (!can(actor, "DELETE_OTHER_MESSAGES")) return false
        val other = role(author) ?: return true
        return RANK.getValue(role(actor)!!) >= RANK.getValue(other)
    }

    /** Validates fully before changing anything. */
    fun apply(op: GroupOp) {
        val a = op.args
        if (op.seq != seq + 1) throw GroupError("out-of-order or replayed op")
        if (!(op.map["prev"] as ByteArray).contentEquals(head)) throw GroupError("op does not extend the log")
        if (op.kind == "CREATE") {
            if (seq != -1L) throw GroupError("group already created")
            val pub = a["pub"] as ByteArray
            if (peerIdOf(pub) != op.actor) throw GroupError("actor/key mismatch")
            if (op.gid != deriveId(pub, a["nonce"] as ByteArray)) throw GroupError("group id does not match creator")
            verify(op, pub)
            gid = op.gid
            name = cleanName(a["name"] as String)
            members[op.actor] = GroupMember("OWNER", pub, "")
        } else if (op.kind == "JOIN") {
            if (seq == -1L || op.gid != gid) throw GroupError("unknown group")
            if (op.actor in members) throw GroupError("already a member")
            if (!isOpen) throw GroupError("this group cannot be joined without approval")
            if (members.size >= MAX_MEMBERS) throw GroupError("the group is full")
            val pub = a["pub"] as ByteArray
            if (peerIdOf(pub) != op.actor) throw GroupError("actor/key mismatch")
            verify(op, pub)
            members[op.actor] = GroupMember("MEMBER", pub, cleanName(a["name"] as String))
        } else {
            if (seq == -1L || op.gid != gid) throw GroupError("unknown group")
            val actor = members[op.actor] ?: throw GroupError("actor is not a member")
            verify(op, actor.pub)
            authorize(op.kind, a, op.actor)
            change(op.kind, a, op.actor)
        }
        seq = op.seq
        head = sha256(Codec.encode(op.map))
    }

    private fun verify(op: GroupOp, pub: ByteArray) {
        if (!verifySignature(pub, op.map["sig"] as ByteArray, signingBytes(op.map))) throw GroupError("bad signature")
    }

    private fun authorize(kind: String, a: Map<String, Any?>, actor: String) {
        val id = a["member"] as? String
        val target = id?.let { members[it] }
        fun need(permission: String) { if (!can(actor, permission)) throw GroupError("You are not allowed to do that") }
        when (kind) {
            "ADD" -> {
                need("ADD_MEMBERS")
                if (id in members) throw GroupError("already a member")
                if (members.size >= MAX_MEMBERS) throw GroupError("the group is full")
                if (peerIdOf(a["pub"] as ByteArray) != id) throw GroupError("member id does not match key")
            }
            "REMOVE" -> {
                need("REMOVE_MEMBERS")
                if (target == null || RANK.getValue(target.role) >= RANK.getValue(role(actor)!!))
                    throw GroupError("You cannot remove that member")
            }
            "LEAVE" -> {}
            "SET_ROLE" -> {
                need("ASSIGN_ADMINS")
                if (target == null || target.role == "OWNER" || a["role"] !in listOf("ADMIN", "MEMBER"))
                    throw GroupError("invalid role change")
            }
            "TRANSFER" -> if (role(actor) != "OWNER" || target == null || id == actor) throw GroupError("invalid new owner")
            "RENAME", "SET_DESC" -> need("EDIT_GROUP_INFO")
            "SET_ICON" -> {
                need("EDIT_GROUP_INFO")
                val icon = a["icon"] as ByteArray
                val png = icon.size > 8 && icon[0] == 0x89.toByte() && icon[1] == 'P'.code.toByte()
                val jpeg = icon.size > 3 && icon[0] == 0xFF.toByte() && icon[1] == 0xD8.toByte()
                if (icon.isNotEmpty() && !png && !jpeg) throw GroupError("the icon must be a PNG or JPEG image")
            }
            "SET_ACCESS" -> {
                need("MANAGE_PERMISSIONS")
                if (a["vis"] !in listOf("PRIVATE", "PUBLIC") || a["join"] !in listOf("OPEN", "APPROVAL")) throw GroupError("invalid access setting")
            }
            "SET_PERM" -> {
                need("MANAGE_PERMISSIONS")
                val permission = a["perm"] as String
                val min = a["min_role"] as String
                if (permission !in DEFAULT_PERMISSIONS || min !in RANK) throw GroupError("invalid permission")
                if (permission == "DELETE_GROUP" && min != "OWNER") throw GroupError("permission is owner-only")
                if (permission in listOf("MANAGE_PERMISSIONS", "ASSIGN_ADMINS") && min == "MEMBER")
                    throw GroupError("this permission cannot be given to every member")
            }
        }
    }

    private fun change(kind: String, a: Map<String, Any?>, actor: String) {
        when (kind) {
            "ADD" -> members[a["member"] as String] = GroupMember("MEMBER", a["pub"] as ByteArray, cleanName(a["name"] as String))
            "REMOVE" -> members.remove(a["member"] as String)
            "LEAVE" -> {
                if (members.getValue(actor).role == "OWNER") {
                    val rest = members.keys.filter { it != actor }
                    val heir = rest.firstOrNull { members.getValue(it).role == "ADMIN" } ?: rest.firstOrNull()
                    if (heir != null) members.getValue(heir).role = "OWNER"
                }
                members.remove(actor)
            }
            "SET_ROLE" -> members.getValue(a["member"] as String).role = a["role"] as String
            "TRANSFER" -> {
                members.getValue(actor).role = "ADMIN"
                members.getValue(a["member"] as String).role = "OWNER"
            }
            "RENAME" -> name = cleanName(a["name"] as String)
            "SET_DESC" -> description = (a["desc"] as String).take(512)
            "SET_ICON" -> icon = a["icon"] as ByteArray
            "SET_ACCESS" -> { visibility = a["vis"] as String; join = a["join"] as String }
            "SET_PERM" -> permissions[a["perm"] as String] = a["min_role"] as String
        }
    }

    companion object {
        const val MAX_MEMBERS = 256
        private val RANK = mapOf("MEMBER" to 0, "ADMIN" to 1, "OWNER" to 2)
        private val DEFAULT_PERMISSIONS = listOf(
            "SEND_MESSAGES:MEMBER", "SEND_FILES:MEMBER", "SEND_VOICE_NOTES:MEMBER", "PIN_MESSAGES:ADMIN",
            "DELETE_OTHER_MESSAGES:ADMIN", "START_VOICE_CALL:MEMBER", "START_VIDEO_CALL:MEMBER", "START_MEETING:ADMIN",
            "SHARE_SCREEN:MEMBER", "REQUEST_REMOTE_CONTROL:ADMIN", "ADD_MEMBERS:ADMIN", "REMOVE_MEMBERS:ADMIN",
            "APPROVE_JOIN_REQUESTS:ADMIN", "EDIT_GROUP_INFO:ADMIN", "ASSIGN_ADMINS:ADMIN", "MENTION_ALL:ADMIN",
            "MANAGE_PERMISSIONS:ADMIN", "DELETE_GROUP:OWNER",
        ).associate { it.substringBefore(':') to it.substringAfter(':') }

        // argument name to (is text, limit)
        private val ARGS: Map<String, Map<String, Pair<Boolean, Int>>> = mapOf(
            "CREATE" to mapOf("name" to (true to 64), "nonce" to (false to 16), "pub" to (false to 32)),
            "ADD" to mapOf("member" to (true to 32), "pub" to (false to 32), "name" to (true to 64)),
            "REMOVE" to mapOf("member" to (true to 32)), "LEAVE" to emptyMap(),
            "SET_ROLE" to mapOf("member" to (true to 32), "role" to (true to 8)),
            "TRANSFER" to mapOf("member" to (true to 32)), "RENAME" to mapOf("name" to (true to 64)),
            "SET_PERM" to mapOf("perm" to (true to 32), "min_role" to (true to 8)),
            "SET_ACCESS" to mapOf("vis" to (true to 8), "join" to (true to 8)),
            "JOIN" to mapOf("pub" to (false to 32), "name" to (true to 64)),
            "SET_DESC" to mapOf("desc" to (true to 512)), "SET_ICON" to mapOf("icon" to (false to 12000)),
        )

        /** What a stranger signs to ask for entry into a public group (kept apart from the group log until an admin accepts). */
        fun joinRequestBytes(gid: String, name: String, ts: Long) = "MEGALAN/1 group-join".toByteArray() + gid.toByteArray() + byteArrayOf(0) + ts.toString().toByteArray() + byteArrayOf(0) + name.toByteArray()

        /** The requester's id if the request really is signed by them and recent, else null. */
        fun verifyJoinRequest(gid: String, name: String, pub: ByteArray, ts: Long, sig: ByteArray, now: Long = System.currentTimeMillis()): String? = try {
            if (kotlin.math.abs(now - ts) > 7L * 24 * 3600 * 1000 || pub.size != 32 || !verifySignature(pub, sig, joinRequestBytes(gid, name, ts))) null else peerIdOf(pub)
        } catch (e: Exception) { null }

        fun deriveId(pub: ByteArray, nonce: ByteArray) = sha256("MEGALAN/1 group".toByteArray(), pub, nonce).hex().take(32)

        private fun signingBytes(map: Map<String, Any?>) = "MEGALAN/1 group-op".toByteArray() + Codec.encode(map - "sig")

        fun parse(raw: ByteArray): GroupOp {
            val value = try { Codec.decode(raw) } catch (e: CodecError) { throw GroupError("malformed op") }
            @Suppress("UNCHECKED_CAST")
            val op = value as? Map<String, Any?> ?: throw GroupError("bad op")
            if (op.keys != setOf("gid", "seq", "prev", "kind", "args", "actor", "ts", "sig")) throw GroupError("bad op fields")
            val ok = (op["gid"] as? String)?.length == 32 && (op["seq"] as? Long ?: -1L) >= 0 && op["ts"] is Long &&
                (op["prev"] as? ByteArray)?.size == 32 && (op["sig"] as? ByteArray)?.size == 64 &&
                (op["actor"] as? String)?.length == 32 && op["kind"] is String && op["args"] is Map<*, *>
            if (!ok) throw GroupError("bad op types")
            val spec = ARGS[op["kind"]] ?: throw GroupError("bad op kind")
            val args = op["args"] as Map<*, *>
            if (args.keys != spec.keys) throw GroupError("bad op args")
            for ((key, rule) in spec) {
                val (text, limit) = rule
                val v = args[key]
                val valid = if (text) v is String && v.codePointCount(0, v.length) <= limit
                    else v is ByteArray && (if (key == "icon") v.size <= limit else v.size == limit)
                if (!valid) throw GroupError("bad argument $key")
            }
            return GroupOp(op, raw)
        }

        /** Creates and signs the next operation. For CREATE pass group = null and the new id. */
        fun build(identity: Identity, group: Group?, kind: String, args: Map<String, Any?>, newId: String? = null,
                  ts: Long = System.currentTimeMillis()): ByteArray {
            val op = linkedMapOf<String, Any?>(
                "gid" to (newId ?: group!!.gid), "seq" to (if (group == null) 0L else group.seq + 1),
                "prev" to (group?.head ?: ByteArray(32)), "kind" to kind, "args" to args, "actor" to identity.peerId, "ts" to ts)
            op["sig"] = identity.sign(signingBytes(op))
            return Codec.encode(op)
        }
    }
}
