package com.megalan.android

import android.app.DownloadManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.core.Manifest

/** A contact's profile: who they are, what device, how to reach them, and where the files from this chat are saved. */
@Composable
fun ProfileDialog(contact: Contact, online: Boolean, message: (() -> Unit)?, dismiss: () -> Unit) {
    val context = LocalContext.current
    val kinds by Platforms.map.collectAsState()
    val name = contact.name.ifBlank { contact.id.take(8) }
    val folder = "Downloads/MegaLAN/" + Manifest.sanitize(name)
    @Composable fun line(label: String, value: String) {
        if (value.isBlank()) return
        Column(Modifier.padding(top = 10.dp)) {
            Text(label, color = Pc.muted, fontSize = 12.sp)
            Text(value, color = Pc.text, fontSize = 15.sp)
        }
    }
    AlertDialog(onDismissRequest = dismiss, containerColor = Pc.panel,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(name, contact.id, 56.dp, online = online)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(name, color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                    Text((if (online) "Online" else "Offline") + (if (kinds[contact.id] != null) " · " + Platforms.label(contact.id) else ""), color = if (online) Pc.ok else Pc.muted, fontSize = 13.sp)
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                line("About", contact.about)
                line("Status", listOf(contact.status.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }, contact.statusMessage).filter { it.isNotBlank() }.joinToString(" · "))
                line("Address", if (contact.host.isNotBlank()) contact.host else "")
                line("Files from this chat are saved in", folder)
                line("Contact ID", contact.id.take(16))
                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = { Row {
            TextButton({ runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Open folder", color = Pc.accent) }
            if (message != null) TextButton({ dismiss(); message() }) { Text("Message", color = Pc.accent) }
            TextButton(dismiss) { Text("Close", color = Pc.muted) }
        } })
}
