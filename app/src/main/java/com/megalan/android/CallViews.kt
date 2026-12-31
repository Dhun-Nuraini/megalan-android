package com.megalan.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.megalan.android.net.CallBus
import com.megalan.android.net.CallPhase
import com.megalan.android.net.CallState
import kotlinx.coroutines.delay

private fun calls() = LanService.node?.calls

private fun has(context: android.content.Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** True if the person can be reached; otherwise says so and nothing is sent. */
fun reachable(context: android.content.Context, peer: String): Boolean {
    if (LanService.node?.isOnline(peer) == true) return true
    android.widget.Toast.makeText(context, "That person is offline. Nothing was sent.", android.widget.Toast.LENGTH_SHORT).show()
    return false
}

/** Voice-call button for a chat header. It asks for the microphone first. */
@Composable
fun CallButtons(peer: String) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) calls()?.start(peer) }
    IconAction(Ic.phone, "Voice call", Pc.muted) {
        if (!reachable(context, peer)) return@IconAction
        if (has(context, Manifest.permission.RECORD_AUDIO)) calls()?.start(peer) else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/** Share-screen button for a chat header: the system asks once, then the other side is invited. */
@Composable
fun ShareScreenButton(peer: String) {
    val context = LocalContext.current
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == android.app.Activity.RESULT_OK && data != null) calls()?.startShare(peer, r.resultCode, data)
    }
    fun ask() = consent.launch(context.getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent())
    // the microphone permission is what lets the share carry the phone's sound: ask once, share either way
    val sound = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ask() }
    IconAction(Ic.monitor, "Share my screen", Pc.muted) {
        if (!reachable(context, peer)) return@IconAction
        if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) ask()
        else sound.launch(android.Manifest.permission.RECORD_AUDIO)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallScreen(s: CallState) {
    val context = LocalContext.current
    val askAccept = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) calls()?.accept() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    fun accept() {
        if (s.screen || has(context, Manifest.permission.RECORD_AUDIO)) calls()?.accept() else askAccept.launch(Manifest.permission.RECORD_AUDIO)
    }

    if (s.screen && s.phase == CallPhase.CONNECTED && !s.sharing) { ScreenViewer(s); return }
    Column(Modifier.fillMaxSize().background(Pc.bg), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Avatar(s.name, s.name, 96.dp); Spacer(Modifier.height(14.dp))
            Text(s.name, color = Pc.text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            val seconds = if (s.startedAt > 0) (now - s.startedAt) / 1000 else 0
            val status = when {
                s.phase == CallPhase.CALLING && s.screen -> "Asking to share your screen…"
                s.phase == CallPhase.CALLING -> "Calling…"
                s.phase == CallPhase.RINGING && s.incoming && s.screen -> "Wants to share their screen"
                s.phase == CallPhase.RINGING && s.incoming -> "Incoming voice call"
                s.phase == CallPhase.CONNECTED && s.screen && s.sharing -> "You are sharing your screen"
                s.phase == CallPhase.RINGING -> "Ringing…"
                s.phase == CallPhase.CONNECTING -> "Connecting…"
                s.phase == CallPhase.CONNECTED && s.reconnecting -> "Reconnecting…"
                s.phase == CallPhase.CONNECTED && s.remoteHold -> "On hold by the other side"
                s.phase == CallPhase.CONNECTED && s.hold -> "You put this call on hold"
                s.phase == CallPhase.CONNECTED -> "%02d:%02d".format(seconds / 60, seconds % 60)
                else -> s.reason.ifBlank { "Call ended" }
            }
            Text(status, color = Pc.muted, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (s.phase == CallPhase.CONNECTED && s.screen && s.sharing) {
                Spacer(Modifier.height(18.dp))
                val chosen by ShareQuality.mode.collectAsState()
                Text("Picture quality", color = Pc.muted, fontSize = 12.sp)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShareMode.values().forEach { m ->
                        val on = m == chosen
                        Text(m.label, Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) Pc.accentSolid else Pc.raised).clickable { ShareQuality.set(context, m) }.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = if (on) Color.White else Pc.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(chosen.hint, color = Pc.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
            if (s.phase == CallPhase.CONNECTED && s.remoteMuted) Row(verticalAlignment = Alignment.CenterVertically) { Ico(Ic.micOff, Pc.muted, 16.dp); Text(" They are muted", color = Pc.muted, fontSize = 13.sp) }
            if (s.phase == CallPhase.CONNECTED && s.lossPercent > 5) Row(verticalAlignment = Alignment.CenterVertically) { Ico(Ic.alert, Pc.warn, 16.dp); Text(" Poor connection", color = Pc.warn, fontSize = 13.sp) }
        }
        when {
            s.phase == CallPhase.RINGING && s.incoming -> Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                CallControl(Ic.phoneOff, "Decline", Pc.danger, Color.White) { calls()?.decline() }
                CallControl(Ic.phone, if (s.screen) "Watch" else "Answer", Pc.ok, Color.White) { accept() }
            }
            s.phase == CallPhase.ENDED -> SoftButton("Close", Ic.x, Modifier.padding(24.dp)) { calls()?.dismiss() }
            else -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (s.phase == CallPhase.CONNECTED && !s.screen) FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    CallControl(if (s.muted) Ic.micOff else Ic.mic, if (s.muted) "Unmute" else "Mute", if (s.muted) Pc.accentSolid else Pc.raised) { calls()?.setMuted(!s.muted) }
                    CallControl(Ic.volume, if (s.speaker) "Earpiece" else "Speaker", if (s.speaker) Pc.accentSolid else Pc.raised) { calls()?.setSpeaker(!s.speaker) }
                    CallControl(if (s.hold) Ic.play else Ic.pause, if (s.hold) "Resume" else "Hold", if (s.hold) Pc.accentSolid else Pc.raised) { calls()?.setHold(!s.hold) }
                }
                CallControl(Ic.phoneOff, if (s.screen) "Stop sharing" else "End call", Pc.danger, Color.White) { calls()?.hangup() }
            }
        }
    }
}

