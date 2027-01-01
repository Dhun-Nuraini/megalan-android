package com.megalan.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.megalan.android.net.GameBus
import com.megalan.android.net.Typing
import kotlinx.coroutines.delay

/** Quick reactions, same set as the Windows app. */
private val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
private val MINE_NAME = Color(0xFF9CC4FF)

private fun stateText(m: Message, self: Boolean): String = when {
    self -> "Saved"
    m.state == "PENDING" -> "Waiting…"
    m.state == "SENT" -> "Sent"
    m.state == "DELIVERED" -> "Delivered"
    m.state == "READ" -> "Read"
    else -> m.state.lowercase().replaceFirstChar { it.uppercase() }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(store: Store, contact: Contact, contacts: List<Contact>, version: Int, back: () -> Unit) {
    val self = contact.id == SELF
    val gid = if (contact.id.startsWith("g:")) contact.id.drop(2) else null
    val group = remember(contact.id, version) { gid?.let { store.groups.state(it) } }
    var info by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var draft by rememberSaveable(contact.id) { mutableStateOf("") }
    var replyId by rememberSaveable(contact.id) { mutableStateOf<String?>(null) }
    var editId by rememberSaveable(contact.id) { mutableStateOf<String?>(null) }
    var query by rememberSaveable(contact.id) { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<Message?>(null) }
    var forward by remember { mutableStateOf<Message?>(null) }
    var more by remember { mutableStateOf(false) }
    var typingSent by remember { mutableLongStateOf(0L) }
    var recording by remember(contact.id) { mutableStateOf(false) }
    var chess by remember { mutableStateOf(false) }
    var safety by remember { mutableStateOf(false) }
    var removeAsk by remember { mutableStateOf(false) }
    if (removeAsk) RemoveContactDialog(contact.name.ifBlank { contact.id.take(8) }, { removeAsk = false }) { LanService.node?.removeContact(contact.id); removeAsk = false; back() }

    val messages = remember(contact.id, version) { store.messages(contact.id) }
    val transfers = remember(contact.id, version) { store.chatTransfers(contact.id) }
    // Messages and file cards share one timeline, newest first.
    val timeline = remember(messages, transfers, query) {
        val q = query.orEmpty()
        val shown = if (q.isBlank()) messages else messages.filter { it.body.contains(q, ignoreCase = true) }
        val files = if (q.isBlank()) transfers else transfers.filter { it.name.contains(q, ignoreCase = true) }
        (shown.map { it.time to (it as Any) } + files.map { it.time to (it as Any) }).sortedByDescending { it.first }
    }
    val byId = remember(messages) { messages.associateBy { it.id } }
    val peers by com.megalan.android.net.LanState.peers.collectAsState()

    val typingUntil by Typing.until.collectAsState()
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(contact.id, typingUntil[contact.id]) {
        val left = (typingUntil[contact.id] ?: 0L) - System.currentTimeMillis()
        typing = left > 0
        if (left > 0) { delay(left); typing = false }
    }
    LaunchedEffect(contact.id, version) {
        val fresh = store.markRead(contact.id)
        if (gid != null && fresh.isNotEmpty()) LanService.node?.sendSeen(gid, fresh)
    }
    val seen = remember(contact.id, version) { if (gid != null) store.seenCounts(contact.id) else emptyMap() }

    /** The message a reference points to, if it is loaded. */
    fun quoted(ref: String?) = ref?.let { byId[it] ?: byId[it.substringAfter(':')]?.takeIf { m -> m.mine } }
    fun senderOf(m: Message) = if (m.mine) "me" else m.id.substringBefore(':')
    fun senderName(m: Message) = when {
        m.mine -> if (self) contact.name.removeSuffix(" (You)") else "You"
        gid != null -> store.groups.nameOf(gid, senderOf(m))
        else -> contact.name
    }

    if (profile) ProfileDialog(contact, peers[contact.id] != null, null) { profile = false }
    Column(Modifier.fillMaxSize().background(Pc.bg)) {
        // ---- header
        Row(Modifier.fillMaxWidth().background(Pc.panel).padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Ic.arrowLeft, "Back", Pc.text, onClick = back)
            if (gid != null) GroupAvatar(group?.icon ?: ByteArray(0), 40.dp)
            else Avatar(contact.name, contact.id, 40.dp, online = if (self) null else peers[contact.id] != null, self = self)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp).clickable(enabled = !self) { if (gid != null) info = true else profile = true }) {
                OneLine(contact.name, Pc.text, 17, FontWeight.SemiBold)
                val kinds by Platforms.map.collectAsState()
                val kind = if (kinds[contact.id] != null) Platforms.label(contact.id) else null
                val sub = when {
                    typing -> "typing…"
                    self -> "Only on this device"
                    gid != null -> "${group?.members?.size ?: 0} members"
                    peers[contact.id] != null -> "Online" + (kind?.let { " · $it" } ?: "")
                    else -> "Offline · messages wait in the queue" + (kind?.let { " · $it" } ?: "")
                }
                OneLine(sub, if (typing || sub.startsWith("Online")) Pc.accent else Pc.muted, 12)
            }
            if (!self && gid == null) { ShareScreenButton(contact.id); CallButtons(contact.id) }
            if (gid != null) GroupCallButton(gid)
            if (gid == null) IconAction(Ic.chess, "Chess", Pc.muted) { if (self) GameBus.menu.value = true else chess = true }
            Box {
                IconAction(Ic.more, "More", Pc.muted) { more = true }
                DropdownMenu(more, { more = false }, containerColor = Pc.raised) {
                    if (!self) MenuItem(Ic.folder, "Files") { files = true; more = false }
                    MenuItem(Ic.search, if (query == null) "Search in chat" else "Close search") { query = if (query == null) "" else null; more = false }
                    if (gid != null) MenuItem(Ic.info, "Group info") { info = true; more = false }
                    if (!self && gid == null) {
                        MenuItem(Ic.info, "Profile") { profile = true; more = false }
                        MenuItem(Ic.shield, "Safety number") { safety = true; more = false }
                        if (Platforms.of(contact.id) != "android") MenuItem(Ic.monitor, "Remote control a PC") { if (reachable(context, contact.id)) LanService.node?.remote?.open(contact.id); more = false }
                        MenuItem(Ic.trash, "Remove contact", Pc.danger) { removeAsk = true; more = false }
                        MenuItem(Ic.ban, "Block", Pc.danger) { LanService.node?.block(contact.id); more = false; back() }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pc.border))

        query?.let { q -> Box(Modifier.padding(10.dp)) { PcField(q, { query = it }, "Search this chat") } }
        messages.filter { it.pinned }.firstOrNull()?.let { p ->
            Row(Modifier.fillMaxWidth().background(Pc.accentBg).clickable { menu = p }.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico(Ic.pin, Pc.accent, 16.dp)
                Text("Pinned", color = Pc.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, end = 8.dp))
                OneLine(p.body, Pc.text, 13, modifier = Modifier.weight(1f))
            }
        }

        // ---- timeline (newest first with reverseLayout keeps the view at the latest message)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (timeline.isEmpty()) Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Ico(if (self) Ic.bookmark else Ic.chat, Pc.border, 44.dp)
                Text(if (self) "Your notes" else "No messages yet", color = Pc.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                Text(if (self) "Save text, links and thoughts here. Only this device can see them." else "Say hello to ${contact.name}.", color = Pc.muted, fontSize = 13.sp)
            }
            LazyColumn(Modifier.fillMaxSize(), reverseLayout = true, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(timeline, key = { _, (_, x) -> if (x is Message) "m" + x.id else "t" + (x as Transfer).id }) { index, (_, item) ->
                    if (item is Transfer) { Box(Modifier.padding(vertical = 2.dp)) { if (item.voice) VoiceCard(item) else TransferCard(item, contact.name) }; return@itemsIndexed }
                    val m = item as Message
                    val older = timeline.getOrNull(index + 1)?.second as? Message
                    val head = older == null || senderOf(older) != senderOf(m) || m.time - older.time > 5 * 60_000
                    val newer = timeline.getOrNull(index - 1)?.second as? Message
                    val last = newer == null || senderOf(newer) != senderOf(m) || newer.time - m.time > 5 * 60_000
                    Bubble(m, head, last, gid != null, seen[m.id] ?: 0, senderName(m), if (m.mine) MINE_NAME else Pc.nameColor(senderOf(m)), quoted(m.replyTo)?.body, self, byId) { if (!m.deleted) menu = m }
                }
            }
        }

        // ---- composer
        if (!self) UploadStatus(transfers)
        val banner = byId[editId]?.let { "Editing message" to it } ?: byId[replyId]?.let { "Replying to ${senderName(it)}" to it }
        banner?.let { (label, m) ->
            Row(Modifier.fillMaxWidth().background(Pc.panel).padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(34.dp).background(Pc.accent))
                Column(Modifier.weight(1f).padding(start = 10.dp)) { Text(label, color = Pc.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold); OneLine(m.body, Pc.muted, 13) }
                IconAction(Ic.x, "Cancel", Pc.muted) { if (editId != null) draft = ""; editId = null; replyId = null }
            }
        }
        if (recording) VoiceRecorderBar(contact.id) { recording = false }
        Row(Modifier.fillMaxWidth().background(Pc.panel).padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (!self) AttachButton(contact.id)
            OutlinedTextField(draft, {
                draft = it
                val now = System.currentTimeMillis()
                if (!self && it.isNotEmpty() && now - typingSent > 3_000) { typingSent = now; LanService.node?.typing(contact.id, true) }
            }, Modifier.weight(1f).padding(horizontal = 4.dp), placeholder = { Text(if (self) "Write a note" else "Message", color = Pc.muted) }, maxLines = 5,
                shape = RoundedCornerShape(22.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Pc.accent, unfocusedBorderColor = Pc.border, focusedContainerColor = Pc.raised, unfocusedContainerColor = Pc.raised, cursorColor = Pc.accent))
            val canSend = draft.isNotBlank()
            Box(Modifier.padding(start = 2.dp, end = 2.dp, bottom = 2.dp).size(46.dp).clip(CircleShape).background(if (canSend) Pc.accentSolid else Pc.raised)
                .clickable(enabled = canSend || (editId == null && !recording)) {
                    if (!canSend) { recording = true; return@clickable }
                    val editing = editId
                    if (editing != null) LanService.node?.edit(contact.id, editing, draft)
                    else LanService.node?.send(contact.id, draft, byId[replyId])
                    if (!self) LanService.node?.typing(contact.id, false)
                    typingSent = 0; draft = ""; editId = null; replyId = null
                }, contentAlignment = Alignment.Center) {
                Ico(if (!canSend) Ic.mic else if (editId != null) Ic.check else Ic.send, if (canSend) Color.White else Pc.muted, 22.dp)
            }
        }
    }

    // ---- message actions
    menu?.let { m ->
        fun done() { menu = null }
        ModalBottomSheet({ done() }, containerColor = Pc.panel, contentColor = Pc.text) {
            Column(Modifier.padding(bottom = 20.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    val mine = remember(m.id, m.reactions) { store.myReaction(m.id) }
                    REACTIONS.forEach { e ->
                        Box(Modifier.size(48.dp).clip(CircleShape).background(if (e == mine) Pc.accentBg else Pc.raised).clickable { LanService.node?.react(contact.id, m.id, e); done() }, contentAlignment = Alignment.Center) { Text(e, fontSize = 22.sp) }
                    }
                }
                if (remember(m.id, m.reactions) { store.myReaction(m.id) } != null) SheetRow(Ic.x, "Remove my reaction") { LanService.node?.unreact(contact.id, m.id); done() }
                SheetRow(Ic.reply, "Reply") { replyId = m.id; editId = null; done() }
                SheetRow(Ic.forward, "Forward") { forward = m; done() }
                SheetRow(Ic.copy, "Copy") {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.body)); done()
                }
                SheetRow(Ic.pin, if (m.pinned) "Unpin" else "Pin") { LanService.node?.pin(contact.id, m.id); done() }
                if (m.mine) SheetRow(Ic.pencil, "Edit") { editId = m.id; replyId = null; draft = m.body; done() }
                SheetRow(Ic.trash, "Delete for me", Pc.danger) { LanService.node?.delete(contact.id, m.id, false); done() }
                val moderate = gid != null && !m.mine && group?.mayModerate(store.myId, m.id.substringBefore(':')) == true
                if (m.mine && !self || moderate) SheetRow(Ic.trash, "Delete for everyone", Pc.danger) { LanService.node?.delete(contact.id, m.id, true); done() }
            }
        }
    }
    if (safety) AlertDialog(
        onDismissRequest = { safety = false }, containerColor = Pc.panel,
        icon = { Ico(Ic.shield, Pc.accent, 28.dp) },
        title = { Text("Safety number", color = Pc.text) },
        text = {
            val number = peers[contact.id]?.safety?.takeIf { it.isNotBlank() }
            Column {
                if (number != null) Text(number, color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                else Text("Connect with ${contact.name} first. The number appears once you are both online.", color = Pc.muted)
                Text("If this is the same number on ${contact.name}'s device, nobody is intercepting your chat.", color = Pc.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = { PrimaryButton("Done", Ic.check) { safety = false } },
    )
    if (chess) ChessChallengeDialog(contact.name, { chess = false }) { idx ->
        if (reachable(context, contact.id)) { LanService.node?.games?.invite(contact.id, idx); GameBus.show.value = true }; chess = false
    }
    if (files) FilesDialog(store, contact.id, contact.name) { files = false }
    if (info && gid != null && group != null) GroupDialog(store, gid, group, contacts) { info = false }
    forward?.let { m ->
        AlertDialog(
            onDismissRequest = { forward = null }, containerColor = Pc.panel,
            confirmButton = { TextButton({ forward = null }) { Text("Cancel", color = Pc.muted) } },
            title = { Text("Forward to", color = Pc.text) },
            text = {
                LazyColumn {
                    items(contacts.filter { it.state == "ACCEPTED" }, key = { it.id }) { c ->
                        Row(Modifier.fillMaxWidth().clickable { LanService.node?.send(c.id, m.body, forwarded = true); forward = null }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c.name, c.id, 36.dp); Text(c.name, Modifier.padding(start = 12.dp), color = Pc.text)
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth().clickable { LanService.node?.send(SELF, m.body, forwarded = true); forward = null }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar("You", SELF, 36.dp, self = true); Text("Notes (You)", Modifier.padding(start = 12.dp), color = Pc.text)
                        }
                    }
                }
            },
        )
    }
}

/** One message, laid out like the Windows app: avatar, bold name, clock, then the text. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Message, head: Boolean, last: Boolean, group: Boolean, seenBy: Int, name: String, nameColor: Color, quote: String?, self: Boolean, byId: Map<String, Message>, longPress: () -> Unit) {
    val mine = m.mine
    val showName = group && !mine && head
    val big = 18.dp; val small = 5.dp
    val shape = RoundedCornerShape(topStart = big, topEnd = big,
        bottomStart = if (!mine && last) small else big, bottomEnd = if (mine && last) small else big)
    val fill = if (mine) Brush.linearGradient(listOf(Pc.accentSolid, Pc.bubbleOut)) else Brush.linearGradient(listOf(Pc.bubbleIn, Pc.bubbleIn))
    val soft = Color.White.copy(alpha = 0.6f)
    Row(Modifier.fillMaxWidth().padding(top = if (head) 6.dp else 0.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
        if (group && !mine) { if (last) Avatar(name, name, 28.dp) else Spacer(Modifier.width(28.dp)); Spacer(Modifier.width(6.dp)) }
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start, modifier = Modifier.weight(1f, fill = false)) {
            Column(Modifier.widthIn(min = 64.dp, max = 300.dp).clip(shape).background(fill).combinedClickable(onClick = {}, onLongClick = longPress)
                .padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 5.dp)) {
                if (showName) Text(name, color = nameColor, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (m.pinned || m.forwarded) Row(Modifier.padding(bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (m.pinned) Tag(Ic.pin, "Pinned")
                    if (m.forwarded) Tag(Ic.forward, "Forwarded")
                }
                if (m.replyTo != null && !m.deleted) Row(Modifier.padding(vertical = 4.dp).height(IntrinsicSize.Min).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.22f))) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(if (mine) Color.White.copy(alpha = 0.8f) else Pc.accent))
                    Text(quote ?: "Earlier message", Modifier.padding(horizontal = 8.dp, vertical = 6.dp), color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (m.deleted) Row(verticalAlignment = Alignment.CenterVertically) {
                    Ico(Ic.ban, Pc.muted, 16.dp); Text("Message deleted", Modifier.padding(start = 6.dp), color = soft, fontStyle = FontStyle.Italic, fontSize = 14.sp)
                } else LinkText(m.body, Color.White, 15.5.sp, 21.sp)
                Row(Modifier.align(Alignment.End).padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (m.revision > 0 && !m.deleted) Text("edited  ", color = soft, fontSize = 10.sp)
                    Text(clock(m.time), color = soft, fontSize = 10.5.sp)
                    if (mine) Text("  " + stateText(m, self) + if (group && seenBy > 0) " · Seen by $seenBy" else "", color = soft, fontSize = 10.5.sp)
                }
            }
            if (m.reactions.isNotEmpty()) Row(Modifier.offset(y = (-6).dp).clip(CircleShape).background(Pc.raised).border(1.dp, Pc.border, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp)) {
                Text(m.reactions.groupingBy { it }.eachCount().entries.joinToString("  ") { if (it.value > 1) "${it.key} ${it.value}" else it.key }, fontSize = 13.sp, color = Pc.text)
            }
        }
    }
}

@Composable
private fun Tag(icon: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) { Ico(icon, Color.White.copy(alpha = 0.6f), 12.dp); Text(label, Modifier.padding(start = 3.dp), color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp) }
}

@Composable
private fun SheetRow(icon: Int, label: String, tint: Color = Pc.text, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Ico(icon, if (tint == Pc.text) Pc.muted else tint, 22.dp); Text(label, Modifier.padding(start = 16.dp), color = tint, fontSize = 16.sp)
    }
}

@Composable
private fun MenuItem(icon: Int, label: String, tint: Color = Pc.text, click: () -> Unit) {
    DropdownMenuItem({ Text(label, color = tint) }, click, leadingIcon = { Ico(icon, if (tint == Pc.text) Pc.muted else tint, 20.dp) })
}
