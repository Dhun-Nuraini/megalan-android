package com.megalan.android

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings card for the backup folder (see Backup.kt): set up, back up now, stop, and restore after a reinstall. */
@Composable
fun BackupCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val on = remember(refresh) { Backup.enabled(context) }
    val folder = remember(refresh) { Backup.folderName(context) }
    val status = remember(refresh) { Backup.status(context) }
    var asking by remember { mutableStateOf<String?>(null) }   // "set" or "restore"
    var folderChoice by remember { mutableStateOf<Uri?>(null) }
    var fileChoice by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) { folderChoice = uri; asking = "set" } }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { fileChoice = uri; asking = "restore" } }

    SettingsCard("Backup", Ic.shield) {
        Text("Keeps an encrypted copy of your contacts, chats, groups and settings in a folder you choose, so they come back after you uninstall or reinstall MegaLAN. Pick a folder outside the app, such as Documents.", color = Pc.muted, fontSize = 13.sp)
        if (on) {
            Text("Folder: ${folder.ifBlank { "chosen" }}", color = Pc.text, fontSize = 13.sp)
            if (status.isNotBlank()) Text(status, color = if (status.startsWith("Saved")) Pc.ok else Pc.warn, fontSize = 12.5.sp)
            PrimaryButton(if (busy) "Saving…" else "Back up now", Ic.upload, Modifier.fillMaxWidth(), enabled = !busy) {
                busy = true
                scope.launch {
                    val error = withContext(Dispatchers.IO) { Backup.run(context, Store.get(context)) }
                    message = error ?: "Backup saved"; busy = false; refresh++
                }
            }
            SoftButton("Change folder or password", Ic.refresh, Modifier.fillMaxWidth()) { pickFolder.launch(null) }
            SoftButton("Stop backing up", Ic.x, Modifier.fillMaxWidth(), danger = true) { Backup.disable(context); message = "Backup is off"; refresh++ }
        } else {
            PrimaryButton("Set up backup", Ic.shield, Modifier.fillMaxWidth()) { pickFolder.launch(null) }
        }
        SoftButton("Restore from a backup file", Ic.download, Modifier.fillMaxWidth()) { pickFile.launch(arrayOf("*/*")) }
        if (message.isNotBlank()) Text(message, color = Pc.muted, fontSize = 12.5.sp)
    }

    if (asking == "set") {
        var password by remember { mutableStateOf("") }
        var again by remember { mutableStateOf("") }
        val problem = when { password.length < 6 -> "At least 6 characters"; password != again -> "The two passwords differ"; else -> null }
        AlertDialog(
            onDismissRequest = { asking = null }, containerColor = Pc.panel,
            title = { Text("Backup password", color = Pc.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("You need this password to restore. It cannot be recovered, so write it down.", color = Pc.muted, fontSize = 13.sp)
                    PasswordField(password, { password = it }, "Password")
                    PasswordField(again, { again = it }, "Repeat password")
                    if (problem != null && password.isNotEmpty()) Text(problem, color = Pc.warn, fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(enabled = problem == null && !busy, onClick = {
                    val chosen = folderChoice ?: return@TextButton
                    val pw = password
                    asking = null; busy = true
                    scope.launch {
                        val error = withContext(Dispatchers.IO) {
                            runCatching { context.contentResolver.takePersistableUriPermission(chosen, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                            Backup.configure(context, chosen, pw)
                            Backup.run(context, Store.get(context))
                        }
                        message = error ?: "Backup saved"; busy = false; refresh++
                    }
                }) { Text("Start backing up", color = Pc.accent) }
            },
            dismissButton = { TextButton({ asking = null }) { Text("Cancel", color = Pc.muted) } },
        )
    }

    if (asking == "restore") {
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { asking = null }, containerColor = Pc.panel,
            title = { Text("Restore backup", color = Pc.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This replaces everything on this phone (contacts, chats, groups, settings and this phone's identity) with the backup, then restarts MegaLAN.", color = Pc.muted, fontSize = 13.sp)
                    PasswordField(password, { password = it }, "Backup password")
                }
            },
            confirmButton = {
                TextButton(enabled = password.isNotEmpty() && !busy, onClick = {
                    val chosen = fileChoice ?: return@TextButton
                    val pw = password
                    asking = null; busy = true
                    scope.launch {
                        val error = withContext(Dispatchers.IO) { Backup.restore(context, chosen, pw) }
                        busy = false
                        if (error == null) Backup.restart(context) else message = error
                    }
                }) { Text("Restore", color = Pc.danger) }
            },
            dismissButton = { TextButton({ asking = null }) { Text("Cancel", color = Pc.muted) } },
        )
    }
}

@Composable
private fun PasswordField(value: String, change: (String) -> Unit, hint: String) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint, color = Pc.muted) },
        visualTransformation = PasswordVisualTransformation(),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Pc.accent, unfocusedBorderColor = Pc.border, focusedTextColor = Pc.text, unfocusedTextColor = Pc.text, cursorColor = Pc.accent))
}
