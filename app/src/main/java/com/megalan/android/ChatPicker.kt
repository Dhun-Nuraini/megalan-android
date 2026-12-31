package com.megalan.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "Send to": your notes, accepted contacts and joined groups. [pick] gets the chat id ("g:<id>" for a group). */
@Composable
fun ChatPickerDialog(store: Store, title: String, close: () -> Unit, pick: (String) -> Unit) {
    val version by store.changes.collectAsState()
    val contacts = remember(version) { store.contacts().filter { it.state == "ACCEPTED" } }
    val groups = remember(version) { store.groups.all().filter { it.invite == "ACCEPTED" } }
    AlertDialog(onDismissRequest = close, containerColor = Pc.panel, title = { Text(title, color = Pc.text) },
        confirmButton = { TextButton(close) { Text("Cancel", color = Pc.muted) } },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { PickRow({ Avatar("You", SELF, 38.dp, self = true) }, "Notes (You)") { pick(SELF); close() } }
                items(groups, key = { "g" + it.chat }) { g -> PickRow({ GroupAvatar(g.group.icon, 38.dp) }, g.group.name) { pick(g.chat); close() } }
                items(contacts, key = { "c" + it.id }) { c -> PickRow({ Avatar(c.name, c.id, 38.dp) }, c.name.ifBlank { c.id.take(8) }) { pick(c.id); close() } }
            }
        })
}

@Composable
private fun PickRow(avatar: @Composable () -> Unit, label: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        avatar(); Text(label, Modifier.padding(start = 12.dp), color = Pc.text, fontSize = 15.sp)
    }
}

/** What another app handed to MegaLAN through the system Share menu. */
object ShareIntake {
    class Item(val uris: List<android.net.Uri>, val text: String?)
    val pending = kotlinx.coroutines.flow.MutableStateFlow<Item?>(null)

    @Suppress("DEPRECATION")
    fun from(intent: android.content.Intent?) {
        if (intent == null || (intent.action != android.content.Intent.ACTION_SEND && intent.action != android.content.Intent.ACTION_SEND_MULTIPLE)) return
        val uris = if (intent.action == android.content.Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM))
            else intent.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM).orEmpty()
        val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT)?.takeIf { uris.isEmpty() && it.isNotBlank() }
        if (uris.isNotEmpty() || text != null) pending.value = Item(uris, text)
        intent.action = null            // handled: a rotation or a return to the app must not offer it again
    }
}

/** Shown on top of the app when something was shared to MegaLAN: choose who gets it. */
@Composable
fun ShareTargetDialog(store: Store) {
    val item by ShareIntake.pending.collectAsState()
    val it = item ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    val count = it.uris.size
    ChatPickerDialog(store, if (it.text != null) "Send this text to" else "Send $count file${if (count == 1) "" else "s"} to", { ShareIntake.pending.value = null }) { chat ->
        val node = LanService.node
        if (node == null) { android.widget.Toast.makeText(context, "MegaLAN is still starting. Try again in a moment", android.widget.Toast.LENGTH_SHORT).show(); return@ChatPickerDialog }
        if (it.text != null) node.send(chat, it.text)
        else {
            // Copy first: the other app's permission to read these files ends soon, and the transfer may run later.
            val dir = java.io.File(context.cacheDir, "share").apply { mkdirs() }
            val local = it.uris.mapNotNull { u -> runCatching {
                val name = context.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "file"
                val copy = java.io.File(java.io.File(dir, System.nanoTime().toString()).apply { mkdirs() }, name)
                context.contentResolver.openInputStream(u)!!.use { input -> copy.outputStream().use { out -> input.copyTo(out) } }
                androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".share", copy)
            }.getOrNull() }
            if (local.isNotEmpty()) node.transfers.send(chat, local, false)
        }
        android.widget.Toast.makeText(context, "Sending…", android.widget.Toast.LENGTH_SHORT).show()
    }
}
