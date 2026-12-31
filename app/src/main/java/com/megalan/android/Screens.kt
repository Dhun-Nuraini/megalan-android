package com.megalan.android

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.net.GameBus
import com.megalan.android.net.LanState
import com.megalan.android.net.RelayState

/** The pages of the app, in the same order as the Windows app (file transfers live inside each chat). */
private enum class Page(val label: String, val icon: Int) {
    HOME("Home", Ic.home), CHATS("Chats", Ic.chat), CONTACTS("Contacts", Ic.users), SETTINGS("Settings", Ic.settings)
}

@Composable
fun HomeScreen(store: Store, version: Int, contacts: List<Contact>, savedName: String, rename: (String) -> Unit, open: (String) -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val unread = contacts.sumOf { it.unread } + remember(version) { store.groups.all().sumOf { it.unread } }
    Column(Modifier.fillMaxSize().background(Pc.bg)) {
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
            when (page) {
                Page.HOME -> HomePage(store, version, contacts, savedName, open, { page = it })
                Page.CHATS -> ChatsPage(store, version, contacts, savedName, open)
                Page.CONTACTS -> ContactsPage(contacts, open)
                Page.SETTINGS -> SettingsPage(savedName, rename)
            }
        }
        NavBar(page, unread) { page = it }
    }
}

@Composable
private fun NavBar(page: Page, unread: Int, select: (Page) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Pc.panel)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pc.border))
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)) {
            Page.entries.forEach { p ->
                val on = p == page
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (on) Pc.accentBg else Color.Transparent)
                    .clickable { select(p) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        Ico(p.icon, if (on) Pc.accent else Pc.muted, 24.dp)
                        if (p == Page.CHATS && unread > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-3).dp).size(10.dp).clip(CircleShape).background(Pc.accentSolid).border(2.dp, Pc.panel, CircleShape))
                    }
                    Text(p.label, color = if (on) Pc.accent else Pc.muted, fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, modifier = Modifier.padding(top = 3.dp))
                }
            }
        }
    }
}

// ---- Home ----

