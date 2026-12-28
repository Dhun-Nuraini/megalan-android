package com.megalan.android

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.core.*
import com.megalan.android.net.GameBus
import com.megalan.android.net.GamePhase
import com.megalan.android.net.GameUi
import com.megalan.android.net.LanState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val accent = Pc.accent
private val muted = Pc.muted

// Piece colours from the Windows chess_pieces.py: ivory and ebony with matching rims.
private class PieceStyle(val top: Color, val bottom: Color, val line: Color, val detail: Color)
private val WHITE_STYLE = PieceStyle(Color(0xFFFFFAF0), Color(0xFFE4D8BD), Color(0xFF2B2016), Color(0xFF5B4A36))
private val BLACK_STYLE = PieceStyle(Color(0xFF4D453E), Color(0xFF1B1714), Color(0xFF0C0907), Color(0xFFD9CCB2))

private val parsedPaths = HashMap<String, Path>()
private fun pathOf(d: String): Path = parsedPaths.getOrPut(d) { PathParser().parsePathString(d).toPath() }

/** A chess piece drawn from the same vector data as the Windows app. `symbol` is lower case for Black. */
@Composable
fun PieceIcon(symbol: Char, size: Dp, modifier: Modifier = Modifier) {
    val style = if (symbol.isUpperCase()) WHITE_STYLE else BLACK_STYLE
    val shapes = ChessArt.shapes.getValue(symbol.lowercaseChar())
    Canvas(modifier.size(size)) {
        scale(this.size.minDimension / 100f, Offset.Zero) {
            for ((kind, d) in shapes) {
                val path = pathOf(d)
                when (kind) {
                    'f' -> {
                        drawPath(path, Brush.verticalGradient(listOf(style.top, style.bottom), startY = 8f, endY = 92f))
                        drawPath(path, style.line, style = Stroke(2.4f, join = StrokeJoin.Round))
                    }
                    'd' -> drawPath(path, style.detail, style = Stroke(2.0f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    else -> drawPath(path, style.detail)
                }
            }
        }
    }
}

/** The board. Squares are 0..63 with 0 = a8; `flipped` puts Black at the bottom. */
@Composable
fun ChessBoardView(position: ChessPosition, flipped: Boolean, selected: Int, targets: Set<Int>, last: ChessMove?, onTap: (Int) -> Unit) {
    val frame = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().aspectRatio(1f).clip(frame).border(1.dp, Pc.border, frame)) {
        for (displayRow in 0..7) Row(Modifier.weight(1f)) {
            for (displayCol in 0..7) {
                val r = if (flipped) 7 - displayRow else displayRow
                val c = if (flipped) 7 - displayCol else displayCol
                val i = r * 8 + c
                val light = (r + c) % 2 == 0
                val base = if (light) Pc.lightSquare else Pc.darkSquare
                val ink = if (light) Pc.darkSquare else Pc.lightSquare
                Box(Modifier.weight(1f).fillMaxHeight().background(base).clickable { onTap(i) }, contentAlignment = Alignment.Center) {
                    if (last != null && (i == last.from || i == last.to)) Box(Modifier.fillMaxSize().background(Color(0xFFF6E05E).copy(alpha = 0.38f)))
                    if (i == selected) Box(Modifier.fillMaxSize().background(Pc.accent.copy(alpha = 0.55f)))
                    val piece = position.board[i]
                    if (piece != '.') PieceIcon(piece, 44.dp, Modifier.fillMaxSize().padding(2.dp))
                    if (i in targets) {
                        if (piece == '.') Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFF1B212A).copy(alpha = 0.35f)))
                        else Box(Modifier.fillMaxSize().border(3.dp, Pc.accent.copy(alpha = 0.75f), CircleShape))
                    }
                    if (displayCol == 0) Text((8 - r).toString(), Modifier.align(Alignment.TopStart).padding(start = 2.dp, top = 1.dp), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = ink)
                    if (displayRow == 7) Text(('a' + c).toString(), Modifier.align(Alignment.BottomEnd).padding(end = 3.dp, bottom = 1.dp), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = ink)
                }
            }
        }
    }
}

@Composable
private fun ChessPanel(content: @Composable ColumnScope.() -> Unit) = CardBox { Column(Modifier.padding(14.dp), content = content) }

