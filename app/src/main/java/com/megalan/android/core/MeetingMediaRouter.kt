package com.megalan.android.core

/** Bounded host-side routing decision for participant media. Transport/encryption stays per peer. */
class MeetingMediaRouter {
    data class Route(val recipients: List<String>, val acceptedBytes: Int)
    private val participants = linkedSetOf<String>()
    private val muted = linkedSetOf<String>()

    @Synchronized fun replaceParticipants(ids: Set<String>) {
        require(ids.size <= MAX_PARTICIPANTS && ids.all { it.matches(Regex("[0-9a-f]{32}")) })
        participants.clear(); participants.addAll(ids)
        muted.retainAll(ids)
    }

    @Synchronized fun setMuted(peer: String, value: Boolean) {
        require(peer in participants)
        if (value) muted += peer else muted -= peer
    }

    /** Never reflect media to its sender; muted senders cannot publish audio. */
    @Synchronized fun route(sender: String, mediaKind: Kind, payloadSize: Int): Route {
        require(sender in participants) { "sender is not admitted" }
        require(payloadSize in 1..MAX_MEDIA_BYTES) { "media payload outside limits" }
        if (mediaKind == Kind.AUDIO && sender in muted) return Route(emptyList(), 0)
        return Route(participants.filter { it != sender }, payloadSize)
    }

    enum class Kind { AUDIO, VIDEO, SCREEN }
    companion object { const val MAX_PARTICIPANTS = 32; const val MAX_MEDIA_BYTES = 256 * 1024 }
}
