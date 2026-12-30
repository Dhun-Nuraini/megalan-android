package com.megalan.android.net

import com.megalan.android.Store
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer

/** Who can be reached through other people (Network mode, stage 1). Shown on the contacts page as "Reachable via X". */
data class Reach(val via: String, val viaName: String, val hops: Int, val seen: Long)

object RelayState { val reach = MutableStateFlow<Map<String, Reach>>(emptyMap()) }

/**
 * Every few seconds a device sends a small signed "I am here" beacon to its contacts and each contact passes it on, up to [MAX_HOPS] devices away.
 * Beacons are signed with the sender's identity key and only accepted for contacts whose key we already know, so nobody in the middle can invent or alter one.
 * Same bytes as the PC app (networking/relay.py). Relayed messages themselves come in a later stage.
 */
internal class Relay(private val identity: Identity, private val name: () -> String, private val store: Store,
            private val channels: () -> Map<String, Channel>, private val enabled: () -> Boolean) {
    private class Route(val via: String, val hops: Int, val ts: Long, val seen: Long, val name: String)
    private val routes = HashMap<String, Route>()
    private val xpub = x25519Public(identity.secret.copyOfRange(32, 64))

    companion object {
        const val BEACON_MS = 8_000L; const val EXPIRE_MS = 30_000L; const val MAX_HOPS = 8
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
            routes[src] = Route(from, hops + 1, ts, now, n); publish()
        }
        if (hops + 1 < MAX_HOPS) { val fwd = b + ("hops" to (hops + 1).toLong()); neighbours(from).forEach { it.post("RELAY_PRESENCE", fwd) } }
    }
}
