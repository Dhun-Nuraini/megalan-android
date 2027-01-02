package com.megalan.android.net

import android.content.Context
import com.megalan.android.Platforms
import com.megalan.android.Updates
import com.megalan.android.Message
import com.megalan.android.Store
import com.megalan.android.core.*
import com.megalan.android.Groups
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import java.util.concurrent.Semaphore

private const val MCAST = "239.255.77.76"
private const val DISCOVERY_PORT = 47600
private const val DEFAULT_TCP_PORT = 47601
private const val TIMEOUT_MS = 10_000
private const val IDLE_MS = 18_000
private const val PEER_TTL_MS = 60_000L

data class Peer(val id: String, val name: String, val host: String, val port: Int,
                val connected: Boolean = false, val safety: String = "", val lastSeen: Long = 0,
                val signPub: ByteArray? = null)

/** Who is typing now; each entry expires on its own. */
object Typing {
    val until = MutableStateFlow<Map<String, Long>>(emptyMap())
    fun set(id: String, on: Boolean) = until.update { if (on) it + (id to System.currentTimeMillis() + 6_000) else it - id }
}

/** Shared with the UI. */
object LanState {
    val peers = MutableStateFlow<Map<String, Peer>>(emptyMap())
    val status = MutableStateFlow("Stopped")
    /** This phone's address on the local network (what another device types to add it), empty when not on a network. */
    val address = MutableStateFlow("")
}

internal class Channel(val socket: Socket, val input: DataInputStream, val output: DataOutputStream, val auth: AuthResult) {
    private val seen = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Unit>?) = size > 1024
    }

    // The lock keeps the nonce counter and the bytes on the wire in the same order.
    @Synchronized fun send(type: String, body: Map<String, Any?> = emptyMap()) =
        output.writeFrame(auth.session.encrypt(Protocol.pack(type, body)))

    private val replies = LinkedBlockingQueue<Pair<String, Map<String, Any?>>>(2048)

    // The read loop must never block on a write, or two busy ends can stall each other.
    private val writer = thread(isDaemon = true) {
        try {
            while (true) { val (type, body) = replies.take(); send(type, body) }
        } catch (e: Exception) { close() }
    }

    /** Messages waiting to be written: a screen picture is skipped while the link is still busy with the last one. */
    val backlog get() = replies.size

    fun post(type: String, body: Map<String, Any?> = emptyMap()) {
        if (!replies.offer(type to body)) close()
    }

    fun receive(): Envelope {
        val env = Protocol.unpack(auth.session.decrypt(input.readFrame(Protocol.MAX_FRAME + 64)))
        if (env.type in Protocol.PRE_AUTH) throw ProtocolError("pre-auth message on secure channel")
        if (seen.put(env.id.hex(), Unit) != null) throw ProtocolError("duplicate message id")
        return env
    }

    fun close() { writer.interrupt(); runCatching { socket.close() } }
}

