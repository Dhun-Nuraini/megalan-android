package com.megalan.android.net

import android.os.SystemClock
import com.megalan.android.Store
import com.megalan.android.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

enum class GamePhase { INVITING, ACTIVE, ENDED }

/** What the screen shows for a LAN game. The inviter plays White and keeps the authoritative position. */
data class GameUi(
    val sid: String, val peer: String, val name: String, val iAmWhite: Boolean, val timeIndex: Int,
    val phase: GamePhase, val position: ChessPosition, val lastMove: ChessMove? = null,
    val history: List<String> = emptyList(), val result: String = "", val waiting: Boolean = false,
    val whiteMs: Long? = null, val blackMs: Long? = null, val activeWhite: Boolean? = null,
)

data class GameInvite(val sid: String, val peer: String, val name: String, val timeIndex: Int)

object GameBus {
    val game = MutableStateFlow<GameUi?>(null)
    val invite = MutableStateFlow<GameInvite?>(null)
    /** True while the game screen should cover the rest of the app. */
    val show = MutableStateFlow(false)
    /** True while the chess menu (computer game, challenge a contact) is open. */
    val menu = MutableStateFlow(false)
}

/** LAN chess against a contact (app/node.py game_*). One game at a time. */
class GameManager internal constructor(
    private val scope: CoroutineScope,
    private val store: Store,
    private val channel: (String) -> Channel?,
    private val notify: (String, String, String?) -> Unit,
    private val ensure: (String) -> Channel? = channel,
) {
    private class Session(val sid: String, val peer: String, val name: String, val host: Boolean, val timeIndex: Int) {
        val control = ChessTime.CONTROLS[timeIndex]
        val clock = ChessGameClock(control.baseSeconds, control.incrementSeconds) { SystemClock.elapsedRealtime() }
        var position = ChessPosition.initial()
        var seq = 0L
        var lastMove: ChessMove? = null
        val history = ArrayList<String>()
        var phase = GamePhase.INVITING
        var result = ""
        var waiting = false          // the guest sent a move and is waiting for the host's state
        var ownMoveInFlight = false
    }

    private var session: Session? = null
    private val lock = Any()

    init {
        scope.launch {
            while (isActive) {
                delay(250)
                synchronized(lock) { session?.let { tick(it); publish(it) } }
            }
        }
    }

    private fun nameOf(peer: String) = store.contact(peer)?.name ?: peer.take(8)

    private fun publish(s: Session?) {
        GameBus.game.value = s?.let {
            GameUi(it.sid, it.peer, it.name, it.host, it.timeIndex, it.phase, it.position, it.lastMove, it.history.toList(),
                it.result, it.waiting,
                if (it.clock.unlimited) null else it.clock.remaining(true), if (it.clock.unlimited) null else it.clock.remaining(false),
                it.clock.active)
        }
    }

    private fun finish(s: Session, result: String) {
        if (s.phase == GamePhase.ENDED) return
        s.phase = GamePhase.ENDED
        s.result = result
        s.clock.stop()
        s.waiting = false
        publish(s)
    }

    /** Game-over rules that both sides can work out on their own. */
    private fun outcome(p: ChessPosition): String? = when {
        p.isCheckmate() -> "Checkmate · ${if (p.whiteToMove) "Black" else "White"} wins"
        p.isStalemate() -> "Draw · stalemate"
        p.isInsufficientMaterial() -> "Draw · insufficient material"
        else -> null
    }

    private fun tick(s: Session) {
        if (s.phase != GamePhase.ACTIVE) return
        val flagged = s.clock.flagged() ?: return
        val mine = flagged == s.host
        // The Windows app reads TIMEOUT as "the sender ran out" and OPP_TIMEOUT as "you ran out".
        channel(s.peer)?.post("GAME_END", mapOf("sid" to s.sid, "reason" to if (mine) "TIMEOUT" else "OPP_TIMEOUT"))
        finish(s, if (mine) "Out of time · you lost" else "Opponent ran out of time · you won")
    }

    // -- user actions
    fun invite(peer: String, timeIndex: Int) {
        scope.launch {
            synchronized(lock) {
                if (session?.phase.let { it == GamePhase.INVITING || it == GamePhase.ACTIVE }) { LanState.status.value = "Finish the current game first"; return@launch }
                val ch = ensure(peer)
                if (store.contact(peer)?.state != "ACCEPTED" || ch == null) {
                    LanState.status.value = "${nameOf(peer)} is offline. The game invitation was not sent."; return@launch
                }
                val sid = ChessTime.encodeSid(Protocol.randomBytes(16).hex(), timeIndex)
                val s = Session(sid, peer, nameOf(peer), true, ChessTime.decodeSid(sid))
                session = s
                ch.post("GAME_INVITE", mapOf("sid" to sid, "game" to "CHESS"))
                publish(s)
            }
        }
    }

    fun answer(accept: Boolean) {
        scope.launch {
            synchronized(lock) {
                val inv = GameBus.invite.value ?: return@launch
                GameBus.invite.value = null
                val ch = channel(inv.peer)
                ch?.post("GAME_REPLY", mapOf("sid" to inv.sid, "accept" to accept))
                if (accept && ch != null && session?.phase.let { it != GamePhase.INVITING && it != GamePhase.ACTIVE }) {
                    val s = Session(inv.sid, inv.peer, inv.name, false, inv.timeIndex)
                    s.phase = GamePhase.ACTIVE
                    session = s
                    publish(s)
                }
            }
        }
    }

    /** A move by the person holding this phone. */
    fun move(move: ChessMove) {
        scope.launch {
            synchronized(lock) {
                val s = session ?: return@launch
                if (s.phase != GamePhase.ACTIVE || s.waiting) return@launch
                if (s.position.whiteToMove != s.host) return@launch    // not my turn
                val next = s.position.move(move) ?: return@launch
                val ch = channel(s.peer) ?: run { LanState.status.value = "The opponent is not connected"; return@launch }
                val uci = ChessFen.uci(s.position, move)
                if (s.host) {
                    commit(s, move, uci, next, true)
                    s.seq++
                    ch.post("GAME_STATE", mapOf("sid" to s.sid, "seq" to s.seq, "state" to ChessFen.toFen(s.position)))
                    afterMove(s)
                } else {
                    s.clock.moveMade(false)          // my clock stops now; the host confirms the position
                    s.ownMoveInFlight = true
                    s.waiting = true
                    ch.post("GAME_MOVE", mapOf("sid" to s.sid, "seq" to s.seq + 1, "move" to uci))
                    publish(s)
                }
            }
        }
    }

    fun resign() {
        scope.launch {
            synchronized(lock) {
                val s = session ?: return@launch
                if (s.phase == GamePhase.ENDED) return@launch
                channel(s.peer)?.post("GAME_END", mapOf("sid" to s.sid, "reason" to "RESIGNED"))
                finish(s, "You resigned")
            }
        }
    }

    /** Closes the finished game's screen. An unfinished game is resigned first. */
    fun leave() {
        scope.launch {
            synchronized(lock) {
                val s = session ?: return@launch
                if (s.phase != GamePhase.ENDED) {
                    channel(s.peer)?.post("GAME_END", mapOf("sid" to s.sid, "reason" to "RESIGNED"))
                }
                session = null
                GameBus.show.value = false
                publish(null)
            }
        }
    }

    // -- bookkeeping shared by both sides
    private fun commit(s: Session, move: ChessMove, uci: String, next: ChessPosition, byMe: Boolean) {
        val white = s.position.whiteToMove
        s.history.add("${s.position.fullMoves}${if (white) "." else "…"} $uci")
        s.position = next
        s.lastMove = move
        if (!(byMe && !s.host)) s.clock.moveMade(white)
    }

    private fun afterMove(s: Session) {
        outcome(s.position)?.let {
            channel(s.peer)?.post("GAME_END", mapOf("sid" to s.sid, "reason" to "COMPLETED"))
            finish(s, it)
            return
        }
        publish(s)
    }

    // -- from the network
    internal fun handle(ch: Channel, env: Envelope) {
        val peer = ch.auth.peerId
        val b = env.body
        synchronized(lock) {
            when (env.type) {
                "GAME_INVITE" -> {
                    val sid = b["sid"] as String
                    val busy = session?.phase.let { it == GamePhase.INVITING || it == GamePhase.ACTIVE } || GameBus.invite.value != null
                    if (store.contact(peer)?.state != "ACCEPTED" || sid.length != 32 || !sid.matches(Regex("[0-9a-f]{32}"))) return
                    if (b["game"] != "CHESS" || busy) { ch.post("GAME_REPLY", mapOf("sid" to sid, "accept" to false)); return }
                    GameBus.invite.value = GameInvite(sid, peer, nameOf(peer), ChessTime.decodeSid(sid))
                    notify("Chess", "${nameOf(peer)} challenges you", peer)
                }
                "GAME_REPLY" -> {
                    val s = session ?: return
                    if (s.sid != b["sid"] || s.peer != peer || !s.host || s.phase != GamePhase.INVITING) return
                    if (b["accept"] == true) { s.phase = GamePhase.ACTIVE; publish(s) }
                    else { finish(s, "${s.name} declined the game") }
                }
                "GAME_MOVE" -> {
                    val s = session ?: return
                    if (s.sid != b["sid"] || s.peer != peer || !s.host || s.phase != GamePhase.ACTIVE) return
                    if (b["seq"] != s.seq + 1) return
                    val uci = b["move"] as String
                    val move = if (!s.position.whiteToMove) ChessFen.parseUci(s.position, uci) else null
                    val next = move?.let { s.position.move(it) }
                    if (move == null || next == null) {
                        ch.post("GAME_END", mapOf("sid" to s.sid, "reason" to "INVALID_MOVE"))
                        finish(s, "The opponent sent an illegal move"); return
                    }
                    commit(s, move, uci, next, false)
                    s.seq++
                    ch.post("GAME_STATE", mapOf("sid" to s.sid, "seq" to s.seq, "state" to ChessFen.toFen(s.position)))
                    afterMove(s)
                }
                "GAME_STATE" -> {
                    val s = session ?: return
                    if (s.sid != b["sid"] || s.peer != peer || s.host || s.phase != GamePhase.ACTIVE) return
                    val seq = b["seq"] as Long
                    if (seq <= s.seq) return
                    val next = ChessFen.parse(b["state"] as String) ?: return
                    val before = s.position
                    // Work out which move produced this position, for the highlight and the move list.
                    val played = before.allLegalMoves().firstOrNull { before.applyLegal(it).board == next.board }
                    s.history.add("${before.fullMoves}${if (before.whiteToMove) "." else "…"} " + (played?.let { ChessFen.uci(before, it) } ?: "?"))
                    s.lastMove = played
                    s.position = next
                    s.seq = seq
                    // My own move already stopped my clock; only the opponent's move is charged here.
                    if (s.ownMoveInFlight && before.whiteToMove == s.host) s.ownMoveInFlight = false else s.clock.moveMade(before.whiteToMove)
                    s.waiting = false
                    afterMove(s)
                }
                "GAME_END" -> {
                    val s = session ?: return
                    if (s.sid != b["sid"] || s.peer != peer || s.phase == GamePhase.ENDED) return
                    finish(s, when (b["reason"] as String) {
                        "RESIGNED" -> "${s.name} resigned · you won"
                        "TIMEOUT" -> "${s.name} ran out of time · you won"
                        "OPP_TIMEOUT" -> "Out of time · you lost"
                        "COMPLETED" -> outcome(s.position) ?: "Game over"
                        "INVALID_MOVE" -> "The game was stopped: illegal move"
                        else -> "The game ended"
                    })
                }
            }
        }
    }

    fun disconnected(peer: String) {
        synchronized(lock) {
            if (GameBus.invite.value?.peer == peer) GameBus.invite.value = null
            val s = session ?: return
            if (s.peer == peer && s.phase != GamePhase.ENDED) finish(s, "${s.name} disconnected")
        }
    }

    fun stopNow() { synchronized(lock) { session = null; GameBus.invite.value = null; GameBus.game.value = null; GameBus.show.value = false } }
}
