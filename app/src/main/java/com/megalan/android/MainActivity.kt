package com.megalan.android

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
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); intent.getStringExtra("chat")?.let { OpenChat.id.value = it } }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        intent?.getStringExtra("chat")?.let { OpenChat.id.value = it }
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val savedName = prefs.getString("name", null) ?: Build.MODEL
        if (LanService.node == null) startLan(savedName)

        val store = Store.get(this)
        setContent {
            MegaLANTheme {
                Surface(Modifier.fillMaxSize(), color = Pc.bg) {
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
                        if (call.phase != CallPhase.IDLE) {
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
