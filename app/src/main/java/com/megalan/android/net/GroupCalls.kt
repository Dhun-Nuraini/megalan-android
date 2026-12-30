package com.megalan.android.net

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.megalan.android.Store
import com.megalan.android.core.Envelope
import com.megalan.android.core.Identity
import com.megalan.android.core.Media
import com.megalan.android.core.MeetingLog
import com.megalan.android.core.Protocol
import com.megalan.android.core.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

enum class GroupPhase { IDLE, INVITED, JOINING, LIVE, ENDED }

data class GroupPerson(val id: String, val name: String, val muted: Boolean, val live: Boolean, val me: Boolean = false)

data class GroupCallState(
    val mid: String = "",
    val title: String = "",
    val host: String = "",
    val iAmHost: Boolean = false,
    val phase: GroupPhase = GroupPhase.IDLE,
    val status: String = "",
    val muted: Boolean = false,
    val speaker: Boolean = false,
    val people: List<GroupPerson> = emptyList(),
    val startedAt: Long = 0,
    val reason: String = "",
)

object GroupCallBus { val state = MutableStateFlow(GroupCallState()) }

private const val GROUP_JOIN_MS = 15_000L
private const val GROUP_INVITE_MS = 45_000L
private const val GROUP_DEAD_MS = 15_000L
private const val MAX_INVITED = 40

/** One 20 ms frame from each speaker, mixed with clipping. */
private class GroupMixer {
    private val slots = ConcurrentHashMap<Int, Jitter>()

    fun push(slot: Int, ts: Long, pcm: ByteArray) {
        if (slots.size >= 64 && !slots.containsKey(slot)) return
        slots.getOrPut(slot) { Jitter() }.push((ts and 0xFFFFFFFFL) / Media.FRAME_SAMPLES, pcm)
    }

    fun drop(slot: Int) { slots.remove(slot) }

