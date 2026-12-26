package com.megalan.android.core

import kotlin.math.abs
import kotlin.math.ceil

/** The shared time-control table (games/clock.py). LAN games carry the index in the first hex digit of the session id. */
class TimeControl(val label: String, val baseSeconds: Int?, val incrementSeconds: Int)

object ChessTime {
    val CONTROLS = listOf(
        TimeControl("Unlimited", null, 0), TimeControl("1 minute", 60, 0), TimeControl("3 minutes", 180, 0),
        TimeControl("3 min + 2 s", 180, 2), TimeControl("5 minutes", 300, 0), TimeControl("5 min + 3 s", 300, 3),
        TimeControl("10 minutes", 600, 0), TimeControl("10 min + 5 s", 600, 5), TimeControl("15 min + 10 s", 900, 10),
        TimeControl("30 minutes", 1800, 0),
    )
    const val DEFAULT = 6

    fun encodeSid(hex: String, index: Int): String =
        (if (index in CONTROLS.indices) index else DEFAULT).toString(16) + hex.substring(1)

    fun decodeSid(sid: String): Int {
        val i = sid.firstOrNull()?.digitToIntOrNull(16) ?: return DEFAULT
        return if (i < CONTROLS.size) i else DEFAULT
    }

    fun format(millis: Long): String {
        val seconds = maxOf(0L, millis) / 1000.0
        if (seconds < 10) return "0:%04.1f".format(java.util.Locale.ROOT, seconds)
        val total = ceil(seconds).toLong()
        val h = total / 3600; val m = total % 3600 / 60; val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}

/** Two-sided clock. Starts when White makes the first move (that move is free); increments follow each move. */
class ChessGameClock(baseSeconds: Int?, incrementSeconds: Int, private val now: () -> Long) {
    val unlimited = baseSeconds == null
    private val incrementMs = incrementSeconds * 1000L
    private val left = longArrayOf((baseSeconds ?: 0) * 1000L, (baseSeconds ?: 0) * 1000L)   // [white, black]
    var active: Boolean? = null; private set   // colour being timed: true = White
    private var since = 0L

    private fun settle(at: Long) {
        active?.let { left[if (it) 0 else 1] = maxOf(0L, left[if (it) 0 else 1] - (at - since)) }
        since = at
    }

    fun remaining(white: Boolean): Long {
        if (unlimited) return Long.MAX_VALUE
        var ms = left[if (white) 0 else 1]
        if (active == white) ms -= now() - since
        return maxOf(0L, ms)
    }

    fun moveMade(moverWhite: Boolean) {
        if (unlimited) return
        val t = now()
        settle(t)
        if (active == moverWhite) left[if (moverWhite) 0 else 1] += incrementMs
        active = !moverWhite
        since = t
    }

    fun stop() { if (!unlimited) { settle(now()); active = null } }

    /** The colour that has run out of time, or null. */
    fun flagged(): Boolean? {
        val a = active ?: return null
        return if (!unlimited && remaining(a) <= 0) a else null
    }
}

/** FEN and long-algebraic (UCI) conversions, as used by python-chess on the Windows side. */
object ChessFen {
    private fun name(i: Int) = "${'a' + i % 8}${8 - i / 8}"
    private fun index(s: String): Int? {
        if (s.length != 2 || s[0] !in 'a'..'h' || s[1] !in '1'..'8') return null
        return (8 - (s[1] - '0')) * 8 + (s[0] - 'a')
    }

    fun toFen(p: ChessPosition): String {
        val rows = (0 until 8).joinToString("/") { r ->
            val sb = StringBuilder(); var empty = 0
            for (c in 0 until 8) {
                val ch = p.board[r * 8 + c]
                if (ch == '.') empty++ else { if (empty > 0) { sb.append(empty); empty = 0 }; sb.append(ch) }
            }
            if (empty > 0) sb.append(empty)
            sb.toString()
        }
        val b = p.board
        val castling = buildString {
            if (!p.whiteKingMoved && !p.whiteRookH && b[60] == 'K' && b[63] == 'R') append('K')
            if (!p.whiteKingMoved && !p.whiteRookA && b[60] == 'K' && b[56] == 'R') append('Q')
            if (!p.blackKingMoved && !p.blackRookH && b[4] == 'k' && b[7] == 'r') append('k')
            if (!p.blackKingMoved && !p.blackRookA && b[4] == 'k' && b[0] == 'r') append('q')
        }.ifEmpty { "-" }
        val ep = if (p.enPassant >= 0) name(p.enPassant) else "-"
        return "$rows ${if (p.whiteToMove) "w" else "b"} $castling $ep ${p.halfMoves} ${p.fullMoves}"
    }

    /** Parses a FEN from the other side. Returns null for anything malformed. */
    fun parse(fen: String): ChessPosition? {
        val f = fen.trim().split(Regex("\\s+"))
        if (f.size < 4) return null
        val rows = f[0].split("/")
        if (rows.size != 8) return null
        val board = ArrayList<Char>(64)
        for (row in rows) {
            var n = 0
            for (ch in row) {
                if (ch in '1'..'8') { repeat(ch - '0') { board.add('.') }; n += ch - '0' }
                else if (ch in "prnbqkPRNBQK") { board.add(ch); n++ } else return null
            }
            if (n != 8) return null
        }
        if (board.count { it == 'K' } != 1 || board.count { it == 'k' } != 1) return null
        val white = when (f[1]) { "w" -> true; "b" -> false; else -> return null }
        val c = f[2]
        val ep = if (f[3] == "-") -1 else index(f[3]) ?: return null
        return ChessPosition(board, white, ep,
            whiteKingMoved = 'K' !in c && 'Q' !in c, blackKingMoved = 'k' !in c && 'q' !in c,
            whiteRookA = 'Q' !in c, whiteRookH = 'K' !in c, blackRookA = 'q' !in c, blackRookH = 'k' !in c,
            halfMoves = f.getOrNull(4)?.toIntOrNull()?.coerceIn(0, 1000) ?: 0,
            fullMoves = f.getOrNull(5)?.toIntOrNull()?.coerceIn(1, 10000) ?: 1)
    }

    fun uci(p: ChessPosition, m: ChessMove): String {
        val promotes = p.board[m.from].lowercaseChar() == 'p' && m.to / 8 in listOf(0, 7)
        return name(m.from) + name(m.to) + if (promotes) m.promotion.lowercaseChar().toString() else ""
    }

    /** The legal move a UCI string names in this position, or null. */
    fun parseUci(p: ChessPosition, text: String): ChessMove? {
        if (text.length !in 4..5) return null
        val from = index(text.substring(0, 2)) ?: return null
        val to = index(text.substring(2, 4)) ?: return null
        val promo = text.getOrNull(4)?.lowercaseChar() ?: 'q'
        if (promo !in "qrbn") return null
        val move = ChessMove(from, to, promo)
        return move.takeIf { p.move(it) != null }
    }

    /** Board and side to move only, shared by the opening data and learning (python: position_key). */
    fun key(p: ChessPosition): String = toFen(p).split(" ").take(4).joinToString(" ")
}