@Composable
private fun HomePage(store: Store, version: Int, contacts: List<Contact>, name: String, open: (String) -> Unit, go: (Page) -> Unit) {
    val peers by LanState.peers.collectAsState()
    var newGroup by remember { mutableStateOf(false) }
    val accepted = contacts.filter { it.state == "ACCEPTED" }
    val onlineContacts = accepted.filter { peers[it.id] != null }
    val all = remember(version) { conversations(store, contacts, name) }
    val unread = all.sumOf { it.unread }
    val recent = all.filter { it.time > 0 }.take(5)
    if (newGroup) NewGroupDialog { newGroup = false }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.padding(top = 14.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("MEGALAN", Modifier.weight(1f), color = Pc.accent, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 3.sp)
                Box(Modifier.clip(CircleShape).clickable { go(Page.SETTINGS) }) { Avatar(name, size = 42.dp) }
            }
        }
        item {   // what needs attention, in one card
            val shape = RoundedCornerShape(20.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF16284A), Pc.card))).border(1.dp, Pc.border, shape)
                .clickable { go(Page.CHATS) }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (unread > 0) "$unread unread message${if (unread == 1) "" else "s"}" else "You're all caught up", color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("${all.count { !it.self }} conversations \u00b7 ${onlineContacts.size} online", Modifier.padding(top = 4.dp), color = Pc.muted, fontSize = 13.sp)
                }
                if (unread > 0) CountBadge(unread) else IconChip(Ic.check, Pc.ok, Color(0xFF10261A), 40.dp)
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionTile("Notes", "Your private space", Ic.bookmark, Modifier.weight(1f)) { open(SELF) }
                    ActionTile("New group", "Chat with several people", Ic.users, Modifier.weight(1f)) { newGroup = true }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionTile("Contacts", "${accepted.size} people", Ic.user, Modifier.weight(1f)) { go(Page.CONTACTS) }
                    ActionTile("Add contact", "Find nearby devices", Ic.userPlus, Modifier.weight(1f)) { go(Page.CONTACTS) }
                }
            }
        }
        if (onlineContacts.isNotEmpty()) {
            item { CountHeader("Online now", onlineContacts.size) }
            item {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(onlineContacts, key = { "o" + it.id }) { c ->
                        Column(Modifier.width(64.dp).clip(RoundedCornerShape(12.dp)).clickable { open(c.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Avatar(c.name, c.id, 56.dp, online = true)
                            Text(c.name.ifBlank { c.id.take(6) }, Modifier.padding(top = 4.dp), color = Pc.text, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item { SectionTitle("Recent conversations", "See all") { go(Page.CHATS) } }
        if (recent.isEmpty()) item { Note("Nothing yet", "Messages you send or receive show up here. Your notes chat is always available.", Ic.chat) }
        items(recent, key = { "r" + it.id }) { ConvRow(it, peers[it.id] != null) { open(it.id) } }
    }
}

@Composable
private fun ActionTile(title: String, subtitle: String, icon: Int, modifier: Modifier, click: () -> Unit) {
    CardBox(modifier, click) { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconChip(icon, Pc.accent, Pc.accentBg, 40.dp)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, color = Pc.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = Pc.muted, fontSize = 11.sp, maxLines = 2)
        }
    } }
}

// ---- Conversation list ----

private class Conv(val id: String, val title: String, val preview: String, val time: Long, val unread: Int, val self: Boolean = false, val group: Boolean = false, val icon: ByteArray = ByteArray(0))

private fun conversations(store: Store, contacts: List<Contact>, myName: String): List<Conv> {
    fun preview(chat: String): Pair<String, Long> {
        val m = store.lastMessage(chat) ?: return "" to 0L
        val text = if (m.deleted) "Message deleted" else m.body.replace('\n', ' ')
        return (if (m.mine && chat != SELF) "You: $text" else text) to m.time
    }
    val list = mutableListOf<Conv>()
    for (c in contacts.filter { it.state == "ACCEPTED" }) { val (p, t) = preview(c.id); list += Conv(c.id, c.name.ifBlank { c.id.take(8) }, p, t, c.unread) }
    for (g in store.groups.all().filter { it.invite == "ACCEPTED" }) { val (p, t) = preview(g.chat); list += Conv(g.chat, g.group.name, p, t, g.unread, group = true, icon = g.group.icon) }
    val (sp, st) = preview(SELF)
    list += Conv(SELF, "$myName (You)", sp.ifBlank { "Notes, links and files for yourself" }, st, 0, self = true)
    return list.sortedByDescending { it.time }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ConvRow(c: Conv, online: Boolean, longClick: (() -> Unit)? = null, click: () -> Unit) {
    val unread = c.unread > 0
    Column {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = click, onLongClick = longClick).padding(horizontal = 4.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (c.group) GroupAvatar(c.icon, 52.dp)
            else Avatar(c.title, c.id, 52.dp, online = if (c.self) null else online, self = c.self)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OneLine(c.title, Pc.text, 16, if (unread) FontWeight.Bold else FontWeight.SemiBold, Modifier.weight(1f, fill = false))
                    if (c.group) Ico(Ic.users, Pc.muted, 14.dp, Modifier.padding(start = 6.dp))
                }
                OneLine(c.preview.ifBlank { if (online) "Online" else "No messages yet" }, if (unread) Pc.text else Pc.muted, 14, if (unread) FontWeight.Medium else FontWeight.Normal)
            }
            Column(horizontalAlignment = Alignment.End) {
                if (c.time > 0) Text(stamp(androidx.compose.ui.platform.LocalContext.current, c.time), color = if (unread) Pc.accent else Pc.muted, fontSize = 12.sp, fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal)
                if (unread) { Spacer(Modifier.height(6.dp)); CountBadge(c.unread) }
            }
        }
        HorizontalDivider(Modifier.padding(start = 70.dp), color = Pc.border.copy(alpha = 0.5f))
    }
}

