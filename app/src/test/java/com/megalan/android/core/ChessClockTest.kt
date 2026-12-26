package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class ChessClockTest {
    @Test fun activeSideLosesElapsedTime() {
        val clock = ChessClockState(60_000, 60_000).start(1_000).tick(6_500)
        assertEquals(54_500, clock.whiteMillis)
        assertEquals(60_000, clock.blackMillis)
    }

    @Test fun incrementIsAwardedWhenTurnCompletes() {
        val clock = ChessClockState(60_000, 60_000, 2_000).start(0).completeTurn(5_000)
        assertEquals(57_000, clock.whiteMillis)
        assertFalse(clock.activeWhite)
        assertEquals(60_000, clock.blackMillis)
    }

    @Test fun timeoutStopsClockAndFlagsCorrectSide() {
        val clock = ChessClockState(1_000, 1_000).start(100).tick(1_100)
        assertTrue(clock.flaggedWhite)
        assertFalse(clock.running)
        assertEquals(0, clock.whiteMillis)
    }

    @Test fun pauseChargesElapsedTime() {
        val clock = ChessClockState(10_000, 10_000).start(1_000).pause(4_000)
        assertFalse(clock.running)
        assertEquals(7_000, clock.whiteMillis)
    }
}
