package com.megalan.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/** A named group of chats on the Chats page. Folders live only on this phone. */
class Folder(val id: String, val name: String, val chats: Set<String>)

/** Chat folders, kept in app preferences so they need no database change. */
object Folders {
    var list by mutableStateOf<List<Folder>>(emptyList())
        private set
    private var prefs: android.content.SharedPreferences? = null

    fun load(context: android.content.Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences("folders", android.content.Context.MODE_PRIVATE)
        list = runCatching {
            val a = JSONArray(prefs!!.getString("list", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val c = o.getJSONArray("chats")
                Folder(o.getString("id"), o.getString("name"), (0 until c.length()).map { c.getString(it) }.toSet())
            }
        }.getOrDefault(emptyList())
    }

    private fun save(next: List<Folder>) {
        list = next
        val a = JSONArray()
        for (f in next) a.put(JSONObject().put("id", f.id).put("name", f.name).put("chats", JSONArray(f.chats.toList())))
        prefs?.edit()?.putString("list", a.toString())?.apply()
    }

    fun create(name: String, firstChat: String? = null) {
        val n = name.trim().take(24)
        if (n.isEmpty() || list.size >= 12) return
        save(list + Folder(java.util.UUID.randomUUID().toString(), n, setOfNotNull(firstChat)))
    }
    fun rename(id: String, name: String) {
        val n = name.trim().take(24)
        if (n.isNotEmpty()) save(list.map { if (it.id == id) Folder(id, n, it.chats) else it })
    }
    fun delete(id: String) = save(list.filter { it.id != id })
    fun toggle(id: String, chat: String) = save(list.map {
        if (it.id == id) Folder(id, it.name, if (chat in it.chats) it.chats - chat else it.chats + chat) else it
    })
    /** Drop chats that no longer exist (a removed contact, a left group). */
    fun prune(existing: Set<String>) {
        if (list.any { f -> f.chats.any { it !in existing } }) save(list.map { Folder(it.id, it.name, it.chats.filter { c -> c in existing }.toSet()) })
    }
}

/** "all", "unread" or a folder id. */
const val FILTER_ALL = "all"
const val FILTER_UNREAD = "unread"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderBar(selected: String, select: (String) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Folder?>(null) }
    val chips = buildList { add(FILTER_ALL to "All"); add(FILTER_UNREAD to "Unread"); Folders.list.forEach { add(it.id to it.name) } }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(chips, key = { it.first }) { (id, label) ->
            val on = id == selected
            val shape = RoundedCornerShape(18.dp)
            Box(Modifier.clip(shape).background(if (on) Pc.accentSolid else Pc.card).border(1.dp, if (on) Pc.accentSolid else Pc.border, shape)
                .combinedClickable(onClick = { select(id) }, onLongClick = { editing = Folders.list.firstOrNull { it.id == id } })
                .padding(horizontal = 14.dp, vertical = 7.dp)) {
                Text(label, color = if (on) androidx.compose.ui.graphics.Color.White else Pc.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
        item {
            val shape = RoundedCornerShape(18.dp)
            Row(Modifier.clip(shape).border(1.dp, Pc.border, shape).clickable { adding = true }.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico(Ic.plus, Pc.accent, 16.dp); Spacer(Modifier.width(4.dp)); Text("Folder", color = Pc.accent, fontSize = 13.sp)
            }
        }
    }
    if (adding) NameDialog("New folder", "", { adding = false }) { Folders.create(it); adding = false }
    editing?.let { f -> FolderEditDialog(f, { editing = null }) { if (selected == f.id) select(FILTER_ALL) } }
}

@Composable
private fun NameDialog(title: String, start: String, dismiss: () -> Unit, done: (String) -> Unit) {
    var text by remember { mutableStateOf(start) }
    AlertDialog(onDismissRequest = dismiss, containerColor = Pc.panel,
        title = { Text(title, color = Pc.text) },
        text = { PcField(text, { text = it.take(24) }, "Folder name") },
        confirmButton = { TextButton(onClick = { done(text) }, enabled = text.isNotBlank()) { Text("Save", color = Pc.accent) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel", color = Pc.muted) } })
}

@Composable
private fun FolderEditDialog(f: Folder, dismiss: () -> Unit, deleted: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    if (renaming) { NameDialog("Rename folder", f.name, { renaming = false; dismiss() }) { Folders.rename(f.id, it); renaming = false; dismiss() }; return }
    AlertDialog(onDismissRequest = dismiss, containerColor = Pc.panel,
        title = { Text(f.name, color = Pc.text) },
        text = { Text("${f.chats.size} chat${if (f.chats.size == 1) "" else "s"} in this folder. Deleting it keeps the chats.", color = Pc.muted) },
        confirmButton = { TextButton(onClick = { renaming = true }) { Text("Rename", color = Pc.accent) } },
        dismissButton = { Row { TextButton(onClick = { Folders.delete(f.id); deleted(); dismiss() }) { Text("Delete", color = Pc.danger) }; TextButton(onClick = dismiss) { Text("Close", color = Pc.muted) } } })
}

/** Long-press on a chat: tick the folders it belongs to, or start a new one with it. */
@Composable
fun ChatFolderDialog(chat: String, title: String, dismiss: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, containerColor = Pc.panel,
        title = { Text("Folders for $title", color = Pc.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (Folders.list.isEmpty()) Text("No folders yet. Name one below to start.", color = Pc.muted, fontSize = 13.sp)
            Folders.list.forEach { f ->
                Row(Modifier.fillMaxWidth().clickable { Folders.toggle(f.id, chat) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(chat in f.chats, { Folders.toggle(f.id, chat) }, colors = CheckboxDefaults.colors(checkedColor = Pc.accentSolid, uncheckedColor = Pc.muted))
                    Text(f.name, color = Pc.text)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { PcField(newName, { newName = it.take(24) }, "New folder") }
                TextButton(onClick = { Folders.create(newName, chat); newName = "" }, enabled = newName.isNotBlank()) { Text("Add", color = Pc.accent) }
            }
        } },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done", color = Pc.accent) } })
}