@Composable
private fun ChessHeader(title: String, subtitle: String? = null, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = back)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            OneLine(title, Pc.text, 20, FontWeight.SemiBold)
            if (subtitle != null) OneLine(subtitle, Pc.muted, 12)
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, click: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.clip(shape).background(if (on) Pc.accentBg else Pc.raised).border(1.dp, if (on) Pc.accent else Pc.border, shape).clickable(onClick = click).padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text(label, color = if (on) Pc.accent else Pc.text, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

/** A player strip: side marker, name and clock, like the PC game window. */
@Composable
private fun ClockBar(name: String, ms: Long?, active: Boolean, white: Boolean) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(if (active) Pc.accentBg else Pc.card).border(1.dp, if (active) Pc.accent else Pc.border, shape).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PieceIcon(if (white) 'K' else 'k', 30.dp)
        Text(name, Modifier.weight(1f).padding(horizontal = 10.dp), color = Pc.text, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(if (active) Pc.accentSolid else Pc.raised).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(Ic.clock, if (active) Color.White else Pc.muted, 16.dp)
            Text(if (ms == null) "No limit" else ChessTime.format(ms), Modifier.padding(start = 6.dp), color = if (active) Color.White else Pc.text, fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun StatusLine(text: String, danger: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Ico(if (danger) Ic.alert else Ic.chess, if (danger) Pc.danger else Pc.accent, 18.dp)
        Text(text, Modifier.padding(start = 8.dp), color = if (danger) Pc.danger else Pc.accent, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MoveFeed(history: List<String>) {
    if (history.isEmpty()) return
    Text(history.takeLast(10).joinToString("   "), color = Pc.muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
}

@Composable
private fun PromotionDialog(white: Boolean, pick: (Char) -> Unit, cancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel, containerColor = Pc.panel,
        title = { Text("Promote pawn", color = Pc.text) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf('q', 'r', 'b', 'n').forEach { p ->
                    Box(Modifier.size(62.dp).clip(RoundedCornerShape(12.dp)).background(Pc.lightSquare).border(1.dp, Pc.border, RoundedCornerShape(12.dp)).clickable { pick(p) }, contentAlignment = Alignment.Center) {
                        PieceIcon(if (white) p.uppercaseChar() else p, 52.dp)
                    }
                }
            }
        },
        confirmButton = { TextButton(cancel) { Text("Cancel", color = Pc.muted) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimeControlPicker(selected: Int, change: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChessTime.CONTROLS.forEachIndexed { i, c -> Chip(c.label, selected == i) { change(i) } }
    }
}

/** Chess menu: resume, play the computer, or challenge a contact. */
@Composable
fun GamesTab(store: Store, contacts: List<Contact>, close: () -> Unit) {
    val game by GameBus.game.collectAsState()
    var computer by rememberSaveable { mutableStateOf(false) }
    val peers by LanState.peers.collectAsState()
    var timeIndex by rememberSaveable { mutableIntStateOf(ChessTime.DEFAULT) }
    val online = contacts.filter { it.state == "ACCEPTED" && peers.containsKey(it.id) }

    if (computer) { ComputerGame(store) { computer = false }; return }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
        item { ChessHeader("Chess", "Against the computer or a contact", close) }
        game?.let { g ->
            item {
                ChessPanel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PieceIcon('N', 40.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(if (g.phase == GamePhase.ENDED) "Game with ${g.name} finished" else "Game with ${g.name}", color = Pc.text, fontWeight = FontWeight.SemiBold)
                            if (g.result.isNotEmpty()) Text(g.result, color = Pc.muted, fontSize = 13.sp)
                        }
                        PrimaryButton(if (g.phase == GamePhase.ENDED) "View" else "Resume") { GameBus.show.value = true }
                    }
                }
            }
        }
        item {
            ChessPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Pc.accentBg), contentAlignment = Alignment.Center) { Ico(Ic.cpu, Pc.accent, 22.dp) }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("Play the computer", color = Pc.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text("Five levels. It remembers lines you beat it with.", color = Pc.muted, fontSize = 13.sp)
                    }
                }
                PrimaryButton("New game", Ic.play, Modifier.padding(top = 12.dp).fillMaxWidth()) { computer = true }
            }
        }
        item {
            ChessPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Pc.accentBg), contentAlignment = Alignment.Center) { Ico(Ic.users, Pc.accent, 22.dp) }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("Challenge a contact", color = Pc.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text("You play White. Pick a time control first.", color = Pc.muted, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                TimeControlPicker(timeIndex) { timeIndex = it }
                if (online.isEmpty()) Text("Nobody is online right now.", color = Pc.muted, modifier = Modifier.padding(top = 12.dp), fontSize = 13.sp)
                online.forEach { c ->
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(c.name, c.id, 38.dp, online = true)
                        Text(c.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = Pc.text, maxLines = 1)
                        SoftButton("Challenge", Ic.chess, enabled = game == null || game?.phase == GamePhase.ENDED) { LanService.node?.games?.invite(c.id, timeIndex); GameBus.show.value = true }
                    }
                }
            }
        }
    }
}