private fun stamp(context: android.content.Context, t: Long): String = try {
    if (DateUtils.isToday(t)) DateUtils.formatDateTime(context, t, DateUtils.FORMAT_SHOW_TIME)
    else DateUtils.formatDateTime(context, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
} catch (e: Exception) { "" }

@Composable
private fun ChatsPage(store: Store, version: Int, contacts: List<Contact>, name: String, open: (String) -> Unit) {
    val peers by LanState.peers.collectAsState()
    var newGroup by remember { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val convs = remember(version, name) { conversations(store, contacts, name) }
    val invites = remember(version) { store.groups.all().filter { it.invite == "PENDING" } }
    val self = convs.firstOrNull { it.self }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { Folders.load(context) }
    var filter by rememberSaveable { mutableStateOf(FILTER_ALL) }
    var folderFor by remember { mutableStateOf<Conv?>(null) }
    LaunchedEffect(convs) { if (convs.isNotEmpty()) Folders.prune(convs.map { it.id }.toSet() + SELF) }
    val folder = Folders.list.firstOrNull { it.id == filter }
    if (filter != FILTER_ALL && filter != FILTER_UNREAD && folder == null) filter = FILTER_ALL
    val rest = convs.filter { !it.self }.filter { when {
        filter == FILTER_UNREAD -> it.unread > 0
        folder != null -> it.id in folder.chats
        else -> true
    } }
    folderFor?.let { c -> ChatFolderDialog(c.id, c.title) { folderFor = null } }
    Column(Modifier.fillMaxSize()) {
        PageTitle("Chats", convs.count { !it.self }.let { n -> val u = convs.sumOf { it.unread }; if (u > 0) "$u unread \u00b7 $n conversations" else "$n conversations" }) {
            IconAction(Ic.users, "New group", Pc.accent) { newGroup = true }
        }
        SearchPill(search, { search = it }, "Search all chats")
        FolderBar(filter) { filter = it }
        Spacer(Modifier.height(4.dp))
        if (search.isNotBlank()) {
            val hits = remember(search, version) { store.searchAll(search) }
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hits.isEmpty()) item { Note("No matches", "Nothing in your chats contains that.", Ic.search) }
                items(hits.size) { i ->
                    val h = hits[i]
                    val title = convs.firstOrNull { it.id == h.chat }?.title ?: "Chat"
                    CardBox(onClick = { open(h.chat) }) { Column(Modifier.padding(12.dp)) {
                        Row { Text(title, Modifier.weight(1f), color = Pc.accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp); Text(stamp(context, h.time), color = Pc.muted, fontSize = 11.sp) }
                        Text(h.body, color = Pc.text, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    } }
                }
            }
            return@Column
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            // Self chat is pinned first, as in the Windows app.
            if (self != null && filter == FILTER_ALL) item { ConvRow(self, false) { open(SELF) } }
            items(if (filter == FILTER_ALL) invites else emptyList(), key = { "i" + it.id }) { g ->
                CardBox(Modifier.padding(vertical = 6.dp)) { Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Ico(Ic.userPlus, Pc.accent, 22.dp)
                        Column(Modifier.padding(start = 12.dp)) { Text(g.group.name, color = Pc.text, fontWeight = FontWeight.SemiBold); Text("Group invitation", color = Pc.muted, fontSize = 13.sp) }
                    }
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton("Accept", Ic.check, Modifier.weight(1f)) { LanService.node?.answerInvite(g.id, true) }
                        SoftButton("Decline", Ic.x, Modifier.weight(1f)) { LanService.node?.answerInvite(g.id, false) }
                    }
                } }
            }
            items(rest, key = { "c" + it.id }) { c -> ConvRow(c, peers[c.id] != null, longClick = { folderFor = c }) { open(c.id) } }
            if (rest.isEmpty() && (invites.isEmpty() || filter != FILTER_ALL)) item {
                if (filter == FILTER_ALL) Note("No conversations yet", "Add someone from the Contacts page, or create a group.", Ic.chat)
                else if (filter == FILTER_UNREAD) Note("All caught up", "No unread chats.", Ic.check)
                else Note("Folder is empty", "Press and hold a chat to add it to this folder.", Ic.chat)
            }
        }
    }
    if (newGroup) NewGroupDialog { newGroup = false }
}

