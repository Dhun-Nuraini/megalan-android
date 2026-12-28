package com.megalan.android

import com.megalan.android.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Properties
import kotlin.concurrent.thread

/** Compares Kotlin output with bytes produced by the real Windows Python code. */
class CompatibilityTest {
    private val props = Properties().apply {
        load(CompatibilityTest::class.java.getResourceAsStream("/vectors.properties"))
    }
    private fun v(key: String) = props.getProperty(key).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun seed(n: Int) = ByteArray(32) { n.toByte() }
    private val phone = Identity(seed(1) + seed(9))
    private val pc = Identity(seed(2) + seed(9))

    private fun hello(i: Identity, eph: Int, nonce: Int, name: String) = mapOf<String, Any?>(
        "proto" to "MEGALAN/1", "peer_id" to i.peerId, "sign_pub" to i.signPublic,
        "eph_pub" to x25519Public(seed(eph)), "nonce" to ByteArray(16) { nonce.toByte() }, "name" to name)

    @Test fun publicKeys() {
        assertArrayEquals(v("signPubA"), phone.signPublic)
        assertArrayEquals(v("ephPubB"), x25519Public(seed(4)))
    }

    @Test fun encodingHandshakeAndKeys() {
        val a = hello(phone, 3, 5, "Phone é 😀")
        val b = hello(pc, 4, 6, "PC")
        val id = ByteArray(16) { 7 }
        assertArrayEquals(v("helloA"), Protocol.pack("HELLO", a, id, 1_790_000_000_000))
        assertArrayEquals(v("helloB"), Codec.encode(b))
        val th = Handshake.transcript(a, b)
        assertArrayEquals(v("transcript"), th)
        assertArrayEquals(v("respSig"), pc.sign("MEGALAN/1 resp".toByteArray() + th))
        assertArrayEquals(v("initSig"), phone.sign("MEGALAN/1 init".toByteArray() + th))
        val k = Handshake.keys(seed(3), x25519Public(seed(4)), th)
        assertArrayEquals(v("keyAB"), k.aToB)
        assertArrayEquals(v("keyBA"), k.bToA)
        assertArrayEquals(v("media"), k.media)
        val s = Session(k.aToB, k.bToA)
        assertArrayEquals(v("pingCipher0"), s.encrypt(v("ping")))
        assertArrayEquals(v("pingCipher1"), s.encrypt(v("ping")))
    }

    @Test fun announcementAndSafetyNumber() {
        assertEquals(pc.peerId, Announcements.parse(v("announce")).peerId)
        assertEquals(String(v("safety")), safetyNumber(phone.signPublic, pc.signPublic))
    }

    @Test fun tamperedAnnouncementIsRejected() {
        val bad = v("announce").also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows(Exception::class.java) { Announcements.parse(bad) }
    }

    @Test fun handshakeOverSocket() {
        ServerSocket(0).use { server ->
            var other: AuthResult? = null
            val t = thread {
                server.accept().use {
                    other = Handshake.respond(DataInputStream(it.getInputStream()), DataOutputStream(it.getOutputStream()), pc, "PC")
                }
            }
            val mine = Socket("127.0.0.1", server.localPort).use {
                Handshake.initiate(DataInputStream(it.getInputStream()), DataOutputStream(it.getOutputStream()), phone, "Phone", pc.peerId)
            }
            t.join(5000)
            assertArrayEquals(mine.mediaSecret, other!!.mediaSecret)
            assertEquals("ok", String(other!!.session.decrypt(mine.session.encrypt("ok".toByteArray()))))
        }
    }

    @Test fun screenFramesFragmentAndReassemble() {
        val jpeg = ByteArray(18_000) { (it * 31).toByte() }
        val fragments = Media.fragment(jpeg, 4, 1_790_000_000_000)
        assertTrue(fragments.size > 1)
        val reassembler = Media.Reassembler()
        var rebuilt: ByteArray? = null
        fragments.reversed().forEach { rebuilt = reassembler.add(it) ?: rebuilt }
        assertArrayEquals(jpeg, rebuilt)
    }

    @Test fun manifestHashAndNamesMatchWindows() {
        val entries = listOf(Entry("docs", -1, ByteArray(32)), Entry("docs/a é.txt", 5, ByteArray(32) { 8 }))
        assertArrayEquals(v("manifestHash"), Manifest.hash(entries))
        for (i in 0..5) assertEquals(String(v("nameOut$i")), Manifest.sanitize(String(v("nameIn$i"))))
    }

