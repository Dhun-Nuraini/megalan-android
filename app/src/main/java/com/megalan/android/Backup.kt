package com.megalan.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.megalan.android.core.BackupCrypto
import com.megalan.android.core.BackupError
import com.megalan.android.core.Identity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * An encrypted copy of everything the phone remembers (contacts, chats, groups, settings and this phone's identity) kept in a
 * folder the person chooses, outside the app's own storage, so it survives an uninstall. The folder is written again a little
 * while after anything changes. Restoring asks for the password that was set when the backup was switched on.
 */
object Backup {
    private const val PREFS = "backup"
    private const val FILE_NAME = "MegaLAN-backup.mlbk"
    private val PREFS_FILES = listOf("settings", "folders", "plat")
    private val lock = Any()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).let { it.getString("folder", null) != null && it.getString("pw", null) != null }

    fun folderName(context: Context): String = prefs(context).getString("folder", null)?.let { Uri.parse(it).lastPathSegment?.substringAfter(':') }.orEmpty()

    fun status(context: Context): String = prefs(context).getString("status", "").orEmpty()

    private fun setStatus(context: Context, text: String) { prefs(context).edit().putString("status", text).apply() }

    /** Remembers the folder and the password (the password is sealed with this phone's keystore key). */
    fun configure(context: Context, folder: Uri, password: String) {
        val sealed = android.util.Base64.encodeToString(IdentityStore.seal(password.toByteArray()), android.util.Base64.NO_WRAP)
        prefs(context).edit().putString("folder", folder.toString()).putString("pw", sealed).remove("file").commit()
    }

    fun disable(context: Context) { prefs(context).edit().clear().commit() }

    private fun password(context: Context): String? = runCatching {
        String(IdentityStore.unseal(android.util.Base64.decode(prefs(context).getString("pw", null), android.util.Base64.NO_WRAP)))
    }.getOrNull()

    // ---- writing

    private fun snapshot(context: Context, store: Store): ByteArray {
        // Move what is waiting in the database's journal into the main file so one file is the whole truth.
        runCatching { store.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() } }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, data: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
            add("info.json", JSONObject().put("format", 1).put("db_version", Store.DB_VERSION).put("time", System.currentTimeMillis()).toString().toByteArray())
            add("megalan.db", context.getDatabasePath("megalan.db").readBytes())
            add("identity", IdentityStore.loadOrCreate(context).secret)
            add("prefs.json", dumpPrefs(context).toString().toByteArray())
        }
        return out.toByteArray()
    }

    private fun dumpPrefs(context: Context): JSONArray {
        val out = JSONArray()
        for (file in PREFS_FILES) {
            for ((key, value) in context.getSharedPreferences(file, Context.MODE_PRIVATE).all) {
                val o = JSONObject().put("file", file).put("key", key)
                when (value) {
                    is String -> o.put("t", "s").put("v", value)
                    is Boolean -> o.put("t", "b").put("v", value)
                    is Int -> o.put("t", "i").put("v", value)
                    is Long -> o.put("t", "l").put("v", value)
                    is Float -> o.put("t", "f").put("v", value.toDouble())
                    is Set<*> -> o.put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                    else -> continue
                }
                out.put(o)
            }
        }
        return out
    }

    private fun target(context: Context, tree: Uri): Uri? {
        prefs(context).getString("file", null)?.let { return Uri.parse(it) }
        val resolver = context.contentResolver
        val parentId = DocumentsContract.getTreeDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == FILE_NAME) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, parentId), "application/octet-stream", FILE_NAME)
    }

    /** Writes the backup now. Returns null on success, otherwise a sentence saying what went wrong. Never throws. */
    fun run(context: Context, store: Store): String? = synchronized(lock) {
        val message = try {
            val folder = prefs(context).getString("folder", null)?.let { Uri.parse(it) } ?: return@synchronized "Backup is not set up"
            val pw = password(context) ?: return@synchronized "The backup password cannot be read. Set the backup up again"
            val blob = BackupCrypto.encrypt(snapshot(context, store), pw)
            val file = target(context, folder) ?: return@synchronized "Could not create the backup file in that folder"
            val sink = context.contentResolver.openOutputStream(file, "wt") ?: return@synchronized "Could not write to that folder"
            sink.use { it.write(blob) }
            prefs(context).edit().putString("file", file.toString()).apply()
            null
        } catch (e: Exception) {
            android.util.Log.e("MegaLAN", "Backup failed", e)
            "Backup failed: ${e.message ?: e.javaClass.simpleName}. Choose the folder again if it was moved or deleted"
        }
        setStatus(context, message ?: "Saved " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date()))
        message
    }

    // ---- restoring

    /** Replaces everything on this phone with the backup. Returns null on success (then call [restart]), otherwise the reason it could not. */
    fun restore(context: Context, file: Uri, password: String): String? = synchronized(lock) {
        try {
            val blob = context.contentResolver.openInputStream(file)?.use { it.readBytes() } ?: return@synchronized "Could not open that file"
            val parts = HashMap<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(BackupCrypto.decrypt(blob, password))).use { zip ->
                var total = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val bytes = zip.readBytes()
                    total += bytes.size
                    if (total > 400L * 1024 * 1024) return@synchronized "The backup is too large to restore"
                    parts[entry.name] = bytes
                }
            }
            val db = parts["megalan.db"]; val secret = parts["identity"]; val settings = parts["prefs.json"]
            if (db == null || secret == null || settings == null) return@synchronized "The backup is incomplete"
            val identity = Identity(secret)   // throws if damaged

            // Check the database before anything is replaced.
            val probeFile = File(context.cacheDir, "restore-check.db")
            probeFile.writeBytes(db)
            try {
                val probe = android.database.sqlite.SQLiteDatabase.openDatabase(probeFile.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
                try {
                    if (probe.version > Store.DB_VERSION) return@synchronized "This backup was made by a newer MegaLAN. Install the newest version first"
                    probe.rawQuery("SELECT COUNT(*) FROM contacts", null).use { it.moveToFirst() }
                } finally { probe.close() }
            } finally { probeFile.delete() }

            // Stop everything that uses the database, then swap the files.
            context.stopService(Intent(context, LanService::class.java))
            Thread.sleep(1000)
            runCatching { Store.get(context).close() }
            val path = context.getDatabasePath("megalan.db")
            dropJournals(context)
            path.parentFile?.mkdirs()
            path.writeBytes(db)
            dropJournals(context)
            IdentityStore.save(context, identity)
            loadPrefs(context, JSONArray(String(settings)))
            null
        } catch (e: BackupError) {
            e.message
        } catch (e: Exception) {
            android.util.Log.e("MegaLAN", "Restore failed", e)
            "Restore failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** The database's side files belong to the old data; leftovers must never be replayed onto the restored file. */
    private fun dropJournals(context: Context) {
        val path = context.getDatabasePath("megalan.db").path
        for (suffix in listOf("-wal", "-shm", "-journal")) runCatching { File(path + suffix).delete() }
    }

    private fun loadPrefs(context: Context, items: JSONArray) {
        val editors = PREFS_FILES.associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear() }
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val e = editors[o.getString("file")] ?: continue
            val key = o.getString("key")
            when (o.getString("t")) {
                "s" -> e.putString(key, o.getString("v"))
                "b" -> e.putBoolean(key, o.getBoolean("v"))
                "i" -> e.putInt(key, o.getInt("v"))
                "l" -> e.putLong(key, o.getLong("v"))
                "f" -> e.putFloat(key, o.getDouble("v").toFloat())
                "set" -> e.putStringSet(key, o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
            }
        }
        editors.values.forEach { it.commit() }
    }

    /** Starts MegaLAN again from scratch so it opens the restored files. */
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) context.startActivity(intent)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            dropJournals(context)
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 400)
    }
}
