package com.megalan.android.core

import org.junit.Assert.*
import org.junit.Test

class ChessTest {
    @Test fun initialPositionHasTwentyLegalMoves() { assertEquals(20, ChessPosition.initial().allLegalMoves().size) }
    @Test fun illegalMoveIsRejected() { assertNull(ChessPosition.initial().move(ChessMove(52, 35))) }
    @Test fun legalPawnMoveAlternatesTurn() { val p=ChessPosition.initial().move(ChessMove(52,36)); assertNotNull(p); assertFalse(p!!.whiteToMove); assertEquals('P',p.board[36]) }
    @Test fun capturesAreGenerated() {
        var p=ChessPosition.initial(); p=p.move(ChessMove(52,36))!!; p=p.move(ChessMove(11,27))!!; p=p.move(ChessMove(36,27))!!
        assertEquals('P',p.board[27]); assertTrue(p.allLegalMoves().isNotEmpty())
    }
    @Test fun whiteKingsideCastlingMovesKingAndRook() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[63] = 'R'; board[4] = 'k'
        val p = ChessPosition(board)
        val castled = p.move(ChessMove(60, 62))
        assertNotNull(castled)
        assertEquals('K', castled!!.board[62]); assertEquals('R', castled.board[61])
        assertEquals('.', castled.board[63]); assertTrue(castled.whiteKingMoved); assertTrue(castled.whiteRookH)
    }
    @Test fun castlingThroughAttackedSquareIsRejected() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[63] = 'R'; board[4] = 'k'; board[5] = 'r'
        assertNull(ChessPosition(board).move(ChessMove(60, 62)))
    }
    @Test fun rookLeavingHomeSquarePermanentlyRemovesCastlingRight() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[63] = 'R'; board[4] = 'k'
        val p = ChessPosition(board)
        val after = p.move(ChessMove(63, 55))
        assertNotNull(after)
        assertTrue(after!!.whiteRookH)
    }
    @Test fun fiftyMoveDrawClaimUsesHalfMoveCounter() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[4] = 'k'
        assertFalse(ChessPosition(board, halfMoves = 99).canClaimFiftyMoveDraw())
        assertTrue(ChessPosition(board, halfMoves = 100).canClaimFiftyMoveDraw())
    }
    @Test fun bareKingsAreInsufficientMaterial() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[4] = 'k'
        assertTrue(ChessPosition(board).isInsufficientMaterial())
    }
    @Test fun rookMaterialIsNotInsufficient() {
        val board = MutableList(64) { '.' }; board[60] = 'K'; board[4] = 'k'; board[0] = 'R'
        assertFalse(ChessPosition(board).isInsufficientMaterial())
    }

}
