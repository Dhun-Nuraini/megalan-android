package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class MeetingRecordingTest {
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)

    @Test fun requiresEveryParticipantConsent() {
        val r = MeetingRecording("meeting")
        r.updateParticipants(setOf(a, b)); r.request(a, true)
        r.respond(a, true)
        assertEquals(MeetingRecording.State.REQUESTING, r.snapshot().state)
        r.respond(b, true)
        assertEquals(MeetingRecording.State.READY, r.snapshot().state)
        r.start(); assertEquals(MeetingRecording.State.RECORDING, r.snapshot().state)
    }

    @Test fun refusalStopsRequest() {
        val r = MeetingRecording("meeting")
        r.updateParticipants(setOf(a, b)); r.request(a, true); r.respond(b, false)
        assertEquals(MeetingRecording.State.STOPPED, r.snapshot().state)
        assertThrows(IllegalStateException::class.java) { r.start() }
    }

    @Test fun participantChangeInvalidatesConsentAndStopsRecording() {
        val r = MeetingRecording("meeting")
        r.updateParticipants(setOf(a)); r.request(a, true); r.respond(a, true); r.start()
        r.updateParticipants(setOf(a, b))
        assertEquals(MeetingRecording.State.STOPPED, r.snapshot().state)
        assertTrue(r.snapshot().consented.isEmpty())
    }
}
