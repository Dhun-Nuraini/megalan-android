package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class ChessLanTest {
    private val start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    @Test fun initialFenMatchesStandardNotation() {
        assertEquals(start, ChessFen.toFen(ChessPosition.initial()))
        assertEquals(ChessPosition.initial(), ChessFen.parse(start))
    }

    @Test fun moveGivesTheFenPythonChessWouldAccept() {
        val p = ChessPosition.initial()
        val move = ChessFen.parseUci(p, "e2e4")!!
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1", ChessFen.toFen(p.move(move)!!))
        assertEquals("e2e4", ChessFen.uci(p, move))
    }

    @Test fun fenRoundTripKeepsCastlingRights() {
        var p = ChessPosition.initial()
        for (m in listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "g8f6", "e1g1")) p = p.move(ChessFen.parseUci(p, m)!!)!!
        val again = ChessFen.parse(ChessFen.toFen(p))!!
        assertEquals(p.board, again.board)
        assertTrue(again.whiteKingMoved)
        assertEquals(ChessFen.toFen(p), ChessFen.toFen(again))
        assertTrue(ChessFen.toFen(p).contains(" kq "))
    }

    @Test fun malformedFenAndMovesAreRejected() {
        assertNull(ChessFen.parse("not a fen"))
        assertNull(ChessFen.parse("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP w KQkq - 0 1"))
        assertNull(ChessFen.parse("rnbqkbnr/pppppppp/9/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"))
        val p = ChessPosition.initial()
        assertNull(ChessFen.parseUci(p, "e2e5"))
        assertNull(ChessFen.parseUci(p, "e7e5"))      // not White's piece
        assertNull(ChessFen.parseUci(p, "zz"))
    }

    @Test fun underPromotionIsAccepted() {
        val p = ChessFen.parse("k7/4P3/8/8/8/8/8/K7 w - - 0 1")!!
        val m = ChessFen.parseUci(p, "e7e8n")!!
        assertEquals('N', p.move(m)!!.board[4])
        assertEquals("e7e8n", ChessFen.uci(p, m))
    }

    @Test fun sessionIdCarriesTheTimeControl() {
        val hex = "0123456789abcdef0123456789abcdef"
        val sid = ChessTime.encodeSid(hex, 5)
        assertEquals(32, sid.length)
        assertEquals("5123456789abcdef0123456789abcdef", sid)
        assertEquals(5, ChessTime.decodeSid(sid))
        assertEquals(ChessTime.DEFAULT, ChessTime.decodeSid("f" + hex.substring(1)))   // unknown index
        assertEquals("5 min + 3 s", ChessTime.CONTROLS[5].label)
    }

    @Test fun clockStartsAfterWhitesFirstMoveAndAddsIncrement() {
        var t = 0L
        val clock = ChessGameClock(300, 3) { t }
        assertNull(clock.active)
        t = 5_000; clock.moveMade(true)                 // the first move is free
        assertEquals(300_000, clock.remaining(true))
        assertEquals(false, clock.active)
        t = 15_000; clock.moveMade(false)               // Black used 10 s and gains 3 s
        assertEquals(293_000, clock.remaining(false))
        t = 20_000
        assertEquals(295_000, clock.remaining(true))    // White has used 5 s so far
        clock.moveMade(true)                            // and gains 3 s for moving
        assertEquals(298_000, clock.remaining(true))
    }

    @Test fun clockReportsTheFlaggedColour() {
        var t = 0L
        val clock = ChessGameClock(60, 0) { t }
        clock.moveMade(true)
        t = 61_000
        assertEquals(false, clock.flagged())
        assertEquals("0:00.0", ChessTime.format(0))
        assertEquals("9:59", ChessTime.format(599_000))
        assertEquals("0:09.5", ChessTime.format(9_500))
    }

    @Test fun unlimitedClockNeverFlags() {
        var t = 0L
        val clock = ChessGameClock(null, 0) { t }
        clock.moveMade(true); t = 10_000_000
        assertNull(clock.flagged())
    }

    @Test fun computerFindsMateInOne() {
        val p = ChessFen.parse("k7/8/1K6/8/8/8/8/7R w - - 0 1")!!
        val level = AiLevel("test", 0, 2, 20_000, 0)
        val move = ChessAi(level).choose(p)!!
        assertEquals("h1h8", ChessFen.uci(p, move))
    }

    @Test fun computerTakesAFreeQueen() {
        val p = ChessFen.parse("4k3/8/8/3q4/8/8/8/3QK3 w - - 0 1")!!
        val move = ChessAi(AiLevel("test", 0, 2, 20_000, 0)).choose(p)!!
        assertEquals("d1d5", ChessFen.uci(p, move))
    }

    @Test fun learnedPenaltyMakesTheComputerAvoidAMove() {
        val p = ChessPosition.initial()
        val level = AiLevel("test", 0, 1, 20_000, 0)
        val first = ChessAi(level, emptyMap(), java.util.Random(1)).choose(p)!!
        val avoided = ChessAi(level, mapOf(ChessFen.uci(p, first) to -250), java.util.Random(1)).choose(p)!!
        assertNotEquals(ChessFen.uci(p, first), ChessFen.uci(p, avoided))
    }

       @Test fun startingPositionIsEvenAndAdaptiveFollowsRating() {
        assertEquals(0, ChessAi.evaluate(ChessPosition.initial()))
        assertEquals("Medium", ChessAi.level("Adaptive", 900.0).name)
        assertEquals("Hard", ChessAi.level("Adaptive", 1000.0).name)
        assertEquals("Expert", ChessAi.level("Adaptive", 1800.0).name)
    }
}
