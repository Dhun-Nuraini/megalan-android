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

/** Voice-call button for a chat header. It asks for the microphone first. */
@Composable
fun CallButtons(peer: String) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) calls()?.start(peer) }
    IconAction(Ic.phone, "Voice call", Pc.muted) {
        if (has(context, Manifest.permission.RECORD_AUDIO)) calls()?.start(peer) else ask.launch(Manifest.permission.RECORD_AUDIO)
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
        if (has(context, Manifest.permission.RECORD_AUDIO)) calls()?.accept() else askAccept.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(Modifier.fillMaxSize().background(Pc.bg), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Avatar(s.name, s.name, 96.dp); Spacer(Modifier.height(14.dp))
            Text(s.name, color = Pc.text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            val seconds = if (s.startedAt > 0) (now - s.startedAt) / 1000 else 0
            val status = when {
                s.phase == CallPhase.CALLING -> "Calling…"
                s.phase == CallPhase.RINGING && s.incoming -> "Incoming voice call"
                s.phase == CallPhase.RINGING -> "Ringing…"
                s.phase == CallPhase.CONNECTING -> "Connecting…"
                s.phase == CallPhase.CONNECTED && s.reconnecting -> "Reconnecting…"
                s.phase == CallPhase.CONNECTED && s.remoteHold -> "On hold by the other side"
                s.phase == CallPhase.CONNECTED && s.hold -> "You put this call on hold"
                s.phase == CallPhase.CONNECTED -> "%02d:%02d".format(seconds / 60, seconds % 60)
                else -> s.reason.ifBlank { "Call ended" }
            }
            Text(status, color = Pc.muted, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (s.phase == CallPhase.CONNECTED && s.remoteMuted) Row(verticalAlignment = Alignment.CenterVertically) { Ico(Ic.micOff, Pc.muted, 16.dp); Text(" They are muted", color = Pc.muted, fontSize = 13.sp) }
            if (s.phase == CallPhase.CONNECTED && s.lossPercent > 5) Row(verticalAlignment = Alignment.CenterVertically) { Ico(Ic.alert, Pc.warn, 16.dp); Text(" Poor connection", color = Pc.warn, fontSize = 13.sp) }
        }
        when {
            s.phase == CallPhase.RINGING && s.incoming -> Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                CallControl(Ic.phoneOff, "Decline", Pc.danger, Color.White) { calls()?.decline() }
                CallControl(Ic.phone, "Answer", Pc.ok, Color.White) { accept() }
            }
            s.phase == CallPhase.ENDED -> SoftButton("Close", Ic.x, Modifier.padding(24.dp)) { calls()?.dismiss() }
            else -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (s.phase == CallPhase.CONNECTED) FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    CallControl(if (s.muted) Ic.micOff else Ic.mic, if (s.muted) "Unmute" else "Mute", if (s.muted) Pc.accentSolid else Pc.raised) { calls()?.setMuted(!s.muted) }
                    CallControl(Ic.volume, if (s.speaker) "Earpiece" else "Speaker", if (s.speaker) Pc.accentSolid else Pc.raised) { calls()?.setSpeaker(!s.speaker) }
                    CallControl(if (s.hold) Ic.play else Ic.pause, if (s.hold) "Resume" else "Hold", if (s.hold) Pc.accentSolid else Pc.raised) { calls()?.setHold(!s.hold) }
                }
                CallControl(Ic.phoneOff, "End call", Pc.danger, Color.White) { calls()?.hangup() }
            }
        }
    }
}

/** Round call button with a caption, like the call window on the PC. */
@Composable
private fun CallControl(icon: Int, label: String, bg: Color, tint: Color = Pc.text, click: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(58.dp).clip(CircleShape).background(bg).border(1.dp, Pc.border, CircleShape).clickable(onClick = click), contentAlignment = Alignment.Center) { Ico(icon, tint, 26.dp) }
        Text(label, color = Pc.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
    }
}