class Node(private val identity: Identity, private val name: String, private val store: Store,
           private val notify: (title: String, text: String, chat: String?) -> Unit,
           context: Context, busy: (Boolean) -> Unit, callHooks: CallHooks) {
    private val prefs = { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val appContext: Context = context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> android.util.Log.e("MegaLAN", "background task failed", e) })
    private val channels = ConcurrentHashMap<String, Channel>()
    private val handshakes = Semaphore(8)
    private val flushLocks = ConcurrentHashMap<String, Any>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private var server: ServerSocket? = null
    private var udp: MulticastSocket? = null
    private var tcpPort = 0
    val games = GameManager(scope, store, { channels[it] }, notify, { liveChannel(it) })

    init { store.myId = identity.peerId; store.changed(); Updates.init(context); Updates.send = { to, t, m -> channels[to]?.let { it.post(t, m); true } ?: false } }   // screens re-read once the id is known
    val remote: RemoteControl = RemoteControl(scope, { channels[it] }, { calls.active || groupCalls.active }, { liveChannel(it) })
    val calls: CallManager = CallManager(context, store, scope, { channels[it] }, callHooks, { Remote.state.value.peer != null || groupCalls.active },
        { prefs().getString("status", null) == "DO_NOT_DISTURB" }, { liveChannel(it) },
        { prefs().getBoolean("ring_forever", true) })
    val transfers = Transfers(context, store, scope, { channels[it] }, ::reconnect, notify, busy)
    val groupCalls: GroupCalls = GroupCalls(identity, store, scope, { channels[it] }, { liveChannel(it) }, callHooks,
        { calls.active || Remote.state.value.peer != null },
        { prefs().getString("status", null) == "DO_NOT_DISTURB" }, { name })

    private fun charging(): Boolean = runCatching {
        (appContext.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager).isCharging
    }.getOrDefault(true)

    internal val relay = Relay(identity, { name }, store, { channels }, { prefs().getBoolean("network_relay", true) },
        { prefs().getBoolean("network_relay", true) && prefs().getBoolean("relay_carry", true) && (!prefs().getBoolean("relay_charging", false) || charging()) },
        { prefs().getInt("relay_hops", 8).coerceIn(1, 8) },
        { src, mid, text -> if (store.receive(src, mid, text, null, false)) notify(store.contact(src)?.name ?: src.take(8), text.take(200), src) },
        { src, gid, mid, text -> receiveGroupText(src, gid, mid, text, null, false) })

    fun start() {
        val tcp = runCatching { ServerSocket(DEFAULT_TCP_PORT) }.getOrElse { ServerSocket(0) }
        server = tcp
        tcpPort = tcp.localPort
        val socket = MulticastSocket(null as SocketAddress?).apply {
            reuseAddress = true
            bind(InetSocketAddress(DISCOVERY_PORT))
            broadcast = true
        }
        udp = socket
        adapters().forEach { nic ->
            runCatching { socket.joinGroup(InetSocketAddress(MCAST, DISCOVERY_PORT), nic) }
        }
        scope.launch { acceptLoop(tcp) }
        scope.launch { receiveLoop(socket) }
        scope.launch { announceLoop() }
        scope.launch { keepaliveLoop() }
        scope.launch { relay.loop() }
        scope.launch { deliveryLoop() }
        scope.launch { backupLoop() }
        Platforms.init(appContext)
        LanState.status.value = "Listening"
        LanState.address.value = lanAddresses()
        transfers.start()
    }

    fun stop() {
        transfers.stop()
        remote.stopNow()
        calls.stopNow()
        groupCalls.stopNow()
        games.stopNow()
        scope.cancel()
        runCatching { server?.close() }
        udp?.close()
        channels.values.forEach { it.close() }
        channels.clear()
        LanState.peers.value = emptyMap()
        LanState.status.value = "Stopped"
        LanState.address.value = ""
    }

    /** Wi-Fi, hotspot or Ethernet addresses (never the mobile-data ones), at most two, joined with a dot. */
    private fun lanAddresses(): String = runCatching {
        adapters().filter { n -> listOf("rmnet", "ccmni", "tun", "ppp", "dummy").none { n.name.startsWith(it) } }
            .flatMap { n -> n.inetAddresses.toList().filter { it is Inet4Address && it.isSiteLocalAddress }.mapNotNull { it.hostAddress } }
            .distinct().take(2).joinToString(" · ")
    }.getOrDefault("")

    private fun adapters(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { nic ->
            nic.isUp && !nic.isLoopback && nic.inetAddresses.toList().any { it is Inet4Address }
        }
    }.getOrDefault(emptyList())

    // -- discovery
    private fun announce(targets: List<InetAddress>) {
        val socket = udp ?: return
        val packet = Announcements.build(identity, name, tcpPort)
        for (t in targets) runCatching { socket.send(DatagramPacket(packet, packet.size, t, DISCOVERY_PORT)) }
    }

    private suspend fun announceLoop() {
        var round = 0
        while (scope.isActive) {
            // Includes each adapter's own broadcast address, which also covers the phone's hotspot.
            LanState.address.value = lanAddresses()
            val broadcasts = adapters().flatMap { n -> n.interfaceAddresses.mapNotNull { it.broadcast } }
            announce(broadcasts + InetAddress.getByName(MCAST) + InetAddress.getByName("255.255.255.255"))
            val cutoff = System.currentTimeMillis() - PEER_TTL_MS
            LanState.peers.update { all -> all.filterValues { it.connected || it.lastSeen > cutoff } }
            // The PC uses these beacons to show presence, so match its 5 second interval.
            delay(if (++round < 3) 700L else (4_000L..6_000L).random())
        }
    }

    private fun receiveLoop(socket: MulticastSocket) {
        val buffer = ByteArray(Announcements.MAX_DATAGRAM + 1)
        while (scope.isActive) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val a = Announcements.parse(buffer.copyOf(packet.length))
                if (a.peerId == identity.peerId) continue
                val isNew = a.peerId !in LanState.peers.value
                val host = packet.address.hostAddress ?: continue
                remember(a.peerId, a.name, host, a.port, a.signPub)
                if (store.contact(a.peerId) != null) store.address(a.peerId, host, a.port)
                if (isNew) announce(listOf(packet.address))
            } catch (e: Exception) {
                if (socket.isClosed) return   // otherwise: a bad datagram, drop it
            }
        }
    }

    private fun remember(id: String, name: String, host: String, port: Int, signPub: ByteArray) =
        LanState.peers.update { all ->
            val old = all[id]
            all + (id to Peer(id, name, host, port, old?.connected ?: false, old?.safety ?: "",
                System.currentTimeMillis(), signPub))
        }

    // -- user actions (safe to call from the screen)
    fun requestContact(peer: Peer) {
        scope.launch {
            val key = peer.signPub ?: return@launch
            store.requestContact(peer.id, key, peer.name, peer.host, peer.port, name)
            flush(peer.id)
        }
    }

    fun respond(id: String, accept: Boolean) {
        scope.launch { store.respond(id, accept); flush(id) }
    }

    val myId get() = identity.peerId

    fun send(id: String, text: String, replyTo: Message? = null, forwarded: Boolean = false) {
        scope.launch {
            val ref = replyTo?.let { store.ref(myId, it) }
            if (store.send(id, text, ref, forwarded)) flushChat(id)
        }
    }

    fun edit(peer: String, id: String, text: String) { scope.launch { store.edit(peer, id, text); flushChat(peer) } }
    fun delete(peer: String, id: String, everyone: Boolean) { scope.launch { store.delete(peer, id, everyone); flushChat(peer) } }
    fun react(peer: String, id: String, emoji: String) { scope.launch { store.react(myId, peer, id, emoji); flushChat(peer) } }
    fun unreact(peer: String, id: String) { scope.launch { store.unreact(myId, peer, id); flushChat(peer) } }
    fun pin(peer: String, id: String) { scope.launch { store.togglePin(myId, peer, id); flushChat(peer) } }

    private fun flushChat(chat: String) = store.targets(chat).forEach { flush(it) }

    fun createGroup(name: String, makePublic: Boolean = false, openJoin: Boolean = false) { scope.launch { store.groups.create(identity, name, makePublic, openJoin) } }

    // ---- public groups: finding them, asking to join, answering
    private class Found(val gid: String, var name: String = "", var desc: String = "", var join: String = "APPROVAL", var count: Int = 0, var icon: ByteArray = ByteArray(0), val peers: MutableSet<String> = HashSet())
    private val found = LinkedHashMap<String, Found>()
    private var scanUntil = 0L
    val publicGroups = MutableStateFlow<List<Groups.Listing>>(emptyList())

    private fun publishFound() {
        publicGroups.value = synchronized(found) {
            found.values.filter { it.name.isNotEmpty() }.sortedBy { it.name.lowercase() }
                .map { Groups.Listing(it.gid, it.name, it.desc, it.join, it.count, it.icon, it.peers.toSet(), store.groups.hasMyRequest(it.gid)) }
        }
    }

    /** Asks everybody nearby (contact or not) which public groups they are in. Answers collect in [publicGroups]. */
    fun scanPublic() {
        synchronized(found) { found.clear() }
        publicGroups.value = emptyList()
        scanUntil = System.currentTimeMillis() + 8_000
        for (id in LanState.peers.value.keys.filter { it != myId }.take(60)) scope.launch {
            if (store.contact(id)?.state == "BLOCKED") return@launch
            sendWhenConnected(id, "PUBLIC_QUERY", emptyMap())
        }
    }

    private suspend fun sendWhenConnected(id: String, type: String, body: Map<String, Any?>) {
        reconnect(id)
        repeat(12) { channels[id]?.let { it.post(type, body); return }; delay(500) }
    }

    /** Joins an open public group at once, or sends a request an admin must accept. Goes to every member that listed the group. */
    fun requestJoin(gid: String) {
        val entry = synchronized(found) { found[gid] }
        if (entry == null) { toast("That group is no longer in the list. Search again."); return }
        val ts = System.currentTimeMillis()
        val sig = identity.sign(Group.joinRequestBytes(gid, name, ts))
        store.groups.addMyRequest(gid, name)
        val body = mapOf("gid" to gid, "name" to cleanName(name), "pub" to identity.signPublic, "ts" to ts, "sig" to sig)
        publishFound()
        for (p in entry.peers.toList()) scope.launch { sendWhenConnected(p, "GROUP_JOIN", body) }
    }

    private fun onPublicGroup(from: String, body: Map<String, Any?>) {
        if (System.currentTimeMillis() > scanUntil) return                    // answers nobody asked for are ignored
        val gid = body["gid"] as String
        val join = body["join"] as String
        if (join != "OPEN" && join != "APPROVAL") return
        if (store.groups.joined(gid)) return
        synchronized(found) {
            if (gid !in found && found.size >= 100) return
            val e = found.getOrPut(gid) { Found(gid) }
            e.name = cleanName(body["name"] as String); e.desc = (body["desc"] as? String).orEmpty().take(512); e.join = join
            e.count = (body["count"] as Long).coerceIn(0, 100000).toInt(); e.icon = body["icon"] as? ByteArray ?: ByteArray(0); e.peers.add(from)
        }
        publishFound()
    }

    private fun onGroupJoin(ch: Channel, body: Map<String, Any?>) {
        val gid = body["gid"] as String
        val name = body["name"] as String
        val pub = body["pub"] as ByteArray
        val ts = body["ts"] as Long
        val sig = body["sig"] as ByteArray
        val fwd = body["fwd"] == true
        val from = ch.auth.peerId
        val rid = Group.verifyJoinRequest(gid, name, pub, ts, sig) ?: return
        val g = store.groups.state(gid) ?: return
        if (!store.groups.joined(gid) || !g.isPublic || rid in g.members) return
        if (!fwd && rid != from) return                                          // a direct request must come from the one asking
        when {
            g.isOpen -> {
                if (fwd) return                                                  // an open group needs the newcomer's own signature over the current head
                scope.launch {
                    runCatching {
                        store.groups.history(gid).forEach { ch.send("GROUP_OP", mapOf("op" to it)) }
                        ch.send("GROUP_JOIN_OK", mapOf("gid" to gid, "seq" to g.seq))
                    }
                }
            }
            g.can(myId, "ADD_MEMBERS") -> {
                if (store.groups.addJoinRequest(gid, name, pub, ts, sig) != null)
                    notify(g.name, "${name.ifBlank { rid.take(8) }} asked to join this group. Open the group info to accept or decline.", "g:$gid")
            }
            !fwd -> for (admin in g.members.keys.filter { g.can(it, "ADD_MEMBERS") && it != myId }) channels[admin]?.post("GROUP_JOIN", body + ("fwd" to true))
        }
    }

    private fun onGroupJoinOk(ch: Channel, body: Map<String, Any?>) {
        val gid = body["gid"] as String
        val from = ch.auth.peerId
        val g = store.groups.state(gid) ?: return
        if (!store.groups.hasMyRequest(gid) || myId in g.members || from !in g.members || g.seq != body["seq"] || !g.isOpen) return
        val raw = store.groups.join(identity, gid, name) ?: return
        ch.post("GROUP_OP", mapOf("op" to raw))
        val now = store.groups.state(gid) ?: return
        for (m in now.members.keys.filter { it != myId && it != from }) { store.enqueue(m, "GROUP_OP", mapOf("op" to raw)); scope.launch { flush(m) } }
        publishFound()
    }

    /** Owner and admins: make the group public or private, and choose whether newcomers get in at once or need an answer. */
    fun setAccess(gid: String, makePublic: Boolean, openJoin: Boolean) {
        scope.launch {
            try {
                store.groups.change(identity, gid, "SET_ACCESS", mapOf("vis" to if (makePublic) "PUBLIC" else "PRIVATE", "join" to if (openJoin) "OPEN" else "APPROVAL")).forEach { flush(it) }
                if (!makePublic || openJoin) store.groups.joinRequests(gid).forEach { store.groups.dropJoinRequest(gid, it.peer) }
            } catch (e: GroupError) { toast(e.message ?: "Not allowed") }
        }
    }

    fun approveJoin(gid: String, peer: String) {
        scope.launch {
            val r = store.groups.joinRequests(gid).firstOrNull { it.peer == peer } ?: return@launch
            try {
                store.groups.change(identity, gid, "ADD", mapOf("member" to peer, "pub" to r.pub, "name" to r.name)).forEach { flush(it) }
                store.groups.dropJoinRequest(gid, peer)
            } catch (e: GroupError) { toast(e.message ?: "Not allowed"); return@launch }
            repeat(30) {
                if (store.ops(peer).none { it.kind == "GROUP_OP" }) return@launch
                reconnect(peer); flush(peer); delay(1_000)
            }
        }
    }

    fun rejectJoin(gid: String, peer: String) { store.groups.dropJoinRequest(gid, peer) }

    fun changeGroup(gid: String, kind: String, args: Map<String, Any?> = emptyMap()) {
        scope.launch {
            try { store.groups.change(identity, gid, kind, args).forEach { flush(it) } }
            catch (e: GroupError) { LanState.status.value = e.message ?: "Not allowed" }
        }
    }

    fun answerInvite(gid: String, accept: Boolean) {
        scope.launch { store.groups.respond(identity, gid, accept).forEach { flush(it) } }
    }

    private fun toast(text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { android.widget.Toast.makeText(appContext, text, android.widget.Toast.LENGTH_LONG).show() } }
    }

    /** Adds a contact to a group, tells the person what happened, and keeps trying to deliver the invitation. */
    fun addMember(gid: String, contactId: String, history: Int = 0) {
        scope.launch {
            val contact = store.contact(contactId)
            val who = contact?.name?.ifBlank { null } ?: contactId.take(8)
            val key = store.publicKey(contactId)
            if (key == null) { toast("Could not add $who: their key is missing. Remove and add the contact again."); return@launch }
            try {
                val targets = store.groups.change(identity, gid, "ADD", mapOf("member" to contactId, "pub" to key, "name" to contact?.name.orEmpty()))
                if (targets.isEmpty()) { toast("Could not add $who: this group's data could not be read."); return@launch }
                targets.forEach { flush(it) }
                // The invitation also lands in their private chat with us, so it is easy to find.
                val gname = store.groups.nameOf(gid, "")
                if (history != 0 && store.groups.state(gid)?.role(myId) in listOf("OWNER", "ADMIN")) {         // only the owner and admins may share earlier messages; the admin chose to share earlier messages: the last N (-1 = up to 1000), oldest first
                    val older = store.messages("g:$gid").filter { it.body.isNotBlank() }.take(if (history < 0) 1000 else minOf(history, 1000)).reversed()
                    for (m in older) {
                        val author = if (m.mine) myId else m.id.substringBefore(':')
                        val mid = if (m.mine) m.id else m.id.substringAfter(':')
                        if (author.length != 32 || mid.length > 32) continue
                        store.enqueue(contactId, "GROUP_BACKFILL", mapOf("gid" to gid, "from" to author, "mid" to mid, "text" to m.body.take(20000), "ts" to m.time))
                    }
                    flush(contactId)
                }
                if (store.send(contactId, "You are invited to join the group \u201c${gname.ifBlank { "new group" }}\u201d. Open Chats and accept the invitation.", null, false)) flushChat(contactId)
            } catch (e: GroupError) {
                toast("Could not add $who: ${e.message}"); return@launch
            } catch (e: Exception) {
                toast("Could not add $who"); return@launch
            }
            // The invitation is queued; push it until it has been sent (they may still be connecting).
            repeat(30) {
                if (store.ops(contactId).none { it.kind == "GROUP_OP" }) { toast("Invitation sent to $who"); return@launch }
                reconnect(contactId); flush(contactId); delay(1_000)
            }
            toast("$who is not reachable right now. The invitation will be sent as soon as they are online.")
        }
    }

    /** Never stored or queued: an offline contact just does not see it. */
    fun typing(id: String, on: Boolean) {
        scope.launch {
            val state = if (on) "typing" else "idle"
            val body = if (id.startsWith("g:")) mapOf("gid" to id.drop(2), "state" to state) else mapOf("state" to state)
            for (peer in store.targets(id))
                if (id.startsWith("g:") || store.contact(peer)?.state == "ACCEPTED") channels[peer]?.post("CHAT_STATE", body)
        }
    }

    /** Tell each author of the given group messages (ids are "<author>:<message id>") that we have viewed them. */
    fun sendSeen(gid: String, refs: List<String>) {
        scope.launch {
            val group = store.groups.state(gid) ?: return@launch
            if (!store.groups.joined(gid)) return@launch
            for ((author, list) in refs.filter { it.length > 33 && it[32] == ':' }.groupBy { it.substring(0, 32) }) {
                if (author == myId || author !in group.members) continue
                for (part in list.map { it.substring(33) }.chunked(50)) store.enqueue(author, "MSG_SEEN", mapOf("gid" to gid, "mids" to part))
                flush(author)
            }
        }
    }

    fun unblock(id: String) { scope.launch { if (store.unblock(id)) { reconnect(id); flush(id) } } }

    fun removeContact(id: String) {
        scope.launch { channels[id]?.close(); store.removeContact(id) }
    }

    fun block(id: String) {
        scope.launch { store.block(id); channels[id]?.close() }
    }

    // -- delivery
    private fun flush(id: String) {
        synchronized(flushLocks.getOrPut(id) { Any() }) {
            if (store.contact(id)?.state == "BLOCKED" || !store.hasWork(id)) return
            val ch = channels[id] ?: run {
                reconnect(id)
                for (op in store.ops(id)) {      // group messages: also through other devices
                    if (op.kind != "GROUP_MSG" || op.body["reply_to"] != null || op.body["fwd"] == true) break
                    if (!relay.sendGroup(id, op.body["mid"] as String, op.body["gid"] as String, op.body["text"] as String)) break
                    store.removeOp(op.rowId); store.groupDelivered(op.body["mid"] as String)
                }
                if (store.contact(id)?.state == "ACCEPTED") for (m in store.pending(id)) {      // no direct link: try through other people's devices (Extended reach)
                    if (m.replyTo != null || m.forwarded || !relay.sendText(id, m.id, m.body)) break
                    store.markSent(m.id)
                }
                return
            }
            runCatching {
                for (op in store.ops(id)) {
                    ch.send(op.kind, op.body)
                    store.removeOp(op.rowId)
                    if (op.kind == "GROUP_MSG") store.groupDelivered(op.body["mid"] as String)
                }
                if (store.contact(id)?.state == "ACCEPTED") {
                    for (m in store.pending(id)) {
                        val extra = buildMap<String, Any?> {
                            m.replyTo?.let { put("reply_to", it) }
                            if (m.forwarded) put("fwd", true)
                        }
                        ch.send("MSG", mapOf<String, Any?>("mid" to m.id, "text" to m.body) + extra)
                        store.markSent(m.id)   // handed to the channel; DELIVERED needs the PC's ACK
                    }
                }
            }.onFailure { ch.close() }
        }
    }

    /**
     * The open channel to a person, for starting something with them. If they are on the network but the link has dropped,
     * reconnect and wait a few seconds; if they are not on the network at all, answer null so nothing is sent.
     */
    /** Connected now, or visible on the network. Used to refuse a request to someone who is offline before anything is sent. */
    fun isOnline(id: String) = channels.containsKey(id) || LanState.peers.value[id] != null

    internal fun liveChannel(id: String): Channel? {
        channels[id]?.let { return it }
        if (LanState.peers.value[id] == null) return null
        repeat(3) {
            reconnect(id)
            repeat(20) { Thread.sleep(150); channels[id]?.let { return it } }
        }
        return null
    }

    private fun reconnect(id: String) {
        if (channels.containsKey(id) || connecting.contains(id)) return
        val live = LanState.peers.value[id]
        val saved = store.contact(id)   // group members need not be contacts
        val host = live?.host ?: saved?.host ?: return
        connect(host, live?.port ?: saved?.port ?: DEFAULT_TCP_PORT, id)
    }

    /** Writes the backup folder again shortly after something changed (at most every two minutes), and once at start-up. */
    private suspend fun backupLoop() {
        var saved = -1
        var lastTry = 0L
        while (scope.isActive) {
            delay(30_000)
            val seen = store.changes.value
            val now = System.currentTimeMillis()
            if (seen != saved && now - lastTry > 120_000 && com.megalan.android.Backup.enabled(appContext)) {
                lastTry = now
                if (com.megalan.android.Backup.run(appContext, store) == null) saved = seen
            }
        }
    }

    private suspend fun deliveryLoop() {
        while (scope.isActive) {
            delay(5_000)
            for (c in store.contacts()) {
                if (c.state == "BLOCKED") continue
                if (c.state == "ACCEPTED" && c.id in LanState.peers.value) reconnect(c.id)
                flush(c.id)
            }
            val contacts = store.contacts().map { it.id }.toSet()
            store.peersWithOps().filter { it !in contacts }.forEach { flush(it) }
        }
    }

    // -- connections
    fun connect(host: String, port: Int = DEFAULT_TCP_PORT, expected: String? = null) {
        if (expected != null && !connecting.add(expected)) return
        scope.launch {
            val socket = Socket()
            try {
                LanState.status.value = "Connecting to $host…"
                socket.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                socket.soTimeout = TIMEOUT_MS
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                val auth = Handshake.initiate(input, output, identity, name, expected)
                expected?.let { connecting.remove(it) }
                serve(Channel(socket, input, output, auth), port)
            } catch (e: Exception) {
                socket.close()
                LanState.status.value = "Could not connect: ${e.message}"
            } finally {
                expected?.let { connecting.remove(it) }
            }
        }
    }

    private fun acceptLoop(tcp: ServerSocket) {
        while (scope.isActive) {
            val socket = runCatching { tcp.accept() }.getOrNull() ?: if (tcp.isClosed) return else continue
            if (!handshakes.tryAcquire()) { socket.close(); continue }
            scope.launch {
                var held = true
                try {
                    socket.soTimeout = TIMEOUT_MS
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    val auth = Handshake.respond(input, output, identity, name)
                    handshakes.release(); held = false
                    serve(Channel(socket, input, output, auth), DEFAULT_TCP_PORT)
                } catch (e: Exception) {
                    socket.close()
                } finally {
                    if (held) handshakes.release()
                }
            }
        }
    }

    private fun serve(ch: Channel, port: Int) {
        val id = ch.auth.peerId
        if (id == identity.peerId || store.contact(id)?.state == "BLOCKED") { ch.close(); return }
        channels.put(id, ch)?.close()
        ch.socket.soTimeout = IDLE_MS
        val host = ch.socket.inetAddress.hostAddress.orEmpty()
        remember(id, ch.auth.name, host, LanState.peers.value[id]?.port ?: port, ch.auth.signPub)
        val safety = safetyNumber(identity.signPublic, ch.auth.signPub)
        LanState.peers.update { all -> all + (id to all.getValue(id).copy(connected = true, safety = safety)) }
        LanState.status.value = "Secure connection with ${ch.auth.name.ifBlank { id.take(8) }}"
        try {
            if (store.contact(id)?.state == "ACCEPTED") sendProfile(ch)
            // Off the read loop, so a large queue cannot stall incoming data.
            for (g in store.groups.joinedWith(id))   // compare histories so either side can catch up
                ch.post("GROUP_HAVE", mapOf("gid" to g.id, "seq" to g.group.seq))
            scope.launch { flush(id) }
            while (scope.isActive) {
                val env = ch.receive()
                if (env.type == "BYE" || store.contact(id)?.state == "BLOCKED") break
                handle(ch, env, port)
            }
        } catch (e: Exception) {
            // Timeout, closed socket or bad data all end the channel.
        } finally {
            ch.close()
            if (channels.remove(id, ch)) {
                LanState.peers.update { all -> all[id]?.let { all + (id to it.copy(connected = false)) } ?: all }
                transfers.disconnected(id)
                remote.disconnected(id)
                calls.disconnected(id)
                games.disconnected(id)
                LanState.status.value = "Disconnected from ${ch.auth.name.ifBlank { id.take(8) }}"
            }
        }
    }

    private fun sendProfile(ch: Channel) {
        val p = prefs()
        ch.post("PROFILE", mapOf("name" to name, "status" to (p.getString("status", null) ?: "AVAILABLE"),
            "status_message" to p.getString("status_message", "").orEmpty(), "about" to p.getString("about", "").orEmpty(),
            "plat" to "android", "vtcp" to true, "ver" to Updates.version().toLong()))
    }

    fun publishProfile() {
        scope.launch { for ((id, ch) in channels) if (store.contact(id)?.state == "ACCEPTED") sendProfile(ch) }
    }

    private fun handle(ch: Channel, env: Envelope, port: Int) {
        val id = ch.auth.peerId
        val body = env.body
        when (env.type) {
            "PING" -> ch.post("PONG")
            "CONTACT_REQUEST" -> {
                val from = (body["name"] as? String)?.ifBlank { null } ?: ch.auth.name.ifBlank { id.take(8) }
                val host = ch.socket.inetAddress.hostAddress.orEmpty()
                val known = LanState.peers.value[id]?.port ?: port
                if (store.incomingRequest(id, ch.auth.signPub, from, host, known))
                    notify(from, "wants to add you to their contacts", null)
                scope.launch { flush(id) }
            }
            "CONTACT_ACCEPT", "CONTACT_DECLINE" -> {
                store.remoteResponse(id, env.type == "CONTACT_ACCEPT")
                if (store.contact(id)?.state == "ACCEPTED") { sendProfile(ch); scope.launch { flush(id) } }
            }
            "MSG" -> {
                if (store.contact(id)?.state != "ACCEPTED") return
                val mid = body["mid"] as String
                val text = body["text"] as String
                val replyTo = store.localId(myId, id, body["reply_to"] as? String)?.let { body["reply_to"] as String }
                if (store.receive(id, mid, text, replyTo, body["fwd"] == true)) notify(store.contact(id)?.name ?: id.take(8), text.take(200), id)
                ch.post("MSG_ACK", mapOf("mid" to mid))   // also for duplicates
            }
            "MSG_ACK" -> store.markDelivered(id, body["mid"] as String)
            "PROFILE" -> if (store.contact(id)?.state == "ACCEPTED") {
                store.rename(id, body["name"] as String)
                Platforms.set(id, body["plat"] as? String, body["vtcp"] == true)
                (body["ver"] as? Long)?.let { if (Updates.seen(id, store.contact(id)?.name ?: id.take(8), it.toInt())) notify("Update available", "${store.contact(id)?.name ?: "A contact"} has a newer MegaLAN. Open Settings to get it", null) }
                store.profile(id, body["status"] as? String ?: "AVAILABLE", body["status_message"] as? String ?: "",
                    body["about"] as? String ?: "")
            }
            "GROUP_OP" -> onGroupOp(ch, body["op"] as ByteArray)
            "PUBLIC_QUERY" -> store.groups.myPublic().take(50).forEach { ch.post("PUBLIC_GROUP", it) }
            "PUBLIC_GROUP" -> onPublicGroup(id, body)
            "GROUP_JOIN" -> onGroupJoin(ch, body)
            "GROUP_JOIN_OK" -> onGroupJoinOk(ch, body)
            "GROUP_HAVE" -> {
                val gid = body["gid"] as String
                val group = store.groups.state(gid)
                val have = body["seq"] as Long
                if (group != null && id in group.members && group.seq > have)
                    store.groups.history(gid, have).forEach { ch.post("GROUP_OP", mapOf("op" to it)) }
            }
            "RELAY_PRESENCE" -> relay.onPresence(id, body)
            "UPDATE_REQ" -> scope.launch {
                val ok = runCatching { Updates.serve({ t, m -> ch.send(t, m) }, body["v"] as Long) }.getOrDefault(false)
                if (!ok) ch.post("UPDATE_NO", mapOf("v" to body["v"]))
            }
            "UPDATE_NO" -> Updates.refused(id)
            "UPDATE_CHUNK" -> Updates.onChunk(id, (body["v"] as Long).toInt(), body["off"] as Long, body["total"] as Long, body["data"] as ByteArray)
            "RELAY_MSG" -> relay.onMessage(id, body)
            "RELAY_ACK" -> relay.onAck(id, body)
            "GROUP_MSG" -> onGroupMessage(ch, body)
            "GROUP_BACKFILL" -> {      // earlier messages: only from the person who invited me, and only while I am in the group
                val gid = body["gid"] as String
                if (store.groups.inviter(gid) == id && store.groups.state(gid)?.members?.containsKey(myId) == true && store.groups.state(gid)?.role(id) in listOf("OWNER", "ADMIN"))
                    store.receiveBackfill(gid, body["from"] as String, body["mid"] as String, body["text"] as String, body["ts"] as Long)
            }
            "MSG_SEEN" -> store.groupSeen(id, body["gid"] as String, body["mids"] as List<*>)
            "MOD_DELETE" -> store.moderate(id, body["gid"] as String, body["ref"] as String)
            "MSG_EDIT", "MSG_DELETE", "REACT", "PIN", "CHAT_STATE" -> if (store.mayTalk(id)) when (env.type) {
                "MSG_EDIT" -> store.remoteEdit(id, body["mid"] as String, body["rev"] as Long, body["text"] as String)
                "MSG_DELETE" -> store.remoteDelete(id, body["mid"] as String)
                "REACT" -> store.remoteReaction(myId, id, body["ref"] as String, body["emoji"] as String, body["on"] as Boolean)
                "PIN" -> store.remotePin(myId, id, body["ref"] as String, body["on"] as Boolean, body["at"] as Long)
                else -> {
                    val gid = body["gid"] as? String
                    if (gid == null) Typing.set(id, body["state"] == "typing")
                    else if (store.groups.state(gid)?.members?.containsKey(id) == true)
                        Typing.set("g:$gid", body["state"] == "typing")
                }
            }
            "GAME_INVITE", "GAME_REPLY", "GAME_MOVE", "GAME_STATE", "GAME_END" -> games.handle(ch, env)
            else -> if (env.type.startsWith("FT_")) transfers.handle(ch, env)
            else if (env.type.startsWith("MEET_")) {
                if (store.contact(id)?.state == "ACCEPTED" || store.groups.joinedWith(id).isNotEmpty()) groupCalls.handle(ch, env)
            }
            else if (env.type.startsWith("RA_") || env.type.startsWith("CALL_")) {
                if (store.contact(id)?.state == "ACCEPTED") {
                    // A screen session belongs to remote control; everything else on a call id to the call manager.
                    if (env.type.startsWith("RA_") || (env.type != "CALL_INVITE" && !calls.owns(body["cid"]))) remote.handle(ch, env)
                    else calls.handle(ch, env)
                }
            }
            // Other features arrive in later stages.
        }
    }

    private fun onGroupOp(ch: Channel, raw: ByteArray) {
        val from = ch.auth.peerId
        val op = try { Group.parse(raw) } catch (e: GroupError) { return }
        val known = store.groups.state(op.gid)
        // Only contacts may introduce a new group, or speak for one they are not in.
        val asked = store.groups.hasMyRequest(op.gid)                                         // the group I asked to join may hand me its log
        val isJoin = known != null && op.kind == "JOIN" && op.actor == from                   // a newcomer's own signed entry into an open public group
        if ((known == null || from !in known.members) && store.contact(from)?.state != "ACCEPTED" && !asked && !isJoin) return
        val change = store.groups.applyRemote(raw)
        if (change == null) {
            // We missed earlier operations of a group we know: ask the sender for the ones in between.
            if (known != null && from in known.members && op.seq > known.seq + 1) ch.post("GROUP_HAVE", mapOf("gid" to op.gid, "seq" to known.seq))
            return
        }
        if (op.kind == "JOIN" && change.wasMember) {                  // pass the newcomer on to the members they could not reach, and tell my user
            store.groups.state(op.gid)?.members?.keys?.filter { it != myId && it != from && it != op.actor }?.forEach { m -> store.enqueue(m, "GROUP_OP", mapOf("op" to raw)); scope.launch { flush(m) } }
            notify(change.name, "${(op.args["name"] as? String).orEmpty().ifBlank { "Someone" }} joined this group", "g:${op.gid}")
        } else if (change.isMember && !change.wasMember)
            notify(change.name, if (change.invited) "You are invited to this group" else "You were added to this group", "g:${change.gid}")
        else if (change.wasMember && !change.isMember) notify(change.name, "You are no longer in this group", null)
    }

    private fun onGroupMessage(ch: Channel, body: Map<String, Any?>) =
        receiveGroupText(ch.auth.peerId, body["gid"] as String, body["mid"] as String, body["text"] as String, body["reply_to"] as? String, body["fwd"] == true)

    private fun receiveGroupText(from: String, gid: String, mid: String, text: String, replyRef: String?, fwd: Boolean) {
        val group = store.groups.state(gid) ?: return
        if (!store.groups.joined(gid) || !group.can(from, "SEND_MESSAGES")) return
        val replyTo = store.localId(myId, "g:$gid", replyRef)?.let { replyRef }
        if (store.receiveGroup(gid, from, mid, text, replyTo, fwd))
            notify(group.name, "${store.groups.nameOf(gid, from)}: ${text.take(200)}", "g:$gid")
    }

    private suspend fun keepaliveLoop() {
        while (scope.isActive) {
            delay(5_000)
            channels.values.forEach { ch -> runCatching { ch.send("PING") }.onFailure { ch.close() } }
        }
    }
}
