package com.megalan.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.megalan.android.core.Keys
import com.megalan.android.net.Control
import com.megalan.android.net.Remote
import kotlin.math.abs

private fun send(vararg events: Map<String, Any?>) { LanService.node?.remote?.input(*events) }
private fun key(code: Int, down: Boolean) = mapOf<String, Any?>("t" to if (down) "kd" else "ku", "k" to code.toLong())
private fun press(code: Int, modifiers: List<Int> = emptyList()) {
    val events = modifiers.map { key(it, true) } + key(code, true) + key(code, false) + modifiers.reversed().map { key(it, false) }
    send(*events.toTypedArray())
}

/** Position on the picture, 0..10000 both ways, or null if the touch is outside it. */
private fun locate(at: Offset, box: IntSize, width: Int, height: Int, zoom: Float, pan: Offset, clamp: Boolean): Pair<Long, Long>? {
    if (box.width == 0 || box.height == 0) return null
    val fit = minOf(box.width.toFloat() / width, box.height.toFloat() / height)
    val centre = Offset(box.width / 2f, box.height / 2f)
    val unzoomed = (at - centre - pan) / zoom + centre
    var x = (unzoomed.x - (box.width - width * fit) / 2) / (width * fit)
    var y = (unzoomed.y - (box.height - height * fit) / 2) / (height * fit)
    if (!clamp && (x !in 0f..1f || y !in 0f..1f)) return null
    x = x.coerceIn(0f, 1f); y = y.coerceIn(0f, 1f)
    return (x * 10000).toLong() to (y * 10000).toLong()
}

private fun pointer(type: String, p: Pair<Long, Long>, button: String? = null): Map<String, Any?> =
    if (button == null) mapOf("t" to type, "x" to p.first, "y" to p.second)
    else mapOf("t" to type, "b" to button, "x" to p.first, "y" to p.second)

private enum class Mode(val label: String, val icon: Int) {
    PAD("Touchpad", Ic.pointer), SCREEN("Screen", Ic.monitor), KEYS("Keyboard", Ic.keyboard), SHORTCUTS("Shortcuts", Ic.copy), MEDIA("Media", Ic.volume)
}

private const val VOL_MUTE = 173; private const val VOL_DOWN = 174; private const val VOL_UP = 175
private const val NEXT = 176; private const val PREV = 177; private const val STOP = 178; private const val PLAY = 179
private const val F1 = 112; private const val HOME = 36; private const val END = 35; private const val PGUP = 33; private const val PGDN = 34
private fun letter(c: Char) = c.uppercaseChar().code

