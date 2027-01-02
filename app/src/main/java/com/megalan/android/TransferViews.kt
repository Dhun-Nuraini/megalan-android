package com.megalan.android

import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.megalan.android.net.TransferProgress
import com.megalan.android.net.Transfers

private fun transfers(): Transfers? = LanService.node?.transfers

/** Paperclip button: send files or a folder. Opens a small menu like the Windows attach button. */
@Composable
fun AttachButton(peer: String) {
    var folder by remember { mutableStateOf<Uri?>(null) }
    var open by remember { mutableStateOf(false) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) transfers()?.send(peer, it, false)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder = it }
    val context = LocalContext.current
    var sendApps by remember { mutableStateOf(false) }
    var captured by remember { mutableStateOf<Pair<java.io.File, Boolean>?>(null) }   // file, is it a video
    var pending by remember { mutableStateOf<Pair<java.io.File, Boolean>?>(null) }
    fun newFile(video: Boolean): java.io.File {
        val dir = java.io.File(context.filesDir, "captured").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        return java.io.File(dir, if (video) "VID_$stamp.mp4" else "IMG_$stamp.jpg")
    }
    fun uriOf(f: java.io.File) = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".share", f)
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pending?.let { (f, v) -> if (ok && f.length() > 0) { saveToCamera(context, f, v); captured = f to v } else f.delete() }; pending = null
    }
    val takeVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        pending?.let { (f, v) -> if (ok && f.length() > 0) { saveToCamera(context, f, v); captured = f to v } else f.delete() }; pending = null
    }
    if (sendApps) SendAppsDialog(peer) { sendApps = false }
    Box {
        IconAction(Ic.paperclip, "Attach", Pc.muted) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Pc.raised) {
            DropdownMenuItem({ Text("Send files", color = Pc.text) }, { open = false; pickFiles.launch(arrayOf("*/*")) }, leadingIcon = { Ico(Ic.file, Pc.muted, 20.dp) })
            DropdownMenuItem({ Text("Take a photo", color = Pc.text) }, { open = false; val f = newFile(false); pending = f to false; runCatching { takePicture.launch(uriOf(f)) } }, leadingIcon = { Ico(Ic.camera, Pc.muted, 20.dp) })
            DropdownMenuItem({ Text("Record a video", color = Pc.text) }, { open = false; val f = newFile(true); pending = f to true; runCatching { takeVideo.launch(uriOf(f)) } }, leadingIcon = { Ico(Ic.video, Pc.muted, 20.dp) })
            if (Platforms.of(peer) == "android") DropdownMenuItem({ Text("Send apps", color = Pc.text) }, { open = false; sendApps = true }, leadingIcon = { Ico(Ic.download, Pc.muted, 20.dp) })
            DropdownMenuItem({ Text("Send folder", color = Pc.text) }, { open = false; pickFolder.launch(null) }, leadingIcon = { Ico(Ic.folder, Pc.muted, 20.dp) })
        }
    }
    captured?.let { (file, video) ->
        AlertDialog(
            onDismissRequest = { file.delete(); captured = null }, containerColor = Pc.panel,
            title = { Text(if (video) "Send this video?" else "Send this photo?", color = Pc.text) },
            text = { MediaPreview(Uri.fromFile(file), if (video) MediaKind.VIDEO else MediaKind.IMAGE) },
            confirmButton = { PrimaryButton("Send", Ic.send) { transfers()?.sendCaptured(peer, file); captured = null } },
            dismissButton = { TextButton({ file.delete(); captured = null }) { Text("Discard", color = Pc.muted) } },
        )
    }
    folder?.let { uri ->
        AlertDialog(
            onDismissRequest = { folder = null }, containerColor = Pc.panel,
            title = { Text("Send this folder?", color = Pc.text) },
            text = { Text(uri.lastPathSegment?.substringAfterLast(':').orEmpty(), color = Pc.muted) },
            confirmButton = { PrimaryButton("Send", Ic.upload) { transfers()?.send(peer, listOf(uri), true); folder = null } },
            dismissButton = { TextButton({ folder = null }) { Text("Cancel", color = Pc.muted) } },
        )
    }
}

/** Keeps a copy of every photo or video taken from MegaLAN in the phone's own Camera folder (DCIM/Camera), so it shows up in the gallery. */
fun saveToCamera(context: android.content.Context, file: java.io.File, video: Boolean) {
    runCatching {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/Camera")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val table = if (video) android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI else android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val resolver = context.contentResolver
        val uri = resolver.insert(table, values) ?: return
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }
}

