package com.megalan.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.core.Group

@Composable
fun NewGroupDialog(close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, containerColor = Pc.panel,
        title = { Text("New group", color = Pc.text) },
        text = { PcField(name, { name = it.take(64) }, "Group name") },
        confirmButton = { PrimaryButton("Create", Ic.plus, enabled = name.isNotBlank()) { LanService.node?.createGroup(name); close() } },
        dismissButton = { TextButton(close) { Text("Cancel", color = Pc.muted) } },
    )
}

/** Members and settings. Only actions this device is allowed to take are offered. */
@Composable
fun GroupDialog(store: Store, gid: String, group: Group, contacts: List<Contact>, close: () -> Unit) {
    val me = store.myId
    val mine = group.role(me)
    var name by remember { mutableStateOf(group.name) }
    var description by remember { mutableStateOf(group.description) }
    var confirmLeave by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(0) }
    fun change(kind: String, args: Map<String, Any?> = emptyMap()) { LanService.node?.changeGroup(gid, kind, args) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var iconError by remember { mutableStateOf(false) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { val bytes = makeGroupIcon(context, uri); if (bytes != null) { iconError = false; change("SET_ICON", mapOf("icon" to bytes)) } else iconError = true }
    }

    AlertDialog(
        onDismissRequest = close, containerColor = Pc.panel,
        confirmButton = { TextButton(close) { Text("Close", color = Pc.accent) } },
        title = { Text(group.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { GroupAvatar(group.icon, 72.dp) }
                if (group.can(me, "EDIT_GROUP_INFO")) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextButton({ pick.launch("image/*") }) { Text("Change icon") }
                        if (group.icon.isNotEmpty()) TextButton({ change("SET_ICON", mapOf("icon" to ByteArray(0))) }) { Text("Remove icon", color = Pc.danger) }
                    }
                    if (iconError) Text("That picture could not be used.", color = Pc.danger, fontSize = 12.sp)
                    OutlinedTextField(name, { name = it.take(64) }, label = { Text("Name") }, singleLine = true)
                    TextButton({ change("RENAME", mapOf("name" to name.trim())) },
                        enabled = name.isNotBlank() && name != group.name) { Text("Rename") }
                    OutlinedTextField(description, { description = it.take(512) }, label = { Text("Description") })
                    TextButton({ change("SET_DESC", mapOf("desc" to description)) },
                        enabled = description != group.description) { Text("Save description") }
                } else if (group.description.isNotEmpty()) Text(group.description)

                Text("Members", style = MaterialTheme.typography.titleSmall)
                for ((id, member) in group.members) {
                    Text((if (id == me) "You" else store.groups.nameOf(gid, id)) + " · " + member.role.lowercase())
                    if (id != me && mine != null) Row {
                        if (group.can(me, "ASSIGN_ADMINS") && member.role != "OWNER") {
                            val next = if (member.role == "ADMIN") "MEMBER" else "ADMIN"
                            TextButton({ change("SET_ROLE", mapOf("member" to id, "role" to next)) }) {
                                Text(if (next == "ADMIN") "Make admin" else "Remove admin")
                            }
                        }
                        if (group.can(me, "REMOVE_MEMBERS") && rank(member.role) < rank(mine))
                            TextButton({ change("REMOVE", mapOf("member" to id)) }) { Text("Remove") }
                        if (mine == "OWNER") TextButton({ change("TRANSFER", mapOf("member" to id)) }) { Text("Make owner") }
                    }
                }
                if (group.can(me, "ADD_MEMBERS")) {
                    Text("Add a contact", style = MaterialTheme.typography.titleSmall)
                    TextButton({ history = (history + 1) % historyChoices.size }) { Text("Earlier messages: " + historyChoices[history].first, color = Pc.accent) }
                    contacts.filter { it.state == "ACCEPTED" && it.id !in group.members }.forEach { c ->
                        TextButton({ LanService.node?.addMember(gid, c.id, historyChoices[history].second) }) { Ico(Ic.userPlus, Pc.accent, 18.dp); Spacer(Modifier.width(8.dp)); Text(c.name) }
                    }
                }
                if (mine != null) TextButton({
                    if (confirmLeave) { change("LEAVE"); close() } else confirmLeave = true
                }) { Text(if (confirmLeave) "Tap again to leave" else "Leave group") }
            }
        },
    )
}

private val historyChoices = listOf("Don't share" to 0, "Share the last 25" to 25, "Share the last 100" to 100, "Share everything" to -1)

private fun rank(role: String) = when (role) { "OWNER" -> 2; "ADMIN" -> 1; else -> 0 }
