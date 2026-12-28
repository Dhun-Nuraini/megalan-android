package com.megalan.android

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Gives MegaLAN to another Android user, the same three ways as the Network app:
 * the share sheet, a direct send to a connected contact, and a download page for a phone that has only a camera
 * (this phone opens its own Wi-Fi hotspot, or uses the Wi-Fi it is on; QR 1 joins the Wi-Fi, QR 2 opens the page).
 */
object ShareApp {
    var running by mutableStateOf(false); private set
    var status by mutableStateOf("")
    var wifiQr by mutableStateOf<String?>(null)
    var url by mutableStateOf<String?>(null)
    var ssid by mutableStateOf("")
    var pass by mutableStateOf("")
    var downloads by mutableIntStateOf(0)

    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null
    private var session = 0

    /** A private copy of the installed app file, so it can be handed out as a normal file. */
    private fun apkCopy(context: Context): File {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, "MegaLAN.apk")
        val source = File(context.applicationInfo.sourceDir)
        if (!out.exists() || out.length() != source.length()) source.copyTo(out, overwrite = true)
        return out
    }

    fun apkUri(context: Context): Uri = FileProvider.getUriForFile(context, context.packageName + ".share", apkCopy(context))

    /** Opens the Android share sheet with the app file (Bluetooth, Nearby Share, messaging apps...). */
    fun shareFile(context: Context) {
        val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, apkUri(context))
            .putExtra(Intent.EXTRA_TEXT, "MegaLAN: chat, files and calls on your local network. Open the file to install it.")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share MegaLAN").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Sends the app to a connected contact through MegaLAN's own file transfer. */
    fun sendTo(context: Context, peer: String) { LanService.node?.transfers?.send(peer, listOf(apkUri(context)), false) }

    // ---- download page for a phone nearby

    private fun addresses(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { n -> n.isUp && !n.isLoopback && listOf("rmnet", "ccmni", "tun", "ppp", "dummy").none { n.name.startsWith(it) } }
            .flatMap { n -> n.inetAddresses.toList().filter { it is Inet4Address && it.isSiteLocalAddress }.map { n.name to it.hostAddress!! } }
    }.getOrDefault(emptyList())

    private fun wifiLike(name: String) = name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")

    fun start(context: Context, sameWifi: Boolean) {
        if (running) return
        val app = context.applicationContext
        val file = runCatching { apkCopy(app) }.getOrNull() ?: run { status = "Couldn't read the app file"; return }
        downloads = 0; wifiQr = null; url = null; ssid = ""; pass = ""
        running = true; status = "Starting…"
        val s = ++session
        fun useWifi() {
            if (!running || s != session || url != null) return
            val ip = addresses().minByOrNull { if (wifiLike(it.first)) 0 else 1 }?.second
            if (ip != null) serve(app, s, file, "", "", ip)
            else { stop(); status = "Couldn't open a Wi-Fi network. Turn Wi-Fi on, or turn on your hotspot, then try again" }
        }
        if (sameWifi) { useWifi(); return }
        val before = addresses().map { it.second }.toSet()
        try {
            app.getSystemService(WifiManager::class.java).startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                @Suppress("DEPRECATION")
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    if (!running || s != session || url != null) { r.close(); return }
                    hotspot = r
                    val name: String; val key: String
                    if (Build.VERSION.SDK_INT >= 30) { name = r.softApConfiguration.ssid ?: ""; key = r.softApConfiguration.passphrase ?: "" }
                    else { name = r.wifiConfiguration?.SSID ?: ""; key = r.wifiConfiguration?.preSharedKey ?: "" }
                    main.postDelayed({
                        val ip = addresses().firstOrNull { it.second !in before }?.second ?: addresses().firstOrNull { wifiLike(it.first) }?.second
                        if (ip != null && running && s == session) serve(app, s, file, name, key, ip) else useWifi()
                    }, 1500)
                }
                override fun onFailed(reason: Int) { useWifi() }
            }, main)
        } catch (_: Exception) { useWifi() }
    }

    fun stop() {
        if (!running) return
        running = false; session++; wifiQr = null; url = null; status = ""
        runCatching { server?.close() }; server = null
        runCatching { hotspot?.close() }; hotspot = null
    }

    private fun serve(app: Context, s: Int, file: File, name: String, key: String, ip: String) {
        if (!running || s != session || url != null) return
        val ss = runCatching { ServerSocket(8080) }.getOrNull() ?: runCatching { ServerSocket(0) }.getOrNull() ?: run { stop(); status = "Couldn't start sharing"; return }
        server = ss
        val token = UUID.randomUUID().toString().take(4)
        fun esc(t: String) = t.replace(Regex("([\\\\;,:\"])"), "\\\\$1")
        ssid = name; pass = key
        wifiQr = if (name.isEmpty()) null else "WIFI:T:WPA;S:${esc(name)};P:${esc(key)};;"
        url = "http://$ip:${ss.localPort}/$token"
        status = "Ready. Keep this screen on until they finish"
        thread(isDaemon = true, name = "apk-share") {
            while (!ss.isClosed) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handle(c, token, file) }
            }
        }
    }

    private fun handle(c: Socket, token: String, file: File) {
        c.use {
            runCatching {
                c.soTimeout = 30_000
                val r = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.ISO_8859_1))
                val first = (r.readLine() ?: return).split(' ')
                var from = 0L
                while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("Range:", true)) from = l.substringAfter("bytes=", "").substringBefore('-').toLongOrNull() ?: 0L }
                val out = c.getOutputStream()
                val path = first.getOrElse(1) { "" }.substringBefore('?').trim('/').split('/')
                val head = first[0] == "HEAD"
                fun reply(code: String, type: String, len: Long, extra: String = "") =
                    out.write("HTTP/1.1 $code\r\nContent-Type: $type\r\nContent-Length: $len\r\nConnection: close\r\n$extra\r\n".toByteArray())
                when {
                    path.size == 1 && path[0] == token -> { val b = page(token, file.length()).toByteArray(); reply("200 OK", "text/html; charset=utf-8", b.size.toLong()); if (!head) out.write(b) }
                    path.size == 2 && path[0] == token && path[1] == "0" -> {
                        val start = if (from in 1 until file.length()) from else 0L
                        val dispo = "Content-Disposition: attachment; filename=\"MegaLAN.apk\"\r\nAccept-Ranges: bytes\r\n" +
                            (if (start > 0) "Content-Range: bytes $start-${file.length() - 1}/${file.length()}\r\n" else "")
                        reply(if (start > 0) "206 Partial Content" else "200 OK", "application/vnd.android.package-archive", file.length() - start, dispo)
                        if (!head) {
                            file.inputStream().use { i -> var skip = start; while (skip > 0) { val n = i.skip(skip); if (n <= 0) break; skip -= n }; i.copyTo(out, 1 shl 17) }
                            main.post { downloads++ }
                        }
                    }
                    else -> reply("404 Not Found", "text/plain", 0)
                }
                out.flush()
            }
        }
    }

    private fun page(token: String, size: Long): String =
        "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\"><title>MegaLAN</title>" +
            "<style>body{font-family:sans-serif;margin:20px;background:#0F1318;color:#E8EBF0}h2{margin:0 0 4px}p{color:#9AA3B2}" +
            "a{display:block;border:1px solid #262D38;background:#171C24;border-radius:14px;padding:16px;margin:14px 0;text-decoration:none;color:inherit}" +
            "span{display:block;color:#3B82F6;margin-top:6px}</style><h2>MegaLAN</h2><p>Chat, files and calls on your local network.</p>" +
            "<a href=\"/$token/0\" download><b>MegaLAN.apk</b><span>${"%.1f".format(size / 1048576.0)} MB · Download</span></a>" +
            "<p>To install: open the downloaded file and allow installs from this browser when your phone asks.</p>"

    fun qr(text: String): ImageBitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600)
        val b = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        for (x in 0 until 600) for (y in 0 until 600) b.setPixel(x, y, if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        return b.asImageBitmap()
    }
}