// ---- Contacts ----

@Composable
private fun ContactsPage(contacts: List<Contact>, open: (String) -> Unit) {
    val peers by LanState.peers.collectAsState()
    var address by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    val q = search.trim().lowercase()
    fun matches(name: String, id: String) = q.isEmpty() || name.lowercase().contains(q) || id.lowercase().startsWith(q)
    val known = contacts.filter { it.state == "ACCEPTED" && matches(it.name, it.id) }
    val requests = contacts.filter { it.state == "PENDING" && it.direction == "IN" }
    val waiting = contacts.filter { it.state == "PENDING" && it.direction != "IN" }
    val nearby = peers.values.filter { p -> contacts.none { it.id == p.id } && matches(p.name, p.id) }.sortedBy { it.name.lowercase() }
    var removing by remember { mutableStateOf<Contact?>(null) }
    var profileOf by remember { mutableStateOf<Contact?>(null) }
    profileOf?.let { c -> ProfileDialog(c, peers[c.id] != null, { open(c.id) }) { profileOf = null } }
    removing?.let { c -> RemoveContactDialog(c.name.ifBlank { c.id.take(8) }, { removing = null }) { LanService.node?.removeContact(c.id); removing = null } }
    var more by remember { mutableStateOf<String?>(null) }
    var manual by rememberSaveable { mutableStateOf(false) }
    val online = known.count { peers[it.id] != null }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { PageTitle("Contacts", "${contacts.count { it.state == "ACCEPTED" }} contacts \u00b7 $online online") }
        item {
            val address by LanState.address.collectAsState()
            val context = LocalContext.current
            if (address.isNotBlank()) CardBox(onClick = { runCatching {
                context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("MegaLAN address", address.substringBefore(" ")))
                android.widget.Toast.makeText(context, "Address copied", android.widget.Toast.LENGTH_SHORT).show() } }) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconChip(Ic.wifi)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Your address", color = Pc.muted, fontSize = 12.sp)
                        Text(address, color = Pc.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Ico(Ic.copy, Pc.muted, 20.dp)
                }
            }
        }
        item { SearchPill(search, { search = it }, "Search contacts") }
        if (requests.isNotEmpty()) item { CountHeader("Requests", requests.size) }
        items(requests, key = { "q" + it.id }) { c ->
            val shape = RoundedCornerShape(14.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(Pc.accentBg).border(1.dp, Pc.accent.copy(alpha = 0.5f), shape).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(c.name, c.id)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { OneLine(c.name, Pc.text, 15, FontWeight.SemiBold); Text("Wants to connect", color = Pc.accent, fontSize = 13.sp) }
                IconAction(Ic.check, "Accept", Pc.ok) { LanService.node?.respond(c.id, true) }
                IconAction(Ic.x, "Decline", Pc.danger) { LanService.node?.respond(c.id, false) }
            }
        }
        item { CountHeader("People", known.size) }
        if (known.isEmpty() && q.isNotEmpty()) item { Note("No matches", "No contact or nearby device matches \u201c${search.trim()}\u201d.", Ic.users) }
        else if (known.isEmpty()) item { Note("No contacts yet", "Devices on your Wi-Fi appear under Nearby. Tap Add to send a request.", Ic.users) }
        items(known.sortedWith(compareByDescending<Contact> { peers[it.id] != null }.thenBy { it.name.lowercase() }), key = { "p" + it.id }) { c ->
            val on = peers[c.id] != null
            val kinds by Platforms.map.collectAsState()
            val via = RelayState.reach.collectAsState().value[c.id]
            CardBox(onClick = { open(c.id) }) { Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(c.name, c.id, 48.dp, online = on)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    OneLine(c.name.ifBlank { c.id.take(8) }, Pc.text, 16, FontWeight.SemiBold)
                    val line = listOf(c.status.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }.takeIf { on }, c.statusMessage).filter { !it.isNullOrBlank() }.joinToString(" \u00b7 ")
                    if (!on && via != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Ico(Ic.swap, Pc.accent, 13.dp); Spacer(Modifier.width(4.dp))
                        OneLine("Reachable via ${via.viaName}" + if (via.hops > 1) " \u00b7 ${via.hops} hops" else "", Pc.accent, 13)
                    } else OneLine(line.ifBlank { if (on) "Online" else "Offline" }, if (on) Pc.ok else Pc.muted, 13)
                    if (kinds[c.id] != null) OneLine(Platforms.label(c.id).orEmpty(), Pc.muted, 11)
                }
                CallButtons(c.id)
                Box {
                    IconAction(Ic.more, "More", Pc.muted) { more = c.id }
                    DropdownMenu(expanded = more == c.id, onDismissRequest = { more = null }) {
                        DropdownMenuItem(text = { Text("Profile") }, leadingIcon = { Ico(Ic.user, Pc.muted, 18.dp) }, onClick = { more = null; profileOf = c })
                        DropdownMenuItem(text = { Text("Remove contact", color = Pc.danger) }, leadingIcon = { Ico(Ic.trash, Pc.danger, 18.dp) }, onClick = { more = null; removing = c })
                    }
                }
            } }
        }
        if (waiting.isNotEmpty()) item { CountHeader("Waiting for reply", waiting.size) }
        items(waiting, key = { "w" + it.id }) { c ->
            CardBox { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(c.name, c.id); Text(c.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = Pc.text); Pill("Pending", Pc.warn, Color(0xFF2B2110))
            } }
        }
        item { CountHeader("Nearby", nearby.size) }
        if (nearby.isEmpty()) item { Note("Looking for devices", "Other MegaLAN devices on this network will appear here.", Ic.wifi) }
        items(nearby, key = { "n" + it.id }) { p ->
            CardBox { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(p.name, p.id, online = true)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { OneLine(p.name.ifBlank { p.id.take(8) }, Pc.text, 15, FontWeight.SemiBold); OneLine(p.host, Pc.muted, 12) }
                SoftButton("Add", Ic.userPlus) { LanService.node?.requestContact(p) }
            } }
        }
        val blocked = contacts.filter { it.state == "BLOCKED" }
        if (blocked.isNotEmpty()) item { CountHeader("Blocked", blocked.size) }
        items(blocked, key = { "b" + it.id }) { c ->
            CardBox { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(c.name, c.id); Text(c.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = Pc.muted)
                SoftButton("Unblock", Ic.ban) { LanService.node?.unblock(c.id) }
                IconAction(Ic.trash, "Remove contact", Pc.muted) { removing = c }
            } }
        }
        item {
            CardBox { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { manual = !manual }, verticalAlignment = Alignment.CenterVertically) {
                    IconChip(Ic.globe); Text("Connect by IP address", Modifier.weight(1f).padding(start = 12.dp), color = Pc.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Ico(if (manual) Ic.chevronDown else Ic.chevronRight, Pc.muted, 20.dp)
                }
                if (manual) {
                    PcField(address, { address = it }, "IPv4 address, e.g. 192.168.1.20")
                    PrimaryButton("Connect", Ic.globe, Modifier.fillMaxWidth(), address.isNotBlank()) { LanService.node?.connect(address.trim()) }
                }
            } }
        }
    }
}

