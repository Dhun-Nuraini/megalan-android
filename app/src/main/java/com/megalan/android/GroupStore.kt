package com.megalan.android

import android.content.ContentValues
import com.megalan.android.core.*

class GroupInfo(val id: String, val group: Group, val invite: String, val inviter: String, val unread: Int) {
    val chat get() = "g:$id"
}

/** What changed when an operation from someone else was accepted. */
class GroupChange(val gid: String, val name: String, val wasMember: Boolean, val isMember: Boolean, val invited: Boolean)

private val EVERYONE = Regex("(?<![\\p{L}\\p{N}_])@(?:all|everyone)(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)

/** Group persistence and actions (messaging/group_service.py). State is always rebuilt by replaying the signed log. */
class Groups internal constructor(private val store: Store) {
    private val cache = HashMap<String, Group>()

    @Synchronized fun state(gid: String): Group? {
        cache[gid]?.let { return it }
        val ops = history(gid)
        if (ops.isEmpty()) return null
        return replay(ops)?.also { cache[gid] = it }
    }

    private fun replay(ops: List<ByteArray>): Group? = try {
        Group().also { g -> ops.forEach { g.apply(Group.parse(it)) } }
    } catch (e: Exception) { null }   // any damaged entry means "no usable group", never a crash

    fun history(gid: String, after: Long = -1): List<ByteArray> =
        store.query("SELECT op FROM group_ops WHERE gid=? AND seq>CAST(? AS INTEGER) ORDER BY seq", gid, after.toString()) { it.getBlob(0) }

    private fun inviteRow(gid: String) =
        store.query("SELECT state, inviter FROM group_invites WHERE gid=?", gid) { it.getString(0) to it.getString(1) }.firstOrNull()

    private fun setInvite(gid: String, state: String, inviter: String) {
        store.writableDatabase.insertWithOnConflict("group_invites", null, ContentValues().apply {
            put("gid", gid); put("state", state); put("inviter", inviter)
        }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun all(): List<GroupInfo> = runCatching { store.query("SELECT DISTINCT gid FROM group_ops") { it.getString(0) } }.getOrDefault(emptyList()).mapNotNull { gid ->
        runCatching {
            val g = state(gid) ?: return@runCatching null
            val (invite, inviter) = inviteRow(gid) ?: return@runCatching null
            val unread = store.query("SELECT COUNT(*) FROM messages WHERE peer_id=? AND read=0", "g:$gid") { it.getInt(0) }.firstOrNull() ?: 0
            GroupInfo(gid, g, invite, inviter, unread)
        }.getOrNull()
    }.sortedBy { it.group.name.lowercase() }

    /** I am a member and have accepted any invitation. */
    fun inviter(gid: String) = inviteRow(gid)?.second.orEmpty()

    fun joined(gid: String) = state(gid)?.members?.containsKey(store.myId) == true && inviteRow(gid)?.first == "ACCEPTED"

    fun joinedWith(peer: String) = all().filter { joined(it.id) && peer in it.group.members }

    fun otherMembers(gid: String) = state(gid)?.members?.keys?.filter { it != store.myId }.orEmpty()

    fun nameOf(gid: String, peer: String): String =
        store.contact(peer)?.name ?: state(gid)?.members?.get(peer)?.name?.ifBlank { null } ?: peer.take(8)

    fun maySend(gid: String, text: String): Boolean {
        val g = state(gid) ?: return false
        return joined(gid) && g.can(store.myId, "SEND_MESSAGES") &&
            (!EVERYONE.containsMatchIn(text) || g.can(store.myId, "MENTION_ALL"))
    }

    private fun append(gid: String, group: Group, op: GroupOp, remote: Boolean) {
        store.writableDatabase.insert("group_ops", null, ContentValues().apply {
            put("gid", gid); put("seq", op.seq); put("op", op.raw)
        })
        cache[gid] = group
        val row = inviteRow(gid)
        if (store.myId in group.members) {
            val byOther = remote && op.actor != store.myId
            // Being added by someone else is an invitation that has to be accepted first.
            if (row == null && byOther && hasMyRequest(gid)) { dropMyRequest(gid); setInvite(gid, "ACCEPTED", "") }      // they accepted the request I sent: nothing to answer
            else if (row == null) setInvite(gid, if (byOther) "PENDING" else "ACCEPTED", if (byOther) op.actor else "")
            else if (row.first == "DECLINED" && byOther) setInvite(gid, "PENDING", op.actor)
        } else if (row?.first == "ACCEPTED") setInvite(gid, "DECLINED", "")
        store.changed()
    }

    /** Accepts an operation from anyone only if it extends our signed log. */
    @Synchronized fun applyRemote(raw: ByteArray): GroupChange? {
        val op = try { Group.parse(raw) } catch (e: Exception) { return null }
        val old = state(op.gid)
        if ((old?.seq ?: -1L) >= op.seq) return null
        val fresh = (if (old == null) Group() else replay(history(op.gid))) ?: return null
        try { fresh.apply(op) } catch (e: Exception) { return null }
        val was = old?.members?.containsKey(store.myId) == true
        val oldName = old?.name.orEmpty()
        append(op.gid, fresh, op, true)
        return GroupChange(op.gid, fresh.name.ifBlank { oldName }, was, store.myId in fresh.members,
            inviteRow(op.gid)?.first == "PENDING")
    }

    // ---- public groups
    class Listing(val gid: String, val name: String, val desc: String, val join: String, val count: Int, val icon: ByteArray, val peers: Set<String>, val requested: Boolean)
    class JoinRequest(val peer: String, val name: String, val pub: ByteArray, val ts: Long)

    /** What I tell a stranger about a public group I am in. */
    fun listing(gid: String): Map<String, Any?>? {
        val g = state(gid) ?: return null
        if (!joined(gid) || !g.isPublic) return null
        return buildMap { put("gid", gid); put("name", g.name); put("desc", g.description.take(512)); put("join", g.join); put("count", g.members.size.toLong()); if (g.icon.isNotEmpty()) put("icon", g.icon) }
    }

    fun myPublic() = all().filter { joined(it.id) && it.group.isPublic }.mapNotNull { listing(it.id) }

    fun hasMyRequest(gid: String) = store.query("SELECT 1 FROM group_my_requests WHERE gid=?", gid) { 1 }.isNotEmpty()
    fun addMyRequest(gid: String, name: String) {
        store.writableDatabase.insertWithOnConflict("group_my_requests", null, ContentValues().apply { put("gid", gid); put("name", name); put("ts", System.currentTimeMillis()) }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun dropMyRequest(gid: String) { store.writableDatabase.delete("group_my_requests", "gid=?", arrayOf(gid)) }

    /** Keeps a signed request until an admin answers. Returns the requester's id when it is new. */
    fun addJoinRequest(gid: String, name: String, pub: ByteArray, ts: Long, sig: ByteArray): String? {
        val peer = Group.verifyJoinRequest(gid, name, pub, ts, sig) ?: return null
        if (store.query("SELECT 1 FROM group_join_requests WHERE gid=? AND peer_id=?", gid, peer) { 1 }.isNotEmpty()) return null
        if ((store.query("SELECT COUNT(*) FROM group_join_requests WHERE gid=?", gid) { it.getInt(0) }.firstOrNull() ?: 0) >= 100) return null
        store.writableDatabase.insert("group_join_requests", null, ContentValues().apply { put("gid", gid); put("peer_id", peer); put("name", name); put("pub", pub); put("ts", ts); put("sig", sig) })
        store.changed(); return peer
    }

    fun joinRequests(gid: String): List<JoinRequest> {
        val g = state(gid)
        return store.query("SELECT peer_id, name, pub, ts FROM group_join_requests WHERE gid=? ORDER BY ts", gid) { JoinRequest(it.getString(0), it.getString(1), it.getBlob(2), it.getLong(3)) }
            .filter { g == null || it.peer !in g.members }
    }

    fun dropJoinRequest(gid: String, peer: String) { store.writableDatabase.delete("group_join_requests", "gid=? AND peer_id=?", arrayOf(gid, peer)); store.changed() }

    /** I sign my own entry into an open public group, on top of the log I was just given. Returns the op to hand to the members. */
    @Synchronized fun join(identity: Identity, gid: String, name: String): ByteArray? {
        val current = state(gid) ?: return null
        if (!current.isOpen || identity.peerId in current.members) return null
        val raw = Group.build(identity, current, "JOIN", mapOf("pub" to identity.signPublic, "name" to cleanName(name)))
        val op = Group.parse(raw)
        val next = replay(history(gid)) ?: return null
        next.apply(op)
        append(gid, next, op, false)
        dropMyRequest(gid)
        return raw
    }

    @Synchronized fun create(identity: Identity, name: String, makePublic: Boolean, openJoin: Boolean): String? {
        val gid = create(identity, name) ?: return null
        if (makePublic) change(identity, gid, "SET_ACCESS", mapOf("vis" to "PUBLIC", "join" to if (openJoin) "OPEN" else "APPROVAL"))
        return gid
    }

    @Synchronized fun create(identity: Identity, name: String): String? {
        val clean = cleanName(name)
        if (clean.isEmpty()) return null
        val nonce = Protocol.randomBytes(16)
        val gid = Group.deriveId(identity.signPublic, nonce)
        val raw = Group.build(identity, null, "CREATE",
            mapOf("name" to clean, "nonce" to nonce, "pub" to identity.signPublic), gid)
        val op = Group.parse(raw)
        append(gid, Group().apply { apply(op) }, op, false)
        return gid
    }

    /** Applies my own change (same rules everyone applies) and queues it for the members. Returns who to send to. */
    @Synchronized fun change(identity: Identity, gid: String, kind: String, args: Map<String, Any?>): List<String> {
        val current = state(gid) ?: return emptyList()
        val before = current.members.keys.toSet()
        val raw = Group.build(identity, current, kind, args)
        val op = Group.parse(raw)
        val next = replay(history(gid)) ?: return emptyList()
        next.apply(op)   // throws GroupError if not allowed
        append(gid, next, op, false)
        val targets = (next.members.keys + before - store.myId).toList()
        if (kind == "ADD") {   // a new member first needs the whole signed history
            history(gid).dropLast(1).forEach { store.enqueue(args["member"] as String, "GROUP_OP", mapOf("op" to it)) }
        }
        targets.forEach { store.enqueue(it, "GROUP_OP", mapOf("op" to raw)) }
        return targets
    }

    fun respond(identity: Identity, gid: String, accept: Boolean): List<String> {
        if (inviteRow(gid)?.first != "PENDING") return emptyList()
        if (accept) { setInvite(gid, "ACCEPTED", ""); store.changed(); return emptyList() }
        val targets = change(identity, gid, "LEAVE", emptyMap())
        setInvite(gid, "DECLINED", "")
        store.changed()
        return targets
    }
}
