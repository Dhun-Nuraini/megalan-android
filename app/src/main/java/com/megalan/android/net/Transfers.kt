package com.megalan.android.net

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.megalan.android.Store
import com.megalan.android.SELF
import com.megalan.android.Transfer
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class Progress(val done: Long, val total: Long, val bytesPerSecond: Long)

object TransferProgress { val all = MutableStateFlow<Map<String, Progress>>(emptyMap()) }

private const val MAX_ACTIVE = 3
private const val SPACE_MARGIN = 50L * 1024 * 1024

/** Port of transfers/transfer_manager.py. Public methods are safe to call from any thread. */
class Transfers internal constructor(
    private val context: Context,
    private val store: Store,
    private val scope: CoroutineScope,
    private val channel: (String) -> Channel?,
    private val reconnect: (String) -> Unit,
    private val notify: (String, String, String?) -> Unit,
    private val busy: (Boolean) -> Unit,
) {
    private class Out(val entries: List<Entry>) {
        val total = entries.sumOf { maxOf(it.size, 0L) }
        @Volatile var sent = 0L
        @Volatile var acked = 0L
        @Volatile var cancelled = false
    }

    private class In(val entries: List<Entry>, val dir: File, val k0: Int, val n0: Long) {
        var k = k0
        var off = n0
        var file: FileOutputStream? = null
        var unacked = 0
        var finishing = false
        val done get() = entries.take(k).sumOf { it.size } + off
    }

    private val outs = ConcurrentHashMap<String, Out>()
    private val ins = HashMap<String, In>()                       // guarded by this
    private val pages = HashMap<String, Pair<Long, HashMap<Long, List<Any?>>>>()
    private val working = ConcurrentHashMap.newKeySet<String>()   // preparing or offering
    private val questions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val marks = ConcurrentHashMap<String, Pair<Long, Long>>()

    fun start() {
        // Anything that was moving when the app stopped resumes from what is on disk.
        for (t in store.openTransfers()) when {
            t.state == "PAUSED" || t.state == "CONFLICT" -> {}
            t.out && t.state in setOf("QUEUED", "SCANNING", "CHECKING") -> set(t.id, "QUEUED")
            t.out -> set(t.id, "RETRYING")
            t.state == "PREPARING" -> set(t.id, "FAILED", "Interrupted while receiving the file list")
            else -> set(t.id, "RETRYING")
        }
        scope.launch {
            while (isActive) {
                delay(3_000)
                for (t in store.outgoingIn("RETRYING")) {
                    if (channel(t.peer) == null) reconnect(t.peer) else offer(t.id)
                }
                pump()
            }
        }
    }

    @Synchronized fun stop() {
        outs.values.forEach { it.cancelled = true }
        ins.values.forEach { runCatching { it.file?.close() } }
        ins.clear()
        TransferProgress.all.value = emptyMap()
        busy(false)
    }

    private fun set(id: String, state: String, error: String = "") {
        store.updateTransfer(id, "state" to state, "error" to error)
        if (state !in setOf("SENDING", "RECEIVING", "PAUSED")) TransferProgress.all.update { it - id }
        busy(outs.isNotEmpty() || synchronized(this) { ins.isNotEmpty() })
    }

    private fun progress(id: String, done: Long, total: Long) {
        val now = System.currentTimeMillis()
        val mark = marks.getOrPut(id) { now to done }
        val previous = TransferProgress.all.value[id]
        if (previous != null && now - mark.first < 500 && done < total) return
        val speed = if (now > mark.first) (done - mark.second) * 1000 / (now - mark.first) else 0L
        marks[id] = now to done
        TransferProgress.all.update { it + (id to Progress(done, total, maxOf(speed, 0))) }
        busy(true)
    }

    private fun tell(peer: String, type: String, body: Map<String, Any?>) {
        val ch = channel(peer)
        if (ch != null) ch.post(type, body) else store.enqueue(peer, type, body)
    }

    // -- user actions
    fun send(chat: String, uris: List<Uri>, folder: Boolean) {
        scope.launch {
            val group = chat.startsWith("g:")
            // A group file is one transfer to each member.
            val targets = if (!group) listOf(chat) else
                if (store.groups.state(chat.drop(2))?.can(store.myId, "SEND_FILES") == true) store.targets(chat) else emptyList()
            for (uri in uris) runCatching {
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }     // not every source allows keeping access
                val name = Manifest.sanitize(displayName(uri, folder))
                val check = !folder && !group
                for (peer in targets) {
                    val tid = Protocol.randomBytes(16).hex()
                    store.newTransfer(Transfer(tid, tid, peer, true, if (folder) "FOLDER" else "FILE", name,
                        if (check) "CHECKING" else "QUEUED", 0, 0, 0, uri.toString(), "", false, "",
                        System.currentTimeMillis(), chat))
                    if (check) checkName(tid)
                }
            }.onFailure { LanState.status.value = "Could not add the file: ${it.message}" }
            pump()
        }
    }

    /** Sends a recorded note (already a valid WAV in app storage). */
    fun sendVoice(chat: String, file: File) {
        scope.launch {
            try { Voice.validate(file) } catch (e: Exception) {
                LanState.status.value = "Voice note: ${e.message}"; return@launch
            }
            val uri = Uri.fromFile(file).toString()
            val now = System.currentTimeMillis()
            if (chat == SELF) {
                val id = Protocol.randomBytes(16).hex()
                store.newTransfer(Transfer(id, id, SELF, true, "FILE", file.name, "COMPLETED", file.length(), 1, 0, uri, uri,
                    false, "", now, SELF, true))
                return@launch
            }
            val group = chat.startsWith("g:")
            val targets = if (!group) listOf(chat) else
                if (store.groups.state(chat.drop(2))?.can(store.myId, "SEND_VOICE_NOTES") == true) store.targets(chat) else emptyList()
            if (targets.isEmpty()) { LanState.status.value = "You cannot send voice notes here"; return@launch }
            for (peer in targets) {
                val tid = Protocol.randomBytes(16).hex()
                store.newTransfer(Transfer(tid, tid, peer, true, "FILE", file.name, "QUEUED", 0, 0, 0, uri, "", false, "", now, chat, true))
            }
            pump()
        }
    }

    /** Sends a photo or video taken inside the app (already a file in app storage). */
    fun sendCaptured(chat: String, file: File) {
        scope.launch {
            val uri = Uri.fromFile(file).toString()
            val now = System.currentTimeMillis()
            if (chat == SELF) {
                val id = Protocol.randomBytes(16).hex()
                store.newTransfer(Transfer(id, id, SELF, true, "FILE", file.name, "COMPLETED", file.length(), 1, 0, uri, uri, false, "", now, SELF))
                return@launch
            }
            val group = chat.startsWith("g:")
            val targets = if (!group) listOf(chat) else
                if (store.groups.state(chat.drop(2))?.can(store.myId, "SEND_FILES") == true) store.targets(chat) else emptyList()
            if (targets.isEmpty()) { LanState.status.value = "You cannot send files here"; return@launch }
            for (peer in targets) {
                val tid = Protocol.randomBytes(16).hex()
                store.newTransfer(Transfer(tid, tid, peer, true, "FILE", file.name, "QUEUED", 0, 0, 0, uri, "", false, "", now, chat))
            }
            pump()
        }
    }

    /** Asks the PC whether it already has this file from us (Rename / Keep both / Replace). */
    private suspend fun checkName(id: String) {
        val t = store.transfer(id) ?: return
        val ch = channel(t.peer)
        var exists = false
        if (ch != null) {
            val qid = Protocol.randomBytes(16).hex()
            val answer = CompletableDeferred<Boolean>()
            questions[qid] = answer
            ch.post("FT_EXISTS", mapOf("tid" to qid, "name" to t.name))
            exists = withTimeoutOrNull(4_000) { answer.await() } == true
            questions.remove(qid)
        }
        if (store.transfer(id)?.state == "CHECKING") set(id, if (exists) "CONFLICT" else "QUEUED")
        pump()
    }

    fun keepBoth(id: String) = scope.launch { resolve(id, false) }
    fun overwrite(id: String) = scope.launch { resolve(id, true) }

    private fun resolve(id: String, overwrite: Boolean) {
        if (store.transfer(id)?.state != "CONFLICT") return
        store.updateTransfer(id, "overwrite" to overwrite)
        set(id, "QUEUED")
        pump()
    }

    /** Works while the file is uploading. */
    fun rename(id: String, newName: String) = scope.launch {
        val t = store.transfer(id) ?: return@launch
        val name = Manifest.sanitize(newName)
        if (!t.out || t.finished || name == t.name) return@launch
        store.updateTransfer(id, "name" to name, "overwrite" to false)
        if (store.blob(id, "manifest") != null) tell(t.peer, "FT_RENAME", mapOf("tid" to t.tid, "name" to name, "ow" to false))
        if (t.state == "CONFLICT") { set(id, "CHECKING"); checkName(id) }
    }

    fun pause(id: String) = scope.launch {
        val t = store.transfer(id) ?: return@launch
        if (!t.out || t.state !in setOf("SENDING", "QUEUED")) return@launch
        set(id, "PAUSED")
        if (t.state == "SENDING") tell(t.peer, "FT_PAUSE", mapOf("tid" to t.tid))
    }

    fun resume(id: String) = scope.launch {
        val t = store.transfer(id) ?: return@launch
        if (t.state != "PAUSED") return@launch
        when {
            outs.containsKey(id) -> { set(id, "SENDING"); tell(t.peer, "FT_RESUME", mapOf("tid" to t.tid)) }
            store.blob(id, "manifest") != null -> set(id, "RETRYING")
            else -> set(id, "QUEUED")
        }
        pump()
    }

    fun cancel(id: String) = scope.launch { cancelNow(id) }

    private fun cancelNow(id: String) {
        val t = store.transfer(id) ?: return
        if (t.finished) return
        outs.remove(id)?.cancelled = true
        discard(id, t.tid)
        set(id, "CANCELLED")
        tell(t.peer, "FT_CANCEL", mapOf("tid" to t.tid, "reason" to "cancelled by the other side"))
        pump()
    }

    /** Removes the card here, and on the PC for files we sent. Saved files are never deleted. */
    fun remove(id: String) = scope.launch {
        cancelNow(id)
        val t = store.transfer(id) ?: return@launch
        if (t.out) tell(t.peer, "FT_RETRACT", mapOf("tid" to t.tid))
        store.updateTransfer(id, "hidden" to true)
    }

    fun retry(id: String) = scope.launch {
        val t = store.transfer(id) ?: return@launch
        if (!t.out || t.state != "FAILED" && t.state != "CANCELLED") return@launch
        store.updateTransfer(id, "hidden" to true)
        val tid = Protocol.randomBytes(16).hex()
        store.newTransfer(t.copy(id = tid, tid = tid, state = "QUEUED", error = "", time = System.currentTimeMillis()))
        pump()
    }

    // -- sending
    @Synchronized private fun pump() {
        // Paused transfers do not hold one of the three slots.
        val active = listOf("SCANNING", "WAITING", "SENDING", "VERIFYING").sumOf { store.outgoingIn(it).size }
        for (t in store.outgoingIn("QUEUED").take(maxOf(MAX_ACTIVE - active, 0))) {
            if (!working.add(t.id)) continue
            set(t.id, "SCANNING")
            scope.launch { prepare(t.id) }
        }
    }

    private fun prepare(id: String) {
        try {
            val t = store.transfer(id) ?: return
            val entries = ArrayList<Entry>(); val sources = ArrayList<String>()
            fun stillWanted() = scope.isActive && store.transfer(id)?.state == "SCANNING"
            fun addFile(path: String, uri: Uri) {
                if (!stillWanted()) throw CancellationException()
                val (size, hash) = digest(uri)
                entries.add(Entry(path, size, hash)); sources.add(uri.toString())
            }
            val root = Uri.parse(t.source)
            if (t.kind == "FILE") addFile(t.name, root)
            else walk(root, DocumentsContract.getTreeDocumentId(root), "") { path, uri ->
                if (entries.size >= Manifest.MAX_ENTRIES) error("Too many files (the limit is ${Manifest.MAX_ENTRIES})")
                if (uri == null) entries.add(Entry(path, -1, Manifest.ZERO)) else addFile(path, uri)
            }
            val files = entries.filter { !it.isDir }
            Manifest.validate(t.kind, entries, files.sumOf { it.size }, files.size.toLong(), (entries.size - files.size).toLong())
            store.updateTransfer(id,
                "manifest" to Codec.encode(entries.map { listOf(it.path, it.size, it.hash) }),
                "sources" to Codec.encode(sources), "mh" to Manifest.hash(entries),
                "size" to files.sumOf { it.size }, "files" to files.size.toLong(), "dirs" to (entries.size - files.size).toLong())
            if (stillWanted()) set(id, "RETRYING")
        } catch (e: CancellationException) {
            return
        } catch (e: Exception) {
            set(id, "FAILED", e.message ?: "The file could not be read")
        } finally {
            working.remove(id)
        }
        offer(id)
    }

    private fun storedEntries(id: String): List<Entry> =
        (Codec.decode(store.blob(id, "manifest")!!) as List<*>).map {
            val row = it as List<*>
            Entry(row[0] as String, row[1] as Long, row[2] as ByteArray)
        }

    private fun offer(id: String) {
        if (!working.add(id)) return
        try {
            val t = store.transfer(id) ?: return
            if (t.state != "RETRYING") return
            val ch = channel(t.peer) ?: return reconnect(t.peer)
            val entries = storedEntries(id)
            val pageCount = Manifest.pages(entries.size)
            set(id, "WAITING")   // before sending: the PC may accept immediately
            ch.send("FT_OFFER", buildMap<String, Any?> {
                put("tid", t.tid); put("kind", t.kind); put("name", t.name); put("size", t.size)
                put("files", t.files); put("dirs", t.dirs); put("pages", pageCount.toLong())
                put("mh", store.blob(id, "mh")!!); put("ow", t.overwrite)
                if (t.voice) put("voice", true)
                if (t.chat.startsWith("g:")) put("gid", t.chat.drop(2))
            })
            entries.chunked(Manifest.PAGE).forEachIndexed { i, page ->
                ch.send("FT_MANIFEST", mapOf("tid" to t.tid, "page" to i.toLong(), "entries" to page.map(Manifest::wire)))
            }
        } catch (e: Exception) {
            set(id, "RETRYING", "Connection lost")
        } finally {
            working.remove(id)
        }
    }

    private fun onAccept(peer: String, b: Map<String, Any?>) {
        val t = store.outgoing(peer, b["tid"] as String) ?: return
        if (t.state != "WAITING" && t.state != "RETRYING") return
        val out = Out(storedEntries(t.id))
        if (outs.put(t.id, out)?.also { it.cancelled = true } != null) marks.remove(t.id)
        scope.launch { sendLoop(t.id, out, b["k"] as Long, b["n"] as Long, b["h"] as ByteArray) }
    }

    private suspend fun sendLoop(id: String, out: Out, k: Long, resumeAt: Long, hash: ByteArray) {
        try {
            val t = store.transfer(id) ?: return
            val files = out.entries.filter { !it.isDir }
            val sources = (Codec.decode(store.blob(id, "sources")!!) as List<*>).map { Uri.parse(it as String) }
            if (k < 0 || k > files.size || resumeAt < 0 || (k < files.size && resumeAt > files[k.toInt()].size) ||
                (k == files.size.toLong() && resumeAt != 0L)) return fail(id, "The other side sent an invalid resume request")
            var n = resumeAt
            if (n > 0 && !digest(sources[k.toInt()], n).second.contentEquals(hash)) n = 0
            out.sent = files.take(k.toInt()).sumOf { it.size } + n
            out.acked = out.sent
            val ch = channel(t.peer) ?: return lost(id, out)
            set(id, "SENDING")
            ch.send("FT_START", mapOf("tid" to t.tid, "k" to k, "n" to n))
            val buffer = ByteArray(Manifest.CHUNK)
            for (i in k.toInt() until files.size) {
                var off = if (i.toLong() == k) n else 0L
                val size = files[i].size
                open(sources[i]).use { input ->
                    skip(input, off)
                    do {
                        var waited = 0
                        while (store.transfer(id)?.state == "PAUSED" || out.sent - out.acked >= Manifest.WINDOW) {
                            if (out.cancelled) return
                            if (store.transfer(id)?.state != "PAUSED" && ++waited > 600) return lost(id, out)
                            delay(50)
                        }
                        if (out.cancelled) return
                        val want = minOf(Manifest.CHUNK.toLong(), size - off).toInt()
                        if (readFully(input, buffer, want) != want) return fail(id, "The file changed while it was being sent")
                        out.sent += want   // before sending, so a fast ACK or COMPLETE is not ignored
                        ch.send("FT_CHUNK", mapOf("tid" to t.tid, "k" to i.toLong(), "off" to off, "data" to buffer.copyOf(want)))
                        off += want
                    } while (off < size)
                }
            }
            if (!out.cancelled && outs[id] === out) set(id, "VERIFYING")
        } catch (e: java.io.FileNotFoundException) {
            fail(id, "The file is no longer available")
        } catch (e: SecurityException) {
            fail(id, "Permission to read the file was lost")
        } catch (e: Exception) {
            lost(id, out)
        }
    }

    private fun lost(id: String, out: Out) {
        if (outs.remove(id, out) && !out.cancelled) set(id, "RETRYING", "Connection lost")
    }

    private fun fail(id: String, why: String) {
        val t = store.transfer(id) ?: return
        if (t.finished) return
        outs.remove(id)?.cancelled = true
        discard(id, t.tid)
        set(id, "FAILED", why)
        if (!t.out) tell(t.peer, "FT_CANCEL", mapOf("tid" to t.tid, "reason" to "receiver error"))
        pump()
    }

    @Synchronized fun disconnected(peer: String) {
        for (t in store.openTransfers().filter { it.peer == peer }) {
            if (t.out) {
                outs.remove(t.id)?.cancelled = true
                if (t.state in setOf("WAITING", "SENDING", "VERIFYING")) set(t.id, "RETRYING", "Waiting for the PC")
            } else {
                val live = ins.remove(t.id)
                if (live?.finishing == true) continue
                runCatching { live?.file?.close() }
                pages.remove(t.id)
                if (t.state == "PREPARING") set(t.id, "FAILED", "Connection lost while receiving the file list")
                else if (!t.finished) set(t.id, "RETRYING", "Waiting for the PC")
            }
        }
    }

    // -- incoming messages
    internal fun handle(ch: Channel, env: Envelope) {
        val peer = ch.auth.peerId
        val b = env.body
        val tid = b["tid"] as String
        if (!store.mayTalk(peer)) return
        try {
            when (env.type) {
                "FT_OFFER" -> onOffer(ch, b)
                "FT_MANIFEST" -> onManifest(ch, b)
                "FT_ACCEPT" -> onAccept(peer, b)
                "FT_START" -> onStart(peer, b)
                "FT_CHUNK" -> onChunk(ch, b)
                "FT_ACK" -> onAck(peer, b)
                "FT_PAUSE", "FT_RESUME" -> onPause(peer, tid, env.type == "FT_PAUSE")
                "FT_CANCEL", "FT_REJECT" -> onCancel(peer, tid, env.type == "FT_REJECT", b["reason"] as? String)
                "FT_COMPLETE" -> onComplete(peer, b)
                "FT_RENAME" -> synchronized(this) {
                    val t = store.incoming(peer, tid)
                    if (t != null && !t.finished) store.updateTransfer(t.id, "name" to Manifest.sanitize(b["name"] as String),
                        "overwrite" to (b["ow"] == true && t.kind == "FILE"))
                }
                "FT_RETRACT" -> synchronized(this) {
                    store.incoming(peer, tid)?.let { t ->
                        if (!t.finished) { discard(t.id, tid); set(t.id, "CANCELLED", "Removed by the sender") }
                        store.updateTransfer(t.id, "hidden" to true)
                    }
                }
                "FT_EXISTS" -> {
                    // Only reveals files this contact sent us.
                    val has = existing(peer, Manifest.sanitize(b["name"] as String)) != null
                    ch.post("FT_EXISTS_REPLY", mapOf("tid" to tid, "exists" to has, "replaceable" to has))
                }
                "FT_EXISTS_REPLY" -> questions[tid]?.complete(b["exists"] == true)
            }
        } catch (e: Exception) {
            LanState.status.value = "Transfer error: ${e.message}"
        }
    }

    private fun onAck(peer: String, b: Map<String, Any?>) {
        val t = store.outgoing(peer, b["tid"] as String) ?: return
        val out = outs[t.id] ?: return
        val files = out.entries.filter { !it.isDir }
        val k = b["k"] as Long
        val off = b["off"] as Long
        if (k < 0 || k >= files.size || off < 0 || off > files[k.toInt()].size) return
        val total = files.take(k.toInt()).sumOf { it.size } + off
        if (total in out.acked..out.sent) { out.acked = total; progress(t.id, total, out.total) }
    }

    private fun onPause(peer: String, tid: String, pause: Boolean) {
        val t = store.outgoing(peer, tid) ?: return
        if (pause && t.state == "SENDING") set(t.id, "PAUSED")
        if (!pause && t.state == "PAUSED" && outs.containsKey(t.id)) set(t.id, "SENDING")
    }

    private fun onCancel(peer: String, tid: String, rejected: Boolean, reason: String?) {
        val t = store.outgoing(peer, tid) ?: store.incoming(peer, tid) ?: return
        if (t.finished) return
        outs.remove(t.id)?.cancelled = true
        discard(t.id, tid)
        val failed = reason in setOf("integrity check failed", "receiver error", "protocol error")
        set(t.id, if (rejected) "REJECTED" else if (failed) "FAILED" else "CANCELLED",
            reason ?: "Cancelled by the other side")
        pump()
    }

    private fun onComplete(peer: String, b: Map<String, Any?>) {
        val t = store.outgoing(peer, b["tid"] as String) ?: return
        if (t.finished) return
        val out = outs[t.id]
        if (b["ok"] != true) return fail(t.id, b["reason"] as? String ?: "The PC could not save the file")
        if (out != null && out.sent < out.total) return
        outs.remove(t.id)
        set(t.id, "COMPLETED")
        pump()
    }

    // -- receiving
    @Synchronized private fun onOffer(ch: Channel, b: Map<String, Any?>) {
        val peer = ch.auth.peerId
        val tid = b["tid"] as String
        if (!tid.matches(Regex("[0-9a-f]{32}"))) return
        fun reject(why: String) = ch.post("FT_REJECT", mapOf("tid" to tid, "reason" to why))
        val mh = b["mh"] as ByteArray
        val size = b["size"] as Long; val files = b["files"] as Long; val dirs = b["dirs"] as Long
        val pageCount = b["pages"] as Long; val kind = b["kind"] as String

        val old = store.incoming(peer, tid)
        if (old != null) {
            if (store.blob(old.id, "mh")?.contentEquals(mh) != true) return reject("transfer id conflict")
            when {
                old.state == "COMPLETED" -> ch.post("FT_COMPLETE", mapOf("tid" to tid, "ok" to true))
                old.finished -> ch.post("FT_CANCEL", mapOf("tid" to tid, "reason" to "transfer closed"))
                old.state == "PREPARING" -> pages[old.id] = pageCount to HashMap()
                else -> {
                    val live = ins.remove(old.id)
                    if (live?.finishing == true) return
                    runCatching { live?.file?.close() }
                    accept(ch, old.id)   // resume without asking again
                }
            }
            return
        }
        val gid = b["gid"] as? String
        val voice = b["voice"] == true
        if (voice && (kind != "FILE" || !(b["name"] as String).lowercase().endsWith(".wav") || size <= 0 || size > Voice.MAX_BYTES))
            return reject("invalid voice note")
        if (gid == null) {
            if (store.contact(peer)?.state != "ACCEPTED") return reject("not a contact")
        } else {
            val group = store.groups.state(gid)
            if (group == null || !store.groups.joined(gid) || !group.can(peer, if (voice) "SEND_VOICE_NOTES" else "SEND_FILES")) return reject("not allowed in this group")
        }
        if (kind != "FILE" && kind != "FOLDER" || size < 0 || files < 0 || dirs < 0 || files + dirs > Manifest.MAX_ENTRIES ||
            pageCount != Manifest.pages((files + dirs).toInt()).toLong() || mh.size != 32) return reject("invalid offer")
        val id = "$peer:$tid"
        val name = Manifest.sanitize(b["name"] as String)
        store.newTransfer(Transfer(id, tid, peer, false, kind, name, "PREPARING", size, files, dirs, "", "",
            b["ow"] == true && kind == "FILE", "", System.currentTimeMillis(), gid?.let { "g:$it" } ?: peer, voice), mh)
        pages[id] = pageCount to HashMap()
        if (pageCount == 0L) manifestComplete(ch, id, emptyList())
    }

    @Synchronized private fun onManifest(ch: Channel, b: Map<String, Any?>) {
        val t = store.incoming(ch.auth.peerId, b["tid"] as String) ?: return
        val (count, got) = pages[t.id] ?: return
        val page = b["page"] as Long
        if (page < 0 || page >= count || page in got) return
        got[page] = b["entries"] as List<*>
        if (got.size.toLong() == count) {
            pages.remove(t.id)
            manifestComplete(ch, t.id, (0 until count).flatMap { got.getValue(it) })
        }
    }

    private fun manifestComplete(ch: Channel, id: String, raw: List<Any?>) {
        val t = store.transfer(id) ?: return
        val entries: List<Entry>
        try {
            entries = raw.map(Manifest::parse)
            if (!Manifest.hash(entries).contentEquals(store.blob(id, "mh"))) throw ProtocolError("manifest hash mismatch")
            Manifest.validate(t.kind, entries, t.size, t.files, t.dirs)
        } catch (e: ProtocolError) {
            set(id, "REJECTED", "Rejected: ${e.message}")
            ch.post("FT_REJECT", mapOf("tid" to t.tid, "reason" to "invalid file list"))
            return
        }
        store.updateTransfer(id, "manifest" to Codec.encode(entries.map { listOf(it.path, it.size, it.hash) }))
        accept(ch, id)
    }

    private fun partial(tid: String) = File(context.filesDir, "partial/$tid")

    private fun accept(ch: Channel, id: String) {
        val t = store.transfer(id) ?: return
        val entries = storedEntries(id).toList()
        val files = entries.filter { !it.isDir }
        val dir = partial(t.tid).apply { mkdirs() }
        var k = 0
        while (k < files.size && File(dir, "$k.ok").let { it.exists() && it.length() == files[k].size }) k++
        val part = File(dir, "$k.part")
        val n = if (k < files.size && part.exists()) minOf(part.length(), files[k].size) else 0L
        val hash = if (n > 0) digest(part.inputStream(), n).second else ByteArray(0)
        val remaining = t.size - files.take(k).sumOf { it.size } - n
        // Saving copies from private storage to Downloads, so both need room for a moment.
        if (StatFs(context.filesDir.path).availableBytes < remaining + t.size + SPACE_MARGIN) {
            set(id, "REJECTED", "Not enough free space")
            discard(id, t.tid)
            ch.post("FT_REJECT", mapOf("tid" to t.tid, "reason" to "not enough disk space"))
            return
        }
        ins[id] = In(files, dir, k, n)
        set(id, "RECEIVING")
        ch.post("FT_ACCEPT", mapOf("tid" to t.tid, "k" to k.toLong(), "n" to n, "h" to hash))
    }

    @Synchronized private fun onStart(peer: String, b: Map<String, Any?>) {
        val t = store.incoming(peer, b["tid"] as String) ?: return
        val live = ins[t.id] ?: return
        if (live.file != null || live.finishing) return
        val k = b["k"] as Long
        val n = b["n"] as Long
        if (k != live.k0.toLong() || n < 0 || n > live.n0) return fail(t.id, "Unexpected start position")
        live.off = n
        if (live.k == live.entries.size) finish(t.id, live) else live.file = openPart(live, n)
    }

    private fun openPart(live: In, length: Long): FileOutputStream {
        val file = File(live.dir, "${live.k}.part")
        FileOutputStream(file, true).use { it.channel.truncate(length) }
        return FileOutputStream(file, true)
    }

    @Synchronized private fun onChunk(ch: Channel, b: Map<String, Any?>) {
        val t = store.incoming(ch.auth.peerId, b["tid"] as String) ?: return
        val live = ins[t.id] ?: return
        val file = live.file ?: return
        val entry = live.entries[live.k]
        val data = b["data"] as ByteArray
        if (b["k"] as Long != live.k.toLong() || b["off"] as Long != live.off || data.size > Manifest.CHUNK ||
            live.off + data.size > entry.size || (data.isEmpty() && entry.size != 0L)) return fail(t.id, "Out-of-order data")
        try {
            file.write(data)
            live.off += data.size
            live.unacked++
            progress(t.id, live.done, t.size)
            if (live.off < entry.size) {
                if (live.unacked >= 4) {
                    live.unacked = 0
                    ch.post("FT_ACK", mapOf("tid" to t.tid, "k" to live.k.toLong(), "off" to live.off))
                }
                return
            }
            file.fd.sync()
            file.close()
            live.file = null
            val part = File(live.dir, "${live.k}.part")
            if (!digest(part.inputStream()).second.contentEquals(entry.hash)) {
                part.delete()
                return fail(t.id, "Integrity check failed")
            }
            check(part.renameTo(File(live.dir, "${live.k}.ok"))) { "could not keep the file" }
            ch.post("FT_ACK", mapOf("tid" to t.tid, "k" to live.k.toLong(), "off" to entry.size))
            live.k++
            live.off = 0
            live.unacked = 0
            if (live.k < live.entries.size) live.file = openPart(live, 0) else finish(t.id, live)
        } catch (e: java.io.IOException) {
            fail(t.id, "The file could not be written")
        }
    }

    private fun finish(id: String, live: In) {
        live.finishing = true
        set(id, "VERIFYING")
        scope.launch {
            val t = store.transfer(id) ?: return@launch
            try {
                val saved = publish(t, live)
                synchronized(this@Transfers) {
                    store.updateTransfer(id, "saved" to saved)
                    ins.remove(id)
                    partial(t.tid).deleteRecursively()
                    set(id, "COMPLETED")
                    tell(t.peer, "FT_COMPLETE", mapOf("tid" to t.tid, "ok" to true))
                }
                notify(store.contact(t.peer)?.name ?: "MegaLAN", if (t.voice) "Voice message" else "${t.name} was downloaded", t.peer)
            } catch (e: Exception) {
                synchronized(this@Transfers) { fail(id, "The file could not be saved: ${e.message}") }
            }
        }
    }

    private fun existing(peer: String, name: String): Uri? =
        store.received(peer, name).map { Uri.parse(it.saved) }.firstOrNull { uri ->
            runCatching { context.contentResolver.openFileDescriptor(uri, "r")!!.close() }.isSuccess
        }

    /** Copies verified files into Downloads/MegaLAN/<contact>. Returns the saved file's address ("" for folders). */
    private fun publish(t: Transfer, live: In): String {
        if (t.voice) {   // voice notes stay private to the app and are played from there
            val source = File(live.dir, "0.ok")
            Voice.validate(source)
            val target = File(context.filesDir, "voice/in").apply { mkdirs() }.let { File(it, "${t.tid}.wav") }
            source.copyTo(target, overwrite = true)
            return Uri.fromFile(target).toString()
        }
        // Every chat and every group has its own folder, like on the PC: Downloads/MegaLAN/<person or group name>.
        val chatId = store.transfer(t.id)?.chat?.ifBlank { null } ?: t.chat
        val who = Manifest.sanitize(
            if (chatId.startsWith("g:")) store.groups.nameOf(chatId.drop(2), "").ifBlank { "Group ${chatId.drop(2).take(6)}" }
            else store.contact(t.peer)?.name ?: t.peer.take(8))
        var base = "${Environment.DIRECTORY_DOWNLOADS}/MegaLAN/$who"
        val name = store.transfer(t.id)?.name ?: t.name
        if (t.kind == "FILE") {
            val source = File(live.dir, "0.ok")
            val replace = if (store.transfer(t.id)?.overwrite == true) existing(t.peer, name) else null
            if (replace != null) {
                context.contentResolver.openOutputStream(replace, "wt")!!.use { out -> source.inputStream().use { it.copyTo(out) } }
                return replace.toString()
            }
            return insert(source, base, name).toString()
        }
        // A short id keeps a second copy of a folder from merging into the first.
        base += "/$name (${t.tid.take(4)})"
        live.entries.forEachIndexed { i, e ->
            val parts = Manifest.components(e.path).map(Manifest::sanitize)
            val sub = parts.dropLast(1).joinToString("") { "/$it" }
            insert(File(live.dir, "$i.ok"), base + sub, parts.last())
        }
        return ""
    }

    private fun insert(source: File, folder: String, name: String): Uri {
        val resolver = context.contentResolver
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Downloads is not available")
        try {
            resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    @Synchronized private fun discard(id: String, tid: String) {
        ins.remove(id)?.let { runCatching { it.file?.close() } }
        pages.remove(id)
        if (tid.matches(Regex("[0-9a-f]{32}"))) partial(tid).deleteRecursively()
    }

    // -- reading what the user picked
    private fun open(uri: Uri): InputStream = context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()

    private fun digest(uri: Uri, limit: Long = Long.MAX_VALUE): Pair<Long, ByteArray> = digest(open(uri), limit)

    private fun digest(input: InputStream, limit: Long = Long.MAX_VALUE): Pair<Long, ByteArray> = input.use<InputStream, Pair<Long, ByteArray>> {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (total < limit) {
            val n = it.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
            if (n < 0) break
            sha.update(buffer, 0, n)
            total += n
        }
        total to sha.digest()
    }

    private fun skip(input: InputStream, count: Long) {
        val buffer = ByteArray(1 shl 16)
        var left = count
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            check(n >= 0) { "file is shorter than before" }
            left -= n
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, want: Int): Int {
        var got = 0
        while (got < want) {
            val n = input.read(buffer, got, want - got)
            if (n < 0) break
            got += n
        }
        return got
    }

    private fun displayName(uri: Uri, folder: Boolean): String {
        val target = if (folder) DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) else uri
        context.contentResolver.query(target, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return "file"
    }

    /** Calls found(path, uri) for every file, and found(path, null) for every folder. */
    private fun walk(tree: Uri, documentId: String, prefix: String, found: (String, Uri?) -> Unit) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        val rows = ArrayList<Triple<String, String, Boolean>>()
        context.contentResolver.query(children,
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
            null, null, null)?.use {
            while (it.moveToNext()) rows.add(Triple(it.getString(0), it.getString(1), it.getString(2) == Document.MIME_TYPE_DIR))
        } ?: error("The folder could not be read")
        for ((id, name, isDir) in rows.sortedBy { it.second.lowercase() }) {
            val path = prefix + Manifest.sanitize(name)
            if (isDir) { found(path, null); walk(tree, id, "$path/", found) }
            else found(path, DocumentsContract.buildDocumentUriUsingTree(tree, id))
        }
    }
}
