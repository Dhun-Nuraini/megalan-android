package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class MeetingMediaRouterTest {
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)

    @Test fun forwardsOnlyToOtherAdmittedParticipants() {
        val r = MeetingMediaRouter(); r.replaceParticipants(setOf(a, b))
        assertEquals(listOf(b), r.route(a, MeetingMediaRouter.Kind.VIDEO, 1024).recipients)
    }

    @Test fun mutedParticipantCannotPublishAudio() {
        val r = MeetingMediaRouter(); r.replaceParticipants(setOf(a, b)); r.setMuted(a, true)
        assertTrue(r.route(a, MeetingMediaRouter.Kind.AUDIO, 128).recipients.isEmpty())
        assertEquals(listOf(b), r.route(a, MeetingMediaRouter.Kind.VIDEO, 128).recipients)
    }

    @Test fun rejectsUnadmittedSenderAndOversizedPayload() {
        val r = MeetingMediaRouter(); r.replaceParticipants(setOf(a))
        assertThrows(IllegalArgumentException::class.java) { r.route(b, MeetingMediaRouter.Kind.AUDIO, 10) }
        assertThrows(IllegalArgumentException::class.java) { r.route(a, MeetingMediaRouter.Kind.VIDEO, MeetingMediaRouter.MAX_MEDIA_BYTES + 1) }
    }
}