// ---- Settings ----

@Composable
fun PcField(value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier, singleLine: Boolean = true) {
    OutlinedTextField(value, change, modifier.fillMaxWidth(), singleLine = singleLine, placeholder = { Text(hint, color = Pc.muted) },
        shape = RoundedCornerShape(8.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Pc.accent, unfocusedBorderColor = Pc.border, focusedContainerColor = Pc.panel, unfocusedContainerColor = Pc.panel, cursorColor = Pc.accent))
}

@Composable
private fun SettingsPage(savedName: String, rename: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(savedName) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    val statusText = (prefs.getString("status", null) ?: "AVAILABLE").lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PageTitle("Settings", "Make MegaLAN yours") }
        item {
            HeroCard {
                Avatar(savedName, savedName, 76.dp)
                Text(savedName, Modifier.padding(top = 12.dp), color = Pc.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatPill(Ic.user, statusText); StatPill(Ic.lock, "Encrypted")
                }
                SoftButton(if (editing) "Close" else "Edit profile", if (editing) Ic.x else Ic.pencil, Modifier.padding(top = 14.dp)) { editing = !editing }
                if (editing) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PcField(name, { name = it.take(64) }, "Display name")
                    PrimaryButton("Save and restart", Ic.refresh, Modifier.fillMaxWidth(), name.isNotBlank()) { rename(name) }
                    ProfileEditor()
                }
            }
        }
        item { CountHeader("General") }
        item { SettingsCard("Notifications", Ic.bell) {
            Toggle("settings", "notify_messages", "Message notifications")
            Toggle("settings", "notify_preview", "Show message previews")
            Toggle("settings", "do_not_disturb", "Do not disturb", default = false, detail = "Mutes message notifications")
            Toggle("settings", "ring_forever", "Calls ring until answered", detail = "Calls keep ringing until answered or cancelled. Off: stops after about 45 seconds")
        } }
        item { CountHeader("Connection") }
        item { ExtendedReachCard() }
        item { ReliabilityCard() }
        item { CountHeader("App and data") }
        item { UpdatesCard() }
        item { ShareCard() }
        item { BackupCard() }
        item { CrashReportsCard() }
        item { CountHeader("About") }
        item { SettingsCard("Remote access", Ic.monitor) {
            Text("This phone can view and control a Windows PC. Every request is approved on the PC, and viewing and control are separate approvals.", color = Pc.muted, fontSize = 13.sp)
            Text("Android phones are never viewed or controlled by another Android device.", color = Pc.muted, fontSize = 13.sp)
        } }
        item { SettingsCard("Privacy", Ic.shield) {
            Text("Messages and files travel directly between devices on your network, encrypted end to end. Nothing is sent to a server.", color = Pc.muted, fontSize = 13.sp)
        } }
        item {
            val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
            Text("MegaLAN for Android \u00b7 $version", color = Pc.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
        }
    }
}

