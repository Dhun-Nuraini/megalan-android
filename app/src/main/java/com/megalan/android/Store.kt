package com.megalan.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.megalan.android.core.Codec
import com.megalan.android.core.cleanName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class Contact(val id: String, val name: String, val state: String, val direction: String,
                   val host: String, val port: Int, val unread: Int,
                   val status: String, val statusMessage: String, val about: String)
data class Message(val id: String, val mine: Boolean, val body: String, val state: String, val time: Long,
                   val replyTo: String?, val forwarded: Boolean, val revision: Long, val deleted: Boolean,
                   val pinned: Boolean, val reactions: List<String>)

/** Peer id used for the notes-to-yourself chat. It never goes on the network. */
const val SELF = "self"
data class Op(val rowId: Long, val kind: String, val body: Map<String, Any?>)

/** One file or folder being sent or received. */
data class Transfer(
    val id: String, val tid: String, val peer: String, val out: Boolean, val kind: String, val name: String,
    val state: String, val size: Long, val files: Long, val dirs: Long, val source: String, val saved: String,
    val overwrite: Boolean, val error: String, val time: Long,
    /** The chat it belongs to: the other person, or "g:<id>" for a group. */
    val chat: String = "",
    val voice: Boolean = false,
) {
    val finished get() = state in setOf("COMPLETED", "CANCELLED", "FAILED", "REJECTED")
}

private const val COOLDOWN_MS = 10 * 60 * 1000L
private const val MAX_PENDING_IN = 100

/** Contacts, messages and the offline queue. Contact rules follow messaging/contact_service.py. */
class Store private constructor(context: Context) : SQLiteOpenHelper(context, "megalan.db", null, DB_VERSION) {
    /** Bumped on every change so the screen re-reads. */
    val changes = MutableStateFlow(0)
    internal fun changed() = changes.update { it + 1 }

