package com.megalan.android.core

/** Pure chess clock state. Call tick with a monotonic timestamp from the UI/service. */
data class ChessClockState(
    val whiteMillis: Long,
    val blackMillis: Long,
    val incrementMillis: Long = 0,
    val running: Boolean = false,
    val activeWhite: Boolean = true,
    val lastTickMillis: Long = 0,
    val flaggedWhite: Boolean = false,
    val flaggedBlack: Boolean = false
) {
    init {
        require(whiteMillis >= 0 && blackMillis >= 0 && incrementMillis >= 0)
    }

    fun start(nowMillis: Long): ChessClockState {
        require(nowMillis >= 0)
        check(!flaggedWhite && !flaggedBlack) { "clock has expired" }
        return copy(running = true, lastTickMillis = nowMillis)
    }

    fun pause(nowMillis: Long): ChessClockState = if (!running) this else tick(nowMillis).copy(running = false)

    /** Ends the active player's turn, charges elapsed time, then awards the increment. */
    fun completeTurn(nowMillis: Long): ChessClockState {
        val charged = if (running) tick(nowMillis) else this
        if (charged.flaggedWhite || charged.flaggedBlack) return charged.copy(running = false)
        return if (charged.activeWhite) charged.copy(
            whiteMillis = charged.whiteMillis + charged.incrementMillis,
            activeWhite = false, lastTickMillis = nowMillis
        ) else charged.copy(
            blackMillis = charged.blackMillis + charged.incrementMillis,
            activeWhite = true, lastTickMillis = nowMillis
        )
    }

    fun tick(nowMillis: Long): ChessClockState {
        if (!running || flaggedWhite || flaggedBlack) return this
        val elapsed = (nowMillis - lastTickMillis).coerceAtLeast(0)
        return if (activeWhite) {
            val left = (whiteMillis - elapsed).coerceAtLeast(0)
            copy(whiteMillis = left, lastTickMillis = nowMillis, flaggedWhite = left == 0L,
                running = left > 0L)
        } else {
            val left = (blackMillis - elapsed).coerceAtLeast(0)
            copy(blackMillis = left, lastTickMillis = nowMillis, flaggedBlack = left == 0L,
                running = left > 0L)
        }
    }

    companion object {
        fun blitz(minutes: Int = 5, incrementSeconds: Int = 3): ChessClockState {
            require(minutes in 1..180 && incrementSeconds in 0..60)
            return ChessClockState(minutes * 60_000L, minutes * 60_000L, incrementSeconds * 1_000L)
        }
    }
}
