package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class MeetingLogTest {
    @Test fun createInviteAndReplayProducesSameState() {
        val host = Identity.create(); val guest = Identity.create()
        val log = MeetingLog()
        log.create(host, "LAN study", "MEETING", ByteArray(16) { it.toByte() }, 1000)
        log.invite(host, guest.signPublic, "Guest", 1001)
        val live = log.snapshot()
        val replay = MeetingLog()
        log.history().forEach(replay::accept)
        val rebuilt = replay.snapshot()
        assertEquals(live.id, rebuilt.id)
        assertEquals(live.host, rebuilt.host)
        assertEquals(live.members.keys, rebuilt.members.keys)
        assertEquals(live.sequence, rebuilt.sequence)
        assertArrayEquals(live.head, rebuilt.head)
    }

    @Test fun policyChangesAreSignedAndValidated() {
        val host = Identity.create(); val log = MeetingLog()
        log.create(host, "Call", "CALL", ByteArray(16), 100)
        log.setPolicy(host, "record", "DISABLED", 101)
        assertEquals("DISABLED", log.snapshot().policy["record"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun replayedOperationIsRejected() {
        val host = Identity.create(); val log = MeetingLog()
        val create = log.create(host, "Call", "CALL", ByteArray(16), 100)
        log.accept(create)
    }

    @Test(expected = IllegalArgumentException::class)
    fun tamperedOperationIsRejected() {
        val host = Identity.create(); val log = MeetingLog()
        val raw = log.create(host, "Call", "CALL", ByteArray(16), 100)
        val op = (Codec.decode(raw) as Map<String, Any?>).toMutableMap()
        op["title"] = "forged"
        val target = MeetingLog()
        target.accept(Codec.encode(op))
    }
}