@Composable
private fun ExtendedReachCard() {
    var how by rememberSaveable { mutableStateOf(false) }
    SettingsCard("Extended reach", Ic.swap, "Reach people who are not on your Wi-Fi") {
        Toggle("settings", "network_relay", "Turn on Extended reach", default = false, detail = "Contacts you can only reach through other people show \u201cReachable via \u2026\u201d and get your private and group text messages through those devices.")
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { how = !how }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("How it works", color = Pc.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium); Ico(if (how) Ic.chevronDown else Ic.chevronRight, Pc.accent, 18.dp)
        }
        if (how) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Every few seconds your phone tells your contacts it is here. Each contact passes that on, up to 8 devices away.",
                "When you message someone you cannot reach directly, the message is locked so only they can open it, then handed from device to device.",
                "The devices in between can see who the message is for, never what it says, and they keep no copy.",
                "Both people need Extended reach turned on. Text only: files, calls and screen sharing still need a direct link.").forEach {
                Row { Text("\u2022", color = Pc.accent, modifier = Modifier.padding(end = 8.dp)); Text(it, color = Pc.muted, fontSize = 12.sp) }
            }
        }
    }
}

@Composable
internal fun SettingsCard(title: String, icon: Int, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    CardBox { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconChip(icon)
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, color = Pc.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) Text(subtitle, color = Pc.muted, fontSize = 12.sp)
            }
        }
        content()
    } }
}

@Composable
private fun Toggle(file: String, key: String, label: String, default: Boolean = true, detail: String? = null) {
    val context = LocalContext.current
    val store = remember { context.getSharedPreferences(file, android.content.Context.MODE_PRIVATE) }
    var on by remember { mutableStateOf(store.getBoolean(key, default)) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(label, color = Pc.text, fontSize = 15.sp); if (detail != null) Text(detail, color = Pc.muted, fontSize = 12.sp) }
        Switch(on, { on = it; store.edit().putBoolean(key, it).apply() }, colors = SwitchDefaults.colors(checkedTrackColor = Pc.accentSolid, checkedThumbColor = Color.White, uncheckedTrackColor = Pc.raised, uncheckedThumbColor = Pc.muted, uncheckedBorderColor = Pc.border))
    }
}