/** A game with a contact. The person who invited plays White and keeps the official position. */
@Composable
fun LanGameScreen(g: GameUi, close: () -> Unit) {
    var selected by remember { mutableIntStateOf(-1) }
    var promotion by remember { mutableStateOf<ChessMove?>(null) }
    val myTurn = g.phase == GamePhase.ACTIVE && !g.waiting && g.position.whiteToMove == g.iAmWhite
    val targets = remember(g.position, selected) { if (selected >= 0) g.position.legalMoves(selected).map { it.to }.toSet() else emptySet() }
    LaunchedEffect(g.position) { selected = -1 }

    promotion?.let { m ->
        PromotionDialog(g.iAmWhite, { p -> promotion = null; LanService.node?.games?.move(m.copy(promotion = p)) }, { promotion = null })
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChessHeader("Chess with ${g.name}", if (g.phase == GamePhase.ENDED) "Finished" else "You play ${if (g.iAmWhite) "White" else "Black"}") {
            if (g.phase == GamePhase.ENDED) { LanService.node?.games?.leave(); GameBus.show.value = false } else GameBus.show.value = false
        }
        ClockBar(g.name, if (g.iAmWhite) g.blackMs else g.whiteMs, g.activeWhite == !g.iAmWhite && g.phase == GamePhase.ACTIVE, !g.iAmWhite)
        ChessBoardView(g.position, !g.iAmWhite, selected, targets, g.lastMove) { i ->
            if (!myTurn) return@ChessBoardView
            if (selected >= 0 && i in targets) {
                val piece = g.position.board[selected]
                if (piece.lowercaseChar() == 'p' && i / 8 in listOf(0, 7)) promotion = ChessMove(selected, i)
                else LanService.node?.games?.move(ChessMove(selected, i))
                selected = -1
            } else if (g.position.board[i] != '.' && g.position.board[i].isUpperCase() == g.iAmWhite) selected = i
            else selected = -1
        }
        ClockBar("You", if (g.iAmWhite) g.whiteMs else g.blackMs, g.activeWhite == g.iAmWhite && g.phase == GamePhase.ACTIVE, g.iAmWhite)
        StatusLine(when {
            g.phase == GamePhase.INVITING -> "Waiting for ${g.name} to accept…"
            g.result.isNotEmpty() -> g.result
            g.waiting -> "Sending your move…"
            g.position.inCheck(g.position.whiteToMove) && myTurn -> "Check · your move"
            myTurn -> "Your move"
            else -> "${g.name}'s move"
        }, danger = g.position.inCheck(g.position.whiteToMove) && g.phase == GamePhase.ACTIVE)
        if (g.phase != GamePhase.ENDED) SoftButton("Resign", Ic.flag, Modifier.fillMaxWidth(), danger = true) { LanService.node?.games?.resign() }
        else PrimaryButton("Close", Ic.check, Modifier.fillMaxWidth()) { LanService.node?.games?.leave(); GameBus.show.value = false }
        MoveFeed(g.history)
    }
}

@Composable
fun GameInviteDialog() {
    val invite by GameBus.invite.collectAsState()
    invite?.let { inv ->
        AlertDialog(
            onDismissRequest = {}, containerColor = Pc.panel,
            icon = { PieceIcon('N', 44.dp) },
            title = { Text("Chess challenge", color = Pc.text) },
            text = { Text("${inv.name} wants to play chess (${ChessTime.CONTROLS[inv.timeIndex].label}). They play White.", color = Pc.muted) },
            confirmButton = { PrimaryButton("Accept", Ic.check) { LanService.node?.games?.answer(true); GameBus.show.value = true } },
            dismissButton = { TextButton({ LanService.node?.games?.answer(false) }) { Text("Decline", color = Pc.muted) } },
        )
    }
}

@Composable
fun ChessChallengeDialog(name: String, dismiss: () -> Unit, send: (Int) -> Unit) {
    var index by remember { mutableIntStateOf(ChessTime.DEFAULT) }
    AlertDialog(
        onDismissRequest = dismiss, containerColor = Pc.panel,
        title = { Text("Challenge $name", color = Pc.text) },
        text = { Column { Text("Choose a time control. You play White.", color = Pc.muted); Spacer(Modifier.height(12.dp)); TimeControlPicker(index) { index = it } } },
        confirmButton = { PrimaryButton("Send challenge", Ic.send) { send(index) } },
        dismissButton = { TextButton(dismiss) { Text("Cancel", color = Pc.muted) } },
    )
}

