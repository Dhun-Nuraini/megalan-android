package com.megalan.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.core.Group
import kotlinx.coroutines.delay

private const val GLOBE = R.drawable.ic_globe
private const val LOCK = R.drawable.ic_lock

/** Two choices on one row: a small segmented control. */
@Composable
private fun Segment(options: List<Pair<String, String>>, selected: String, enabled: Boolean = true, pick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Pc.raised).padding(3.dp)) {
        for ((value, label) in options) {
            val on = value == selected
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) Pc.accentSolid else androidx.compose.ui.graphics.Color.Transparent)
                .clickable(enabled = enabled && !on) { pick(value) }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                Text(label, color = if (on) androidx.compose.ui.graphics.Color.White else Pc.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/** The type (private or public) and the joining rule, as the dialog for a new group shows them. */
@Composable
fun GroupTypePicker(public: Boolean, open: Boolean, change: (Boolean, Boolean) -> Unit, enabled: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Segment(listOf("private" to "Private", "public" to "Public"), if (public) "public" else "private", enabled) { change(it == "public", open) }
        Text(if (public) "Anyone nearby can find this group while one of its members is online." else "Only people you add can join. Nobody else can see it.", color = Pc.muted, fontSize = 12.sp)
        if (public) {
            Segment(listOf("approval" to "Admins accept requests", "open" to "Anyone can join"), if (open) "open" else "approval", enabled) { change(true, it == "open") }
            Text(if (open) "People who find the group join at once, without asking." else "People send a request. The owner or an admin accepts or declines it.", color = Pc.muted, fontSize = 12.sp)
        }
    }
}

/** Group info: who can join, and the requests waiting for an answer. */
@Composable
fun GroupAccessCard(store: Store, gid: String, group: Group) {
    val me = store.myId
    val version by store.changes.collectAsState()
    val canChange = group.can(me, "MANAGE_PERMISSIONS")
    val canAnswer = group.can(me, "ADD_MEMBERS")
    val requests = remember(version, group.seq) { if (group.isPublic && !group.isOpen && canAnswer) store.groups.joinRequests(gid) else emptyList() }
    CardBox { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(if (group.isPublic) GLOBE else LOCK)
            Column(Modifier.padding(start = 12.dp)) {
                Text(if (group.isPublic) "Public group" else "Private group", color = Pc.text, fontWeight = FontWeight.SemiBold)
                Text(if (!group.isPublic) "Only people an admin adds" else if (group.isOpen) "Anyone nearby can join at once" else "Joining needs an admin's answer", color = Pc.muted, fontSize = 12.sp)
            }
        }
        if (canChange) GroupTypePicker(group.isPublic, group.isOpen, { p, o -> LanService.node?.setAccess(gid, p, o) })
        else Text("Only the owner and admins can change who can join.", color = Pc.muted, fontSize = 12.sp)
        if (requests.isNotEmpty()) {
            Text("Requests to join", color = Pc.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            for (r in requests) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Avatar(r.name.ifBlank { r.peer }, r.peer, 38.dp)
                Text(r.name.ifBlank { r.peer.take(8) }, Modifier.padding(start = 10.dp).weight(1f), color = Pc.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                SoftButton("Decline", danger = true) { LanService.node?.rejectJoin(gid, r.peer) }
                Spacer(Modifier.width(6.dp))
                PrimaryButton("Accept") { LanService.node?.approveJoin(gid, r.peer) }
            }
        } else if (group.isPublic && !group.isOpen && canAnswer) Text("No requests waiting.", color = Pc.muted, fontSize = 12.sp)
    } }
}

/** Public groups of people nearby. A group appears while at least one of its members is online. */
@Composable
fun FindGroupsDialog(store: Store, close: () -> Unit) {
    val node = LanService.node
    val found by (node?.publicGroups ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<Groups.Listing>()) }).collectAsState()
    var searching by remember { mutableStateOf(true) }
    var round by remember { mutableStateOf(0) }
    LaunchedEffect(round) { searching = true; node?.scanPublic(); delay(9_000); searching = false }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Pc.bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = close)
                    Text("Find public groups", Modifier.weight(1f), color = Pc.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    SoftButton("Search again", enabled = !searching) { round++ }
                    Spacer(Modifier.width(12.dp))
                }
                Text(if (searching) "Searching nearby\u2026" else if (found.isEmpty()) "Nothing found" else "${found.size} public group${if (found.size == 1) "" else "s"} nearby",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Pc.muted, fontSize = 13.sp)
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!searching && found.isEmpty()) item { Note("No public groups found", "A public group shows up while at least one of its members is online on your network.", GLOBE) }
                    items(found, key = { it.gid }) { g ->
                        CardBox { Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            GroupAvatar(g.icon, 46.dp)
                            Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
                                Text(g.name, color = Pc.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text("${g.count} member${if (g.count == 1) "" else "s"} \u00b7 " + if (g.join == "OPEN") "Joins at once" else "An admin accepts requests", color = Pc.muted, fontSize = 12.sp)
                                if (g.desc.isNotBlank()) Text(g.desc.lineSequence().first().take(90), color = Pc.muted, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            if (g.requested) Pill(if (g.join == "OPEN") "Joining\u2026" else "Requested", Pc.warn, androidx.compose.ui.graphics.Color(0xFF2B2110))
                            else PrimaryButton(if (g.join == "OPEN") "Join" else "Ask to join") {
                                node?.requestJoin(g.gid)
                                android.widget.Toast.makeText(context, if (g.join == "OPEN") "Joining\u2026" else "Request sent. You will be added when an admin accepts.", android.widget.Toast.LENGTH_LONG).show()
                            }
                        } }
                    }
                }
            }
        }
    }
}