    fun mix(): ByteArray? {
        val a = IntArray(Media.FRAME_SAMPLES)
        var any = false
        for (jitter in slots.values) {
            val f = jitter.pop() ?: continue
            any = true
            for (i in 0 until Media.FRAME_SAMPLES) a[i] += ((f[2 * i].toInt() and 0xFF) or (f[2 * i + 1].toInt() shl 8)).toShort().toInt()
        }
        if (!any) return null
        val out = ByteArray(Media.FRAME_BYTES)
        for (i in a.indices) {
            val v = a[i].coerceIn(-32768, 32767)
            out[2 * i] = v.toByte(); out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }
}

/**
 * Group voice calls, in the same MEGALAN/1 form the PC uses (communication/meeting_manager.py): a signed meeting log, one
 * media link per person to the host, and the host relays each speaker to everyone else. This phone can start a call from a
 * group (it is the host) or join a call hosted by a PC or another phone. It cannot take over as host if the host leaves.
 */
class GroupCalls internal constructor(
    private val identity: Identity,
    private val store: Store,
    private val scope: CoroutineScope,
    private val channel: (String) -> Channel?,
    private val ensure: (String) -> Channel?,
    private val hooks: CallHooks,
    private val busyElsewhere: () -> Boolean,
    private val doNotDisturb: () -> Boolean,
    private val myName: () -> String,
) {
    private class Link(val peer: String, val slot: Int, val ch: Channel, mid: String, initiator: Boolean) {
        val socket = DatagramSocket(0)
        val protector: Media.Protector
        @Volatile var remote: Pair<InetAddress, Int>? = null
        @Volatile var heard = false
        @Volatile var live = false
        @Volatile var closed = false
        @Volatile var muted = false
        @Volatile var lastPacket = System.currentTimeMillis()
        val jobs = ArrayList<Job>()

        init {
            val (send, receive) = Media.keys(ch.auth.mediaSecret, mid, initiator)
            protector = Media.Protector(send, receive, mid)
        }

        fun udp(kind: Int, payload: ByteArray) {
            val (host, port) = remote ?: return
            runCatching {
                val data = protector.protect(kind, payload)
                socket.send(DatagramPacket(data, data.size, host, port))
            }
        }
    }

    private class Session(val mid: String, val title: String, val gid: String, val host: String, val iAmHost: Boolean, val log: MeetingLog) {
        val links = ConcurrentHashMap<String, Link>()
        val mixer = GroupMixer()
        val levels = ConcurrentHashMap<Int, Pair<Double, Long>>()      // host: how loudly each speaker has been talking lately
        val jobs = ArrayList<Job>()
        val workers = ArrayList<Thread>()
        val roster = ConcurrentHashMap<String, GroupPerson>()    // what the host last told us (when we are not the host)
        @Volatile var nextSlot = 1
        @Volatile var mySlot = 0
        @Volatile var closed = false
        @Volatile var live = false
        @Volatile var muted = false
        @Volatile var audioStarted = false
        var audioTs = 0L
        var hostCh: Channel? = null
    }

    @Volatile private var session: Session? = null
    private val seen = HashSet<String>()     // invitations already answered: a repeated one is ignored
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private fun act(block: () -> Unit) { scope.launch(serial) { runCatching(block).onFailure { android.util.Log.e("MegaLAN", "group call", it) } } }
    private fun update(change: (GroupCallState) -> GroupCallState) { GroupCallBus.state.value = change(GroupCallBus.state.value) }

    val active: Boolean get() = session != null
    private val me get() = identity.peerId
    private fun nameOf(peer: String, fallback: String = "") = store.contact(peer)?.name ?: fallback.ifBlank { peer.take(8) }

    // -- starting a call from a group
    fun start(gid: String) = act {
        if (session != null || busyElsewhere()) { LanState.status.value = "Finish the current call first"; return@act }
        val group = store.groups.state(gid) ?: return@act
        if (!group.can(me, "START_VOICE_CALL")) { LanState.status.value = "You are not allowed to start a call in this group"; return@act }
        val others = group.members.filterKeys { it != me }.entries.take(MAX_INVITED)
        if (others.isEmpty()) { LanState.status.value = "Nobody else is in this group"; return@act }
        val title = group.name.take(64).ifBlank { "Group call" }
        val log = MeetingLog()
        val first = log.create(identity, title, "CALL")
        for ((id, member) in others) log.invite(identity, member.pub, nameOf(id, member.name).take(64))
        val mid = log.snapshot().id ?: return@act
        val s = Session(mid, title, gid, me, true, log)
        session = s
        s.live = true
        seen.add(mid)
        store.addCall(mid, gid, title, false, false)   // shows in the call list like any other call
        GroupCallBus.state.value = GroupCallState(mid, title, me, true, GroupPhase.LIVE, "Calling the group…", startedAt = System.currentTimeMillis())
        hooks.callMode(true)
        startAudio(s)
        publish(s)
        s.jobs += scope.launch(Dispatchers.IO) { while (isActive && !s.closed) { delay(1_000); act { if (session === s) publish(s) } } }
        for ((id, _) in others) inviteLoop(s, id, first)
    }

    private fun inviteLoop(s: Session, peer: String, op: ByteArray) {
        s.jobs += scope.launch(Dispatchers.IO) {
            for (wait in longArrayOf(0, 3_000, 8_000, 15_000, 30_000, 60_000, 60_000)) {   // someone just starting the app is tried again
                delay(wait)
                if (s.closed || s.links.containsKey(peer)) return@launch
                val ch = channel(peer) ?: ensure(peer)
                if (ch != null) {
                    val body = mutableMapOf<String, Any?>("mid" to s.mid, "kind" to "CALL", "title" to s.title, "video" to false, "op" to op)
                    if (s.gid.isNotEmpty()) body["gid"] = s.gid
                    ch.post("MEET_INVITE", body)
                    return@launch
                }
            }
        }
    }

    // -- answering an invitation
    fun accept() = act {
        val s = session ?: return@act
        if (s.iAmHost || GroupCallBus.state.value.phase != GroupPhase.INVITED) return@act
        hooks.stopRing()
        val ch = ensure(s.host)
        if (ch == null) { end(s, "The host is offline"); return@act }
        s.hostCh = ch
        val link = Link(s.host, 0, ch, s.mid, true)
        s.links[s.host] = link
        update { it.copy(phase = GroupPhase.JOINING, status = "Joining…") }
        startLink(s, link)                      // listens now; the greeting starts when the host answers with its port
        ch.post("MEET_JOIN", mapOf("mid" to s.mid, "port" to link.socket.localPort.toLong(), "video" to false))
        s.jobs += scope.launch { delay(GROUP_JOIN_MS); act { if (session === s && !s.live) end(s, "Could not connect to the host. Check that Windows Firewall allows MegaLAN on this network.") } }
    }

    fun decline() = act {
        val s = session ?: return@act
        if (s.iAmHost || GroupCallBus.state.value.phase != GroupPhase.INVITED) return@act
        hooks.stopRing()
        channel(s.host)?.post("MEET_DENY", mapOf("mid" to s.mid, "reason" to "declined"))
        end(s, "")
    }

    fun leave() = act { session?.let { end(it, "") } }
    fun dismiss() = act { if (session == null) GroupCallBus.state.value = GroupCallState() }
    fun stopNow() { session?.let { end(it, "Stopped") } }

    fun setMuted(on: Boolean) = act {
        val s = session ?: return@act
        s.muted = on
        if (s.iAmHost) broadcastRoster(s) else s.hostCh?.post("MEET_SELF", mapOf("mid" to s.mid, "muted" to on, "cam" to false, "hand" to false))
        publish(s)
    }

    fun setSpeaker(on: Boolean) { hooks.speaker(on); update { it.copy(speaker = on) } }

    // -- messages (Node routes every MEET_ type here)
    internal fun handle(ch: Channel, env: Envelope) = act {
        val b = env.body
        val peer = ch.auth.peerId
        if (env.type == "MEET_INVITE") { onInvite(ch, b); return@act }
        val s = session ?: return@act
        if (b["mid"] != s.mid) return@act
        when (env.type) {
            "MEET_JOIN" -> if (s.iAmHost) onJoin(s, ch, b)
            "MEET_JOINED" -> if (!s.iAmHost && peer == s.host) {
                val port = b["port"] as Long
                val link = s.links[s.host] ?: return@act
                if (port !in 1L..65535L) return@act
                s.mySlot = (b["slot"] as Long).toInt()
                link.remote = ch.socket.inetAddress to port.toInt()
                greet(s, link)
            }
            "MEET_WAIT" -> if (!s.iAmHost && peer == s.host) update { it.copy(status = "Waiting for the host to let you in…") }
            "MEET_DENY" -> if (!s.iAmHost && peer == s.host) end(s, when (b["reason"]) {
                "removed" -> "You were removed from the call"; "locked" -> "The call is locked"; "not invited" -> "You are not invited to this call"
                "full" -> "The call is full"; "busy" -> "The host is busy"; "dnd" -> "The host is not available"; else -> "The host did not let you in" })
            "MEET_LOG" -> if (!s.iAmHost && peer == s.host) {
                for (raw in b["ops"] as List<*>) {
                    val bytes = raw as? ByteArray ?: break
                    runCatching { s.log.accept(bytes) }      // one already known (the first) is simply refused
                }
                if (s.log.snapshot().ended) end(s, "The call was ended by the host")
            }
            "MEET_ROSTER" -> if (!s.iAmHost && peer == s.host) {
                s.roster.clear()
                for (e in b["entries"] as List<*>) {
                    val m = e as? Map<*, *> ?: continue
                    val id = m["id"] as? String ?: continue
                    s.roster[id] = GroupPerson(id, if (id == me) "You" else nameOf(id, m["name"] as? String ?: ""), m["muted"] == true || m["hm"] == true, m["live"] == true, id == me)
                }
                publish(s)
            }
            "MEET_SELF" -> if (s.iAmHost) { s.links[peer]?.let { it.muted = b["muted"] == true; broadcastRoster(s) } }
            "MEET_LEAVE" -> if (s.iAmHost) dropLink(s, peer)
        }
    }

    private fun onInvite(ch: Channel, b: Map<String, Any?>) {
        val peer = ch.auth.peerId
        val mid = b["mid"] as String
        val gid = b["gid"] as? String
        if (!seen.add(mid)) return
        if (session != null || busyElsewhere()) { ch.post("MEET_DENY", mapOf("mid" to mid, "reason" to "busy")); return }
        val log = MeetingLog()
        try { log.accept(b["op"] as ByteArray) } catch (e: Exception) { return }
        val snap = log.snapshot()
        if (snap.id != mid || snap.host != peer || snap.kind != b["kind"] || snap.title != b["title"]) return   // it must come from the call's own creator
        if (gid != null) {
            val g = store.groups.state(gid)
            if (g == null || me !in g.members || !g.can(peer, "START_VOICE_CALL")) return
        } else if (store.contact(peer)?.state != "ACCEPTED") return
        if (doNotDisturb()) { ch.post("MEET_DENY", mapOf("mid" to mid, "reason" to "dnd")); return }
        val title = snap.title ?: "Group call"
        val s = Session(mid, title, gid ?: "", peer, false, log)
        s.hostCh = ch
        session = s
        GroupCallBus.state.value = GroupCallState(mid, title, peer, false, GroupPhase.INVITED, "Group call from ${nameOf(peer)}", people = listOf(GroupPerson(peer, nameOf(peer), false, true)))
        store.addCall(mid, peer, title, true, false)
        hooks.ring(title, false)
        s.jobs += scope.launch { delay(GROUP_INVITE_MS); act { if (session === s && GroupCallBus.state.value.phase == GroupPhase.INVITED) { hooks.stopRing(); hooks.missed(title); end(s, "Missed group call") } } }
    }

    // -- the host admits people
    private fun onJoin(s: Session, ch: Channel, b: Map<String, Any?>) {
        val peer = ch.auth.peerId
        val snap = s.log.snapshot()
        if (peer !in snap.members || peer in snap.banned || snap.locked) { ch.post("MEET_DENY", mapOf("mid" to s.mid, "reason" to if (peer in snap.banned) "removed" else if (snap.locked) "locked" else "not invited")); return }
        val port = b["port"] as Long
        if (port !in 1L..65535L) return
        s.links.remove(peer)?.let { closeLink(it) }
        val link = Link(peer, s.nextSlot++, ch, s.mid, false)
        link.remote = ch.socket.inetAddress to port.toInt()
        s.links[peer] = link
        startLink(s, link)
        greet(s, link)
        ch.post("MEET_JOINED", mapOf("mid" to s.mid, "slot" to link.slot.toLong(), "port" to link.socket.localPort.toLong()))
        for (chunk in s.log.history().chunked(30)) ch.post("MEET_LOG", mapOf("mid" to s.mid, "ops" to chunk))
        publish(s)
    }

    private fun dropLink(s: Session, peer: String) {
        val link = s.links.remove(peer) ?: return
        s.mixer.drop(link.slot); s.levels.remove(link.slot)
        closeLink(link)
        broadcastRoster(s)
        publish(s)
    }

    private fun closeLink(l: Link) {
        if (l.closed) return
        l.closed = true
        repeat(2) { l.udp(Media.BYE, ByteArray(0)) }
        l.jobs.forEach { it.cancel() }
        l.socket.close()
    }

    private fun broadcastRoster(s: Session) {
        if (!s.iAmHost) return
        val entries = buildList {
            add(entry(me, 0, "You", s.muted, true))
            for (l in s.links.values) add(entry(l.peer, l.slot, nameOf(l.peer), l.muted, l.live))
        }
        for (l in s.links.values) if (l.live) l.ch.post("MEET_ROSTER", mapOf("mid" to s.mid, "entries" to entries))
    }

    private fun entry(id: String, slot: Int, name: String, muted: Boolean, live: Boolean): Map<String, Any?> = mapOf(
        "id" to id, "slot" to slot.toLong(), "name" to (if (id == me) myName() else name).take(64), "muted" to muted, "hm" to false,
        "cam" to false, "hand" to false, "live" to live, "share" to false, "rec" to false)

    private fun publish(s: Session) {
        val people = if (s.iAmHost) {
            val snap = s.log.snapshot()
            listOf(GroupPerson(me, "You", s.muted, true, true)) + snap.members.filterKeys { it != me }.map { (id, m) ->
                val l = s.links[id]
                GroupPerson(id, nameOf(id, m.name), l?.muted == true, l?.live == true)
            }
        } else if (s.roster.isNotEmpty()) s.roster.values.sortedBy { if (it.me) 0 else 1 } else listOf(GroupPerson(s.host, nameOf(s.host), false, s.live))
        update { it.copy(muted = s.muted, people = people) }
    }

    // -- media
    private fun startLink(s: Session, l: Link) {
        s.workers += thread(isDaemon = true) {
            val buffer = ByteArray(Media.MAX_DATAGRAM + 1)
            while (!l.closed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    l.socket.receive(packet)
                    val (kind, payload) = l.protector.open(buffer, packet.length) ?: continue
                    l.remote = packet.address to packet.port
                    l.lastPacket = System.currentTimeMillis()
                    l.heard = true
                    onMedia(s, l, kind, payload)
                } catch (e: Exception) { if (l.closed) return@thread }
            }
        }
        if (s.iAmHost) greet(s, l)
    }

