package com.megalan.android.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.content.Intent
import com.megalan.android.ScreenCapture
import com.megalan.android.Store
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.TreeMap
import kotlin.concurrent.thread

enum class CallPhase { IDLE, CALLING, RINGING, CONNECTING, CONNECTED, ENDED }

data class CallState(
    val cid: String = "", val peer: String = "", val name: String = "",
    val incoming: Boolean = false, val video: Boolean = false,
    val phase: CallPhase = CallPhase.IDLE, val reason: String = "",
    val muted: Boolean = false, val hold: Boolean = false,
    val speaker: Boolean = false, val remoteHold: Boolean = false, val remoteMuted: Boolean = false,
    val startedAt: Long = 0, val reconnecting: Boolean = false, val lossPercent: Int = 0,
    /** A screen-share session: [sharing] is true on the phone that shows its screen. */
    val screen: Boolean = false, val sharing: Boolean = false,
)

object CallBus {
    val state = MutableStateFlow(CallState())
    val level = MutableStateFlow(0f)
    /** The latest picture of the other side's screen while a share is running. */
    val remoteScreen = MutableStateFlow<Bitmap?>(null)
}

/** What the Android service provides to a call: ringing, the audio mode and foreground service types. */
interface CallHooks {
    fun ring(name: String, screen: Boolean)
    fun stopRing()
    fun missed(name: String)
    fun callMode(on: Boolean)
    /** The service must declare the media-projection type before the phone's screen can be captured. */
    fun screenMode(on: Boolean)
    fun speaker(on: Boolean)
}

private const val RING_MS = 45_000L
private const val RING_FOREVER_MS = 6 * 3_600_000L
private const val CONNECT_MS = 12_000L
private const val SCREEN_CONNECT_MS = 30_000L
private const val STALL_MS = 3_000L
private const val DEAD_MS = 15_000L

/** Reorders 20 ms frames, conceals gaps and counts loss. */
internal class Jitter {
    /** Frames collected before playing starts: 60 ms on UDP, 120 ms when the voice arrives in bursts on the open connection. */
    @Volatile var prebuffer = 3
    private val frames = TreeMap<Long, ByteArray>()
    private var next = -1L
    private var last: ByteArray? = null
    private var gaps = 0
    private var total = 0
    val lossPercent get() = if (total == 0) 0 else gaps * 100 / total

    @Synchronized fun push(index: Long, pcm: ByteArray) {
        if (next >= 0 && index < next) return          // too late
        frames[index] = pcm
        while (frames.size > 40) frames.pollFirstEntry()
    }

    /** The next frame to play, or null when we should wait. */
    @Synchronized fun pop(): ByteArray? {
        if (next < 0) {
            if (frames.size < prebuffer) return null   // a little pre-buffer
            next = frames.firstKey()
        }
        val have = frames.remove(next)
        if (have != null) { next++; total++; last = have; return have }
        if (frames.size >= prebuffer) {                // newer frames are waiting: this one is lost
            next++; total++; gaps++
            return ByteArray(Media.FRAME_BYTES)   // silence for a lost frame
        }
        return null
    }

    @Synchronized fun resetStats() { gaps = 0; total = 0 }
}

