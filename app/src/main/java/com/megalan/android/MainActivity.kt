package com.megalan.android

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.megalan.android.net.CallBus
import com.megalan.android.net.CallPhase
import com.megalan.android.net.GameBus
import com.megalan.android.net.Remote

/** The chat a notification asked to open. */
object OpenChat { val id = kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); intent.getStringExtra("chat")?.let { OpenChat.id.value = it }; ShareIntake.from(intent) }

    private val lockScope = kotlinx.coroutines.MainScope()
    override fun onDestroy() { lockScope.cancel(); super.onDestroy() }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        intent?.getStringExtra("chat")?.let { OpenChat.id.value = it }
        ShareIntake.from(intent)
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        Platforms.init(this); ShareQuality.init(this)
        // The app may appear over the lock screen and wake the display only for a call: an incoming call that is ringing, or a call in progress.
        // Before, this was always on, so any launch while the phone was locked lit the screen and opened MegaLAN on the lock screen.
        lockScope.launch {
            CallBus.state.collect { c ->
                val ringing = c.phase == CallPhase.RINGING && c.incoming
                val active = c.phase != CallPhase.IDLE && c.phase != CallPhase.ENDED
                setShowWhenLocked(ringing || active)
                setTurnScreenOn(ringing)
            }
        }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val savedName = prefs.getString("name", null) ?: Build.MODEL
        if (LanService.node == null) startLan(savedName)

        val store = Store.get(this)
        setContent {
            MegaLANTheme {
                Surface(Modifier.fillMaxSize(), color = Pc.bg) {
                    CrashReportDialog()
                    UpdatePrompt()
                    ShareTargetDialog(store)
                    LinkConfirmDialog()
                    var openId by rememberSaveable { mutableStateOf<String?>(null) }
                    val requested by OpenChat.id.collectAsState()
                    LaunchedEffect(requested) { requested?.let { openId = it; OpenChat.id.value = null } }
                    val version by store.changes.collectAsState()
                    val contacts = remember(version) { store.contacts() }
                    val notes = Contact(SELF, "$savedName (You)", "ACCEPTED", "OUT", "", 0, 0, "", "", "")
                    val groupChat = openId?.takeIf { it.startsWith("g:") }?.let { id ->
                        store.groups.state(id.drop(2))?.let { Contact(id, it.name, "ACCEPTED", "OUT", "", 0, 0, "", "", "") }
                    }
                    val open = if (openId == SELF) notes else if (groupChat != null) groupChat else contacts.firstOrNull { it.id == openId && it.state == "ACCEPTED" }
                    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        val remote by Remote.state.collectAsState()
                        val call by CallBus.state.collectAsState()
                        val game by GameBus.game.collectAsState()
                        val showGame by GameBus.show.collectAsState()
                        val menu by GameBus.menu.collectAsState()
                        GameInviteDialog()
                        val groupCall by com.megalan.android.net.GroupCallBus.state.collectAsState()
                        if (groupCall.phase != com.megalan.android.net.GroupPhase.IDLE) {
                            GroupCallScreen(groupCall)
                        } else if (call.phase != CallPhase.IDLE) {
                            Box(Modifier.padding(16.dp)) { CallScreen(call) }
                        } else if (showGame && game != null) {
                            BackHandler { GameBus.show.value = false }
                            LanGameScreen(game!!) {}
                        } else if (remote.peer != null) {
                            RemoteScreen()
                        } else if (menu) {
                            BackHandler { GameBus.menu.value = false }
                            GamesTab(store, contacts) { GameBus.menu.value = false }
                        } else if (open != null) {
                            BackHandler { openId = null }
                            ChatScreen(store, open, contacts, version) { openId = null }
                        } else {
                            HomeScreen(store, version, contacts, savedName, { name ->
                                prefs.edit().putString("name", name).apply(); startLan(name)
                            }) { openId = it }
                        }
                    }
                }
            }
        }
    }

    private fun startLan(name: String) {
        startForegroundService(Intent(this, LanService::class.java).putExtra("name", name))
    }
}

/** After the app closed by itself, offers the error text so it can be copied and sent. */
@Composable
private fun CrashReportDialog() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("crash", android.content.Context.MODE_PRIVATE) }
    var report by remember { mutableStateOf(prefs.getString("pending", null)) }
    val text = report ?: return
    fun done() { prefs.edit().remove("pending").apply(); report = null }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { done() },
        containerColor = Pc.panel,
        title = { androidx.compose.material3.Text("MegaLAN closed unexpectedly", color = Pc.text) },
        text = { androidx.compose.material3.Text(text.take(1500), color = Pc.muted, fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("MegaLAN crash", text))
            done()
        }) { androidx.compose.material3.Text("Copy and close", color = Pc.accent) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { done() }) { androidx.compose.material3.Text("Close", color = Pc.muted) } })
}
