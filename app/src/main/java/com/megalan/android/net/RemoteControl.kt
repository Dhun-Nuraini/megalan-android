package com.megalan.android.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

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
    private val ensure: (String) -> Channel? = channel,
) {

    private class Session(val peer: String, val ch: Channel) {
        val cid = Protocol.randomBytes(16).hex()
        val sid = Protocol.randomBytes(16).hex()
        @Volatile var closed = false
        var seq = 0L
        val input = ArrayDeque<Map<String, Any?>>()   // guarded by itself
        val jobs = ArrayList<Job>()
        val sound = ScreenSound()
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
        val ch = ensure(peer)
        if (ch == null) {
            Remote.state.value = RemoteState(peer, "The PC is offline. Nothing was sent.", ended = true)
            return@act
        }
        val s = Session(peer, ch)
        session = s
        Remote.frame.value = null
        Remote.state.value = RemoteState(peer, "Waiting for the PC to allow control", control = Control.REQUESTED)   // view and control are asked for together: one Allow on the PC
        // Everything travels on the connection that is already open (no second port, no firewall question). The PC accepts the
        // session by itself and asks its owner once with an Allow / Reject box.
        ch.post("CALL_INVITE", mapOf("cid" to s.cid, "video" to false, "port" to 0L, "mode" to "REMOTE"))
        askToView(s)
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
        s.closed = true; s.sound.release()
        if (tell) {
            s.ch.post("RA_END", mapOf("sid" to s.sid))
            s.ch.post("CALL_END", mapOf("cid" to s.cid, "reason" to "hangup"))
        }
        s.jobs.forEach { it.cancel() }
        update { it.copy(status = why, viewing = false, control = Control.NONE, ended = true) }
    }

    fun disconnected(peer: String) = act { session?.takeIf { it.peer == peer }?.let { finish(it, "The PC disconnected", false) } }

    fun stopNow() { session?.let { finish(it, "Stopped", false) } }

    private fun askToView(s: Session) {
        s.jobs += scope.launch {
            // The PC ignores the request until it has accepted the session (a split second), so repeat it until it answers.
            repeat(40) {
                delay(if (it == 0) 150 else if (it < 6) 400 else 1_500)
                if (!Remote.state.value.viewing && !s.closed) s.ch.post("RA_REQUEST", mapOf("sid" to s.sid, "mode" to "CONTROL"))
            }
        }
        startInput(s)
    }

    private fun startInput(s: Session) {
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
                "CALL_ACCEPT" -> update { if (it.viewing) it else it.copy(status = "Waiting for the PC to allow control") }
                "CALL_SCREEN" -> if (Remote.state.value.viewing) (b["jpeg"] as? ByteArray)?.let { jpeg ->
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { if (!s.closed) Remote.frame.value = it }
                }
                "CALL_SCREEN_AUDIO" -> if (Remote.state.value.viewing) (b["pcm"] as? ByteArray)?.let { if (!s.closed) s.sound.play(it) }
                "CALL_DECLINE" -> finish(s, "The PC declined", false)
                "CALL_BUSY" -> finish(s, "The PC is busy in another call", false)
                "CALL_END" -> finish(s, "The PC ended the session", false)
                "RA_ACCEPT" -> update { it.copy(viewing = true, status = "Starting the PC screen") }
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