    @Test fun unsafeManifestsAreRejected() {
        for (path in listOf("../x", "/x", "a//b", "c:\\x")) {
            assertThrows(ProtocolError::class.java) {
                Manifest.validate("FOLDER", listOf(Entry(path, 1, ByteArray(32))), 1, 1, 0)
            }
        }
    }

    @Test fun mediaPacketsMatchWindows() {
        val cid = "07".repeat(16)
        val (send, receive) = Media.keys(v("media"), cid, true)
        assertArrayEquals(v("mediaSend"), send)
        assertArrayEquals(v("mediaRecv"), receive)
        val p = Media.Protector(send, receive, cid)
        assertArrayEquals(v("packet0"), p.protect(Media.HELLO, "0123456789".toByteArray()))
        val opened = p.open(v("packetFromPc"))!!
        assertEquals(Media.SCREEN, opened.first)
        assertEquals("frame", String(opened.second))
        assertNull(p.open(v("packetFromPc")))   // replay
    }

    @Test fun groupHistoryFromWindowsReplays() {
        val group = Group()
        for (i in 0..4) group.apply(Group.parse(v("groupOp$i")))
        assertEquals("Lab", group.name)
        assertEquals(listOf(pc.peerId), group.members.keys.toList())
        assertEquals("OWNER", group.role(pc.peerId))   // ownership passed on when the owner left
    }

    @Test fun groupOperationsMatchWindows() {
        val nonce = ByteArray(16) { 9 }
        val gid = Group.deriveId(phone.signPublic, nonce)
        val built = Group.build(phone, null, "CREATE",
            mapOf("name" to "Study é", "nonce" to nonce, "pub" to phone.signPublic), gid, 1_790_000_000_000)
        assertArrayEquals(v("groupOp0"), built)
    }

    @Test fun replayedGroupOperationIsRejected() {
        val group = Group()
        group.apply(Group.parse(v("groupOp0")))
        assertThrows(GroupError::class.java) { group.apply(Group.parse(v("groupOp0"))) }
    }

    @Test fun voiceWavFromWindowsParsesAndHasSamePeaks() {
        val wav = v("voiceWav")
        val info = Voice.parse(wav)
        assertEquals(1, info.channels); assertEquals(2, info.width); assertEquals(16000, info.rate)
        assertEquals(1.0, info.duration, 0.001)
        val expected = String(v("voicePeaks")).split(" ").map { it.toFloat() }
        val actual = Voice.peaks(wav)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i].toDouble(), actual[i].toDouble(), 0.002)
    }

    @Test fun voiceWavWrittenHereHasTheSameFormat() {
        val pcm = ByteArray(32000) { (it % 97).toByte() }
        val wav = Voice.wav(pcm)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals(16000, Voice.parse(wav).rate)
        assertArrayEquals(v("voiceWav").copyOf(44).copyOfRange(0, 4), wav.copyOf(4))
    }

    @Test fun truncatedVoiceNoteIsRejected() {
        assertThrows(VoiceError::class.java) { Voice.parse(v("voiceWav").copyOf(5000)) }
    }

    @Test fun callPacketsMatchWindows() {
        assertArrayEquals(v("callHello"), Media.hello(false, true, ByteArray(8) { it.toByte() }))
        assertArrayEquals(v("callAudio"), Media.audio(1920, v("callPcm")))
        assertArrayEquals(v("callFeedback"), Media.feedback(25, 40))
        assertArrayEquals(v("callPing"), Media.ping(false, 123456789))
    }

    @Test fun videoFragmentsMatchWindowsAndRebuild() {
        val bytes = v("callFragments")
        val expected = ArrayList<ByteArray>()
        var at = 0
        while (at < bytes.size) {
            val n = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
            expected.add(bytes.copyOfRange(at + 2, at + 2 + n)); at += 2 + n
        }
        val mine = Media.fragment(v("callJpeg"), 77, 4242)
        assertEquals(expected.size, mine.size)
        for (i in mine.indices) assertArrayEquals(expected[i], mine[i])
        val rebuilt = Media.Reassembler()
        var done: ByteArray? = null
        for (f in mine) rebuilt.add(f)?.let { done = it }
        assertArrayEquals(v("callJpeg"), done)
    }
}