/** Remote control, laid out for landscape: a mode rail on the left and the working area on the right. */
@Composable
fun RemoteScreen() {
    val state by Remote.state.collectAsState()
    val frame by Remote.frame.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val active = state.control == Control.ACTIVE
    var mode by rememberSaveable { mutableStateOf(Mode.SCREEN) }
    val close = { LanService.node?.remote?.close(); Unit }

    BackHandler(onBack = close)
    ImmersiveMode()
    DisposableEffect(Unit) {
        val activity = context as? android.app.Activity
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    Row(Modifier.fillMaxSize().background(Color.Black)) {
        // Mode rail: icons only, so the picture gets the width
        Column(Modifier.width(48.dp).fillMaxHeight().background(Pc.panel).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Mode.values().forEach { m ->
                val on = m == mode
                Box(Modifier.padding(horizontal = 4.dp).size(40.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Pc.accentBg else Color.Transparent)
                    .border(1.dp, if (on) Pc.accent else Color.Transparent, RoundedCornerShape(10.dp)).clickable { mode = m }, contentAlignment = Alignment.Center) {
                    Ico(m.icon, if (on) Pc.accent else Pc.muted, 20.dp)
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            // Slim status strip: one line
            Row(Modifier.fillMaxWidth().height(26.dp).background(Pc.panel).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(when { active -> Pc.ok; state.viewing -> Pc.warn; state.ended -> Pc.danger; else -> Pc.muted }))
                Text((if (active) "Controlling the PC" else if (state.viewing) "Viewing only" else "Remote control") + if (state.status.isNotBlank()) " · ${state.status}" else "",
                    Modifier.weight(1f).padding(horizontal = 8.dp), color = Pc.muted, fontSize = 11.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (state.viewing && state.control == Control.NONE) MiniAction("Ask for control", Pc.accent) { LanService.node?.remote?.requestControl() }
                MiniAction(if (state.ended) "Close" else "End", Pc.danger, onClick = close)
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(if (mode == Mode.SCREEN || mode == Mode.PAD) Color.Black else Pc.card)) {
                when (mode) {
                    Mode.PAD -> TouchPad(active, frame)
                    Mode.SCREEN -> ScreenSurface(active, frame, state.ended)
                    Mode.KEYS -> KeyboardPanel(active)
                    Mode.SHORTCUTS -> ShortcutPanel(active)
                    Mode.MEDIA -> MediaPanel(active)
                }
                if (!active && mode != Mode.SCREEN && mode != Mode.PAD) Box(Modifier.fillMaxSize().background(Color(0xCC0F1318)), contentAlignment = Alignment.Center) {
                    Text(if (state.viewing) "Ask for control to use this" else "Waiting for the PC to approve", color = Pc.muted)
                }
            }
        }
    }
}

/** Laptop-style trackpad. The PC only understands absolute positions, so the phone keeps a virtual pointer and moves it by the finger's travel. */
@Composable
private fun TouchPad(active: Boolean, frame: android.graphics.Bitmap?) {
    var cursor by remember { mutableStateOf(Offset(5000f, 5000f)) }
    val touch = LocalViewConfiguration.current
    val view = LocalView.current
    Row(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val widthPx = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.toPx() }
            val heightPx = with(androidx.compose.ui.platform.LocalDensity.current) { (maxHeight - 64.dp).toPx() }
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)
                    .pointerInput(active) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val t0 = System.currentTimeMillis()
                            var prev = down.position
                            var moved = false
                            var two = false
                            var twoTravel = 0f
                            var scroll = 0f
                            while (true) {
                                val ev = awaitPointerEvent()
                                val pressed = ev.changes.filter { it.pressed }
                                ev.changes.forEach { it.consume() }
                                if (pressed.isEmpty()) break
                                val now = pressed.map { it.position }.reduce { a, b -> (a + b) / 2f }
                                if (pressed.size > 1) {
                                    if (!two) { two = true; prev = now }
                                    val dy = now.y - prev.y
                                    twoTravel += abs(dy) + abs(now.x - prev.x)
                                    scroll += dy
                                    val steps = (scroll / 30).toInt()
                                    if (steps != 0 && active) {
                                        send(mapOf("t" to "wheel", "d" to (steps * 120).coerceIn(-2400, 2400).toLong()))
                                        scroll -= steps * 30
                                    }
                                } else if (!two) {
                                    val d = now - prev
                                    if (!moved && (now - down.position).getDistance() > touch.touchSlop) moved = true
                                    if (moved && active) {
                                        val gain = 1.3f + minOf(d.getDistance() / 18f, 1.7f)   // faster swipes travel further
                                        cursor = Offset((cursor.x + d.x / widthPx * 10000f * gain).coerceIn(0f, 10000f),
                                            (cursor.y + d.y / heightPx * 10000f * gain).coerceIn(0f, 10000f))
                                        send(pointer("move", cursor.x.toLong() to cursor.y.toLong()))
                                    }
                                }
                                prev = now
                            }
                            val quick = System.currentTimeMillis() - t0 < 300
                            if (active && quick && !moved && !two) send(pointer("down", cursor.x.toLong() to cursor.y.toLong(), "l"), pointer("up", cursor.x.toLong() to cursor.y.toLong(), "l"))
                            if (active && quick && two && twoTravel < touch.touchSlop * 2) {
                                view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                                send(pointer("down", cursor.x.toLong() to cursor.y.toLong(), "r"), pointer("up", cursor.x.toLong() to cursor.y.toLong(), "r"))
                            }
                        }
                    }, contentAlignment = Alignment.Center) {
                    frame?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().alpha(0.3f), contentScale = ContentScale.Fit) }
                    Text(if (active) "Slide to move · tap to click\ntwo fingers: scroll · two-finger tap: right click" else "Ask the PC for control to use the touchpad",
                        color = Pc.muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    PadButton("Left", "l", Modifier.weight(2f)) { cursor }
                    PadButton("Middle", "m", Modifier.weight(1f)) { cursor }
                    PadButton("Right", "r", Modifier.weight(2f)) { cursor }
                }
            }
        }
    }
}