    /** Sends the greeting until the other side answers, then pings; the link is dropped if it goes quiet. */
    private fun greet(s: Session, l: Link) {
        if (l.jobs.isNotEmpty()) return
        l.jobs += scope.launch(Dispatchers.IO) {
            while (isActive && !l.closed) {
                l.udp(Media.HELLO, Media.hello(!s.iAmHost, l.heard, Protocol.randomBytes(8)))
                if (l.live) {
                    val now = System.currentTimeMillis()
                    l.udp(Media.PING, Media.ping(false, now))
                    if (now - l.lastPacket > GROUP_DEAD_MS) {
                        act { if (session === s) if (s.iAmHost) dropLink(s, l.peer) else end(s, "The connection to the host was lost") }
                        return@launch
                    }
                }
                delay(if (l.live) 1_000 else 100)
            }
        }
    }

    private fun onMedia(s: Session, l: Link, kind: Int, payload: ByteArray) {
        when (kind) {
            Media.HELLO -> if (payload.size == 10 && payload[1].toInt() and 1 == 1 && !l.live) {
                l.live = true
                act { if (session === s) linkUp(s, l) }
            }
            Media.AUDIO -> if (s.iAmHost && l.live && payload.size == 5 + Media.FRAME_BYTES && payload[4] == 0.toByte()) {
                val ts = ByteBuffer.wrap(payload, 0, 4).int.toLong() and 0xFFFFFFFFL
                val pcm = payload.copyOfRange(5, payload.size)
                s.mixer.push(l.slot, ts, pcm)
                if (worthForwarding(s, l.slot, pcm)) forward(s, l.slot, ts, pcm, l.peer)
            }
            Media.MAUDIO -> if (!s.iAmHost && l.live && payload.size == 7 + Media.FRAME_BYTES && payload[6] == 0.toByte()) {
                val b = ByteBuffer.wrap(payload)
                val slot = b.short.toInt() and 0xFFFF
                val ts = b.int.toLong() and 0xFFFFFFFFL
                if (slot != s.mySlot) s.mixer.push(slot, ts, payload.copyOfRange(7, payload.size))
            }
            Media.PING -> if (payload.size == 9 && payload[0] == 0.toByte()) l.udp(Media.PING, payload.copyOf().also { it[0] = 1 })
            Media.BYE -> act { if (session === s) { if (s.iAmHost) dropLink(s, l.peer) else end(s, "The host ended the call") } }
        }
    }

