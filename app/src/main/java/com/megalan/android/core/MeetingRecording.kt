package com.megalan.android.core

/**
 * Recording consent gate. Recording cannot begin until every currently admitted participant
 * has explicitly consented. A membership change invalidates the consent round.
 * This class does not capture or persist media; it is the policy boundary for that service.
 */
class MeetingRecording(private val meetingId: String) {
    enum class State { IDLE, REQUESTING, READY, RECORDING, STOPPED }
    data class Snapshot(val state: State, val participants: Set<String>, val consented: Set<String>, val revision: Long)

    private val participants = linkedSetOf<String>()
    private val consented = linkedSetOf<String>()
    private var state = State.IDLE
    private var revision = 0L

    @Synchronized fun snapshot() = Snapshot(state, participants.toSet(), consented.toSet(), revision)

    @Synchronized fun updateParticipants(current: Set<String>) {
        require(current.size <= 128 && current.all { it.matches(Regex("[0-9a-f]{32}")) })
        if (current != participants) {
            participants.clear(); participants.addAll(current)
            consented.clear(); revision++
            if (state == State.RECORDING || state == State.READY) state = State.STOPPED
            else if (state == State.REQUESTING) state = State.REQUESTING
        }
    }

    @Synchronized fun request(host: String, policyAllows: Boolean) {
        require(policyAllows) { "recording is disabled by meeting policy" }
        require(host in participants) { "requester is not a participant" }
        require(participants.isNotEmpty()) { "meeting has no participants" }
        check(state != State.RECORDING) { "recording already active" }
        consented.clear(); state = State.REQUESTING; revision++
    }

    @Synchronized fun respond(participant: String, allow: Boolean) {
        check(state == State.REQUESTING) { "no recording request is pending" }
        require(participant in participants) { "response from non-participant" }
        if (!allow) {
            consented.clear(); state = State.STOPPED; revision++
            return
        }
        consented += participant
        if (consented.containsAll(participants)) state = State.READY
        revision++
    }

    @Synchronized fun start() {
        check(state == State.READY && participants.isNotEmpty() && consented.containsAll(participants)) {
            "all participants must consent before recording starts"
        }
        state = State.RECORDING; revision++
    }

    @Synchronized fun stop() {
        if (state == State.RECORDING || state == State.READY || state == State.REQUESTING) {
            state = State.STOPPED; revision++
        }
    }

    fun id(): String = meetingId
}