/** A held mouse button: down while the finger is down, up on release, so drag and select work. */
@Composable
private fun PadButton(label: String, button: String, modifier: Modifier, at: () -> Offset) {
    Box(modifier.fillMaxHeight().background(Pc.raised).pointerInput(button) {
        detectTapGestures(onPress = {
            val p = at().let { it.x.toLong() to it.y.toLong() }
            send(pointer("down", p, button))
            try { tryAwaitRelease() } finally { send(pointer("up", p, button)) }
        })
    }, contentAlignment = Alignment.Center) { Text(label, color = Pc.text, fontSize = 13.sp) }
}

/** Taps on the picture point at the PC; two fingers scroll; long press is a right click. Zoom for small targets. */
@Composable
private fun ScreenSurface(active: Boolean, frame: android.graphics.Bitmap?, ended: Boolean) {
    var box by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var panning by remember { mutableStateOf(false) }
    val view = LocalView.current
    val touch = LocalViewConfiguration.current
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clipToBounds().onSizeChanged { box = it }
                .pointerInput(active, panning, zoom, frame?.width, frame?.height) {
                    val picture = frame ?: return@pointerInput
                    fun where(at: Offset, clamp: Boolean = false) = locate(at, box, picture.width, picture.height, zoom, pan, clamp)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        var previous = down.position
                        var dragging = false
                        var twoFingers = false
                        var longPressed = false
                        var scroll = 0f
                        while (true) {
                            val event = if (!dragging && !twoFingers && !longPressed && !panning) {
                                withTimeoutOrNull(touch.longPressTimeoutMillis) { awaitPointerEvent() }
                            } else awaitPointerEvent()
                            if (event == null) {
                                longPressed = true
                                if (active) where(down.position)?.let {
                                    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                    send(pointer("down", it, "r"), pointer("up", it, "r"))
                                }
                                continue
                            }
                            val pressed = event.changes.filter { it.pressed }
                            event.changes.forEach { it.consume() }
                            if (pressed.isEmpty()) break
                            val now = pressed.first().position
                            if (pressed.size > 1) {
                                if (!twoFingers) {
                                    twoFingers = true
                                    if (dragging && !panning && active) where(now, true)?.let { send(pointer("up", it, "l")) }
                                    previous = now
                                }
                                scroll += now.y - previous.y
                                val steps = (scroll / 40).toInt()
                                if (steps != 0 && active) {
                                    send(mapOf("t" to "wheel", "d" to (steps * 120).coerceIn(-2400, 2400).toLong()))
                                    scroll -= steps * 40
                                }
                            } else if (!twoFingers && !longPressed) {
                                if (!dragging && (now - down.position).getDistance() > touch.touchSlop) {
                                    dragging = true
                                    if (!panning && active) where(down.position)?.let { send(pointer("down", it, "l")) }
                                }
                                if (dragging) {
                                    if (panning) pan += now - previous
                                    else if (active) where(now, true)?.let { send(pointer("move", it)) }
                                }
                            }
                            previous = now
                        }
                        if (active && !twoFingers && !longPressed && !panning) {
                            if (dragging) where(previous, true)?.let { send(pointer("up", it, "l")) }
                            else where(down.position)?.let { send(pointer("down", it, "l"), pointer("up", it, "l")) }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (frame == null) Text(if (ended) "" else "Waiting for the PC screen", color = Pc.muted)
            else Image(frame.asImageBitmap(), "PC screen", Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
            }, contentScale = ContentScale.Fit)
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (zoom > 1f) KeyChip("Move view", panning, Ic.move) { panning = !panning }
            KeyChip("Zoom ${zoom.toInt()}x", false, Ic.zoomIn) { zoom = if (zoom >= 3f) 1f else zoom + 1f; if (zoom == 1f) { pan = Offset.Zero; panning = false } }
        }
    }
}

