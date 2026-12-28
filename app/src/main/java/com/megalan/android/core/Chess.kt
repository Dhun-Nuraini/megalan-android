package com.megalan.android.core

/** Deterministic chess position model. Coordinates are 0..7, row 0 is rank 8. */
data class ChessMove(val from: Int, val to: Int, val promotion: Char = 'q')
data class ChessPosition(val board: List<Char>, val whiteToMove: Boolean = true, val enPassant: Int = -1,
                        val whiteKingMoved: Boolean = false, val blackKingMoved: Boolean = false,
                        val whiteRookA: Boolean = false, val whiteRookH: Boolean = false,
                        val blackRookA: Boolean = false, val blackRookH: Boolean = false,
                        val halfMoves: Int = 0, val fullMoves: Int = 1) {
    companion object {
        fun initial() = ChessPosition(listOf(
            'r','n','b','q','k','b','n','r', *"pppppppp".toCharArray().toTypedArray(),
            *"........".toCharArray().toTypedArray(), *"........".toCharArray().toTypedArray(),
            *"........".toCharArray().toTypedArray(), *"........".toCharArray().toTypedArray(),
            *"PPPPPPPP".toCharArray().toTypedArray(), 'R','N','B','Q','K','B','N','R'
        ))
    }
    fun legalMoves(from: Int): List<ChessMove> {
        if (from !in 0..63) return emptyList()
        val p = board[from]; if (p == '.' || p.isUpperCase() != whiteToMove) return emptyList()
        return pseudo(from).filter { move -> !applyUnchecked(move).inCheck(whiteToMove) }
    }
    fun allLegalMoves(): List<ChessMove> = board.indices.flatMap { legalMoves(it) }
    /** Plays a move only if it is legal. Promotion pieces other than the queen are accepted too. */
    fun move(move: ChessMove): ChessPosition? {
        if (legalMoves(move.from).none { it.from == move.from && it.to == move.to }) return null
        val promoting = board[move.from].lowercaseChar() == 'p' && move.to / 8 in listOf(0, 7)
        if (promoting && move.promotion.lowercaseChar() !in listOf('q', 'r', 'b', 'n')) return null
        return applyUnchecked(move)
    }
    /** For moves taken from allLegalMoves(): skips the legality check. */
    fun applyLegal(move: ChessMove): ChessPosition = applyUnchecked(move)
    fun inCheck(white: Boolean): Boolean {
        val king = board.indexOf(if (white) 'K' else 'k'); if (king < 0) return true
        return board.indices.any { i -> board[i] != '.' && board[i].isUpperCase() != white && attacks(i, king) }
    }
    fun isCheckmate() = inCheck(whiteToMove) && allLegalMoves().isEmpty()
    fun isStalemate() = !inCheck(whiteToMove) && allLegalMoves().isEmpty()
    /** A claim is available after 100 half-moves without a pawn move or capture. */
    fun canClaimFiftyMoveDraw() = halfMoves >= 100
    /** Conservative FIDE dead-position cases: bare kings, one minor, or bishops on one colour. */
    fun isInsufficientMaterial(): Boolean {
        val pieces = board.withIndex().filter { it.value != '.' && it.value.lowercaseChar() != 'k' }
        if (pieces.isEmpty()) return true
        if (pieces.any { it.value.lowercaseChar() in "pqr" }) return false
        if (pieces.size == 1) return true
        if (pieces.all { it.value.lowercaseChar() == 'b' }) {
            val squareColours = pieces.map { (it.index / 8 + it.index % 8) % 2 }.distinct()
            return squareColours.size == 1
        }
        return false
    }
    private fun pseudo(i: Int): List<ChessMove> {
        val p=board[i]; val white=p.isUpperCase(); val kind=p.lowercaseChar(); val r=i/8; val c=i%8; val out=mutableListOf<ChessMove>()
        fun add(rr:Int,cc:Int) { if(rr !in 0..7 || cc !in 0..7) return; val j=rr*8+cc; val t=board[j]; if(t=='.' || t.isUpperCase()!=white) out += ChessMove(i,j) }
        when(kind) {
            'p' -> { val d=if(white)-1 else 1; val start=if(white)6 else 1; val one=r+d
                if(one in 0..7 && board[one*8+c]=='.') { add(one,c); if(r==start && board[(r+2*d)*8+c]=='.') add(r+2*d,c) }
                for(dc in listOf(-1,1)) if(one in 0..7 && c+dc in 0..7) { val j=one*8+c+dc; if(board[j]!='.' && board[j].isUpperCase()!=white || j==enPassant) out+=ChessMove(i,j) }
            }
            'n' -> listOf(-2 to -1,-2 to 1,-1 to -2,-1 to 2,1 to -2,1 to 2,2 to -1,2 to 1).forEach{add(r+it.first,c+it.second)}
            'k' -> {
                for(dr in -1..1) for(dc in -1..1) if(dr!=0||dc!=0) add(r+dr,c+dc)
                val home = if (white) 60 else 4
                val kingMoved = if (white) whiteKingMoved else blackKingMoved
                if (i == home && !kingMoved && !inCheck(white)) {
                    val rook = if (white) 'R' else 'r'
                    val kingSideRight = if (white) !whiteRookH else !blackRookH
                    val queenSideRight = if (white) !whiteRookA else !blackRookA
                    if (kingSideRight && board[home + 3] == rook && board[home + 1] == '.' && board[home + 2] == '.' &&
                        !attackedBy(home + 1, !white) && !attackedBy(home + 2, !white)) out += ChessMove(i, home + 2)
                    if (queenSideRight && board[home - 4] == rook && board[home - 1] == '.' && board[home - 2] == '.' && board[home - 3] == '.' &&
                        !attackedBy(home - 1, !white) && !attackedBy(home - 2, !white)) out += ChessMove(i, home - 2)
                }
            }
            'b','r','q' -> { val dirs= when(kind){'b'->listOf(-1 to -1,-1 to 1,1 to -1,1 to 1);'r'->listOf(-1 to 0,1 to 0,0 to -1,0 to 1);else->listOf(-1 to -1,-1 to 1,1 to -1,1 to 1,-1 to 0,1 to 0,0 to -1,0 to 1)}
                dirs.forEach { (dr,dc)-> var rr=r+dr;var cc=c+dc;while(rr in 0..7&&cc in 0..7){val j=rr*8+cc;if(board[j]=='.'){out+=ChessMove(i,j)}else{if(board[j].isUpperCase()!=white)out+=ChessMove(i,j);break};rr+=dr;cc+=dc} }
            }
        }
        return out
    }
    private fun attackedBy(square: Int, white: Boolean): Boolean = board.indices.any { i -> board[i] != '.' && board[i].isUpperCase() == white && attacks(i, square) }
    private fun attacks(from:Int,to:Int):Boolean {
        val p=board[from]; val dr=to/8-from/8; val dc=to%8-from%8
        return when(p.lowercaseChar()) { 'p'->dr==(if(p.isUpperCase())-1 else 1)&&kotlin.math.abs(dc)==1; 'n'->kotlin.math.abs(dr)*kotlin.math.abs(dc)==2; 'k'->maxOf(kotlin.math.abs(dr),kotlin.math.abs(dc))==1; 'b'->kotlin.math.abs(dr)==kotlin.math.abs(dc)&&clear(from,to); 'r'->(dr==0||dc==0)&&clear(from,to); 'q'->(dr==0||dc==0||kotlin.math.abs(dr)==kotlin.math.abs(dc))&&clear(from,to); else->false }
    }
    private fun clear(a:Int,b:Int):Boolean { val dr=(b/8-a/8).compareTo(0);val dc=(b%8-a%8).compareTo(0);var r=a/8+dr;var c=a%8+dc;while(r!=b/8||c!=b%8){if(board[r*8+c]!='.')return false;r+=dr;c+=dc};return true }
    private fun applyUnchecked(m:ChessMove):ChessPosition {
        val b=board.toMutableList(); val p=b[m.from]; val captured=b[m.to]
        b[m.from]='.'
        var target=p
        if(p.lowercaseChar()=='p' && (m.to/8==0||m.to/8==7)) target=if(p.isUpperCase())m.promotion.uppercaseChar() else m.promotion.lowercaseChar()
        if(p.lowercaseChar()=='p' && m.to==enPassant) b[if(p.isUpperCase())m.to+8 else m.to-8]='.'
        if (p.lowercaseChar() == 'k' && kotlin.math.abs(m.to - m.from) == 2) {
            val row = m.from / 8
            if (m.to > m.from) { b[row * 8 + 5] = b[row * 8 + 7]; b[row * 8 + 7] = '.' }
            else { b[row * 8 + 3] = b[row * 8]; b[row * 8] = '.' }
        }
        b[m.to]=target
        var wra=whiteRookA; var wrh=whiteRookH; var bra=blackRookA; var brh=blackRookH
        if (m.from==56 || m.to==56 || (p=='K' && m.to==58)) wra=true
        if (m.from==63 || m.to==63 || (p=='K' && m.to==62)) wrh=true
        if (m.from==0 || m.to==0 || (p=='k' && m.to==2)) bra=true
        if (m.from==7 || m.to==7 || (p=='k' && m.to==6)) brh=true
        return copy(board=b, whiteToMove=!whiteToMove,
            enPassant=if(p.lowercaseChar()=='p'&&kotlin.math.abs(m.to-m.from)==16)(m.to+m.from)/2 else -1,
            whiteKingMoved=whiteKingMoved || p=='K', blackKingMoved=blackKingMoved || p=='k',
            whiteRookA=wra, whiteRookH=wrh, blackRookA=bra, blackRookH=brh,
            halfMoves=if(p.lowercaseChar()=='p'||captured!='.')0 else halfMoves+1,
            fullMoves=fullMoves+if(!whiteToMove)1 else 0)
    }
}