@Composable
private fun ProfileEditor() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var status by remember { mutableStateOf(prefs.getString("status", null) ?: "AVAILABLE") }
    var message by remember { mutableStateOf(prefs.getString("status_message", "").orEmpty()) }
    var about by remember { mutableStateOf(prefs.getString("about", "").orEmpty()) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    SoftButton(if (expanded) "Hide status and about" else "Status and about", if (expanded) Ic.chevronDown else Ic.chevronRight, Modifier.fillMaxWidth()) { expanded = !expanded }
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("AVAILABLE" to "Available", "AWAY" to "Away", "BUSY" to "Busy", "DO_NOT_DISTURB" to "DND").forEach { (value, label) ->
                FilterChip(status == value, { status = value }, { Text(label, fontSize = 12.sp, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pc.accentBg, selectedLabelColor = Pc.accent, containerColor = Pc.raised, labelColor = Pc.muted),
                    border = FilterChipDefaults.filterChipBorder(true, status == value, borderColor = Pc.border, selectedBorderColor = Pc.accent))
            }
        }
        PcField(message, { message = it.take(140) }, "Status message")
        PcField(about, { about = it.take(500) }, "About", singleLine = false)
        PrimaryButton("Save profile", Ic.check, Modifier.fillMaxWidth()) {
            prefs.edit().putString("status", status).putString("status_message", message).putString("about", about).apply()
            LanService.node?.publishProfile(); expanded = false
        }
    }
}

@Composable
private fun ShareCard() {
    var open by remember { mutableStateOf(ShareApp.running) }
    SettingsCard("Share MegaLAN", Ic.upload) {
        Text("Give the app to another Android phone: send the file, send it to a contact, or let a phone nearby scan a code.", color = Pc.muted, fontSize = 13.sp)
        PrimaryButton(if (ShareApp.running) "Sharing is on · open" else "Open sharing", Ic.upload, Modifier.fillMaxWidth()) { open = true }
    }
    if (open) ShareScreen { open = false }
}

@Composable
private fun ShareTile(icon: Int, title: String, detail: String, onClick: () -> Unit) {
    CardBox(onClick = onClick) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Pc.accentBg), contentAlignment = Alignment.Center) { Ico(icon, Pc.accent, 24.dp) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text(title, color = Pc.text, fontWeight = FontWeight.SemiBold); Text(detail, color = Pc.muted, fontSize = 12.5.sp) }
            Ico(Ic.chevronRight, Pc.muted, 20.dp)
        }
    }
}