/** One-to-one voice and video calls (communication/call_manager.py, media_engine.py). */
class CallManager internal constructor(
    private val context: Context,
    private val store: Store,
    private val scope: CoroutineScope,
    private val channel: (String) -> Channel?,
    private val hooks: CallHooks,
    private val busyElsewhere: () -> Boolean,
    private val doNotDisturb: () -> Boolean,
    /** For starting a call: the open channel, or a fresh one if the person is on the network but not connected yet. Null when they are offline. */
    private val ensure: (String) -> Channel? = channel,
    /** "Calls ring until answered" (on by default): no 45-second cut-off on either side. */
    private val ringForever: () -> Boolean = { true },
) {
    private fun ringMs() = if (ringForever()) RING_FOREVER_MS else RING_MS

    private class Live(val cid: String, val peer: String, val ch: Channel, val incoming: Boolean, val video: Boolean) {
        val socket = DatagramSocket(0)
        val protector: Media.Protector
        @Volatile var remote: Pair<InetAddress, Int>? = null
        @Volatile var heard = false
        @Volatile var established = false
        @Volatile var lastPacket = System.currentTimeMillis()
        @Volatile var closed = false
        @Volatile var muted = false
        @Volatile var hold = false
        @Volatile var peerLoss = 0
        /** Voice travels as CALL_VOICE messages on the open connection (phone to phone) instead of UDP packets. */
        @Volatile var viaTcp = false
        @Volatile var voiceSeq = 0L
        @Volatile var echo: AcousticEchoCanceler? = null
        val jitter = Jitter()
        var audioTs = 0L
        val jobs = ArrayList<Job>()
        var hello: Job? = null
        @Volatile var screen = false
        @Volatile var sharing = false
        @Volatile var capture: ScreenCapture? = null
        val screenIn = Media.Reassembler()
        val sound = ScreenSound()
        @Volatile var soundSeq = 0L
        var screenTs = 0L
        val workers = ArrayList<Thread>()

        init {
            val (send, receive) = Media.keys(ch.auth.mediaSecret, cid, !incoming)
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

    @Volatile private var live: Live? = null
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private fun act(block: () -> Unit) { scope.launch(serial) { runCatching(block) } }
    private fun update(change: (CallState) -> CallState) { CallBus.state.value = change(CallBus.state.value) }

    fun owns(cid: Any?) = live?.cid == cid && cid != null
    val active: Boolean get() = live != null

    private fun nameOf(peer: String) = store.contact(peer)?.name ?: peer.take(8)

    // -- user actions
    fun start(peer: String) = act {
        if (live != null || busyElsewhere()) { LanState.status.value = "You are already in a call or session"; return@act }
        val ch = ensure(peer)
        if (ch == null || store.contact(peer)?.state != "ACCEPTED") {
            LanState.status.value = "${nameOf(peer)} is offline. Nothing was sent."; return@act
        }
        val l = Live(Protocol.randomBytes(16).hex(), peer, ch, false, false)
        l.viaTcp = com.megalan.android.Platforms.of(peer) == "android" && com.megalan.android.Platforms.tcpVoice(peer)
        if (l.viaTcp) l.jitter.prebuffer = 6
        live = l
        CallBus.state.value = CallState(l.cid, peer, nameOf(peer), false, false, CallPhase.CALLING)
        store.addCall(l.cid, peer, nameOf(peer), false, false)
        if (l.viaTcp) ch.post("CALL_INVITE", mapOf("cid" to l.cid, "video" to false, "port" to 0L, "mode" to "VOICE"))   // phone to phone: the voice uses this same connection, so there is no media port to block
        else {
            listen(l)
            ch.post("CALL_INVITE", mapOf("cid" to l.cid, "video" to false, "port" to l.socket.localPort.toLong()))
        }
        l.jobs += scope.launch { delay(ringMs()); act { if (live === l && !l.established && CallBus.state.value.phase <= CallPhase.RINGING) {
            l.ch.post("CALL_END", mapOf("cid" to l.cid, "reason" to "no_answer")); end(l, "No answer", "NO_ANSWER") } } }
    }

    /** Share this phone's screen with a contact. [resultCode] and [data] come from the system screen-capture consent. */
    fun startShare(peer: String, resultCode: Int, data: Intent) = act {
        if (live != null || busyElsewhere()) { LanState.status.value = "You are already in a call or session"; return@act }
        val ch = ensure(peer)
        if (ch == null || store.contact(peer)?.state != "ACCEPTED") {
            LanState.status.value = "${nameOf(peer)} is offline. Nothing was sent."; hooks.screenMode(false); return@act
        }
        val l = Live(Protocol.randomBytes(16).hex(), peer, ch, false, false)
        l.screen = true; l.sharing = true
        live = l
        hooks.screenMode(true)
        try {
            l.capture = ScreenCapture(context, resultCode, data, { jpeg -> sendFrame(l, jpeg) }, { pcm -> sendSound(l, pcm) },
                { act { if (live === l) { l.ch.post("CALL_END", mapOf("cid" to l.cid, "reason" to "hangup")); end(l, "Screen sharing stopped", if (l.established) "COMPLETED" else "CANCELLED") } } })
        } catch (e: Exception) {
            live = null; hooks.screenMode(false); LanState.status.value = "Screen capture could not start: ${e.message}"; return@act
        }
        CallBus.state.value = CallState(l.cid, peer, nameOf(peer), false, false, CallPhase.CALLING, screen = true, sharing = true)
        store.addCall(l.cid, peer, nameOf(peer), false, false)
        ch.post("CALL_INVITE", mapOf("cid" to l.cid, "video" to false, "port" to 0L, "mode" to "SCREEN"))   // pictures travel on this same connection: no media port
        l.jobs += scope.launch { delay(ringMs()); act { if (live === l && !l.established && CallBus.state.value.phase <= CallPhase.RINGING) {
            l.ch.post("CALL_END", mapOf("cid" to l.cid, "reason" to "no_answer")); end(l, "No answer", "NO_ANSWER") } } }
    }

    /** The sound this phone is playing travels with the screen (a 100 ms piece at a time, written from the capture thread so it paces itself). */
    private fun sendSound(l: Live, pcm: ByteArray) {
        if (!l.established || l.closed || !l.sharing) return
        val ch = channel(l.peer) ?: return
        runCatching { ch.send("CALL_SCREEN_AUDIO", mapOf("cid" to l.cid, "seq" to l.soundSeq++, "pcm" to pcm)) }
    }

    private fun sendFrame(l: Live, jpeg: ByteArray) {
        if (!l.established || l.closed || !l.sharing || jpeg.size > 900_000) return
        val ch = channel(l.peer) ?: return                    // the link is being re-opened: the next picture goes out as soon as it is back
        l.capture?.congestion(ch.backlog > 1)                 // a slow connection makes the pictures smaller and rarer
        if (ch.backlog > 1) return                            // still sending the last picture: skip this one instead of building a delay
        ch.post("CALL_SCREEN", mapOf("cid" to l.cid, "jpeg" to jpeg))
    }

    fun accept() = act {
        val l = live ?: return@act
        if (!l.incoming || CallBus.state.value.phase != CallPhase.RINGING) return@act
        hooks.stopRing()
        if (l.screen || l.viaTcp) {                              // connected the moment it is allowed: pictures and voice arrive on the connection that is already open
            l.ch.post("CALL_ACCEPT", mapOf("cid" to l.cid, "port" to 0L))
            l.established = true; connected(l); return@act
        }
        update { it.copy(phase = CallPhase.CONNECTING) }
        listen(l)
        l.ch.post("CALL_ACCEPT", mapOf("cid" to l.cid, "port" to l.socket.localPort.toLong()))
        // Starts at once; if the first packets are lost the accept is repeated and the media link keeps retrying until the deadline.
        l.jobs += scope.launch { repeat(10) { delay(2_000); if (!l.established && !l.closed) l.ch.post("CALL_ACCEPT", mapOf("cid" to l.cid, "port" to l.socket.localPort.toLong())) } }
        l.jobs += scope.launch { delay(if (l.screen) SCREEN_CONNECT_MS else CONNECT_MS); act { if (live === l && !l.established)
            end(l, "Could not establish a media connection. Check that Windows Firewall allows MegaLAN on this network.", "FAILED") } }
        startHello(l)
    }

    fun decline() = act {
        val l = live ?: return@act
        hooks.stopRing()
        if (l.incoming && CallBus.state.value.phase == CallPhase.RINGING) {
            l.ch.post("CALL_DECLINE", mapOf("cid" to l.cid, "reason" to "declined")); end(l, "", "DECLINED")
        }
    }

    fun hangup() = act {
        val l = live ?: return@act
        if (l.incoming && CallBus.state.value.phase == CallPhase.RINGING) { decline(); return@act }
        l.ch.post("CALL_END", mapOf("cid" to l.cid, "reason" to if (l.established) "hangup" else "cancelled"))
        end(l, "", if (l.established) "COMPLETED" else "CANCELLED")
    }

    fun dismiss() = act { if (live == null) CallBus.state.value = CallState() }

    private fun sendState(l: Live) = l.ch.post("CALL_STATE", mapOf("cid" to l.cid, "muted" to l.muted,
        "video" to false, "hold" to l.hold))

    fun setMuted(on: Boolean) = act { live?.let { it.muted = on; update { s -> s.copy(muted = on) }; sendState(it) } }

    fun setHold(on: Boolean) = act {
        val l = live ?: return@act
        if (!l.established) return@act
        l.hold = on
        update { it.copy(hold = on) }
        sendState(l)
    }

    fun setSpeaker(on: Boolean) {
        hooks.speaker(on); update { it.copy(speaker = on) }
        runCatching { live?.echo?.enabled = on }   // phone-to-phone calls: echo cancelling only matters on the loudspeaker
    }

    fun disconnected(peer: String) = act {
        val l = live?.takeIf { it.peer == peer } ?: return@act
        if (!((l.screen || l.viaTcp) && l.established)) { end(l, "The connection was lost", "FAILED"); return@act }
        // A screen session or a phone-to-phone call waits a little for the connection to come back (MegaLAN reconnects by itself) before giving up.
        update { it.copy(reconnecting = true) }
        scope.launch { repeat(25) { delay(1_000); if (channel(peer) != null) { act { if (live === l) update { s -> s.copy(reconnecting = false) } }; return@launch } }
            act { if (live === l && channel(peer) == null) end(l, "The connection was lost", "FAILED") } }
    }

    fun stopNow() { live?.let { close(it) } }

    // -- signalling
    internal fun handle(ch: Channel, env: Envelope) = act {
        val b = env.body
        val peer = ch.auth.peerId
        if (env.type == "CALL_INVITE") { onInvite(ch, b); return@act }
        val l = live ?: return@act
        if (l.peer != peer || b["cid"] != l.cid) return@act
        when (env.type) {
            "CALL_RINGING" -> if (!l.incoming && CallBus.state.value.phase == CallPhase.CALLING)
                update { it.copy(phase = CallPhase.RINGING) }
            "CALL_ACCEPT" -> if (!l.incoming && (l.screen || l.viaTcp) && !l.established) {
                l.jobs.forEach { it.cancel() }; l.jobs.clear()
                l.established = true; connected(l)
            } else if (!l.incoming && l.remote == null && CallBus.state.value.phase <= CallPhase.RINGING) {
                val port = b["port"] as Long
                if (port !in 1L..65535L) return@act
                l.remote = ch.socket.inetAddress to port.toInt()
                l.jobs.forEach { it.cancel() }; l.jobs.clear()
                update { it.copy(phase = CallPhase.CONNECTING) }
                l.jobs += scope.launch { delay(if (l.screen) SCREEN_CONNECT_MS else CONNECT_MS); act { if (live === l && !l.established)
                    end(l, "Could not establish a media connection. Check that Windows Firewall allows MegaLAN on this network.", "FAILED") } }
                startHello(l)
            }
            "CALL_DECLINE" -> if (!l.incoming) end(l, (b["reason"] as? String)?.let { if (it == "dnd") "Do not disturb is on" else "Declined" } ?: "Declined", "DECLINED")
            "CALL_BUSY" -> if (!l.incoming) end(l, "Busy in another call", "BUSY")
            "CALL_END" -> end(l, if (l.incoming && !l.established) "Missed call" else "Call ended",
                if (l.established) "COMPLETED" else if (l.incoming) "MISSED" else "CANCELLED")
            "CALL_SCREEN" -> if (l.screen && !l.sharing && l.established)
                (b["jpeg"] as? ByteArray)?.let { jpeg -> BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { CallBus.remoteScreen.value = it } }
            "CALL_SCREEN_AUDIO" -> if (l.screen && !l.sharing && l.established) (b["pcm"] as? ByteArray)?.let { l.sound.play(it) }
            "CALL_VOICE" -> if (l.viaTcp && l.established) {
                val pcm = b["pcm"] as? ByteArray
                if (pcm != null && pcm.size == Media.FRAME_BYTES) { l.lastPacket = System.currentTimeMillis(); l.jitter.push((b["seq"] as Number).toLong(), pcm) }
            }
            "CALL_STATE" -> update { it.copy(remoteMuted = b["muted"] == true, remoteHold = b["hold"] == true) }
        }
    }

    private fun onInvite(ch: Channel, b: Map<String, Any?>) {
        val peer = ch.auth.peerId
        val cid = b["cid"] as String
        val port = b["port"] as Long
        val mode = b["mode"] as? String
        if (mode == "REMOTE") { ch.post("CALL_DECLINE", mapOf("cid" to cid, "reason" to "declined")); return }   // this phone cannot be viewed or controlled
        if ((mode != "SCREEN" && mode != "VOICE" && port !in 1L..65535L) || !cid.matches(Regex("[0-9a-f]{32}"))) return
        if (store.contact(peer)?.state != "ACCEPTED" || store.callKnown(cid)) return
        if (live != null || busyElsewhere()) { ch.post("CALL_BUSY", mapOf("cid" to cid)); return }
        val video = false   // video calls were removed: an invite that asks for video is answered as a voice call
        if (doNotDisturb()) {
            store.addCall(cid, peer, nameOf(peer), true, video); store.finishCall(cid, 0, "DECLINED")
            ch.post("CALL_DECLINE", mapOf("cid" to cid, "reason" to "dnd")); return
        }
        val screen = b["mode"] == "SCREEN"
        val l = Live(cid, peer, ch, true, video)
        l.screen = screen
        l.viaTcp = mode == "VOICE"
        if (l.viaTcp) l.jitter.prebuffer = 6
        if (port in 1L..65535L) l.remote = ch.socket.inetAddress to port.toInt()
        live = l
        CallBus.state.value = CallState(cid, peer, nameOf(peer), true, video, CallPhase.RINGING, screen = screen)
        CallBus.remoteScreen.value = null
        store.addCall(cid, peer, nameOf(peer), true, video)
        ch.post("CALL_RINGING", mapOf("cid" to cid))
        hooks.ring(nameOf(peer), screen)
        l.jobs += scope.launch { delay(ringMs() + 2_000); act { if (live === l && CallBus.state.value.phase == CallPhase.RINGING) {
            hooks.stopRing(); end(l, "Missed call", "MISSED") } } }
    }

    // -- ending
    private fun close(l: Live) {
        if (l.closed) return
        l.closed = true
        repeat(2) { l.udp(Media.BYE, ByteArray(0)) }
        l.jobs.forEach { it.cancel() }
        runCatching { l.capture?.stop(false) }; l.capture = null; l.sound.release()
        l.socket.close()
        l.workers.forEach { it.interrupt() }
    }

    private fun end(l: Live, reason: String, outcome: String) {
        if (live !== l) return
        val started = CallBus.state.value.startedAt
        val duration = if (started > 0) (System.currentTimeMillis() - started) / 1000 else 0
        close(l)
        live = null
        hooks.stopRing()
        if (l.screen) { hooks.screenMode(false); CallBus.remoteScreen.value = null } else hooks.callMode(false)
        store.finishCall(l.cid, duration, outcome)
        if (outcome == "MISSED") hooks.missed(nameOf(l.peer))
        update { it.copy(phase = CallPhase.ENDED, reason = reason) }
        scope.launch { delay(2_500); act { if (live == null) CallBus.state.value = CallState() } }
    }

    // -- media
    private fun listen(l: Live) {
        l.workers += thread(isDaemon = true) {
            val buffer = ByteArray(Media.MAX_DATAGRAM + 1)
            while (!l.closed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    l.socket.receive(packet)
                    val (kind, payload) = l.protector.open(buffer, packet.length) ?: continue
                    l.remote = packet.address to packet.port
                    l.lastPacket = System.currentTimeMillis()
                    l.heard = true
                    onMedia(l, kind, payload)
                } catch (e: Exception) { if (l.closed) return@thread }
            }
        }
    }

    private fun onMedia(l: Live, kind: Int, payload: ByteArray) {
        when (kind) {
            Media.HELLO -> if (payload.size == 10 && payload[1].toInt() and 1 == 1 && !l.established) {
                l.established = true
                act { if (live === l) connected(l) }
            }
            Media.AUDIO -> if (l.established && payload.size == 5 + Media.FRAME_BYTES && payload[4] == 0.toByte()) {
                val ts = java.nio.ByteBuffer.wrap(payload, 0, 4).int.toLong() and 0xFFFFFFFFL
                l.jitter.push(ts / Media.FRAME_SAMPLES, payload.copyOfRange(5, payload.size))
            }
            Media.SCREEN -> if (l.established && !l.sharing) l.screenIn.add(payload)?.let { jpeg ->
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let { CallBus.remoteScreen.value = it }
            }
            Media.PING -> if (payload.size == 9 && payload[0] == 0.toByte()) l.udp(Media.PING, payload.copyOf().also { it[0] = 1 })
            Media.FEEDBACK -> if (payload.size == 4) l.peerLoss = (java.nio.ByteBuffer.wrap(payload).short.toInt() and 0xFFFF) / 10
            Media.BYE -> act { if (live === l) end(l, "Call ended", if (l.established) "COMPLETED" else "CANCELLED") }
        }
    }

    private fun startHello(l: Live) {
        l.hello = scope.launch(Dispatchers.IO) {
            while (isActive) {
                l.udp(Media.HELLO, Media.hello(!l.incoming, l.heard, Protocol.randomBytes(8)))
                if (l.established) {
                    val now = System.currentTimeMillis()
                    l.udp(Media.PING, Media.ping(false, now))
                    l.udp(Media.FEEDBACK, Media.feedback(l.jitter.lossPercent * 10, 0))
                    l.jitter.resetStats()
                    val idle = now - l.lastPacket
                    update { it.copy(reconnecting = idle > STALL_MS, lossPercent = l.peerLoss) }
                    if (idle > DEAD_MS) act { if (live === l) end(l, "The call connection was lost", "FAILED") }
                }
                delay(if (l.established) 1_000 else 100)
            }
        }
        l.jobs += l.hello!!
    }

    private fun connected(l: Live) {
        l.jobs.filter { it !== l.hello }.forEach { it.cancel() }   // the timers; the hello loop keeps running
        update { it.copy(phase = CallPhase.CONNECTED, startedAt = System.currentTimeMillis()) }
        if (l.screen) {               // a screen session carries pictures only: no microphone, no speaker
            if (l.sharing) l.ch.post("CALL_STATE", mapOf("cid" to l.cid, "muted" to true, "video" to false, "share" to true))   // lets the viewer's PC know a picture is coming
            return
        }
        hooks.callMode(true)
        startAudio(l)
        sendState(l)
    }

    /** One 20 ms frame as a message on the open connection. When the connection is behind, the frame is dropped rather than delaying the voice. */
    private fun sendVoice(l: Live, frame: ByteArray) {
        if (!l.established || l.closed) return
        val ch = channel(l.peer) ?: return
        if (ch.backlog > 6) return
        ch.post("CALL_VOICE", mapOf("cid" to l.cid, "seq" to l.voiceSeq++, "pcm" to frame.copyOf()))
    }

    @android.annotation.SuppressLint("MissingPermission")   // the screens ask for the microphone first
    private fun startAudio(l: Live) {
        l.workers += thread(isDaemon = true) {   // microphone
            val minimum = AudioRecord.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // The microphone can still be busy for a moment as the phone switches into call mode, which made a call sometimes start without
            // the other side hearing anything. Try a few times, and fall back to the plain microphone, before giving up.
            var found: AudioRecord? = null
            for (attempt in 0 until 4) {
                if (l.closed) return@thread
                val source = if (l.viaTcp || attempt >= 2) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_COMMUNICATION
                found = try {
                    AudioRecord(source, Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 8000))
                } catch (e: Exception) { null }
                if (found != null && found.state == AudioRecord.STATE_INITIALIZED) break
                found?.release(); found = null
                Thread.sleep(400)
            }
            val record = found
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                LanState.status.value = "The microphone is not available: you can listen but not speak"; record?.release(); return@thread
            }
            if (l.viaTcp) {
                // Phone to phone: the plain microphone, like the Network app. Noise suppression stacked on the phone's own call processing makes
                // speech thin, so it stays off, and echo cancelling is switched on only while the loudspeaker is in use.
                runCatching { if (AcousticEchoCanceler.isAvailable()) l.echo = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = CallBus.state.value.speaker } }
            } else {
                runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.enabled = true }
                runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.enabled = true }
            }
            val frame = ByteArray(Media.FRAME_BYTES)
            try {
                record.startRecording()
                while (!l.closed) {
                    var got = 0
                    while (got < frame.size && !l.closed) {
                        val n = record.read(frame, got, frame.size - got)
                        if (n <= 0) return@thread
                        got += n
                    }
                    var peak = 0
                    for (i in 0 until frame.size step 2) peak = maxOf(peak, Math.abs(((frame[i].toInt() and 0xFF) or (frame[i + 1].toInt() shl 8)).toShort().toInt()))
                    CallBus.level.value = peak / 32768f
                    if (!l.muted && !l.hold) { if (l.viaTcp) sendVoice(l, frame) else l.udp(Media.AUDIO, Media.audio(l.audioTs, frame)) }
                    l.audioTs += Media.FRAME_SAMPLES
                }
            } catch (e: Exception) { LanState.status.value = "Microphone error: ${e.message}"
            } finally { runCatching { record.stop() }; runCatching { l.echo?.release() }; l.echo = null; record.release() }
        }
        l.workers += thread(isDaemon = true) {   // speaker
            val size = maxOf(AudioTrack.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), Media.FRAME_BYTES * 5)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(Voice.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                track.play()
                while (!l.closed) {
                    val pcm = l.jitter.pop()
                    if (pcm == null) { Thread.sleep(5); continue }
                    if (!l.hold) track.write(pcm, 0, pcm.size)   // blocks until there is room, which sets the pace
                }
            } catch (e: Exception) {
            } finally { runCatching { track.stop() }; track.release() }
        }
    }
}
