package com.megalan.android.core

import kotlin.math.abs
import kotlin.math.max

class AiLevel(val name: String, val rating: Int, val depth: Int, val timeMs: Long, val noise: Int)

/** Alpha-beta search with a small positional evaluation. Strength comes from depth, time and a little randomness. */
class ChessAi(
    private val level: AiLevel,
    private val bias: Map<String, Int> = emptyMap(),
    private val random: java.util.Random = java.util.Random(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var deadline = 0L
    private var stop = false
    private var nodes = 0

    /** Picks a move without playing it. Safe to run on a worker thread. */
    fun choose(pos: ChessPosition): ChessMove? {
        val roots = pos.allLegalMoves()
        if (roots.isEmpty()) return null
        if (roots.size == 1) return roots[0]
        deadline = clockMs() + level.timeMs
        var ordered = order(pos, roots)
        var scored: List<Pair<ChessMove, Int>> = ordered.map { it to 0 }
        for (depth in 1..level.depth) {
            stop = false
            val round = ArrayList<Pair<ChessMove, Int>>()
            var best = -INF
            for (m in ordered) {
                // Without randomness only moves at least as good as the best so far need exact scores;
                // a worse move then scores exactly best - 1, still strictly below the best.
                val window = if (level.noise > 0) -INF else best - 1
                val score = -search(pos.applyLegal(m), depth - 1, -INF, -window, 1)
                if (stop) break
                round.add(m to score)
                if (score > best) best = score
            }
            if (stop || round.size < ordered.size) break    // keep the last completed depth
            scored = round.sortedByDescending { it.second }
            ordered = scored.map { it.first }
            if (best >= MATE - 100) break                    // a forced mate is already found
        }
        val adjusted = scored.map { (m, s) -> m to s + (bias[ChessFen.uci(pos, m)] ?: 0) }
        val top = adjusted.maxOf { it.second }
        val candidates = adjusted.filter { it.second >= top - level.noise }
        return candidates[random.nextInt(candidates.size)].first
    }

    private fun search(p: ChessPosition, depth: Int, alpha0: Int, beta: Int, ply: Int): Int {
        if ((++nodes and 127) == 0 && clockMs() > deadline) stop = true
        if (stop) return 0
        if (depth == 0) return evaluate(p)
        if (p.halfMoves >= 100 || p.isInsufficientMaterial()) return 0
        val moves = p.allLegalMoves()
        if (moves.isEmpty()) return if (p.inCheck(p.whiteToMove)) -(MATE - ply) else 0
        var alpha = alpha0
        for (m in order(p, moves)) {
            val score = -search(p.applyLegal(m), depth - 1, -beta, -alpha, ply + 1)
            if (stop) return 0
            if (score >= beta) return beta
            if (score > alpha) alpha = score
        }
        return alpha
    }

    private fun order(p: ChessPosition, moves: List<ChessMove>): List<ChessMove> = moves.sortedByDescending { m ->
        val victim = p.board[m.to]
        val mover = p.board[m.from]
        var s = 0
        if (victim != '.') s += 10 * value(victim) - value(mover)
        if (mover.lowercaseChar() == 'p' && m.to / 8 in listOf(0, 7)) s += 800
        s
    }

    companion object {
        const val INF = 1_000_000
        const val MATE = 100_000
        val LEVELS = listOf(AiLevel("Easy", 600, 1, 300, 150), AiLevel("Medium", 1000, 2, 1_200, 40),
            AiLevel("Hard", 1400, 3, 2_500, 10), AiLevel("Expert", 1800, 4, 4_500, 0))
        const val DEFAULT_RATING = 800

        /** "Adaptive" plays a little above your estimated rating, so it gets harder as you improve. */
        fun level(name: String, playerRating: Double): AiLevel =
            if (name == "Adaptive") when {              // follows the player's rating: wins move it up a step, losses down
                playerRating < 750 -> LEVELS[0]; playerRating < 1000 -> LEVELS[1]; playerRating < 1250 -> LEVELS[2]; else -> LEVELS[3]
            }
            else LEVELS.firstOrNull { it.name == name } ?: LEVELS[1]

        private fun value(c: Char) = when (c.lowercaseChar()) { 'p' -> 100; 'n' -> 320; 'b' -> 330; 'r' -> 500; 'q' -> 900; else -> 0 }

        /** Score for the side to move, in centipawns. */
        fun evaluate(p: ChessPosition): Int {
            var white = 0
            for (i in 0 until 64) {
                val c = p.board[i]
                if (c == '.') continue
                val isWhite = c.isUpperCase()
                val row = if (isWhite) i / 8 else 7 - i / 8     // 0 = the side's own far rank
                val col = i % 8
                val ring = max(abs(2 * row - 7), abs(2 * col - 7))     // 1 in the centre .. 7 on the edge
                val centre = (7 - ring) * 5
                val positional = when (c.lowercaseChar()) {
                    'p' -> (6 - row) * 6 + (if (col in 3..4) 6 else 0)
                    'n' -> centre
                    'b' -> centre / 2
                    'r' -> if (row == 1) 15 else 0
                    'k' -> if (row == 7 && (col <= 2 || col >= 6)) 20 else 0
                    else -> 0
                }
                val v = value(c) + positional
                white += if (isWhite) v else -v
            }
            return if (p.whiteToMove) white else -white
        }
    }
}
