package com.megalan.android.core

/** Local mirror of Windows meeting policy values. It does not claim to implement signed meeting logs or media forwarding. */
data class MeetingPolicy(
    val speak: String = "EVERYONE",
    val camera: String = "EVERYONE",
    val share: String = "HOST_AND_CO_HOST",
    val chat: String = "EVERYONE",
    val waitingRoom: Boolean = false,
    val record: String = "HOST_ONLY"
) {
    fun canRecord(role: MeetingRole, ended: Boolean = false) = !ended && when(record) {
        "HOST_ONLY" -> role == MeetingRole.HOST
        "HOST_AND_CO_HOST" -> role == MeetingRole.HOST || role == MeetingRole.CO_HOST
        else -> false
    }
    fun canShare(role: MeetingRole, ended: Boolean = false) = !ended && when(share) {
        "HOST_ONLY" -> role == MeetingRole.HOST
        "HOST_AND_CO_HOST" -> role != MeetingRole.PARTICIPANT
        "ALL_PARTICIPANTS" -> true
        else -> false
    }
    fun canSpeak(role: MeetingRole, muted: Boolean = false, ended: Boolean = false) = !ended && !muted && (role != MeetingRole.PARTICIPANT || speak == "EVERYONE")
}
enum class MeetingRole { HOST, CO_HOST, PARTICIPANT }

data class MeetingParticipant(val peerId: String, val displayName: String, val role: MeetingRole, val live: Boolean, val muted: Boolean = false, val camera: Boolean = false, val handRaised: Boolean = false)

class MeetingRoster {
    private val entries = LinkedHashMap<String, MeetingParticipant>()
    @Synchronized fun replace(participants: List<MeetingParticipant>) {
        require(participants.size <= 32) { "participant limit exceeded" }
        require(participants.map { it.peerId }.toSet().size == participants.size) { "duplicate participant" }
        require(participants.all { it.peerId.matches(Regex("[0-9a-f]{32}")) && it.displayName.length <= 64 }) { "invalid participant" }
        entries.clear(); participants.forEach { entries[it.peerId] = it }
    }
    @Synchronized fun snapshot(): List<MeetingParticipant> = entries.values.toList()
}
