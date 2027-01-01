package com.megalan.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Sends installed apps to a phone in a chat, and installs the ones that arrive. They travel like any other file, so they show up in the chat and in Files.
 *
 * Many apps are installed in several parts (a base plus pieces for the processor, screen and language), and the base alone will not install.
 * An app in one part is sent as "Name.apk". One in several parts is sent as "Name.apks": a plain zip with every part, info.json and icon.png.
 * Android's own installer cannot open that, so [install] hands the parts to it together.
 */
object AppShare {
    class App(val pkg: String, val label: String, val version: String, val code: Long, val system: Boolean, val files: List<File>) { val size = files.sumOf { it.length() } }

    fun isApp(name: String) = name.endsWith(".apk", true) || name.endsWith(".apks", true)

    /** Installed apps, apps from the store and sideloaded ones first. Slow: never call on the main thread. */
    fun installed(c: Context): List<App> {
        val pm = c.packageManager
        @Suppress("DEPRECATION")
        return pm.getInstalledPackages(0).mapNotNull { p ->
            val a = p.applicationInfo ?: return@mapNotNull null
            if (p.packageName == c.packageName) return@mapNotNull null
            val files = (listOf(a.sourceDir) + (a.splitSourceDirs?.toList() ?: emptyList())).filterNotNull().map { File(it) }
            if (files.isEmpty() || files.any { !it.canRead() }) return@mapNotNull null
            App(p.packageName, a.loadLabel(pm).toString().trim().ifEmpty { p.packageName }, p.versionName.orEmpty(), PackageInfoCompat.getLongVersionCode(p), a.flags and ApplicationInfo.FLAG_SYSTEM != 0, files)
        }.sortedWith(compareBy<App> { it.system }.thenBy { it.label.lowercase() })
    }

    fun icon(c: Context, pkg: String): androidx.compose.ui.graphics.ImageBitmap? =
        runCatching { c.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()

    private fun dir(c: Context) = File(c.cacheDir, "share/apps").apply { mkdirs() }

    private fun safe(label: String) = label.filter { it.isLetterOrDigit() || it in " ._-" }.trim().take(60).ifEmpty { "app" }

    /** Copies an app into something the transfer can read, and returns it. Slow: call off the main thread. */
    fun prepare(c: Context, a: App): Uri? = runCatching {
        val d = dir(c)
        d.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
        val base = safe(a.label)
        val out = if (a.files.size == 1) File(d, "$base.apk").also { a.files[0].inputStream().use { i -> it.outputStream().use { o -> i.copyTo(o, 1 shl 18) } } }
        else bundle(c, a, File(d, "$base.apks"))
        FileProvider.getUriForFile(c, c.packageName + ".share", out)
    }.getOrNull()

    private fun bundle(c: Context, a: App, f: File): File {
        ZipOutputStream(f.outputStream().buffered(1 shl 18)).use { z ->
            z.setLevel(0)                                       // APKs are compressed already
            fun put(name: String, write: () -> Unit) { z.putNextEntry(ZipEntry(name)); write(); z.closeEntry() }
            put("info.json") { z.write(JSONObject().put("package", a.pkg).put("label", a.label).put("version", a.version).put("versionCode", a.code).toString().toByteArray()) }
            runCatching {
                val png = ByteArrayOutputStream().also { c.packageManager.getApplicationIcon(a.pkg).toBitmap(144, 144).compress(Bitmap.CompressFormat.PNG, 100, it) }
                put("icon.png") { z.write(png.toByteArray()) }
            }
            a.files.forEachIndexed { i, x -> put(if (i == 0) "base.apk" else "$i-${x.name}") { x.inputStream().use { it.copyTo(z, 1 shl 18) } } }
        }
        return f
    }

    // ---- installing what arrived
    private const val ACTION = "com.megalan.android.APP_INSTALL"
    private var receiverReady = false

    private fun ready(c: Context) {
        if (receiverReady) return
        receiverReady = true
        val app = c.applicationContext
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) {
                when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> @Suppress("DEPRECATION") (i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                    PackageInstaller.STATUS_SUCCESS -> Toast.makeText(ctx, "App installed", Toast.LENGTH_SHORT).show()
                    PackageInstaller.STATUS_FAILURE_ABORTED -> {}
                    else -> Toast.makeText(ctx, i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Could not install the app", Toast.LENGTH_LONG).show()
                }
            }
        }, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Installs a received .apk or .apks. [file] is a copy in our own cache. Slow for .apks: call off the main thread. */
    fun install(c: Context, source: Uri, name: String) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(c, "Allow MegaLAN to install apps, then tap Install again", Toast.LENGTH_LONG).show()
            runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        Thread {
            runCatching {
                val d = File(c.cacheDir, "share/install").apply { mkdirs() }
                d.listFiles()?.forEach { it.delete() }
                val copy = File(d, if (name.endsWith(".apks", true)) "app.apks" else "app.apk")
                c.contentResolver.openInputStream(source)!!.use { i -> copy.outputStream().use { o -> i.copyTo(o, 1 shl 18) } }
                if (copy.name.endsWith(".apk")) {
                    val u = FileProvider.getUriForFile(c, c.packageName + ".share", copy)
                    c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                } else installParts(c, copy)
            }.onFailure { android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(c, "Could not open that app file", Toast.LENGTH_LONG).show() } }
        }.start()
    }

    private fun installParts(c: Context, bundle: File) {
        ready(c)
        val installer = c.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        installer.openSession(id).use { s ->
            ZipFile(bundle).use { z ->
                val parts = z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", true) && '/' !in it.name }.take(60).toList()
                if (parts.isEmpty()) throw IllegalStateException("no parts")
                parts.forEachIndexed { n, e ->
                    s.openWrite("part$n.apk", 0, e.size).use { out -> z.getInputStream(e).use { it.copyTo(out, 1 shl 18) }; s.fsync(out) }     // our own file names: nothing from the zip is trusted
                }
            }
            val pi = PendingIntent.getBroadcast(c, id, Intent(ACTION).setPackage(c.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pi.intentSender)
        }
    }
}
