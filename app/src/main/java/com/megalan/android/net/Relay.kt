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
data class Reach(val via: String, val viaName: String, val hops: Int, val seen: Long, val paths: Int = 1)

object RelayState { val reach = MutableStateFlow<Map<String, Reach>>(emptyMap()) }

/**
 * Every few seconds a device sends a small signed "I am here" beacon to its contacts and each contact passes it on, up to [MAX_HOPS] devices away.
 * Beacons are signed with the sender's identity key and only accepted for contacts whose key we already know, so nobody in the middle can invent or alter one.
 * Same bytes as the PC app (networking/relay.py). Messages travel through those devices end to end encrypted. A device that cannot pass one on yet holds it
 * (up to 6 hours) and sends it when a route appears, the sender keeps every path it has heard of and switches when an acknowledgment does not come,
 * and each person chooses whether their device carries for others and how far ([carry], [limit]).
 */
internal class Relay(private val identity: Identity, private val name: () -> String, private val store: Store,
            private val channels: () -> Map<String, Channel>, private val enabled: () -> Boolean,
                     private val carry: () -> Boolean, private val limit: () -> Int,
                     private val onText: (src: String, mid: String, text: String) -> Unit,
                     private val onGroupText: (src: String, gid: String, mid: String, text: String) -> Unit) {
    private class Route(val via: String, val hops: Int, val ts: Long, val seen: Long, val name: String, val xpub: ByteArray)
    private val routes = HashMap<String, Route>()                       // best path to each source
    private class Path(val hops: Int, val ts: Long, val seen: Long)
    private val paths = HashMap<String, HashMap<String, Path>>()         // source -> neighbour -> path: every way we have heard of
    private class Held(val b: Map<String, Any?>, val from: String, val until: Long)
    private val held = LinkedHashMap<String, Held>()                    // "src|mid" -> a message waiting here for a route
    private class Pending(val dst: String, val plain: String, val tried: MutableSet<String>, var n: Int, val first: Long, var t: Long)
    private val pending = HashMap<String, Pending>()                    // mid -> my own message waiting for an acknowledgment
    private val seen = HashMap<String, Long>()                          // "src|mid" -> delivered here
    private val fwdSeen = HashMap<String, Long>()                       // "src|mid" -> passed on
    private val xpub = x25519Public(identity.secret.copyOfRange(32, 64))

    companion object {
        const val BEACON_MS = 8_000L; const val EXPIRE_MS = 30_000L; const val MAX_HOPS = 8
        const val HOLD_MS = 6 * 3600_000L; const val MAX_HELD = 200; const val MAX_HELD_PER_SRC = 40
        const val RETRY_MS = 10_000L; const val MAX_TRIES = 3; const val GIVE_UP_MS = 90_000L; const val SEEN_MS = 120_000L; const val FWD_SEEN_MS = 8_000L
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
        RelayState.reach.value = routes.filterValues { now - it.seen <= EXPIRE_MS && it.hops <= limit() }.mapValues { (k, r) -> Reach(r.via, store.contact(r.via)?.name?.ifBlank { null } ?: r.via.take(8), r.hops, r.seen, paths[k]?.size ?: 1) }
    }

    /** The best of the fresh paths to [src]: fewest hops, then the most recently heard. Call with the lock held. */
    private fun rebuild(src: String, name: String? = null, xpub: ByteArray? = null) {
        val now = System.currentTimeMillis(); val ps = paths[src] ?: return
        ps.entries.removeAll { now - it.value.seen > EXPIRE_MS }
        if (ps.isEmpty()) { paths.remove(src); routes.remove(src); return }
        val (via, p) = ps.entries.minWith(compareBy({ it.value.hops }, { -it.value.seen })).let { it.key to it.value }
        val old = routes[src]
        routes[src] = Route(via, p.hops, p.ts, p.seen, name ?: old?.name ?: "", xpub ?: old?.xpub ?: ByteArray(0))
    }

    /** Connected contacts that lead to [dst], best first. */
    private fun candidates(dst: String, skip: String? = null): List<Channel> {
        val now = System.currentTimeMillis(); val chans = channels(); val lim = limit()
        return synchronized(routes) { paths[dst]?.entries.orEmpty().filter { now - it.value.seen <= EXPIRE_MS && it.value.hops <= lim && it.key != skip && it.key in chans && store.contact(it.key)?.state == "ACCEPTED" }
            .sortedWith(compareBy({ it.value.hops }, { -it.value.seen })).mapNotNull { chans[it.key] } }
    }

    suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            delay(BEACON_MS)
            runCatching {
                if (!enabled()) { synchronized(routes) { routes.clear(); paths.clear(); held.clear(); pending.clear() }; RelayState.reach.value = emptyMap(); return@runCatching }
                val now = System.currentTimeMillis()
                synchronized(routes) {
                    paths.keys.toList().forEach { rebuild(it) }
                    seen.entries.removeAll { now - it.value > SEEN_MS }; fwdSeen.entries.removeAll { now - it.value > SEEN_MS }
                    publish()
                }
                val n = name().take(64)
                val body = mapOf("src" to identity.peerId, "name" to n, "pub" to identity.signPublic, "xpub" to xpub, "ts" to now, "hops" to 0L,
                    "sig" to identity.sign(data(identity.peerId, n, xpub, now)))
                neighbours().forEach { it.post("RELAY_PRESENCE", body) }
                release(null); retry()
            }
        }
    }

    fun onPresence(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val src = b["src"] as String; val pub = b["pub"] as ByteArray; val bx = b["xpub"] as ByteArray
        val hops = (b["hops"] as Long).toInt(); val ts = b["ts"] as Long; val n = b["name"] as String
        val now = System.currentTimeMillis()
        if (src == identity.peerId || hops < 0 || hops >= MAX_HOPS || hops + 1 > limit() || ts > now + 600_000) return
        val known = store.publicKey(src)
        if (store.contact(src)?.state != "ACCEPTED" || known == null || !known.contentEquals(pub) || peerIdOf(pub) != src) return
        if (!verifySignature(pub, b["sig"] as ByteArray, data(src, n, bx, ts))) return
        val better = synchronized(routes) {
            val old = routes[src]; val ps = paths.getOrPut(src) { HashMap() }; val prev = ps[from]
            if (prev == null || ts >= prev.ts) ps[from] = Path(hops + 1, ts, now)
            val improves = old == null || ts > old.ts || (ts == old.ts && hops + 1 < old.hops)
            rebuild(src, n, bx); publish(); improves
        }
        if (!better) return                                                        // already known from a shorter or newer beacon: not passed on again
        if (carry() && hops + 1 < minOf(MAX_HOPS, limit())) { val fwd = b + ("hops" to (hops + 1).toLong()); neighbours(from).forEach { it.post("RELAY_PRESENCE", fwd) } }
        release(src)                                                               // a route to src just appeared: send what was waiting for it
    }

    // ---- private text messages through other people's devices (end to end encrypted; the devices in between only see who it is for)
    private fun nextHop(dst: String, skip: String? = null): Channel? = candidates(dst, skip).firstOrNull()

    /** Hands a private message to a neighbour that leads to [dst]. False when there is no route (the message stays queued). */
    fun sendText(dst: String, mid: String, text: String): Boolean = send(dst, mid, "T$text", track = true)
    fun sendGroup(dst: String, mid: String, gid: String, text: String): Boolean = send(dst, mid, "G$gid\n$text")

    private fun send(dst: String, mid: String, plain: String, track: Boolean = false, avoid: Set<String> = emptySet()): Boolean {
        if (!enabled()) return false
        val r = synchronized(routes) { routes[dst] } ?: return false
        if (r.xpub.isEmpty()) return false
        val cands = candidates(dst)
        val order = cands.filter { it.auth.peerId !in avoid } + cands.filter { it.auth.peerId in avoid }
        val ch = order.firstOrNull() ?: return false
        val me = identity.peerId
        val eph = Protocol.randomBytes(32); val epub = x25519Public(eph)
        val ct = aead(true, key(x25519Shared(eph, r.xpub), me, dst), "$me$dst$mid".toByteArray(), plain.toByteArray(Charsets.UTF_8))
        ch.post("RELAY_MSG", mapOf("src" to me, "dst" to dst, "mid" to mid, "hops" to 0L, "eph" to epub, "ct" to ct, "sig" to identity.sign(msgData(me, dst, mid, epub, ct))))
        if (track) synchronized(routes) {
            val now = System.currentTimeMillis()
            val p = pending.getOrPut(mid) { Pending(dst, plain, HashSet(), 0, now, now) }
            p.tried.add(ch.auth.peerId); p.n++; p.t = now
        }
        return true
    }

    /** A message nobody acknowledged goes out again through a path it has not tried. */
    private fun retry() {
        val now = System.currentTimeMillis()
        val due = synchronized(routes) {
            pending.entries.removeAll { now - it.value.first > GIVE_UP_MS || it.value.n >= MAX_TRIES }
            pending.filter { now - it.value.t >= RETRY_MS }.map { (mid, p) -> p.t = now; Triple(mid, p.dst, p) }
        }
        for ((mid, dst, p) in due) send(dst, mid, p.plain, track = true, avoid = p.tried.toSet())
    }

    private fun forward(b: Map<String, Any?>, skip: String?): Boolean {
        val ch = nextHop(b["dst"] as String, skip) ?: return false
        ch.post("RELAY_MSG", b + ("hops" to ((b["hops"] as Long) + 1))); return true
    }

    private fun hold(b: Map<String, Any?>, from: String) = synchronized(routes) {
        val key = "${b["src"]}|${b["mid"]}"
        if (key in held || held.keys.count { it.startsWith("${b["src"]}|") } >= MAX_HELD_PER_SRC) return@synchronized
        if (held.size >= MAX_HELD) held.remove(held.entries.minBy { it.value.until }.key)
        held[key] = Held(b, from, System.currentTimeMillis() + HOLD_MS)
    }

    /** Sends on whatever was waiting here for a route (for one destination, or for all). */
    private fun release(dst: String?) {
        val now = System.currentTimeMillis()
        val list = synchronized(routes) { held.entries.toList().map { it.key to it.value } }
        for ((key, h) in list) {
            if (now > h.until || !carry()) { synchronized(routes) { held.remove(key) }; continue }
            if (dst != null && h.b["dst"] != dst) continue
            if (forward(h.b, h.from)) synchronized(routes) { held.remove(key) }
        }
    }

    fun onMessage(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val dst = b["dst"] as String; val hops = (b["hops"] as Long).toInt(); val me = identity.peerId
        if (dst != me) {                                   // not for us: pass it along, unread
            if (!carry() || hops + 1 >= minOf(MAX_HOPS, limit())) return
            val key = "${b["src"]}|${b["mid"]}"; val now = System.currentTimeMillis()
            val skip = synchronized(routes) { if (key in held || now - (fwdSeen[key] ?: -FWD_SEEN_MS * 2) < FWD_SEEN_MS) return; false }
            if (!skip && forward(b, from)) synchronized(routes) { fwdSeen[key] = now }
            else hold(b, from)                                   // no route right now: keep it and try again when one appears
            return
        }
        val src = b["src"] as String; val mid = b["mid"] as String
        val known = store.publicKey(src)
        if (store.contact(src)?.state != "ACCEPTED" || known == null || peerIdOf(known) != src) return
        val eph = b["eph"] as ByteArray; val ct = b["ct"] as ByteArray
        if (!verifySignature(known, b["sig"] as ByteArray, msgData(src, dst, mid, eph, ct))) return
        val plain = runCatching { String(aead(false, key(x25519Shared(identity.secret.copyOfRange(32, 64), eph), src, me), "$src$me$mid".toByteArray(), ct), Charsets.UTF_8) }.getOrNull() ?: return
        val dup = synchronized(routes) { val k = "$src|$mid"; (k in seen).also { seen[k] = System.currentTimeMillis() } }
        if (plain.startsWith("G")) { if (!dup) { val body = plain.drop(1); onGroupText(src, body.substringBefore('\n'), mid, body.substringAfter('\n', "")) }; return }      // group messages are not acknowledged one by one
        if (!plain.startsWith("T")) return
        val text = plain.drop(1)
        if (!dup) onText(src, mid, text)                         // a resend is answered again (the first acknowledgment may have been lost) but not shown twice
        nextHop(src)?.post("RELAY_ACK", mapOf("src" to me, "dst" to src, "mid" to mid, "hops" to 0L, "sig" to identity.sign(ackData(me, src, mid))))
    }

    fun onAck(from: String, b: Map<String, Any?>) {
        if (!enabled() || store.contact(from)?.state != "ACCEPTED") return
        val dst = b["dst"] as String; val hops = (b["hops"] as Long).toInt(); val me = identity.peerId
        if (dst != me) {
            val nxt = nextHop(dst, from)
            if (carry() && nxt != null && hops + 1 < minOf(MAX_HOPS, limit())) nxt.post("RELAY_ACK", b + ("hops" to (hops + 1).toLong()))
            return
        }
        val src = b["src"] as String; val mid = b["mid"] as String
        val known = store.publicKey(src) ?: return
        if (store.contact(src)?.state == "ACCEPTED" && verifySignature(known, b["sig"] as ByteArray, ackData(src, me, mid))) { synchronized(routes) { pending.remove(mid) }; store.markDelivered(src, mid) }
    }
}
