package com.megalan.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.core.Group

@Composable
fun NewGroupDialog(close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var public by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close, containerColor = Pc.panel,
        title = { Text("New group", color = Pc.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PcField(name, { name = it.take(64) }, "Group name")
            GroupTypePicker(public, open, { p, o -> public = p; open = o })
        } },
        confirmButton = { PrimaryButton("Create", Ic.plus, enabled = name.isNotBlank()) { LanService.node?.createGroup(name, public, public && open); close() } },
        dismissButton = { TextButton(close) { Text("Cancel", color = Pc.muted) } },
    )
}

/** Group info: a full page with the group header, the member list and the actions this device is allowed to take. */
@Composable
fun GroupDialog(store: Store, gid: String, group: Group, contacts: List<Contact>, close: () -> Unit) {
    val me = store.myId
    val mine = group.role(me)
    val privileged = mine == "OWNER" || mine == "ADMIN"
    var name by remember { mutableStateOf(group.name) }
    var description by remember { mutableStateOf(group.description) }
    var editing by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf<String?>(null) }
    fun change(kind: String, args: Map<String, Any?> = emptyMap()) { LanService.node?.changeGroup(gid, kind, args) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var iconError by remember { mutableStateOf(false) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { val bytes = makeGroupIcon(context, uri); if (bytes != null) { iconError = false; change("SET_ICON", mapOf("icon" to bytes)) } else iconError = true }
    }
    val canEdit = group.can(me, "EDIT_GROUP_INFO")
    val members = group.members.entries.sortedWith(compareByDescending<Map.Entry<String, *>> { group.role(it.key) == "OWNER" }.thenByDescending { group.role(it.key) == "ADMIN" })
        .map { it.key }
    val addable = contacts.filter { it.state == "ACCEPTED" && it.id !in group.members }

    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Pc.bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = close)
                    Text("Group info", color = Pc.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HeroCard {
                        Box { GroupAvatar(group.icon, 96.dp)
                            if (canEdit) Box(Modifier.align(Alignment.BottomEnd).size(34.dp).clip(CircleShape).background(Pc.accentSolid).clickable { pick.launch("image/*") }, contentAlignment = Alignment.Center) { Ico(Ic.camera, Color.White, 18.dp) }
                        }
                        Text(group.name, Modifier.padding(top = 12.dp), color = Pc.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        Text("Group \u00b7 ${group.members.size} member${if (group.members.size == 1) "" else "s"}", color = Pc.muted, fontSize = 13.sp)
                        if (group.description.isNotEmpty()) Text(group.description, Modifier.padding(top = 10.dp), color = Pc.text, fontSize = 14.sp, textAlign = TextAlign.Center)
                        if (iconError) Text("That picture could not be used.", color = Pc.danger, fontSize = 12.sp)
                        if (canEdit || group.can(me, "ADD_MEMBERS")) Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (group.can(me, "ADD_MEMBERS")) PrimaryButton("Add members", Ic.userPlus) { adding = !adding; editing = false }
                            if (canEdit) SoftButton("Edit", Ic.pencil) { editing = !editing; adding = false }
                        }
                    }
                    GroupAccessCard(store, gid, group)
                    if (editing && canEdit) CardBox { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Edit group", color = Pc.text, fontWeight = FontWeight.SemiBold)
                        PcField(name, { name = it.take(64) }, "Group name")
                        PcField(description, { description = it.take(512) }, "Description", singleLine = false)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton("Save", Ic.check, Modifier.weight(1f), enabled = name.isNotBlank() && (name != group.name || description != group.description)) {
                                if (name != group.name) change("RENAME", mapOf("name" to name.trim()))
                                if (description != group.description) change("SET_DESC", mapOf("desc" to description))
                                editing = false
                            }
                            if (group.icon.isNotEmpty()) SoftButton("Remove icon", Ic.trash, Modifier.weight(1f), danger = true) { change("SET_ICON", mapOf("icon" to ByteArray(0))) }
                        }
                    } }
                    if (adding && group.can(me, "ADD_MEMBERS")) CardBox { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Add a contact", color = Pc.text, fontWeight = FontWeight.SemiBold)
                        if (privileged) {          // only the owner and admins may hand earlier messages to a new member
                            Text("Earlier messages (owner and admins)", color = Pc.muted, fontSize = 12.sp)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                historyChoices.forEachIndexed { i, (label, _) ->
                                    FilterChip(history == i, { history = i }, { Text(label, fontSize = 12.sp, maxLines = 1) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pc.accentBg, selectedLabelColor = Pc.accent, containerColor = Pc.raised, labelColor = Pc.muted),
                                        border = FilterChipDefaults.filterChipBorder(true, history == i, borderColor = Pc.border, selectedBorderColor = Pc.accent))
                                }
                            }
                        }
                        if (addable.isEmpty()) Text("All your contacts are already in this group.", color = Pc.muted, fontSize = 13.sp)
                        addable.forEach { c ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(c.name, c.id, 40.dp); Text(c.name.ifBlank { c.id.take(8) }, Modifier.weight(1f).padding(horizontal = 12.dp), color = Pc.text, fontSize = 15.sp)
                                SoftButton("Add", Ic.plus) { LanService.node?.addMember(gid, c.id, if (privileged) historyChoices[history].second else 0) }
                            }
                        }
                    } }
                    CountHeader("Members", members.size)
                    CardBox { Column {
                        members.forEachIndexed { idx, id ->
                            val role = group.role(id) ?: "MEMBER"
                            val nm = if (id == me) "You" else store.groups.nameOf(gid, id)
                            val actions = id != me && mine != null && (
                                (group.can(me, "ASSIGN_ADMINS") && role != "OWNER") || (group.can(me, "REMOVE_MEMBERS") && rank(role) < rank(mine)) || mine == "OWNER")
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = if (actions) 2.dp else 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(nm, id, 42.dp)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { OneLine(nm, Pc.text, 15, FontWeight.Medium) }
                                if (role == "OWNER") Pill("Owner", Pc.warn, Color(0xFF2B2110)) else if (role == "ADMIN") Pill("Admin", Pc.accent, Pc.accentBg)
                                if (actions) Box {
                                    IconAction(Ic.more, "Member options", Pc.muted) { menu = id }
                                    DropdownMenu(expanded = menu == id, onDismissRequest = { menu = null }) {
                                        if (group.can(me, "ASSIGN_ADMINS") && role != "OWNER") {
                                            val next = if (role == "ADMIN") "MEMBER" else "ADMIN"
                                            DropdownMenuItem(text = { Text(if (next == "ADMIN") "Make admin" else "Remove admin") }, leadingIcon = { Ico(Ic.shield, Pc.muted, 18.dp) }, onClick = { menu = null; change("SET_ROLE", mapOf("member" to id, "role" to next)) })
                                        }
                                        if (mine == "OWNER") DropdownMenuItem(text = { Text("Make owner") }, leadingIcon = { Ico(Ic.swap, Pc.muted, 18.dp) }, onClick = { menu = null; change("TRANSFER", mapOf("member" to id)) })
                                        if (group.can(me, "REMOVE_MEMBERS") && rank(role) < rank(mine))
                                            DropdownMenuItem(text = { Text("Remove from group", color = Pc.danger) }, leadingIcon = { Ico(Ic.trash, Pc.danger, 18.dp) }, onClick = { menu = null; change("REMOVE", mapOf("member" to id)) })
                                    }
                                }
                            }
                            if (idx < members.lastIndex) HorizontalDivider(Modifier.padding(start = 68.dp), color = Pc.border.copy(alpha = 0.5f))
                        }
                    } }
                    if (mine != null) SoftButton(if (confirmLeave) "Tap again to leave" else "Leave group", Ic.arrowRight, Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 20.dp), danger = true) {
                        if (confirmLeave) { change("LEAVE"); close() } else confirmLeave = true
                    }
                }
            }
        }
    }
}

private val historyChoices = listOf("Don't share" to 0, "Share the last 25" to 25, "Share the last 100" to 100, "Share everything" to -1)

private fun rank(role: String) = when (role) { "OWNER" -> 2; "ADMIN" -> 1; else -> 0 }
