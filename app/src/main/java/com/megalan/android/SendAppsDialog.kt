package com.megalan.android

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pick installed apps and send them into this chat. */
@Composable
fun SendAppsDialog(peer: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<AppShare.App>?>(null) }
    var query by remember { mutableStateOf("") }
    var system by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.Default) { AppShare.installed(context) } }
    val shown = remember(apps, query, system) { apps.orEmpty().filter { (system || !it.system) && it.label.contains(query.trim(), true) } }
    val total = apps.orEmpty().filter { it.pkg in chosen }.sumOf { it.size }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (busy.isEmpty()) close() }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Pc.bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Ic.arrowLeft, "Back", Pc.text) { if (busy.isEmpty()) close() }
                    Text("Send apps", Modifier.weight(1f), color = Pc.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Box(Modifier.padding(horizontal = 16.dp)) { SearchPill(query, { query = it }, "Search apps") }
                Row(Modifier.fillMaxWidth().clickable { system = !system }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(system, { system = it }); Text("Show system apps", color = Pc.muted, fontSize = 13.sp)
                }
                when {
                    apps == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Pc.accent) }
                    else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        if (shown.isEmpty()) item { Note("No apps found", "Try another name, or show system apps.", Ic.search) }
                        items(shown, key = { it.pkg }) { a ->
                            val on = a.pkg in chosen
                            Row(Modifier.fillMaxWidth().clickable { chosen = if (on) chosen - a.pkg else chosen + a.pkg }.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                val icon = remember(a.pkg) { AppShare.icon(context, a.pkg) }
                                if (icon != null) Image(icon, null, Modifier.size(44.dp)) else IconChip(Ic.file, size = 44.dp)
                                Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
                                    OneLine(a.label, Pc.text, 15, FontWeight.Medium)
                                    OneLine("${android.text.format.Formatter.formatShortFileSize(context, a.size)} \u00b7 ${a.version.ifBlank { "version ${a.code}" }}" + if (a.files.size > 1) " \u00b7 ${a.files.size} parts" else "", Pc.muted, 12)
                                }
                                Checkbox(on, { chosen = if (it) chosen + a.pkg else chosen - a.pkg })
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    if (busy.isNotEmpty()) Text(busy, color = Pc.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                    PrimaryButton(if (chosen.isEmpty()) "Choose apps to send" else "Send ${chosen.size} app${if (chosen.size == 1) "" else "s"} \u00b7 ${android.text.format.Formatter.formatShortFileSize(context, total)}",
                        Ic.send, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty() && busy.isEmpty()) {
                        val picked = apps.orEmpty().filter { it.pkg in chosen }
                        scope.launch {
                            val uris = withContext(Dispatchers.IO) { picked.mapNotNull { a -> busy = "Getting ${a.label} ready\u2026"; AppShare.prepare(context, a) } }
                            busy = ""
                            if (uris.isEmpty()) android.widget.Toast.makeText(context, "Could not read those apps", android.widget.Toast.LENGTH_LONG).show()
                            else { LanService.node?.transfers?.send(peer, uris, false); close() }
                        }
                    }
                }
            }
        }
    }
}
