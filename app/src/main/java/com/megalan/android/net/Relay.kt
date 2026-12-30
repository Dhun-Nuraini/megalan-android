package com.megalan.android.net

import com.megalan.android.Store
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer

/** Who can be reached through other people (Extended reach, stage 1). Shown on the contacts page as "Reachable via X". */
data class Reach(val via: String, val viaName: String, val hops: Int, val seen: Long)

object RelayState { val reach = MutableStateFlow<Map<String, Reach>>(emptyMap()) }

/**
 * Every few seconds a device sends a small signed "I am here" beacon to its contacts and each contact passes it on, up to [MAX_HOPS] devices away.
 * Beacons are signed with the sender's identity key and only accepted for contacts whose key we already know, so nobody in the middle can invent or alter one.
 * Same bytes as the PC app (networking/relay.py). Relayed messages themselves come in a later stage.
 */
internal class Relay(private val identity: Identity, private val name: () -> String, private val store: Store,
            private val channels: () -> Map<String, Channel>, private val enabled: () -> Boolean,
                     private val onText: (src: String, mid: String, text: String) -> Unit,
                     private val onGroupText: (src: String, gid: String, mid: String, text: String) -> Unit) {
    private class Route(val via: String, val hops: Int, val ts: Long, val seen: Long, val name: String, val xpub: ByteArray)
    private val routes = HashMap<String, Route>()
    private val xpub = x25519Public(identity.secret.copyOfRange(32, 64))

    companion object {
        const val BEACON_MS = 8_000L; const val EXPIRE_MS = 30_000L; const val MAX_HOPS = 8
        fun msgData(src: String, dst: String, mid: String, eph: ByteArray, ct: ByteArray): ByteArray =
            "MEGALAN-RELAY-MSG\u0000$src\u0000$dst\u0000$mid\u0000".toByteArray() + eph + ct
        fun ackData(acker: String, sender: String, mid: String): ByteArray = "MEGALAN-RELAY-ACK\u0000$acker\u0000$sender\u0000$mid".toByteArray()
        private fun key(shared: ByteArray, src: String, dst: String) = hkdf(shared, ByteArray(32), "megalan-relay-msg/1$src$dst", 32)
        private fun aead(encrypt: Boolean, key: ByteArray, aad: ByteArray, data: ByteArray): ByteArray {
            val c = ChaCha20Poly1305(); c.init(encrypt, AEADParameters(KeyParameter(key), 128, ByteArray(12), aad))
            val out = ByteArray(c.getOutputSize(data.size)); val n = c.processBytes(data, 0, data.size, out, 0); c.doFinal(out, n); return out
        }
        private val TAG = "MEGALAN-RELAY-PRESENCE\u0000".toByteArray()
        fun data(src: String, name: String, xpub: ByteArray, ts: Long): ByteArray =
            TAG + src.toByteArray() + byteArrayOf(0) + name.toByteArray(Charsets.UTF_8) + byteArrayOf(0) + xpub + ByteBuffer.allocate(8).putLong(ts).array()
    }

    private fun neighbours(skip: String? = null) = channels().filter { (id, _) -> id != skip && store.contact(id)?.state == "ACCEPTED" }.values

    private fun publish() {
        val now = System.currentTimeMillis()
        RelayState.reach.value = routes.filterValues { now - it.seen <= EXPIRE_MS }.mapValues { (_, r) -> Reach(r.via, store.contact(r.via)?.name?.ifBlank { null } ?: r.via.take(8), r.hops, r.seen) }
    }

    suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            delay(BEACON_MS)
            runCatching {
                if (!enabled()) { synchronized(routes) { routes.clear() }; RelayState.reach.value = emptyMap(); return@runCatching }
                val now = System.currentTimeMillis()
                synchronized(routes) { routes.entries.removeAll { now - it.value.seen > EXPIRE_MS }; publish() }
                val n = name().take(64)
                val body = mapOf("src" to identity.peerId, "name" to n, "pub" to identity.signPublic, "xpub" to xpub, "ts" to now, "hops" to 0L,
                    "sig" to identity.sign(data(identity.peerId, n, xpub, now)))
                neighbours().forEach { it.post("RELAY_PRESENCE", body) }
            }
        }
    }

    fun onPresence(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val src = b["src"] as String; val pub = b["pub"] as ByteArray; val bx = b["xpub"] as ByteArray
        val hops = (b["hops"] as Long).toInt(); val ts = b["ts"] as Long; val n = b["name"] as String
        val now = System.currentTimeMillis()
        if (src == identity.peerId || hops < 0 || hops >= MAX_HOPS || ts > now + 600_000) return
        val known = store.publicKey(src)
        if (store.contact(src)?.state != "ACCEPTED" || known == null || !known.contentEquals(pub) || peerIdOf(pub) != src) return
        if (!verifySignature(pub, b["sig"] as ByteArray, data(src, n, bx, ts))) return
        synchronized(routes) {
            val old = routes[src]
            if (old != null && (ts < old.ts || (ts == old.ts && hops + 1 >= old.hops))) return
            routes[src] = Route(from, hops + 1, ts, now, n, bx); publish()
        }
        if (hops + 1 < MAX_HOPS) { val fwd = b + ("hops" to (hops + 1).toLong()); neighbours(from).forEach { it.post("RELAY_PRESENCE", fwd) } }
    }

    // ---- stage 2: private text messages through other people's devices (end to end encrypted; the devices in between only see who it is for)
    private fun nextHop(dst: String): Channel? {
        val r = synchronized(routes) { routes[dst] } ?: return null
        if (System.currentTimeMillis() - r.seen > EXPIRE_MS) return null
        return channels()[r.via]?.takeIf { store.contact(r.via)?.state == "ACCEPTED" }
    }

    /** Hands a private message to the neighbour that leads to [dst]. False when there is no route (the message stays queued). */
    fun sendText(dst: String, mid: String, text: String): Boolean = send(dst, mid, "T$text")
    fun sendGroup(dst: String, mid: String, gid: String, text: String): Boolean = send(dst, mid, "G$gid\n$text")

    private fun send(dst: String, mid: String, plain: String): Boolean {
        if (!enabled()) return false
        val r = synchronized(routes) { routes[dst] } ?: return false
        val ch = nextHop(dst) ?: return false
        val me = identity.peerId
        val eph = Protocol.randomBytes(32); val epub = x25519Public(eph)
        val ct = aead(true, key(x25519Shared(eph, r.xpub), me, dst), "$me$dst$mid".toByteArray(), plain.toByteArray(Charsets.UTF_8))
        ch.post("RELAY_MSG", mapOf("src" to me, "dst" to dst, "mid" to mid, "hops" to 0L, "eph" to epub, "ct" to ct, "sig" to identity.sign(msgData(me, dst, mid, epub, ct))))
        return true
    }

    fun onMessage(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val dst = b["dst"] as String; val hops = (b["hops"] as Long).toInt(); val me = identity.peerId
        if (dst != me) {                                   // not for us: pass it along, unread
            val nxt = nextHop(dst)
            if (nxt != null && hops + 1 < MAX_HOPS && channels()[from] !== nxt) nxt.post("RELAY_MSG", b + ("hops" to (hops + 1).toLong()))
            return
        }
        val src = b["src"] as String; val mid = b["mid"] as String
        val known = store.publicKey(src)
        if (store.contact(src)?.state != "ACCEPTED" || known == null || peerIdOf(known) != src) return
        val eph = b["eph"] as ByteArray; val ct = b["ct"] as ByteArray
        if (!verifySignature(known, b["sig"] as ByteArray, msgData(src, dst, mid, eph, ct))) return
        val plain = runCatching { String(aead(false, key(x25519Shared(identity.secret.copyOfRange(32, 64), eph), src, me), "$src$me$mid".toByteArray(), ct), Charsets.UTF_8) }.getOrNull() ?: return
        if (plain.startsWith("G")) { val body = plain.drop(1); onGroupText(src, body.substringBefore('\n'), mid, body.substringAfter('\n', "")); return }      // group messages are not acknowledged one by one
        if (!plain.startsWith("T")) return
        val text = plain.drop(1)
        onText(src, mid, text)
        nextHop(src)?.post("RELAY_ACK", mapOf("src" to me, "dst" to src, "mid" to mid, "hops" to 0L, "sig" to identity.sign(ackData(me, src, mid))))
    }

    fun onAck(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val dst = b["dst"] as String; val hops = (b["hops"] as Long).toInt(); val me = identity.peerId
        if (dst != me) {
            val nxt = nextHop(dst)
            if (nxt != null && hops + 1 < MAX_HOPS && channels()[from] !== nxt) nxt.post("RELAY_ACK", b + ("hops" to (hops + 1).toLong()))
            return
        }
        val src = b["src"] as String; val mid = b["mid"] as String
        val known = store.publicKey(src) ?: return
        if (store.contact(src)?.state == "ACCEPTED" && verifySignature(known, b["sig"] as ByteArray, ackData(src, me, mid))) store.markDelivered(src, mid)
    }
}
