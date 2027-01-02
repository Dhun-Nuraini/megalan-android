package com.megalan.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Newer versions of MegaLAN seen on connected phones, like the Network app does it. A version is fetched from that phone only when the person asks,
 * checked (same app, same signing key, really newer) and then handed to Android's own installer, which asks for confirmation.
 */
object Updates {
    class Entry(val from: String, val name: String)
    val entries = mutableStateMapOf<Int, Entry>()
    var status by mutableStateOf("")
    var progress by mutableStateOf(-1)          // percent while downloading, -1 otherwise
    var fileTick by mutableIntStateOf(0)
    var prompt by mutableStateOf<Int?>(null)
    /** Set by the Node: sends a message to a connected phone, false when not connected. */
    var send: (String, String, Map<String, Any?>) -> Boolean = { _, _, _ -> false }
    private lateinit var app: Context
    private var current = 0
    private var wantedFrom = ""; private var wantedVersion = 0; private var wantedAt = 0L; private var nextOffset = 0L
    private val prefs get() = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun dir() = File(app.filesDir, "updates").apply { mkdirs() }
    fun apk(v: Int) = File(dir(), "$v.apk")
    private fun part() = File(dir(), "incoming.part")
    private const val MAX_BYTES = 250L * 1024 * 1024

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        runCatching {
            val o = JSONObject(prefs.getString("seen", "{}")!!)
            o.keys().forEach { k -> val v = k.toInt(); if (v > version()) entries[v] = Entry(o.getJSONObject(k).getString("from"), o.getJSONObject(k).getString("name")) }
            dir().listFiles()?.forEach { if ((it.nameWithoutExtension.toIntOrNull() ?: 0) <= version()) it.delete() }
        }
    }

    fun version(): Int {
        if (current == 0) current = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0)).toInt()
        return current
    }
    fun versionName(): String = app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"

    private fun save() {
        val o = JSONObject(); entries.forEach { (v, e) -> o.put("$v", JSONObject().put("from", e.from).put("name", e.name)) }
        prefs.edit().putString("seen", o.toString()).apply()
    }

    /** A connected phone says it runs version [v]. True the first time a newer version is seen. */
    fun seen(id: String, name: String, v: Int): Boolean {
        if (v <= version()) return false
        if (entries[v] == null) { entries[v] = Entry(id, name); save() }
        val first = !prefs.getBoolean("asked$v", false)
        if (first) { prefs.edit().putBoolean("asked$v", true).apply(); prompt = v }
        return first
    }

    fun request(v: Int) {
        val e = entries[v] ?: return
        if (progress >= 0) return
        wantedFrom = e.from; wantedVersion = v; wantedAt = System.currentTimeMillis(); nextOffset = 0
        part().delete()
        if (send(e.from, "UPDATE_REQ", mapOf("v" to v.toLong()))) { status = "Asking ${e.name} for version $v\u2026"; progress = 0 }
        else status = "${e.name} isn't connected right now"
    }

    /** The other phone does not have that version (or is busy). */
    fun refused(from: String) { if (from == wantedFrom) { status = "They can't send it right now. Try again in a moment"; progress = -1 } }

    fun onChunk(from: String, v: Int, off: Long, total: Long, data: ByteArray) {
        if (from != wantedFrom || v != wantedVersion || System.currentTimeMillis() - wantedAt > 15 * 60_000 || off != nextOffset || total <= 0 || total > MAX_BYTES) return
        runCatching {
            RandomAccessFile(part(), "rw").use { it.seek(off); it.write(data) }
            nextOffset = off + data.size
            progress = (nextOffset * 100 / total).toInt()
            if (nextOffset >= total) { progress = -1; finish(v) }
        }.onFailure { progress = -1; status = "Download failed"; part().delete() }
    }

    @Suppress("DEPRECATION")
    private fun finish(v: Int) {
        val f = part(); val pm = app.packageManager
        val info = pm.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNATURES)
        val mine = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures
        val theirs = info?.signatures
        val genuine = info != null && info.packageName == app.packageName && PackageInfoCompat.getLongVersionCode(info) > version() &&
            (theirs == null || mine == null || theirs.toSet() == mine.toSet())      // (some phones cannot read the signature of a file, the installer still refuses a different one)
        if (genuine && (f.renameTo(apk(v)) || runCatching { f.copyTo(apk(v), true); f.delete() }.isSuccess)) { status = "Downloaded. Tap Install"; prompt = v }
        else { f.delete(); status = "That file is not a valid newer MegaLAN, so it was removed" }
        fileTick++
    }

    /** Another phone asks for my version: send my own installed app in pieces. */
    fun serve(ch: (String, Map<String, Any?>) -> Unit, v: Long): Boolean {
        if (v.toInt() != version()) return false
        val src = File(app.applicationInfo.sourceDir)
        if (!src.exists() || src.length() > MAX_BYTES) return false
        RandomAccessFile(src, "r").use { f ->
            val buf = ByteArray(32 * 1024); var off = 0L
            while (off < f.length()) { val n = f.read(buf); if (n <= 0) break; ch("UPDATE_CHUNK", mapOf("v" to v, "off" to off, "total" to f.length(), "data" to buf.copyOf(n))); off += n }
        }
        return true
    }

    fun install(c: Context, v: Int) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(c, "Allow MegaLAN to install apps, then tap Install again", Toast.LENGTH_LONG).show()
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val u = FileProvider.getUriForFile(c, "${c.packageName}.share", apk(v))
        c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun UpdatePrompt() {
    val v = Updates.prompt ?: return
    val ctx = LocalContext.current; val e = Updates.entries[v]
    val have = Updates.fileTick >= 0 && Updates.apk(v).exists()
    AlertDialog(onDismissRequest = { Updates.prompt = null }, containerColor = Pc.raised,
        title = { Text("MegaLAN $v is available", color = Pc.text) },
        text = { Text(if (have) "It is downloaded and ready to install." else "${e?.name ?: "A connected phone"} has a newer version. Get it from them now?", color = Pc.muted) },
        confirmButton = { TextButton({ Updates.prompt = null; if (have) Updates.install(ctx, v) else Updates.request(v) }) { Text(if (have) "Install" else "Update") } },
        dismissButton = { TextButton({ Updates.prompt = null }) { Text("Later") } })
}

@Composable
fun UpdatesCard() {
    val ctx = LocalContext.current; Updates.init(ctx); val tick = Updates.fileTick
    SettingsCard("App updates", Ic.download) {
        Text("This phone runs version ${Updates.versionName()} (${Updates.version()})", color = Pc.muted, fontSize = 13.sp)
        if (Updates.entries.isEmpty()) Text("You are up to date. When a phone nearby has a newer version, it shows up here and you can get it from that phone, no internet needed.", color = Pc.muted, fontSize = 12.sp)
        Updates.entries.entries.sortedByDescending { it.key }.forEach { (v, e) ->
            val have = tick >= 0 && Updates.apk(v).exists()
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Version $v", color = Pc.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (have) "Downloaded" else "From ${e.name}", color = Pc.muted, fontSize = 12.sp)
                }
                Button({ if (have) Updates.install(ctx, v) else Updates.request(v) }, enabled = have || Updates.progress < 0) { Text(if (have) "Install" else "Update") }
            }
        }
        if (Updates.progress >= 0) LinearProgressIndicator(progress = { Updates.progress / 100f }, Modifier.fillMaxWidth())
        if (Updates.status.isNotEmpty()) Text(Updates.status, color = Pc.muted, fontSize = 12.sp)
    }
}