/** Offline game against the computer: levels, time control, and memory between games. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComputerGame(store: Store, exit: () -> Unit) {
    val scope = rememberCoroutineScope()
    var started by rememberSaveable { mutableStateOf(false) }
    var level by rememberSaveable { mutableStateOf("Medium") }
    var playerWhite by rememberSaveable { mutableStateOf(true) }
    var timeIndex by rememberSaveable { mutableIntStateOf(ChessTime.DEFAULT) }

    if (!started) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChessHeader("Play the computer", "Your rating estimate: ${store.chessRating().toInt()}", exit)
            ChessPanel {
                Text("Level", color = Pc.text, fontWeight = FontWeight.SemiBold)
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Easy", "Medium", "Hard", "Expert", "Adaptive").forEach { Chip(it, level == it) { level = it } }
                }
                if (level == "Adaptive") Text("Follows your rating (${store.chessRating().toInt()}): it plays at ${ChessAi.level("Adaptive", store.chessRating()).name} now, steps up after wins and down after losses.", color = Pc.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                Text("You play", color = Pc.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("White", playerWhite) { playerWhite = true }
                    Chip("Black", !playerWhite) { playerWhite = false }
                }
                Text("Time control", color = Pc.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                TimeControlPicker(timeIndex) { timeIndex = it }
            }
            PrimaryButton("Start game", Ic.play, Modifier.fillMaxWidth()) { started = true }
        }
        return
    }

    val control = ChessTime.CONTROLS[timeIndex]
    val clock = remember { ChessGameClock(control.baseSeconds, control.incrementSeconds) { SystemClock.elapsedRealtime() } }
    val aiLevel = remember { ChessAi.level(level, store.chessRating()) }
    var position by remember { mutableStateOf(ChessPosition.initial()) }
    var selected by remember { mutableIntStateOf(-1) }
    var last by remember { mutableStateOf<ChessMove?>(null) }
    var promotion by remember { mutableStateOf<ChessMove?>(null) }
    var thinking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val history = remember { mutableStateListOf<String>() }
    val seen = remember { mutableMapOf<String, Int>() }
    val records = remember { mutableListOf<Pair<String, String>>() }   // the computer's moves, for learning
    class Snap(val position: ChessPosition, val last: ChessMove?, val moves: Int, val learned: Int)
    val snaps = remember { mutableStateListOf<Snap>() }   // the board before every move, for Undo
    var askNew by remember { mutableStateOf(false) }
    var tick by remember { mutableLongStateOf(0L) }
    @Suppress("UNUSED_VARIABLE") val clockTick = tick   // reading it redraws the clocks every 200 ms
    val playerTurn = position.whiteToMove == playerWhite
    val targets = remember(position, selected) { if (selected >= 0) position.legalMoves(selected).map { it.to }.toSet() else emptySet() }

    fun conclude(text: String, outcome: String) {
        if (result != null) return
        result = text
        clock.stop()
        scope.launch(Dispatchers.IO) {
            store.chessLearn(records.toList(), outcome)
            store.updateChessRating(aiLevel.rating, outcome, if (level == "Adaptive") 64.0 else 32.0)
        }
    }

    fun check(p: ChessPosition) {
        when {
            p.isCheckmate() -> { val playerWon = p.whiteToMove != playerWhite
                conclude("Checkmate · ${if (playerWon) "you win" else "the computer wins"}", if (playerWon) "WIN" else "LOSS") }
            p.isStalemate() -> conclude("Draw · stalemate", "DRAW")
            p.isInsufficientMaterial() -> conclude("Draw · insufficient material", "DRAW")
            p.halfMoves >= 150 -> conclude("Draw · 75-move rule", "DRAW")
        }
    }

    fun play(move: ChessMove, byComputer: Boolean) {
        val before = position
        val next = before.move(move) ?: return
        snaps.add(Snap(before, last, history.size, records.size))
        history.add("${before.fullMoves}${if (before.whiteToMove) "." else "…"} ${ChessFen.uci(before, move)}")
        if (byComputer) records.add(ChessFen.key(before) to ChessFen.uci(before, move))
        clock.moveMade(before.whiteToMove)
        position = next
        last = move
        selected = -1
        val key = ChessFen.key(next); seen[key] = (seen[key] ?: 0) + 1
        if (seen.getValue(key) >= 3) { conclude("Draw · threefold repetition", "DRAW"); return }
        check(next)
    }

    val canUndo = result == null && playerTurn && !thinking && snaps.any { it.position.whiteToMove == playerWhite }
    fun undo() {
        if (!canUndo) return
        // Back to the position before your last move (the computer's reply goes too).
        while (snaps.isNotEmpty()) {
            val s = snaps.removeAt(snaps.lastIndex)
            position = s.position; last = s.last; selected = -1; promotion = null
            while (history.size > s.moves) history.removeAt(history.lastIndex)
            while (records.size > s.learned) records.removeAt(records.lastIndex)
            if (s.position.whiteToMove == playerWhite) break
        }
        seen.clear()
        for (i in 1 until snaps.size) { val k = ChessFen.key(snaps[i].position); seen[k] = (seen[k] ?: 0) + 1 }
        if (snaps.isNotEmpty()) { val k = ChessFen.key(position); seen[k] = (seen[k] ?: 0) + 1 }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(200)
            tick = SystemClock.elapsedRealtime()
            clock.flagged()?.let { flaggedWhite ->
                val playerWon = flaggedWhite != playerWhite
                conclude(if (playerWon) "The computer ran out of time · you win" else "Out of time · you lose", if (playerWon) "WIN" else "LOSS")
            }
        }
    }
    // The computer thinks on a background thread and plays only if the board has not changed.
    LaunchedEffect(position, result) {
        if (result != null || playerTurn || thinking) return@LaunchedEffect
        thinking = true
        val snapshot = position
        val choice = try {
            val bias = withContext(Dispatchers.IO) { store.chessBias(ChessFen.key(snapshot)) }
            withContext(Dispatchers.Default) { ChessAi(aiLevel, bias).choose(snapshot) }
        } finally { thinking = false }   // also when the effect is cancelled mid-search
        if (position === snapshot && result == null && choice != null) play(choice, true)
    }

    if (askNew) AlertDialog(
        onDismissRequest = { askNew = false }, containerColor = Pc.panel,
        title = { Text("Start a new game?", color = Pc.text) },
        text = { Text("The game in progress will be counted as a loss.", color = Pc.muted) },
        confirmButton = { TextButton({ askNew = false; conclude("You gave up", "LOSS"); started = false }) { Text("New game", color = Pc.danger) } },
        dismissButton = { TextButton({ askNew = false }) { Text("Keep playing", color = Pc.muted) } })
    promotion?.let { m -> PromotionDialog(playerWhite, { p -> promotion = null; play(m.copy(promotion = p), false) }, { promotion = null }) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChessHeader("Computer · ${aiLevel.name}", "You play ${if (playerWhite) "White" else "Black"}") { if (result == null) conclude("You resigned", "LOSS"); exit() }
        val cw = if (clock.unlimited) null else clock.remaining(true)
        val cb = if (clock.unlimited) null else clock.remaining(false)
        ClockBar("Computer", if (playerWhite) cb else cw, clock.active == !playerWhite && result == null, !playerWhite)
        ChessBoardView(position, !playerWhite, selected, targets, last) { i ->
            if (!playerTurn || result != null || thinking) return@ChessBoardView
            if (selected >= 0 && i in targets) {
                if (position.board[selected].lowercaseChar() == 'p' && i / 8 in listOf(0, 7)) promotion = ChessMove(selected, i)
                else play(ChessMove(selected, i), false)
            } else if (position.board[i] != '.' && position.board[i].isUpperCase() == playerWhite) selected = i
            else selected = -1
        }
        ClockBar("You", if (playerWhite) cw else cb, clock.active == playerWhite && result == null, playerWhite)
        StatusLine(result ?: when {
            thinking -> "The computer is thinking…"
            position.inCheck(position.whiteToMove) -> "Check"
            playerTurn -> "Your move"
            else -> "Computer's move"
        }, danger = result == null && position.inCheck(position.whiteToMove))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SoftButton("Undo", Ic.history, Modifier.weight(1f), enabled = canUndo) { undo() }
            SoftButton("New game", Ic.refresh, Modifier.weight(1f)) { if (result != null || history.isEmpty()) started = false else askNew = true }
        }
        if (result != null) PrimaryButton("Done", Ic.check, Modifier.fillMaxWidth()) { exit() }
        else SoftButton("Resign", Ic.flag, Modifier.fillMaxWidth(), danger = true) { conclude("You resigned", "LOSS"); exit() }
        MoveFeed(history)
    }
}