/** One-line summary above the composer while uploads are running. */
@Composable
fun UploadStatus(list: List<Transfer>) {
    val sending = list.count { it.out && it.state in setOf("SCANNING", "WAITING", "SENDING", "VERIFYING") }
    val queued = list.count { it.out && it.state == "QUEUED" }
    if (sending + queued == 0) return
    Row(Modifier.fillMaxWidth().background(Pc.accentBg).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Ico(Ic.upload, Pc.accent, 16.dp); Text("$sending uploading · $queued queued", Modifier.padding(start = 8.dp), color = Pc.accent, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TransferCard(t: Transfer, chatName: String = "") {
    val context = LocalContext.current
    val progress by TransferProgress.all.collectAsState()
    var renaming by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var forwarding by remember { mutableStateOf(false) }
    var confirmInstall by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) { transfers()?.remove(t.id); transfers()?.send(t.chat, listOf(it), false) }
    }
    val p = progress[t.id]
    fun size(n: Long) = Formatter.formatShortFileSize(context, n)
    val failed = t.state in setOf("FAILED", "REJECTED", "CANCELLED")
    val fileUri = if (t.kind == "FILE") (if (t.out) t.source else t.saved).takeIf { it.isNotBlank() && (t.out || t.state == "COMPLETED") }?.let { Uri.parse(it) } else null
    val risk = if (!t.out && t.kind == "FILE" && t.state == "COMPLETED") Risk.reason(t.name) else null
    fun openNow() {
        val intent = if (t.kind == "FILE") {
            val uri = fileUri ?: return
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else if (t.state == "COMPLETED") Intent(DownloadManager.ACTION_VIEW_DOWNLOADS) else return
        runCatching { context.startActivity(intent) }
    }
    fun openIt() { if (risk != null && t.kind == "FILE") confirmOpen = true else openNow() }
    fun shareIt() {
        val uri = fileUri ?: return
        val send = Intent(Intent.ACTION_SEND).setType(context.contentResolver.getType(uri) ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (t.out) Alignment.End else Alignment.Start) {
        Column(Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(14.dp)).background(Pc.card).border(1.dp, Pc.border, RoundedCornerShape(14.dp)).combinedClickable(onClick = { openIt() }, onLongClick = { menu = true }).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Pc.accentBg), contentAlignment = Alignment.Center) { Ico(kindIcon(t.kind, t.name), Pc.accent, 22.dp) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    OneLine(t.name, Pc.text, 14, FontWeight.SemiBold)
                    if (t.chat.startsWith("g:")) OneLine((if (t.out) "To " else "From ") + Store.get(context).groups.nameOf(t.chat.drop(2), t.peer), Pc.muted, 12)
                    val detail = if (t.kind == "FOLDER") "Folder · ${t.files} files · " else ""
                    OneLine(detail + size(t.size), Pc.muted, 12)
                }
                Ico(if (t.out) Ic.upload else Ic.download, Pc.muted, 18.dp)
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val (label, color) = when {
                    t.state == "COMPLETED" -> "Completed" to Pc.ok
                    failed -> t.state.lowercase().replaceFirstChar { it.uppercase() } to Pc.danger
                    t.state == "CONFLICT" -> "Name conflict" to Pc.warn
                    else -> t.state.lowercase().replaceFirstChar { it.uppercase() } to Pc.accent
                }
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(color)); Text(label, Modifier.padding(start = 6.dp), color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            if (t.error.isNotEmpty()) Text(t.error, color = Pc.danger, fontSize = 12.sp)
            if (risk != null) Text("\u26a0 Risky file. $risk. Only open it if you trust ${chatName.ifBlank { "the sender" }}.", color = Pc.warn, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            if (p != null) {
                LinearProgressIndicator(progress = { if (p.total > 0) p.done.toFloat() / p.total else 1f }, Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp).clip(RoundedCornerShape(2.dp)), color = Pc.accent, trackColor = Pc.raised)
                Text("${size(p.done)} of ${size(p.total)} · ${size(p.bytesPerSecond)}/s", color = Pc.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
            if (t.state == "CONFLICT") Text("The PC already has a file with this name.", color = Pc.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            if (t.state == "CONFLICT") Row {
                TextButton({ transfers()?.keepBoth(t.id) }) { Text("Keep both", color = Pc.accent, fontSize = 13.sp) }
                TextButton({ transfers()?.overwrite(t.id) }) { Text("Replace on PC", color = Pc.accent, fontSize = 13.sp) }
            }
            if (t.finished.not() && t.state != "CONFLICT") Text("Press and hold for options", color = Pc.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            DropdownMenu(menu, { menu = false }, containerColor = Pc.raised) {
                @Composable fun item(label: String, icon: Int, danger: Boolean = false, run: () -> Unit) =
                    DropdownMenuItem({ Text(label, color = if (danger) Pc.danger else Pc.text) }, { menu = false; run() }, leadingIcon = { Ico(icon, if (danger) Pc.danger else Pc.muted, 20.dp) })
                if (fileUri != null || (t.kind != "FILE" && t.state == "COMPLETED")) item(if (t.kind == "FILE") "Open" else "Open Downloads", Ic.folder) { openIt() }
                if (fileUri != null && !t.out && AppShare.isApp(t.name)) item("Install", Ic.download) { confirmInstall = true }
                if (fileUri != null) item("Forward", Ic.forward) { forwarding = true }
                if (fileUri != null) item("Share", Ic.upload) { shareIt() }
                item("Details", Ic.info) { details = true }
                item("Copy name", Ic.copy) { (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("file", t.name)) }
                if (t.out && !t.finished) item("Rename", Ic.pencil) { renaming = t.name }
                if (t.out && (t.state == "SENDING" || t.state == "QUEUED")) item("Pause", Ic.pause) { transfers()?.pause(t.id) }
                if (t.state == "PAUSED" && t.out) item("Resume", Ic.play) { transfers()?.resume(t.id) }
                if (t.out && (t.state == "FAILED" || t.state == "CANCELLED")) item("Retry", Ic.refresh) { transfers()?.retry(t.id) }
                if (t.out && t.finished && t.kind == "FILE" && !t.chat.startsWith("g:")) item("Change file", Ic.file) { pickReplacement.launch(arrayOf("*/*")) }
                if (!t.finished) item("Cancel", Ic.x, true) { transfers()?.cancel(t.id) }
                if (t.finished) item("Remove", Ic.trash, true) { transfers()?.remove(t.id) }
            }
        }
    }
    if (confirmInstall) AlertDialog(onDismissRequest = { confirmInstall = false }, containerColor = Pc.panel,
        title = { Text("Install this app?", color = Pc.text) },
        text = { Text((if (risk != null) "$risk. " else "") + "${t.name.substringBeforeLast('.')} came from ${chatName.ifBlank { "a contact" }}. Only install apps from people you trust. Android will ask you to confirm.", color = Pc.muted) },
        confirmButton = { TextButton({ confirmInstall = false; fileUri?.let { AppShare.install(context, it, t.name) } }) { Text("Install", color = Pc.accent) } },
        dismissButton = { TextButton({ confirmInstall = false }) { Text("Cancel", color = Pc.muted) } })
    if (confirmOpen) AlertDialog(onDismissRequest = { confirmOpen = false }, containerColor = Pc.panel,
        title = { Text("Open a risky file?", color = Pc.text) },
        text = { Text("${risk ?: ""}. Only open it if you trust ${chatName.ifBlank { "the sender" }}.", color = Pc.muted) },
        confirmButton = { TextButton({ confirmOpen = false; openNow() }) { Text("Open anyway", color = Pc.warn) } },
        dismissButton = { TextButton({ confirmOpen = false }) { Text("Cancel", color = Pc.accent) } })
    if (forwarding) ChatPickerDialog(Store.get(context), "Forward to", { forwarding = false }) { chat -> fileUri?.let { transfers()?.send(chat, listOf(it), false) } }
    if (details) {
        val kind = if (t.kind == "FILE") (context.contentResolver.getType(fileUri ?: Uri.EMPTY) ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(t.name.substringAfterLast('.', "").lowercase()) ?: "File") else "Folder"
        val rows = buildList {
            add("Name" to t.name)
            add("Type" to kind)
            add("Size" to size(t.size))
            if (t.kind != "FILE") add("Contains" to "${t.files} files, ${t.dirs} folders")
            add("Direction" to if (t.out) "Sent" else "Received")
            add((if (t.out) "To" else "From") to chatName.ifBlank { t.peer.take(8) })
            if (t.chat.startsWith("g:")) add("Chat" to "Group")
            add("Date" to android.text.format.DateFormat.format("d MMM yyyy, HH:mm", t.time).toString())
            add("Status" to t.state.lowercase().replaceFirstChar { it.uppercase() } + (if (t.error.isNotBlank()) " · ${t.error}" else ""))
            if (!t.out && t.state == "COMPLETED") add("Saved in" to "Downloads/MegaLAN/" + com.megalan.android.core.Manifest.sanitize(chatName.ifBlank { t.peer.take(8) }))
        }
        AlertDialog(onDismissRequest = { details = false }, containerColor = Pc.panel, title = { Text("Details", color = Pc.text) },
            text = { Column { rows.forEach { (k, v) -> Column(Modifier.padding(bottom = 8.dp)) { Text(k, color = Pc.muted, fontSize = 12.sp); Text(v, color = Pc.text, fontSize = 14.sp) } } } },
            confirmButton = { TextButton({ details = false }) { Text("Close", color = Pc.accent) } })
    }
    renaming?.let { value ->
        AlertDialog(
            onDismissRequest = { renaming = null }, containerColor = Pc.panel,
            title = { Text("Rename", color = Pc.text) },
            text = { PcField(value, { renaming = it }, "File name") },
            confirmButton = { PrimaryButton("Save") { transfers()?.rename(t.id, value); renaming = null } },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel", color = Pc.muted) } },
        )
    }
}
