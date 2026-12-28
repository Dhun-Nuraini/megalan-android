package com.megalan.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.megalan.android.net.GroupCallState
import com.megalan.android.net.GroupPhase
import kotlinx.coroutines.delay

private fun groupCalls() = LanService.node?.groupCalls

/** Group-call button for a group chat header. It asks for the microphone first. */
@Composable
fun GroupCallButton(gid: String) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) groupCalls()?.start(gid) }
    IconAction(Ic.phone, "Group call", Pc.muted) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) groupCalls()?.start(gid)
        else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
fun GroupCallScreen(s: GroupCallState) {
    val context = LocalContext.current
    val askAccept = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) groupCalls()?.accept() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    fun accept() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) groupCalls()?.accept()
        else askAccept.launch(Manifest.permission.RECORD_AUDIO)
    }
    Column(Modifier.fillMaxSize().background(Pc.bg), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().padding(top = 28.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(s.title, color = Pc.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            val seconds = if (s.startedAt > 0) (now - s.startedAt) / 1000 else 0
            val line = when (s.phase) {
                GroupPhase.INVITED -> "Incoming group call"
                GroupPhase.JOINING -> s.status.ifBlank { "Joining…" }
                GroupPhase.LIVE -> if (s.status.isNotBlank() && s.people.none { !it.me && it.live }) s.status else "%02d:%02d".format(seconds / 60, seconds % 60)
                GroupPhase.ENDED -> s.reason.ifBlank { "Call ended" }
                else -> ""
            }
            Text(line, color = Pc.muted, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.people, key = { it.id }) { p ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Pc.panel).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(p.name, p.id, 40.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(p.name, color = Pc.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(if (p.live) (if (p.muted) "Muted" else "In the call") else "Connecting…", color = Pc.muted, fontSize = 12.sp)
                    }
                    if (p.live && p.muted) Ico(Ic.micOff, Pc.muted, 18.dp)
                }
            }
        }
        when (s.phase) {
            GroupPhase.INVITED -> Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                CallControl(Ic.phoneOff, "Decline", Pc.danger, Color.White) { groupCalls()?.decline() }
                CallControl(Ic.phone, "Join", Pc.ok, Color.White) { accept() }
            }
            GroupPhase.ENDED -> SoftButton("Close", Ic.x, Modifier.padding(24.dp)) { groupCalls()?.dismiss() }
            else -> Row(Modifier.padding(24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                CallControl(if (s.muted) Ic.micOff else Ic.mic, if (s.muted) "Unmute" else "Mute", if (s.muted) Pc.accentSolid else Pc.raised) { groupCalls()?.setMuted(!s.muted) }
                CallControl(Ic.volume, if (s.speaker) "Earpiece" else "Speaker", if (s.speaker) Pc.accentSolid else Pc.raised) { groupCalls()?.setSpeaker(!s.speaker) }
                CallControl(Ic.phoneOff, if (s.iAmHost) "End for all" else "Leave", Pc.danger, Color.White) { groupCalls()?.leave() }
            }
        }
    }
}