/** Round call button with a caption, like the call window on the PC. */
@Composable
internal fun CallControl(icon: Int, label: String, bg: Color, tint: Color = Pc.text, click: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(58.dp).clip(CircleShape).background(bg).border(1.dp, Pc.border, CircleShape).clickable(onClick = click), contentAlignment = Alignment.Center) { Ico(icon, tint, 26.dp) }
        Text(label, color = Pc.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
    }
}


/** The other side's screen, full size, with a bar to leave. */
@Composable
private fun ScreenViewer(s: CallState) {
    val frame by CallBus.remoteScreen.collectAsState()
    val context = LocalContext.current
    FollowOrientation(frame)            // the viewer turns the way the shared screen is shaped, and goes back afterwards
    ImmersiveMode()
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val f = frame
        if (f != null) Image(f.asImageBitmap(), "${s.name}'s screen", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Waiting for the first picture…", color = Pc.muted)
        }
        // A small pill in the corner instead of a full-width banner: the picture keeps the whole display.
        Row(Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xB30F1318)).padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${s.name}'s screen", color = Pc.text, fontSize = 11.sp, maxLines = 1)
            val muted by com.megalan.android.net.ScreenSoundState.muted.collectAsState()
            MiniAction(if (muted) "Unmute" else "Mute", Pc.accent) { com.megalan.android.net.ScreenSoundState.muted.value = !muted }
            MiniAction("Close", Pc.danger) { calls()?.hangup() }
        }
    }
}


/** Turns the phone the same way as the picture it is showing: wide screens sideways, tall screens upright. */
@Composable
fun FollowOrientation(frame: android.graphics.Bitmap?) {
    val activity = LocalContext.current as? android.app.Activity
    val landscape = frame?.let { it.width >= it.height } ?: true
    LaunchedEffect(landscape) {
        activity?.requestedOrientation = if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }
    DisposableEffect(Unit) { onDispose { activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
}