@Composable
private fun KeyboardPanel(active: Boolean) {
    var text by remember { mutableStateOf("") }
    var mods by remember { mutableStateOf(listOf<Int>()) }
    fun tap(code: Int) { press(code, mods); mods = emptyList() }
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PcField(text, { text = it.take(300) }, "Type on the PC", singleLine = true) }
            Spacer(Modifier.width(8.dp))
            PrimaryButton("Send", Ic.send, enabled = text.isNotEmpty() && active) {
                for (c in text) Keys.of(c)?.let { (code, shift) -> press(code, if (shift) (mods + Keys.SHIFT).distinct() else mods) }
                text = ""; mods = emptyList()
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Ctrl" to Keys.CTRL, "Alt" to Keys.ALT, "Shift" to Keys.SHIFT).forEach { (l, c) ->
                KeyChip(l, c in mods) { mods = if (c in mods) mods - c else mods + c }
            }
            KeyChip("Esc", false) { tap(Keys.ESC) }; KeyChip("Tab", false) { tap(Keys.TAB) }; KeyChip("Enter", false) { tap(Keys.ENTER) }
            KeyChip("", false, Ic.backspace) { tap(Keys.BACKSPACE) }; KeyChip("Del", false) { tap(Keys.DELETE) }
            KeyChip("Home", false) { tap(HOME) }; KeyChip("End", false) { tap(END) }
            KeyChip("PgUp", false) { tap(PGUP) }; KeyChip("PgDn", false) { tap(PGDN) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in 1..12) KeyChip("F$i", false) { tap(F1 + i - 1) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            KeyChip("", false, Ic.arrowLeft) { tap(Keys.LEFT) }
            KeyChip("", false, Ic.arrowUp) { tap(Keys.UP) }
            KeyChip("", false, Ic.arrowDown) { tap(Keys.DOWN) }
            KeyChip("", false, Ic.arrowRight) { tap(Keys.RIGHT) }
            Spacer(Modifier.weight(1f))
        }
    }
}

private class Shortcut(val label: String, val code: Int, val mods: List<Int> = emptyList())

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutPanel(active: Boolean) {
    val c = Keys.CTRL
    val items = listOf(
        Shortcut("Copy", letter('c'), listOf(c)), Shortcut("Paste", letter('v'), listOf(c)), Shortcut("Cut", letter('x'), listOf(c)),
        Shortcut("Undo", letter('z'), listOf(c)), Shortcut("Redo", letter('y'), listOf(c)), Shortcut("Select all", letter('a'), listOf(c)),
        Shortcut("Save", letter('s'), listOf(c)), Shortcut("Find", letter('f'), listOf(c)), Shortcut("Print", letter('p'), listOf(c)),
        Shortcut("Switch app", Keys.TAB, listOf(Keys.ALT)), Shortcut("Close window", 115, listOf(Keys.ALT)), Shortcut("Task manager", Keys.ESC, listOf(c, Keys.SHIFT)),
        Shortcut("New tab", letter('t'), listOf(c)), Shortcut("Close tab", letter('w'), listOf(c)), Shortcut("Next tab", Keys.TAB, listOf(c)),
        Shortcut("Refresh", F1 + 4), Shortcut("Full screen", F1 + 10), Shortcut("Rename", F1 + 1),
    )
    FlowRow(Modifier.fillMaxSize().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { s -> KeyChip(s.label, false) { press(s.code, s.mods) } }
    }
}

@Composable
private fun MediaPanel(active: Boolean) {
    Row(Modifier.fillMaxSize().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Media and volume", color = Pc.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { KeyChip("Previous", false) { press(PREV) }; KeyChip("Play / pause", false, Ic.play) { press(PLAY) }; KeyChip("Next", false) { press(NEXT) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { KeyChip("Vol -", false) { press(VOL_DOWN) }; KeyChip("Mute", false) { press(VOL_MUTE) }; KeyChip("Vol +", false) { press(VOL_UP) } }
            KeyChip("Stop", false, Ic.stop) { press(STOP) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Presentation", color = Pc.muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { KeyChip("Start", false) { press(F1 + 4) }; KeyChip("End", false) { press(Keys.ESC) }; KeyChip("Black", false) { press(letter('b')) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { KeyChip("Back", false, Ic.arrowLeft) { press(Keys.LEFT) }; KeyChip("Next", false, Ic.arrowRight) { press(Keys.RIGHT) } }
        }
    }
}

@Composable
private fun KeyChip(label: String, on: Boolean, icon: Int? = null, click: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.clip(shape).background(if (on) Pc.accentBg else Pc.raised).border(1.dp, if (on) Pc.accent else Pc.border, shape).clickable(onClick = click).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Ico(icon, if (on) Pc.accent else Pc.muted, 18.dp)
        if (label.isNotEmpty()) Text(label, Modifier.padding(start = if (icon != null) 6.dp else 0.dp), color = if (on) Pc.accent else Pc.text, fontSize = 13.sp)
    }
}


/** A small text button for the slim strips above the shared screen. */
@Composable
internal fun MiniAction(text: String, color: Color, onClick: () -> Unit) {
    Text(text, Modifier.padding(start = 4.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 3.dp),
        color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

/** Hides the status and navigation bars while a shared screen is shown, so the picture can use the whole display. A swipe from the edge brings them back for a moment. */
@Composable
internal fun ImmersiveMode() {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val window = (context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}
