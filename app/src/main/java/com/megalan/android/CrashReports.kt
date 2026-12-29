package com.megalan.android

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/** One problem that was written to crash.log: when it happened, where, and the full error text. */
class CrashEntry(val time: Long, val source: String, val text: String) {
    val headline: String get() = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(160).orEmpty()
}

/** crash.log is a plain text file: a line "<milliseconds> <thread or part of the app>" followed by the error text. */
object CrashLog {
    private val HEAD = Regex("(?m)^(\\d{12,14}) (\\S.*)$")
    private const val KEEP = 60

    private fun file(context: Context) = File(context.filesDir, "crash.log")

    /** Newest first. */
    fun read(context: Context): List<CrashEntry> = runCatching {
        val f = file(context)
        if (!f.exists()) return emptyList()
        val raw = f.readText().takeLast(300_000)
        val marks = HEAD.findAll(raw).toList()
        val all = marks.mapIndexed { i, m ->
            val end = if (i + 1 < marks.size) marks[i + 1].range.first else raw.length
            CrashEntry(m.groupValues[1].toLong(), m.groupValues[2].trim(), raw.substring(m.range.last + 1, end).trim())
        }
        if (all.size > KEEP || f.length() > 300_000) write(context, all.takeLast(KEEP))   // keeps the file from growing for ever
        all.takeLast(KEEP).reversed()
    }.getOrDefault(emptyList())

    private fun write(context: Context, entries: List<CrashEntry>) {
        runCatching { file(context).writeText(entries.joinToString("") { "${it.time} ${it.source}\n${it.text}\n" }) }
    }

    fun remove(context: Context, entry: CrashEntry) {
        write(context, read(context).filter { it !== entry && !(it.time == entry.time && it.source == entry.source) }.reversed())
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
        runCatching { context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().remove("pending").commit() }
    }

    fun asText(entries: List<CrashEntry>): String = entries.joinToString("\n\n") { describe(it) }

    fun describe(e: CrashEntry): String = "[${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(e.time))}] ${label(e.source)}\n${e.text}"

    fun label(source: String) = when (source) {
        "main" -> "App closed (main thread)"
        "database" -> "Database problem"
        else -> "Background problem ($source)"
    }
}

private fun copy(context: Context, text: String) {
    runCatching {
        context.getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("MegaLAN crash report", text))
    }
}

/** Settings entry that opens the crash reports page. */
@Composable
fun CrashReportsCard() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var count by remember { mutableIntStateOf(CrashLog.read(context).size) }
    CardBox(onClick = { open = true }) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(Ic.alert, Pc.accent, 20.dp)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text("Crash reports", color = Pc.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (count == 0) "Nothing has gone wrong" else "$count saved. Open to copy or clear them", color = Pc.muted, fontSize = 12.5.sp)
            }
            if (count > 0) Pill("$count", Pc.warn, androidx.compose.ui.graphics.Color(0xFF2B2110))
            Ico(Ic.chevronRight, Pc.muted, 20.dp)
        }
    }
    if (open) CrashReportsScreen(close = { open = false; count = CrashLog.read(context).size })
}

/** Full-screen page listing every saved report, newest first, with copy and clear. */
@Composable
fun CrashReportsScreen(close: () -> Unit) {
    val context = LocalContext.current
    var reports by remember { mutableStateOf(CrashLog.read(context)) }
    var copied by remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(close, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Pc.bg).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = close)
                Text("Crash reports", color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("When MegaLAN closes by itself or hits an error, the details are saved here. Copy a report and send it to the developer.", color = Pc.muted, fontSize = 13.sp) }
                if (reports.isEmpty()) item { Note("No reports", "Nothing has gone wrong on this phone.", Ic.check) }
                if (reports.isNotEmpty()) item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(if (copied) "Copied" else "Copy all", Ic.copy, Modifier.weight(1f)) { copy(context, CrashLog.asText(reports)); copied = true }
                        SoftButton("Clear all", Ic.trash, Modifier.weight(1f), danger = true) { CrashLog.clear(context); reports = emptyList() }
                    }
                }
                items(reports, key = { it.time.toString() + it.source + it.text.hashCode() }) { r ->
                    var shown by remember { mutableStateOf(false) }
                    CardBox(onClick = { shown = !shown }) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(CrashLog.label(r.source), color = Pc.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(r.time)), color = Pc.muted, fontSize = 12.sp)
                                }
                                Ico(if (shown) Ic.chevronDown else Ic.chevronRight, Pc.muted, 20.dp)
                            }
                            Text(r.headline, color = Pc.warn, fontSize = 12.sp, maxLines = if (shown) 6 else 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            if (shown) {
                                Text(r.text.take(4000), color = Pc.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SoftButton("Copy", Ic.copy, Modifier.weight(1f)) { copy(context, CrashLog.describe(r)) }
                                    SoftButton("Delete", Ic.trash, Modifier.weight(1f), danger = true) { CrashLog.remove(context, r); reports = CrashLog.read(context) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
