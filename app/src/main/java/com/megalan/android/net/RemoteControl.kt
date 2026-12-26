package com.megalan.android.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer

enum class Control { NONE, REQUESTED, ACTIVE, PAUSED }

data class RemoteState(
    val peer: String? = null,          // non-null while the remote screen should be shown
    val status: String = "",
    val viewing: Boolean = false,      // the PC accepted the view request
    val control: Control = Control.NONE,
    val ended: Boolean = false,
)

object Remote {
    val state = MutableStateFlow(RemoteState())
    val frame = MutableStateFlow<Bitmap?>(null)
}

/**
 * The phone is only ever the helper. It starts a silent "screen" call, asks to view, then asks to control.
 * The PC decides every step; this side never accepts requests to be viewed or controlled.
 */
class RemoteControl internal constructor(
    private val scope: CoroutineScope, private val channel: (String) -> Channel?, private val busy: () -> Boolean,
) {

    private class Session(val peer: String, val ch: Channel) {
        val cid = Protocol.randomBytes(16).hex()
        val sid = Protocol.randomBytes(16).hex()
        val socket = DatagramSocket(0)
        val protector: Media.Protector
        @Volatile var remote: Pair<InetAddress, Int>? = null
        @Volatile var heard = false
        @Volatile var established = false
        @Volatile var lastPacket = System.currentTimeMillis()
        @Volatile var closed = false
        var seq = 0L
        val input = ArrayDeque<Map<String, Any?>>()   // guarded by itself
        val frames = Media.Reassembler()
        val jobs = ArrayList<Job>()

        init {
            val (send, receive) = Media.keys(ch.auth.mediaSecret, cid, true)
            protector = Media.Protector(send, receive, cid)
        }

        fun udp(kind: Int, payload: ByteArray) {
            val (host, port) = remote ?: return
            runCatching {
                val data = protector.protect(kind, payload)
                socket.send(DatagramPacket(data, data.size, host, port))
            }
        }
    }

    @Volatile private var session: Session? = null

    // All state changes run on one thread, so the steps cannot overtake each other.
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private fun act(block: () -> Unit) { scope.launch(serial) { runCatching(block) } }

    private fun update(change: (RemoteState) -> RemoteState) { Remote.state.value = change(Remote.state.value) }

    // -- user actions
    fun open(peer: String) = act {
        if (session != null) return@act
        if (busy()) {
            Remote.state.value = RemoteState(peer, "You are in a call. End it first.", ended = true)
            return@act
        }
        val ch = channel(peer)
        if (ch == null) {
            Remote.state.value = RemoteState(peer, "The PC is not connected. Try again when it shows Online.", ended = true)
            return@act
        }
        val s = Session(peer, ch)
        session = s
        Remote.frame.value = null
        Remote.state.value = RemoteState(peer, "Calling. Accept the screen session on the PC.")
        s.jobs += scope.launch(Dispatchers.IO) { receiveLoop(s) }
        ch.post("CALL_INVITE", mapOf("cid" to s.cid, "video" to false,
            "port" to s.socket.localPort.toLong(), "mode" to "SCREEN"))
        s.jobs += scope.launch {
            delay(60_000)
            if (!Remote.state.value.viewing) stop(s, "No answer from the PC", true)
        }
    }

    fun requestControl() = act {
        val s = session ?: return@act
        if (!Remote.state.value.viewing || Remote.state.value.control != Control.NONE) return@act
        update { it.copy(control = Control.REQUESTED, status = "Waiting for the PC to allow control") }
        s.ch.post("RA_CONTROL_REQUEST", mapOf("sid" to s.sid))
        s.jobs += scope.launch {
            delay(60_000)
            act {
                if (session === s && Remote.state.value.control == Control.REQUESTED)
                    update { it.copy(control = Control.NONE, status = "Control request timed out") }
            }
        }
    }

    /** Ends the session and closes the remote screen. */
    fun close() = act {
        session?.let { finish(it, "", true) }
        Remote.state.value = RemoteState()
        Remote.frame.value = null
    }

    /** Queues input. A newer pointer position replaces one that has not been sent yet. */
    fun input(vararg events: Map<String, Any?>) {
        val s = session ?: return
        if (Remote.state.value.control != Control.ACTIVE) return
        synchronized(s.input) {
            for (e in events) {
                if (e["t"] == "move" && s.input.lastOrNull()?.get("t") == "move") s.input.removeLast()
                if (s.input.size < 2000) s.input.addLast(e)
            }
        }
    }

    // -- internals
    private fun stop(s: Session, why: String, tell: Boolean) = act { if (session === s) finish(s, why, tell) }

    private fun finish(s: Session, why: String, tell: Boolean) {
        session = null
        s.closed = true
        if (tell) {
            s.ch.post("RA_END", mapOf("sid" to s.sid))
            s.ch.post("CALL_END", mapOf("cid" to s.cid, "reason" to "hangup"))
        }
        repeat(2) { s.udp(Media.BYE, ByteArray(0)) }
        s.jobs.forEach { it.cancel() }
        s.socket.close()
        update { it.copy(status = why, viewing = false, control = Control.NONE, ended = true) }
    }

    fun disconnected(peer: String) = act { session?.takeIf { it.peer == peer }?.let { finish(it, "The PC disconnected", false) } }

    fun stopNow() { session?.let { finish(it, "Stopped", false) } }

    private fun receiveLoop(s: Session) {
        val buffer = ByteArray(Media.MAX_DATAGRAM + 1)
        while (!s.closed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                s.socket.receive(packet)
                val (kind, payload) = s.protector.open(buffer, packet.length) ?: continue
                s.remote = packet.address to packet.port
                s.lastPacket = System.currentTimeMillis()
                s.heard = true
                when (kind) {
                    Media.HELLO -> if (payload.size == 10 && payload[1].toInt() and 1 == 1 && !s.established) {
                        s.established = true
                        act { if (session === s) askToView(s) }
                    }
                    Media.PING -> if (payload.size == 9 && payload[0] == 0.toByte()) {
                        s.udp(Media.PING, payload.copyOf().also { it[0] = 1 })
                    }
                    Media.SCREEN -> {
                        val jpeg = s.frames.add(payload) ?: continue
                        // Nothing is shown until the PC has agreed to the view request.
                        if (Remote.state.value.viewing) BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let {
                            if (!s.closed) Remote.frame.value = it
                        }
                    }
                    Media.BYE -> stop(s, "The PC ended the session", false)
                }
            } catch (e: Exception) {
                if (s.closed) return
            }
        }
    }

    private fun askToView(s: Session) {
        update { it.copy(status = "Connected. Approve screen viewing on the PC.") }
        s.ch.post("CALL_STATE", mapOf("cid" to s.cid, "muted" to true, "video" to false))
        s.jobs += scope.launch {
            // The PC ignores the request until its side of the call is connected, so repeat it.
            repeat(10) {
                delay(if (it == 0) 800 else 3_000)
                if (!Remote.state.value.viewing) s.ch.post("RA_REQUEST", mapOf("sid" to s.sid, "mode" to "VIEW"))
            }
        }
    }

    private fun startMediaLoops(s: Session) {
        s.jobs += scope.launch(Dispatchers.IO) {
            var lastReport = 0L
            while (isActive) {
                val nonce = Protocol.randomBytes(8)
                s.udp(Media.HELLO, byteArrayOf(0, if (s.heard) 1 else 0) + nonce)
                val now = System.currentTimeMillis()
                if (s.established && now - lastReport >= 1_000) {
                    lastReport = now
                    val total = s.frames.delivered + s.frames.dropped
                    val loss = if (total == 0) 0 else s.frames.dropped * 1000 / total
                    s.frames.reset()
                    // Lets the PC lower the picture quality on a weak network.
                    s.udp(Media.FEEDBACK, ByteBuffer.allocate(4).putShort(loss.toShort()).putShort(0).array())
                }
                if (s.established && now - s.lastPacket > 10_000) stop(s, "The screen connection was lost", true)
                delay(if (s.established) 500 else 100)
            }
        }
        s.jobs += scope.launch(Dispatchers.IO) {
            while (isActive) {
                val batch = synchronized(s.input) { List(minOf(s.input.size, 32)) { s.input.removeFirst() } }
                if (batch.isNotEmpty() && Remote.state.value.control == Control.ACTIVE) {
                    s.ch.post("RA_INPUT", mapOf("sid" to s.sid, "seq" to s.seq++, "events" to batch))
                }
                // At most about 250 events a second; the PC revokes control above 400.
                delay(maxOf(16L, batch.size * 4L))
            }
        }
    }

    internal fun handle(ch: Channel, env: Envelope) {
        val b = env.body
        // This phone cannot be called, viewed or controlled.
        if (env.type == "CALL_INVITE") {
            ch.post("CALL_DECLINE", mapOf("cid" to b["cid"], "reason" to "declined"))
            return
        }
        if (env.type == "RA_REQUEST") {
            ch.post("RA_DECLINE", mapOf("sid" to b["sid"]))
            return
        }
        act {
            val s = session ?: return@act
            if (ch.auth.peerId != s.peer) return@act
            val mine = if (env.type.startsWith("CALL_")) b["cid"] == s.cid else b["sid"] == s.sid
            if (!mine) return@act
            when (env.type) {
                "CALL_ACCEPT" -> {
                    val port = b["port"] as Long
                    if (s.remote == null && port in 1L..65535L) {
                        s.remote = ch.socket.inetAddress to port.toInt()
                        startMediaLoops(s)
                    }
                }
                "CALL_DECLINE" -> finish(s, "The PC declined", false)
                "CALL_BUSY" -> finish(s, "The PC is busy in another call", false)
                "CALL_END" -> finish(s, "The PC ended the session", false)
                "RA_ACCEPT" -> update { it.copy(viewing = true, status = "Choose what to share on the PC") }
                "RA_DECLINE" -> finish(s, "Screen viewing was declined", true)
                "RA_CONTROL_GRANT" -> if (Remote.state.value.control == Control.REQUESTED) {
                    synchronized(s.input) { s.input.clear() }
                    s.seq = 0
                    update { it.copy(control = Control.ACTIVE, status = "You are controlling the PC") }
                }
                "RA_CONTROL_DENY" -> update { it.copy(control = Control.NONE, status = "Control was not allowed") }
                "RA_PAUSE" -> update { it.copy(control = Control.PAUSED, status = "The PC paused control") }
                "RA_RESUME" -> if (Remote.state.value.control == Control.PAUSED)
                    update { it.copy(control = Control.ACTIVE, status = "You are controlling the PC") }
                "RA_REVOKE" -> {
                    synchronized(s.input) { s.input.clear() }
                    update { it.copy(control = Control.NONE, status = "The PC stopped remote control") }
                }
                "RA_END" -> finish(s, "The PC ended the session", true)
            }
        }
    }
}