    private fun linkUp(s: Session, l: Link) {
        if (s.iAmHost) { broadcastRoster(s); publish(s); return }
        s.live = true
        s.jobs.forEach { it.cancel() }               // the join time-out
        update { it.copy(phase = GroupPhase.LIVE, status = "", startedAt = System.currentTimeMillis()) }
        hooks.callMode(true)
        startAudio(s)
        s.hostCh?.post("MEET_SELF", mapOf("mid" to s.mid, "muted" to s.muted, "cam" to false, "hand" to false))
        publish(s)
    }

    /**
     * In a big call everybody hears at most the three loudest speakers at any moment, so each listener receives a few streams however large
     * the group is (the same rule the PC host uses). In a small call (up to four people) everyone is forwarded.
     */
    private fun worthForwarding(s: Session, slot: Int, pcm: ByteArray): Boolean {
        val now = System.currentTimeMillis()
        var sum = 0.0
        for (i in 0 until pcm.size / 2) { val v = ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)).toShort().toDouble(); sum += v * v }
        val level = Math.sqrt(sum / (pcm.size / 2)) / 32768.0
        val old = s.levels[slot]?.first ?: level
        s.levels[slot] = (0.6 * old + 0.4 * level) to now
        if (1 + s.links.values.count { it.live } <= 4) return true
        val top = s.levels.entries.filter { now - it.value.second < 1_500 }.sortedByDescending { it.value.first }.take(3).map { it.key }
        return slot in top
    }

    /** Sends one speaker's frame to everyone except where it came from. */
    private fun forward(s: Session, slot: Int, ts: Long, pcm: ByteArray, except: String?) {
        val payload = ByteBuffer.allocate(7 + pcm.size).putShort(slot.toShort()).putInt(ts.toInt()).put(0).put(pcm).array()
        for (l in s.links.values) if (l.live && l.peer != except) l.udp(Media.MAUDIO, payload)
    }

    @SuppressLint("MissingPermission")   // the screens ask for the microphone first
    private fun startAudio(s: Session) {
        if (s.audioStarted) return
        s.audioStarted = true
        s.workers += thread(isDaemon = true) {   // microphone
            val minimum = AudioRecord.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 8000))
            } catch (e: Exception) { null }
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                LanState.status.value = "The microphone is not available: you can listen but not speak"; record?.release(); return@thread
            }
            runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.enabled = true }
            runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.enabled = true }
            val frame = ByteArray(Media.FRAME_BYTES)
            try {
                record.startRecording()
                while (!s.closed) {
                    var got = 0
                    while (got < frame.size && !s.closed) {
                        val n = record.read(frame, got, frame.size - got)
                        if (n <= 0) return@thread
                        got += n
                    }
                    if (!s.muted) {
                        val ts = s.audioTs
                        if (s.iAmHost) { if (worthForwarding(s, 0, frame)) forward(s, 0, ts, frame.copyOf(), null) }
                        else s.links[s.host]?.takeIf { it.live }?.udp(Media.AUDIO, Media.audio(ts, frame))
                    }
                    s.audioTs += Media.FRAME_SAMPLES
                }
            } catch (e: Exception) { LanState.status.value = "Microphone error: ${e.message}"
            } finally { runCatching { record.stop() }; record.release() }
        }
        s.workers += thread(isDaemon = true) {   // speaker
            val size = maxOf(AudioTrack.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), Media.FRAME_BYTES * 5)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(Voice.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
            try {
                track.play()
                while (!s.closed) {
                    val pcm = s.mixer.mix()
                    if (pcm == null) { Thread.sleep(5); continue }
                    track.write(pcm, 0, pcm.size)   // blocks until there is room, which sets the pace
                }
            } catch (e: Exception) {
            } finally { runCatching { track.stop() }; track.release() }
        }
    }

    // -- ending
    private fun end(s: Session, reason: String) {
        if (session !== s) return
        val phaseWas = GroupCallBus.state.value.phase
        session = null
        s.closed = true
        hooks.stopRing()
        if (s.iAmHost) {
            // Tell everyone the call is over, in the log they can verify, then say goodbye on the media links.
            runCatching {
                val raw = s.log.end(identity)
                for (l in s.links.values) l.ch.post("MEET_LOG", mapOf("mid" to s.mid, "ops" to listOf(raw)))
            }
        } else if (phaseWas != GroupPhase.INVITED) s.hostCh?.post("MEET_LEAVE", mapOf("mid" to s.mid))
        s.links.values.forEach { closeLink(it) }
        s.jobs.forEach { it.cancel() }
        s.workers.forEach { it.interrupt() }
        if (phaseWas == GroupPhase.LIVE || phaseWas == GroupPhase.JOINING) hooks.callMode(false)
        val started = GroupCallBus.state.value.startedAt
        runCatching { store.finishCall(s.mid, if (started > 0) (System.currentTimeMillis() - started) / 1000 else 0, if (started > 0) "COMPLETED" else if (phaseWas == GroupPhase.INVITED) "MISSED" else "CANCELLED") }
        if (reason.isEmpty() && phaseWas != GroupPhase.JOINING) { GroupCallBus.state.value = GroupCallState(); return }
        update { it.copy(phase = GroupPhase.ENDED, reason = reason.ifBlank { "Call ended" }) }
        scope.launch { delay(2_500); act { if (session == null) GroupCallBus.state.value = GroupCallState() } }
    }
}