    /** Set by the node before anything else uses the store. */
    @Volatile var myId = ""
    val groups = Groups(this)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE contacts(peer_id TEXT PRIMARY KEY, name TEXT NOT NULL, public_key BLOB NOT NULL, " +
            "state TEXT NOT NULL, direction TEXT NOT NULL, host TEXT NOT NULL, port INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE messages(id TEXT PRIMARY KEY, peer_id TEXT NOT NULL, mine INTEGER NOT NULL, " +
            "body TEXT NOT NULL, state TEXT NOT NULL, read INTEGER NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX messages_peer ON messages(peer_id, created_at)")
        createStage3(db)
        createStage5(db)
        createStage6(db)
        db.execSQL("ALTER TABLE transfers ADD COLUMN voice INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE contacts ADD COLUMN blocked_from TEXT NOT NULL DEFAULT ''")
        createCalls(db)
        createChess(db)
        createSeen(db)
        createPublicGroups(db)
    }

    private fun createPublicGroups(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS group_join_requests(gid TEXT NOT NULL, peer_id TEXT NOT NULL, name TEXT NOT NULL, pub BLOB NOT NULL, ts INTEGER NOT NULL, sig BLOB NOT NULL, PRIMARY KEY(gid, peer_id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS group_my_requests(gid TEXT PRIMARY KEY, name TEXT NOT NULL, ts INTEGER NOT NULL)")
    }

    private fun createSeen(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE IF NOT EXISTS message_seen(message_id TEXT NOT NULL, peer_id TEXT NOT NULL, seen_at INTEGER NOT NULL, PRIMARY KEY(message_id, peer_id))")

    private fun createChess(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chess_learning(pos TEXT NOT NULL, move TEXT NOT NULL, weight INTEGER NOT NULL, PRIMARY KEY(pos, move))")
        db.execSQL("CREATE TABLE chess_profile(key TEXT PRIMARY KEY, value REAL NOT NULL)")
    }

    private fun createCalls(db: SQLiteDatabase) = db.execSQL("CREATE TABLE calls(id TEXT PRIMARY KEY, peer_id TEXT NOT NULL, " +
        "name TEXT NOT NULL, incoming INTEGER NOT NULL, video INTEGER NOT NULL, started INTEGER NOT NULL, " +
        "duration INTEGER NOT NULL DEFAULT 0, outcome TEXT NOT NULL DEFAULT '')")

    private fun createStage6(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE group_ops(gid TEXT NOT NULL, seq INTEGER NOT NULL, op BLOB NOT NULL, PRIMARY KEY(gid, seq))")
        db.execSQL("CREATE TABLE group_invites(gid TEXT PRIMARY KEY, state TEXT NOT NULL, inviter TEXT NOT NULL)")
        db.execSQL("ALTER TABLE transfers ADD COLUMN chat TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE transfers SET chat=peer_id")
    }

    private fun createStage5(db: SQLiteDatabase) {
        for (c in listOf("reply_to TEXT", "fwd INTEGER NOT NULL DEFAULT 0", "revision INTEGER NOT NULL DEFAULT 0",
            "deleted INTEGER NOT NULL DEFAULT 0", "pinned INTEGER NOT NULL DEFAULT 0", "pin_ts INTEGER NOT NULL DEFAULT 0",
            "pin_actor TEXT NOT NULL DEFAULT ''")) db.execSQL("ALTER TABLE messages ADD COLUMN $c")
        for (c in listOf("status", "status_message", "about"))
            db.execSQL("ALTER TABLE contacts ADD COLUMN $c TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE TABLE reactions(message_id TEXT NOT NULL, reactor TEXT NOT NULL, emoji TEXT NOT NULL, " +
            "PRIMARY KEY(message_id, reactor))")
    }

    private fun createStage3(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE ops(id INTEGER PRIMARY KEY AUTOINCREMENT, peer_id TEXT NOT NULL, kind TEXT NOT NULL, data BLOB NOT NULL)")
        db.execSQL("CREATE TABLE transfers(id TEXT PRIMARY KEY, tid TEXT NOT NULL, peer_id TEXT NOT NULL, out INTEGER NOT NULL, " +
            "kind TEXT NOT NULL, name TEXT NOT NULL, state TEXT NOT NULL, size INTEGER NOT NULL DEFAULT 0, " +
            "files INTEGER NOT NULL DEFAULT 0, dirs INTEGER NOT NULL DEFAULT 0, source TEXT NOT NULL DEFAULT '', " +
            "saved TEXT NOT NULL DEFAULT '', overwrite INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '', " +
            "manifest BLOB, sources BLOB, mh BLOB, hidden INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) { db.execSQL("DROP TABLE IF EXISTS ops"); createStage3(db) }
        if (old < 3) createStage5(db)
        if (old < 4) createStage6(db)
        if (old < 6) createCalls(db)
        if (old < 7) createChess(db)
        if (old < 8) db.execSQL("ALTER TABLE contacts ADD COLUMN blocked_from TEXT NOT NULL DEFAULT ''")
        if (old < 9) createSeen(db)
        if (old < 10) createPublicGroups(db)
        if (old < 5) db.execSQL("ALTER TABLE transfers ADD COLUMN voice INTEGER NOT NULL DEFAULT 0")
    }

    internal fun <T> query(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    // -- contacts
    private fun contactRows(where: String, vararg args: String) = query(
        "SELECT peer_id, name, state, direction, host, port, " +
            "(SELECT COUNT(*) FROM messages m WHERE m.peer_id=c.peer_id AND m.read=0), status, status_message, about FROM contacts c $where",
        *args
    ) { Contact(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getInt(5), it.getInt(6),
        it.getString(7), it.getString(8), it.getString(9)) }

    fun contacts() = contactRows("ORDER BY name COLLATE NOCASE")
    fun contact(id: String) = contactRows("WHERE peer_id=?", id).firstOrNull()

    private fun insert(id: String, key: ByteArray, name: String, direction: String, host: String, port: Int) {
        writableDatabase.insert("contacts", null, ContentValues().apply {
            put("peer_id", id); put("name", cleanName(name)); put("public_key", key); put("state", "PENDING")
            put("direction", direction); put("host", host); put("port", port); put("updated_at", System.currentTimeMillis())
        })
    }

    private fun setState(id: String, state: String, direction: String? = null) {
        writableDatabase.update("contacts", ContentValues().apply {
            put("state", state); put("updated_at", System.currentTimeMillis())
            if (direction != null) put("direction", direction)
        }, "peer_id=?", arrayOf(id))
        changed()
    }

    fun enqueue(id: String, kind: String, body: Map<String, Any?> = emptyMap()) {
        writableDatabase.insert("ops", null, ContentValues().apply {
            put("peer_id", id); put("kind", kind); put("data", Codec.encode(body))
        })
    }

    @Synchronized fun requestContact(id: String, key: ByteArray, name: String, host: String, port: Int, myName: String) {
        val old = contact(id)
        when {
            old == null -> insert(id, key, name, "OUT", host, port)
            old.state in setOf("DECLINED", "CANCELLED", "EXPIRED") -> setState(id, "PENDING", "OUT")
            else -> return
        }
        enqueue(id, "CONTACT_REQUEST", mapOf("name" to myName))
        changed()
    }

    /** Returns true if the user should be told about a new request. */
    @Synchronized fun incomingRequest(id: String, key: ByteArray, name: String, host: String, port: Int): Boolean {
        val old = contact(id)
        if (old == null) {
            val waiting = query("SELECT COUNT(*) FROM contacts WHERE state='PENDING' AND direction='IN'") { it.getInt(0) }.first()
            if (waiting >= MAX_PENDING_IN) return false
            insert(id, key, name, "IN", host, port)
            changed()
            return true
        }
        if (old.state == "ACCEPTED") {   // they removed us and are asking again: we still know them, so just accept again
            enqueue(id, "CONTACT_ACCEPT"); changed(); return false
        }
        if (old.state == "PENDING" && old.direction == "OUT") {   // crossed requests: mutual accept
            setState(id, "ACCEPTED")
            enqueue(id, "CONTACT_ACCEPT")
            return false
        }
        val since = query("SELECT updated_at FROM contacts WHERE peer_id=?", id) { it.getLong(0) }.first()
        if (old.state in setOf("DECLINED", "CANCELLED", "EXPIRED") && System.currentTimeMillis() - since >= COOLDOWN_MS) {
            setState(id, "PENDING", "IN")
            return true
        }
        return false
    }

    @Synchronized fun respond(id: String, accept: Boolean) {
        val c = contact(id) ?: return
        if (c.state != "PENDING" || c.direction != "IN") return
        setState(id, if (accept) "ACCEPTED" else "DECLINED")
        enqueue(id, if (accept) "CONTACT_ACCEPT" else "CONTACT_DECLINE")
    }

    /** Valid only for our own outgoing request. */
    @Synchronized fun remoteResponse(id: String, accepted: Boolean) {
        val c = contact(id) ?: return
        if (c.state == "PENDING" && c.direction == "OUT") setState(id, if (accepted) "ACCEPTED" else "DECLINED")
    }

    /** Remembers what the contact was (usually ACCEPTED) so Unblock can put them straight back. */
    @Synchronized fun block(id: String) {
        val c = contact(id) ?: return
        writableDatabase.delete("ops", "peer_id=?", arrayOf(id))
        if (c.state != "BLOCKED") writableDatabase.update("contacts", ContentValues().apply { put("blocked_from", c.state) }, "peer_id=?", arrayOf(id))
        setState(id, "BLOCKED")
    }

    /** Back to what they were before the block: a former contact is a contact again, with the chat intact and no new request. */
    @Synchronized fun unblock(id: String): Boolean {
        if (contact(id)?.state != "BLOCKED") return false
        val before = query("SELECT blocked_from FROM contacts WHERE peer_id=?", id) { it.getString(0) }.firstOrNull().orEmpty()
        setState(id, if (before == "ACCEPTED") "ACCEPTED" else "DECLINED")
        return before == "ACCEPTED"
    }

    /** Forget a contact for good: the person, the whole conversation, reactions, files listed, queued sends and call log. */
    @Synchronized fun removeContact(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM reactions WHERE message_id IN (SELECT id FROM messages WHERE peer_id=?)", arrayOf(id))
            db.execSQL("DELETE FROM message_seen WHERE message_id IN (SELECT id FROM messages WHERE peer_id=?)", arrayOf(id))
            db.delete("messages", "peer_id=?", arrayOf(id))
            db.delete("ops", "peer_id=?", arrayOf(id))
            db.delete("transfers", "peer_id=? OR chat=?", arrayOf(id, id))
            db.delete("calls", "peer_id=?", arrayOf(id))
            db.delete("contacts", "peer_id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changed()
    }

    fun rename(id: String, name: String) {
        val clean = cleanName(name)
        if (clean.isEmpty() || contact(id)?.name == clean) return
        writableDatabase.update("contacts", ContentValues().apply { put("name", clean) }, "peer_id=?", arrayOf(id))
        changed()
    }

    fun address(id: String, host: String, port: Int) {
        writableDatabase.update("contacts", ContentValues().apply { put("host", host); put("port", port) }, "peer_id=?", arrayOf(id))
    }

    // -- queue
    @Suppress("UNCHECKED_CAST")
    fun ops(id: String) = query("SELECT id, kind, data FROM ops WHERE peer_id=? ORDER BY id LIMIT 200", id) {
        Op(it.getLong(0), it.getString(1), Codec.decode(it.getBlob(2)) as Map<String, Any?>)
    }

    fun removeOp(rowId: Long) { writableDatabase.delete("ops", "id=?", arrayOf(rowId.toString())) }

    fun hasWork(id: String) = ops(id).isNotEmpty() || pending(id).isNotEmpty()
    fun peersWithOps() = query("SELECT DISTINCT peer_id FROM ops") { it.getString(0) }

    /** A group message counts as sent once no member still has it queued. */
    @Suppress("UNCHECKED_CAST")
    private fun queuedFor(mid: String, peer: String? = null) =
        query("SELECT id, peer_id, data FROM ops WHERE kind IN ('GROUP_MSG','MSG_EDIT')") {
            Triple(it.getLong(0), it.getString(1), (Codec.decode(it.getBlob(2)) as Map<String, Any?>)["mid"])
        }.filter { it.third == mid && (peer == null || it.second == peer) }

    fun groupDelivered(mid: String) { if (queuedFor(mid).isEmpty()) markSent(mid) }

    /** Who receives what happens in a chat. */
    fun targets(chat: String): List<String> = when {
        chat == SELF -> emptyList()
        chat.startsWith("g:") -> if (groups.joined(chat.drop(2))) groups.otherMembers(chat.drop(2)) else emptyList()
        else -> listOf(chat)
    }

    private fun fanOut(chat: String, kind: String, body: Map<String, Any?>) =
        targets(chat).forEach { enqueue(it, kind, body) }

    /** May this device's data reach us at all? */
    fun mayTalk(peer: String) = contact(peer)?.state == "ACCEPTED" ||
        contact(peer)?.state != "BLOCKED" && groups.joinedWith(peer).isNotEmpty()

    private fun chatOf(id: String) = query("SELECT peer_id FROM messages WHERE id=?", id) { it.getString(0) }.firstOrNull()

    /** May `sender` act in this chat? */
    private fun mayAct(sender: String, chat: String, permission: String? = null): Boolean {
        if (!chat.startsWith("g:")) return chat == sender && contact(sender)?.state == "ACCEPTED"
        val gid = chat.drop(2)
        val g = groups.state(gid) ?: return false
        return groups.joined(gid) && sender in g.members && (permission == null || g.can(sender, permission))
    }

    private fun idFromRef(ref: String) =
        if (ref.length < 34 || ref[32] != ':') null else if (ref.take(32) == myId) ref.substring(33) else ref

    // -- messages
    private fun messageRows(where: String, vararg args: String) =
        query("SELECT id, mine, body, state, created_at, reply_to, fwd, revision, deleted, pinned, " +
            "(SELECT GROUP_CONCAT(emoji, ' ') FROM reactions r WHERE r.message_id=messages.id) FROM messages $where", *args) {
            Message(it.getString(0), it.getInt(1) == 1, it.getString(2), it.getString(3), it.getLong(4),
                it.getString(5), it.getInt(6) == 1, it.getLong(7), it.getInt(8) != 0, it.getInt(9) == 1,
                it.getString(10)?.split(" ").orEmpty())
        }

    class Hit(val chat: String, val body: String, val time: Long, val mine: Boolean)
    /** Search every chat for a word. Deleted messages are skipped. */
    fun searchAll(text: String): List<Hit> = if (text.isBlank()) emptyList() else query(
        "SELECT peer_id, body, created_at, mine FROM messages WHERE deleted<2 AND body LIKE ? ESCAPE '\\' ORDER BY created_at DESC LIMIT 40",
        "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%") { Hit(it.getString(0), it.getString(1), it.getLong(2), it.getInt(3) == 1) }
    fun lastMessage(chat: String) = messageRows("WHERE peer_id=? AND deleted<2 ORDER BY created_at DESC, rowid DESC LIMIT 1", chat).firstOrNull()
    fun message(id: String) = messageRows("WHERE id=?", id).firstOrNull()
    /** The newest file, folder or voice note in a chat, for the chat list. */
    fun lastTransfer(chat: String) = transferRows("WHERE chat=? AND hidden=0 AND state NOT IN ('CANCELLED','REJECTED') ORDER BY created_at DESC LIMIT 1", chat).firstOrNull()

    fun messages(id: String) = messageRows("WHERE peer_id=? AND deleted<2 ORDER BY created_at DESC, rowid DESC LIMIT 500", id)
    fun pending(id: String) = messageRows("WHERE peer_id=? AND mine=1 AND state='PENDING' AND deleted=0 ORDER BY created_at, rowid LIMIT 200", id)

    private fun add(id: String, peer: String, mine: Boolean, body: String, state: String,
                    replyTo: String? = null, forwarded: Boolean = false, createdAt: Long? = null, alreadyRead: Boolean = false): Boolean {
        val row = writableDatabase.insertWithOnConflict("messages", null, ContentValues().apply {
            put("id", id); put("peer_id", peer); put("mine", if (mine) 1 else 0); put("body", body)
            put("state", state); put("read", if (mine || alreadyRead) 1 else 0); put("created_at", createdAt ?: System.currentTimeMillis())
            put("reply_to", replyTo); put("fwd", if (forwarded) 1 else 0)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        if (row == -1L) return false
        changed()
        return true
    }

    private fun validText(body: String) = body.isNotBlank() && body.codePointCount(0, body.length) <= 20000

    fun send(peer: String, text: String, replyTo: String? = null, forwarded: Boolean = false): Boolean {
        val body = text.trim()
        if (!validText(body)) return false
        val group = peer.startsWith("g:")
        val allowed = when {
            peer == SELF -> true
            group -> groups.maySend(peer.drop(2), body)
            else -> contact(peer)?.state == "ACCEPTED"
        }
        if (!allowed) return false
        val mid = UUID.randomUUID().toString().replace("-", "")
        val added = add(mid, peer, true, body, if (peer == SELF) "DELIVERED" else "PENDING", replyTo, forwarded)
        if (added && group) {
            val extra = buildMap<String, Any?> {
                replyTo?.let { put("reply_to", it) }
                if (forwarded) put("fwd", true)
            }
            fanOut(peer, "GROUP_MSG", mapOf<String, Any?>("gid" to peer.drop(2), "mid" to mid, "text" to body) + extra)
            groupDelivered(mid)   // a group with nobody else in it has nothing to wait for
        }
        return added
    }

    /** Ids are scoped by sender, as on Windows, so duplicates are ignored. */
    fun receive(peer: String, mid: String, text: String, replyTo: String?, forwarded: Boolean) =
        add("$peer:$mid", peer, false, text, "DELIVERED", replyTo, forwarded)

    fun receiveGroup(gid: String, from: String, mid: String, text: String, replyTo: String?, forwarded: Boolean) =
        add("$from:$mid", "g:$gid", false, text, "DELIVERED", replyTo, forwarded)

    /** An earlier group message handed over by the person who invited me. It keeps its original time and is not counted as unread. */
    fun receiveBackfill(gid: String, from: String, mid: String, text: String, ts: Long) {
        if (from == myId || !validText(text)) return
        add("$from:$mid", "g:$gid", false, text, "DELIVERED", createdAt = ts.coerceIn(0L, System.currentTimeMillis()), alreadyRead = true)
    }

    fun publicKey(id: String) = query("SELECT public_key FROM contacts WHERE peer_id=?", id) { it.getBlob(0) }.firstOrNull()

    // -- references are "<author id>:<message id>", as on Windows
    fun ref(myId: String, m: Message) = if (m.mine) "$myId:${m.id}" else m.id

    /** The local id for a reference, but only if that message is in this chat. */
    fun localId(myId: String, peer: String, ref: String?): String? {
        if (ref == null || ref.length < 34 || ref[32] != ':') return null
        val id = if (ref.take(32) == myId) ref.substring(33) else ref
        return query("SELECT id FROM messages WHERE id=? AND peer_id=? AND deleted=0", id, peer) { it.getString(0) }.firstOrNull()
    }

    private fun updateMessage(id: String, values: ContentValues) {
        writableDatabase.update("messages", values, "id=?", arrayOf(id))
        changed()
    }

    @Synchronized fun edit(peer: String, id: String, text: String) {
        val m = message(id) ?: return
        val body = text.trim()
        if (!m.mine || m.deleted || !validText(body) || body == m.body) return
        updateMessage(id, ContentValues().apply { put("body", body); put("revision", m.revision + 1) })
        // An unsent private message simply goes out with the new text. Group edits queue behind the original.
        if (peer.startsWith("g:") || peer != SELF && m.state != "PENDING")
            fanOut(peer, "MSG_EDIT", mapOf("mid" to id, "rev" to m.revision + 1, "text" to body))
    }

    /** deleted: 1 = shown as deleted, 2 = hidden here only. */
    @Synchronized fun delete(peer: String, id: String, everyone: Boolean) {
        val m = message(id) ?: return
        val group = peer.startsWith("g:")
        val moderating = everyone && group && !m.mine &&
            groups.state(peer.drop(2))?.mayModerate(myId, id.substringBefore(':')) == true
        val shared = everyone && m.mine && peer != SELF && (group || m.state != "PENDING")
        val ref = ref(myId, m)
        if (shared && group) for (member in targets(peer)) {
            // Members who never received it just have it taken out of the queue.
            val waiting = queuedFor(id, member)
            if (waiting.isNotEmpty()) waiting.forEach { removeOp(it.first) }
            else enqueue(member, "MSG_DELETE", mapOf("mid" to id))
        }
        if (!shared && everyone && moderating) fanOut(peer, "MOD_DELETE", mapOf("gid" to peer.drop(2), "ref" to ref))
        updateMessage(id, ContentValues().apply { put("body", ""); put("deleted", if (shared || moderating) 1 else 2); put("pinned", 0) })
        writableDatabase.delete("reactions", "message_id=?", arrayOf(id))
        if (shared && !group) enqueue(peer, "MSG_DELETE", mapOf("mid" to id))
    }

    fun remoteEdit(peer: String, mid: String, revision: Long, text: String) {
        val m = message("$peer:$mid") ?: return
        if (m.mine || m.deleted || revision <= m.revision || !validText(text)) return
        if (!mayAct(peer, chatOf(m.id) ?: return)) return
        updateMessage(m.id, ContentValues().apply { put("body", text); put("revision", revision) })
    }

    fun remoteDelete(peer: String, mid: String) {
        val m = message("$peer:$mid") ?: return
        if (m.mine || m.deleted || !mayAct(peer, chatOf(m.id) ?: return)) return
        updateMessage(m.id, ContentValues().apply { put("body", ""); put("deleted", 1); put("pinned", 0) })
        writableDatabase.delete("reactions", "message_id=?", arrayOf(m.id))
    }

    private fun setReaction(id: String, reactor: String, emoji: String) {
        writableDatabase.insertWithOnConflict("reactions", null, ContentValues().apply {
            put("message_id", id); put("reactor", reactor); put("emoji", emoji)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** One reaction per person; choosing the same one again removes it. */
    @Synchronized fun react(myId: String, peer: String, id: String, emoji: String) {
        val m = message(id) ?: return
        if (m.deleted || m.mine && peer != SELF && m.state == "PENDING") return
        val old = query("SELECT emoji FROM reactions WHERE message_id=? AND reactor='me'", id) { it.getString(0) }.firstOrNull()
        if (old == emoji) writableDatabase.delete("reactions", "message_id=? AND reactor='me'", arrayOf(id))
        else setReaction(id, "me", emoji)
        val ref = ref(myId, m)
        if (old != null && old != emoji) fanOut(peer, "REACT", mapOf("ref" to ref, "emoji" to old, "on" to false))
        fanOut(peer, "REACT", mapOf("ref" to ref, "emoji" to emoji, "on" to (old != emoji)))
        changed()
    }

    fun myReaction(id: String): String? = query("SELECT emoji FROM reactions WHERE message_id=? AND reactor='me'", id) { it.getString(0) }.firstOrNull()

    /** Takes my reaction off a message, and tells the others. */
    @Synchronized fun unreact(myId: String, peer: String, id: String) {
        val m = message(id) ?: return
        val old = myReaction(id) ?: return
        writableDatabase.delete("reactions", "message_id=? AND reactor='me'", arrayOf(id))
        fanOut(peer, "REACT", mapOf("ref" to ref(myId, m), "emoji" to old, "on" to false))
        changed()
    }

    fun remoteReaction(myId: String, peer: String, ref: String, emoji: String, on: Boolean) {
        if (emoji.isEmpty() || emoji.codePointCount(0, emoji.length) > 8 || emoji.any { it.isISOControl() || it == ' ' }) return
        val id = idFromRef(ref) ?: return
        val m = message(id) ?: return
        if (m.deleted || !mayAct(peer, chatOf(id) ?: return)) return
        if (on) setReaction(id, peer, emoji)
        else writableDatabase.delete("reactions", "message_id=? AND reactor=? AND emoji=?", arrayOf(id, peer, emoji))
        changed()
    }

    private fun pinStamp(id: String) =
        query("SELECT pin_ts, pin_actor FROM messages WHERE id=?", id) { it.getLong(0) to it.getString(1) }.first()

    @Synchronized fun togglePin(myId: String, peer: String, id: String) {
        val m = message(id) ?: return
        if (m.deleted || m.mine && peer != SELF && m.state == "PENDING") return
        if (peer.startsWith("g:") && groups.state(peer.drop(2))?.can(myId, "PIN_MESSAGES") != true) return
        // Always newer than the state we have seen, even if this clock is behind.
        val at = maxOf(System.currentTimeMillis(), pinStamp(id).first + 1)
        updateMessage(id, ContentValues().apply { put("pinned", if (m.pinned) 0 else 1); put("pin_ts", at); put("pin_actor", myId) })
        fanOut(peer, "PIN", mapOf("ref" to ref(myId, m), "on" to !m.pinned, "at" to at))
    }

    @Synchronized fun remotePin(myId: String, peer: String, ref: String, on: Boolean, at: Long) {
        if (at <= 0 || at > System.currentTimeMillis() + 300_000) return
        val id = idFromRef(ref) ?: return
        val chat = chatOf(id) ?: return
        if (message(id)?.deleted != false || !mayAct(peer, chat, if (chat.startsWith("g:")) "PIN_MESSAGES" else null)) return
        val (ts, actor) = pinStamp(id)
        if (at < ts || at == ts && peer <= actor) return
        updateMessage(id, ContentValues().apply { put("pinned", if (on) 1 else 0); put("pin_ts", at); put("pin_actor", peer) })
    }

    fun profile(id: String, status: String, statusMessage: String, about: String) {
        writableDatabase.update("contacts", ContentValues().apply {
            put("status", cleanName(status)); put("status_message", cleanName(statusMessage)); put("about", about.take(500))
        }, "peer_id=?", arrayOf(id))
        changed()
    }

    private fun updateState(where: String, state: String, vararg args: String) {
        if (writableDatabase.update("messages", ContentValues().apply { put("state", state) }, where, args) > 0) changed()
    }

    fun markSent(mid: String) = updateState("id=? AND state='PENDING'", "SENT", mid)
    fun markDelivered(peer: String, mid: String) =
        updateState("id=? AND peer_id=? AND mine=1 AND state IN ('PENDING','SENT')", "DELIVERED", mid, peer)

    /** Marks the chat read and returns the ids that were unread, so a group can tell the authors they were seen. */
    fun markRead(peer: String): List<String> {
        val fresh = if (peer.startsWith("g:")) query("SELECT id FROM messages WHERE peer_id=? AND read=0 AND mine=0 AND deleted=0", peer) { it.getString(0) } else emptyList()
        val values = ContentValues().apply { put("read", 1) }
        if (writableDatabase.update("messages", values, "peer_id=? AND read=0", arrayOf(peer)) > 0) changed()
        return fresh
    }

    /** A member says they viewed messages of ours in a group. Accepted only from a current member, for our own live messages there. */
    @Synchronized fun groupSeen(from: String, gid: String, mids: List<*>) {
        val g = groups.state(gid) ?: return
        if (from == myId || from !in g.members || !groups.joined(gid)) return
        var n = 0
        for (mid in mids) {
            if (mid !is String || mid.isEmpty() || mid.length > 32 || ':' in mid) continue
            val ok = query("SELECT 1 FROM messages WHERE id=? AND peer_id=? AND mine=1 AND deleted=0", mid, "g:$gid") { 1 }.isNotEmpty()
            if (ok) { writableDatabase.execSQL("INSERT OR IGNORE INTO message_seen(message_id, peer_id, seen_at) VALUES(?,?,?)", arrayOf(mid, from, System.currentTimeMillis())); n++ }
        }
        if (n > 0) changed()
    }

    /** How many members have viewed each of our messages in a chat. */
    fun seenCounts(chat: String): Map<String, Int> =
        query("SELECT s.message_id, COUNT(*) FROM message_seen s JOIN messages m ON m.id=s.message_id WHERE m.peer_id=? GROUP BY s.message_id", chat) { it.getString(0) to it.getInt(1) }.toMap()

    // -- what the chess computer remembers (games/chess_learning.py)
    fun chessBias(pos: String): Map<String, Int> =
        query("SELECT move, weight FROM chess_learning WHERE pos=?", pos) { it.getString(0) to it.getInt(1) }.toMap()

    /** records: the computer's own moves as (position key, uci). Only decisive games teach anything. */
    fun chessLearn(records: List<Pair<String, String>>, playerOutcome: String) {
        if (records.isEmpty() || playerOutcome !in setOf("WIN", "LOSS")) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            records.forEachIndexed { index, (pos, uci) ->
                val delta = if (playerOutcome == "WIN") -maxOf(8, 48 - 4 * (records.size - 1 - index)) else 15
                // No UPSERT: Android 10 ships an older SQLite.
                db.execSQL("INSERT OR IGNORE INTO chess_learning(pos, move, weight) VALUES(?,?,0)", arrayOf<Any>(pos, uci))
                db.execSQL("UPDATE chess_learning SET weight=MAX(-250, MIN(150, weight + ?)) WHERE pos=? AND move=?",
                    arrayOf<Any>(delta, pos, uci))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun chessRating(): Double =
        query("SELECT value FROM chess_profile WHERE key='rating'") { it.getDouble(0) }.firstOrNull() ?: 800.0

    /** Elo-style update after a game against the computer; returns the new rating. */
    fun updateChessRating(engineRating: Int, playerOutcome: String, k: Double = 32.0): Double {
        val score = when (playerOutcome) { "WIN" -> 1.0; "DRAW" -> 0.5; else -> 0.0 }
        val rating = chessRating()
        val expected = 1.0 / (1.0 + Math.pow(10.0, (engineRating - rating) / 400.0))
        val updated = (rating + k * (score - expected)).coerceIn(300.0, 2000.0)
        writableDatabase.execSQL("INSERT OR REPLACE INTO chess_profile(key, value) VALUES('rating', ?)", arrayOf<Any>(updated))
        return updated
    }

    // -- calls
    class CallRow(val id: String, val peer: String, val name: String, val incoming: Boolean, val video: Boolean,
                  val started: Long, val duration: Long, val outcome: String)

    fun callKnown(id: String) = query("SELECT 1 FROM calls WHERE id=?", id) { it.getInt(0) }.isNotEmpty()

    fun addCall(id: String, peer: String, name: String, incoming: Boolean, video: Boolean) {
        writableDatabase.insertWithOnConflict("calls", null, ContentValues().apply {
            put("id", id); put("peer_id", peer); put("name", name); put("incoming", if (incoming) 1 else 0)
            put("video", if (video) 1 else 0); put("started", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        changed()
    }

    fun finishCall(id: String, seconds: Long, outcome: String) {
        writableDatabase.update("calls", ContentValues().apply { put("duration", seconds); put("outcome", outcome) }, "id=?", arrayOf(id))
        changed()
    }

    fun recentCalls(limit: Int = 20) = query("SELECT id, peer_id, name, incoming, video, started, duration, outcome FROM calls " +
        "ORDER BY started DESC LIMIT $limit") {
        CallRow(it.getString(0), it.getString(1), it.getString(2), it.getInt(3) == 1, it.getInt(4) == 1,
            it.getLong(5), it.getLong(6), it.getString(7))
    }

    fun moderate(sender: String, gid: String, ref: String) {
        val id = idFromRef(ref) ?: return
        val m = message(id) ?: return
        val author = if (m.mine) myId else id.substringBefore(':')
        if (m.deleted || chatOf(id) != "g:$gid" || groups.state(gid)?.mayModerate(sender, author) != true) return
        updateMessage(id, ContentValues().apply { put("body", ""); put("deleted", 1); put("pinned", 0) })
        writableDatabase.delete("reactions", "message_id=?", arrayOf(id))
    }

    // -- transfers
    private fun transferRows(where: String, vararg args: String) = query(
        "SELECT id, tid, peer_id, out, kind, name, state, size, files, dirs, source, saved, overwrite, error, created_at, chat, voice " +
            "FROM transfers $where", *args
    ) {
        Transfer(it.getString(0), it.getString(1), it.getString(2), it.getInt(3) == 1, it.getString(4), it.getString(5),
            it.getString(6), it.getLong(7), it.getLong(8), it.getLong(9), it.getString(10), it.getString(11),
            it.getInt(12) == 1, it.getString(13), it.getLong(14), it.getString(15), it.getInt(16) == 1)
    }

    fun transfer(id: String) = transferRows("WHERE id=?", id).firstOrNull()
    fun incoming(peer: String, tid: String) = transferRows("WHERE peer_id=? AND tid=? AND out=0", peer, tid).firstOrNull()
    fun outgoing(peer: String, tid: String) = transferRows("WHERE peer_id=? AND tid=? AND out=1", peer, tid).firstOrNull()
    fun chatTransfers(peer: String) = transferRows("WHERE chat=? AND hidden=0 ORDER BY created_at DESC LIMIT 200", peer)
    fun allTransfers(limit: Int = 100) = transferRows("WHERE hidden=0 ORDER BY created_at DESC LIMIT $limit")
    fun outgoingIn(state: String) = transferRows("WHERE out=1 AND state=? ORDER BY created_at", state)
    fun openTransfers() = transferRows("WHERE state NOT IN ('COMPLETED','CANCELLED','FAILED','REJECTED')")
    fun received(peer: String, name: String) = transferRows(
        "WHERE peer_id=? AND name=? AND out=0 AND kind='FILE' AND voice=0 AND state='COMPLETED' ORDER BY created_at DESC", peer, name)

    fun newTransfer(t: Transfer, mh: ByteArray? = null) {
        writableDatabase.insert("transfers", null, ContentValues().apply {
            put("id", t.id); put("tid", t.tid); put("peer_id", t.peer); put("out", if (t.out) 1 else 0)
            put("kind", t.kind); put("name", t.name); put("state", t.state); put("size", t.size)
            put("files", t.files); put("dirs", t.dirs); put("source", t.source); put("created_at", t.time)
            put("overwrite", if (t.overwrite) 1 else 0); put("chat", t.chat.ifEmpty { t.peer }); put("voice", if (t.voice) 1 else 0); if (mh != null) put("mh", mh)
        })
        changed()
    }

    /** Column names are fixed by the callers in this app, never taken from the network. */
    fun updateTransfer(id: String, vararg values: Pair<String, Any?>) {
        writableDatabase.update("transfers", ContentValues().apply {
            for ((k, v) in values) when (v) {
                is String -> put(k, v)
                is Long -> put(k, v)
                is Boolean -> put(k, if (v) 1 else 0)
                is ByteArray -> put(k, v)
                null -> putNull(k)
                else -> error("unsupported value")
            }
        }, "id=?", arrayOf(id))
        changed()
    }

    fun blob(id: String, column: String): ByteArray? =
        query("SELECT $column FROM transfers WHERE id=?", id) { it.getBlob(0) }.firstOrNull()

    companion object {
        const val DB_VERSION = 10
        @Volatile private var instance: Store? = null
        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: open(context.applicationContext).also { instance = it }
        }

        /** A database that cannot be opened (a failed upgrade, a damaged file) is set aside as megalan.db.broken and
         *  replaced, so the app starts instead of closing every time until its data is cleared. */
        private fun open(context: Context): Store {
            try { return Store(context).also { it.writableDatabase } } catch (e: Exception) {
                android.util.Log.e("MegaLAN", "Database could not be opened", e)
                runCatching { java.io.File(context.filesDir, "crash.log").appendText("${System.currentTimeMillis()} database\n${android.util.Log.getStackTraceString(e)}\n") }
                val db = context.getDatabasePath("megalan.db")
                runCatching { java.io.File(db.path + ".broken").delete(); db.renameTo(java.io.File(db.path + ".broken")) }
                for (suffix in listOf("-wal", "-shm", "-journal")) runCatching { java.io.File(db.path + suffix).delete() }
                return Store(context).also { it.writableDatabase }
            }
        }
    }
}