@Composable
private fun QrStep(n: Int, title: String, caption: String, text: String, modifier: Modifier = Modifier) {
    CardBox(modifier) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(Pc.accentSolid), contentAlignment = Alignment.Center) { Text("$n", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                Text(title, Modifier.padding(start = 8.dp), color = Pc.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            androidx.compose.foundation.Image(remember(text) { ShareApp.qr(text) }, title, Modifier.size(170.dp).clip(RoundedCornerShape(10.dp)))
            Text(caption, color = Pc.muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

/** Full-screen sharing page: three ways to hand MegaLAN to someone, and the live QR steps for the nearby mode. */
@Composable
private fun ShareScreen(close: () -> Unit) {
    val context = LocalContext.current
    var pick by remember { mutableStateOf(false) }
    var sameWifi by remember { mutableStateOf(false) }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { ShareApp.start(context, sameWifi) }
    fun begin() {
        val need = buildList {
            add(android.Manifest.permission.ACCESS_FINE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        }.filter { androidx.core.content.ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (sameWifi || need.isEmpty()) ShareApp.start(context, sameWifi) else ask.launch(need.toTypedArray())
    }
    androidx.compose.ui.window.Dialog(close, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Pc.bg).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = close)
                Text("Share MegaLAN", color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!ShareApp.running) {
                    ShareTile(Ic.upload, "Send the app file", "Pick WhatsApp, Bluetooth, Nearby Share or any app") { runCatching { ShareApp.shareFile(context) } }
                    ShareTile(Ic.send, "Send to a contact", "Straight to someone online in MegaLAN") { pick = true }
                }
                CardBox { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Ico(Ic.globe, Pc.accent, 22.dp)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text("Phone nearby", color = Pc.text, fontWeight = FontWeight.SemiBold)
                            Text(if (ShareApp.running) ShareApp.status else "No internet needed. The other phone only needs a camera.", color = if (ShareApp.running) Pc.accent else Pc.muted, fontSize = 12.5.sp)
                        }
                        if (ShareApp.downloads > 0) Pill("${ShareApp.downloads} downloaded")
                    }
                    if (!ShareApp.running) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Both phones are already on the same Wi-Fi", Modifier.weight(1f), color = Pc.text, fontSize = 14.sp)
                            Switch(sameWifi, { sameWifi = it }, colors = SwitchDefaults.colors(checkedTrackColor = Pc.accentSolid, checkedThumbColor = Color.White, uncheckedTrackColor = Pc.raised, uncheckedThumbColor = Pc.muted))
                        }
                        if (ShareApp.status.isNotEmpty()) Text(ShareApp.status, color = Pc.warn, fontSize = 13.sp)
                        PrimaryButton("Start sharing", Ic.globe, Modifier.fillMaxWidth()) { begin() }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ShareApp.wifiQr?.let { QrStep(1, "Join Wi-Fi", "${ShareApp.ssid}\n${ShareApp.pass}", it, Modifier.weight(1f)) }
                            ShareApp.url?.let { QrStep(if (ShareApp.wifiQr != null) 2 else 1, "Download", it, it, Modifier.weight(1f)) }
                        }
                        SoftButton("Stop sharing", Ic.x, Modifier.fillMaxWidth(), danger = true) { ShareApp.stop() }
                    }
                } }
                Text("The other phone may need to allow installs from the app it opens the file with.", color = Pc.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 16.dp))
            }
        }
    }
    if (pick) {
        val contacts = remember { Store.get(context).contacts().filter { it.state == "ACCEPTED" } }
        val peers by LanState.peers.collectAsState()
        AlertDialog(
            onDismissRequest = { pick = false }, containerColor = Pc.panel,
            title = { Text("Send MegaLAN to", color = Pc.text) },
            text = {
                Column {
                    if (contacts.none { peers[it.id] != null }) Text("Nobody is online. Contacts must be connected to receive it.", color = Pc.muted)
                    contacts.filter { peers[it.id] != null }.forEach { c ->
                        Row(Modifier.fillMaxWidth().clickable { ShareApp.sendTo(context, c.id); pick = false }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c.name, c.id, 36.dp, online = true); Text(c.name, Modifier.padding(start = 12.dp), color = Pc.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ pick = false }) { Text("Cancel", color = Pc.muted) } },
        )
    }
}

/** Asks before a contact and everything shared with them is deleted from this phone. */
@Composable
fun RemoveContactDialog(name: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = Pc.panel,
        title = { Text("Remove $name?", color = Pc.text) },
        text = { Text("$name, the whole conversation, shared files in the list and the call log will be deleted from this phone for good. They can send a new request later.", color = Pc.muted) },
        confirmButton = { TextButton(onClick = confirm) { Text("Remove", color = Pc.danger) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel", color = Pc.muted) } })
}


/** Keeps the connection alive in the background. Crash reports have their own page (CrashReports.kt). */
@Composable
private fun ReliabilityCard() {
    val context = LocalContext.current
    val power = remember { context.getSystemService(android.os.PowerManager::class.java) }
    var exempt by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    SettingsCard("Staying connected", Ic.globe) {
        Text("Some phones close apps that run in the background. Allowing MegaLAN to ignore battery limits keeps messages and calls arriving.", color = Pc.muted, fontSize = 13.sp)
        if (exempt) Text("Battery limits are off for MegaLAN.", color = Pc.ok, fontSize = 13.sp)
        else SoftButton("Allow in the background", Ic.refresh, Modifier.fillMaxWidth()) {
            runCatching {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName)))
            }.onFailure { runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
            exempt = power.isIgnoringBatteryOptimizations(context.packageName)
        }
    }
}
