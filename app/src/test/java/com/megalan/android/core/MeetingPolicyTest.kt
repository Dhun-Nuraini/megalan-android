package com.megalan.android.core
import org.junit.Assert.*
import org.junit.Test
class MeetingPolicyTest {
 @Test fun defaultRecordingIsHostOnly() { val p=MeetingPolicy(); assertTrue(p.canRecord(MeetingRole.HOST)); assertFalse(p.canRecord(MeetingRole.CO_HOST)) }
 @Test fun hostAndCohostRecordingPolicy() { val p=MeetingPolicy(record="HOST_AND_CO_HOST"); assertTrue(p.canRecord(MeetingRole.CO_HOST)); assertFalse(p.canRecord(MeetingRole.PARTICIPANT)) }
 @Test fun endedMeetingCannotShare() { assertFalse(MeetingPolicy().canShare(MeetingRole.HOST, true)) }
 @Test fun mutedParticipantCannotSpeak() { assertFalse(MeetingPolicy().canSpeak(MeetingRole.HOST, muted=true)) }
 @Test fun rosterRejectsDuplicatePeers() { val r=MeetingRoster(); val p=MeetingParticipant("a".repeat(32),"A",MeetingRole.HOST,true); try { r.replace(listOf(p,p)); fail("duplicate accepted") } catch (_: IllegalArgumentException) { } }
}
