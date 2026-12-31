package com.megalan.android

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class FileKind(val label: String) { ALL("All"), IMAGES("Images"), VIDEOS("Videos"), AUDIO("Audio"), DOCS("Documents"), OTHER("Other") }

private fun kindOf(name: String): FileKind = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> FileKind.IMAGES
    "mp4", "mkv", "mov", "avi", "webm", "3gp" -> FileKind.VIDEOS
    "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" -> FileKind.AUDIO
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "md", "rtf", "odt" -> FileKind.DOCS
    else -> FileKind.OTHER
}

/** Every file sent or received in one chat, as a plain list in the style of the Network app: a tinted icon tile, the name, who sent it and how big it is. */
@Composable
fun FilesDialog(store: Store, chat: String, title: String, close: () -> Unit) {
    val context = LocalContext.current
    val version by store.changes.collectAsState()
    val all = remember(version) { store.chatTransfers(chat).filter { it.kind == "FILE" && !it.voice && (it.state == "COMPLETED" || (it.out && it.source.isNotBlank())) } }
    var filter by remember { mutableStateOf(FileKind.ALL) }
    var query by remember { mutableStateOf("") }
    val list = all.filter { (filter == FileKind.ALL || kindOf(it.name) == filter) && (query.isBlank() || it.name.contains(query.trim(), true)) }
    var details by remember { mutableStateOf<Transfer?>(null) }
    fun who(t: Transfer) = if (t.out) "You" else if (chat.startsWith("g:")) store.groups.nameOf(chat.drop(2), t.peer) else title.removeSuffix(" (You)").ifBlank { "Them" }
    fun uriOf(t: Transfer): Uri? = (if (t.out) t.source else t.saved).takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
    fun open(t: Transfer) { val u = uriOf(t) ?: return; runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, context.contentResolver.getType(u)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    fun share(t: Transfer) { val u = uriOf(t) ?: return; runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(context.contentResolver.getType(u) ?: "*/*").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Pc.bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = close)
                    Column(Modifier.padding(start = 4.dp)) {
                        Text("Files", color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text("${all.size} in ${title.removeSuffix(" (You)").ifBlank { "this chat" }}", color = Pc.muted, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                SearchPill(query, { query = it }, "Search files")
                LazyRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(FileKind.values().filter { it == FileKind.ALL || all.any { t -> kindOf(t.name) == it } }) { k ->
                        val on = k == filter; val shape = RoundedCornerShape(18.dp)
                        Box(Modifier.clip(shape).background(if (on) Pc.accentSolid else Pc.card).border(1.dp, if (on) Pc.accentSolid else Pc.border, shape).clickable { filter = k }.padding(horizontal = 14.dp, vertical = 7.dp)) {
                            Text(k.label, color = if (on) Color.White else Pc.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                if (list.isEmpty()) Note(if (all.isEmpty()) "No files yet" else "No matches", if (all.isEmpty()) "Files you send or receive in this chat are listed here." else "Nothing matches that search or filter.", Ic.folder)
                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.id }) { t -> FileRowCard(t, who(t), { open(t) }, { share(t) }, { details = t }) }
                }
            }
        }
    }
    details?.let { t ->
        AlertDialog(onDismissRequest = { details = null }, containerColor = Pc.panel, title = { Text("Details", color = Pc.text) },
            text = { Column {
                listOf("Name" to t.name, "Size" to Formatter.formatShortFileSize(context, t.size), (if (t.out) "Sent to" else "From") to who(t).let { if (t.out) title else it },
                    "Date" to android.text.format.DateFormat.format("d MMM yyyy, HH:mm", t.time).toString()).forEach { (k, v) ->
                    Column(Modifier.padding(bottom = 8.dp)) { Text(k, color = Pc.muted, fontSize = 12.sp); Text(v, color = Pc.text, fontSize = 14.sp) }
                }
            } },
            confirmButton = { TextButton({ details = null }) { Text("Close", color = Pc.accent) } })
    }
}

/** One file, in the Network app's style: tinted rounded icon tile, name, "who · size · date". Tap opens it. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun FileRowCard(t: Transfer, who: String, open: () -> Unit, share: () -> Unit, details: () -> Unit) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(Pc.card).border(1.dp, Pc.border, shape).combinedClickable(onClick = open, onLongClick = details).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconChip(kindIcon(t.kind, t.name), Pc.accent, Pc.accentBg, 46.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            OneLine(t.name, Pc.text, 15, FontWeight.SemiBold)
            OneLine(listOf(who, Formatter.formatShortFileSize(context, t.size), android.text.format.DateUtils.getRelativeTimeSpanString(t.time, System.currentTimeMillis(), android.text.format.DateUtils.DAY_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString()).joinToString(" \u00b7 "), Pc.muted, 12)
        }
        IconAction(Ic.forward, "Share", Pc.muted, onClick = share)
    }
}
