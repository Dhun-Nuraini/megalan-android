package com.megalan.android.core

/** Port of transfers/path_validation.py and the manifest rules in chunk_protocol.py. */
class Entry(val path: String, val size: Long, val hash: ByteArray) { val isDir get() = size == -1L }

object Manifest {
    const val CHUNK = 128 * 1024
    const val WINDOW = 4L * 1024 * 1024
    const val PAGE = 200
    const val MAX_ENTRIES = 4000   // one stored list must stay within the codec's 4096-item limit
    val ZERO = ByteArray(32)

    private val BAD = Regex("[<>\"|?*\\x00-\\x1f\\x7f]")
    private val INVISIBLE = Regex("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2064\\u2066-\\u2069\\ufeff\\u00ad\\u061c\\u180e]")
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }

    fun sanitize(name: String): String {
        var n = name.replace(INVISIBLE, "").replace(BAD, "_").replace('/', '_').replace('\\', '_').replace(':', '_')
        n = n.trim(' ').trimEnd(' ', '.')
        if (n == "" || n == "." || n == "..") n = "file"
        if (n.substringBefore('.').uppercase() in RESERVED) n = "_$n"
        if (n.length > 120) {
            val dot = n.lastIndexOf('.')
            val ext = if (dot > 0) n.substring(dot) else ""
            n = if (ext.length < 20) n.take(120 - ext.length) + ext else n.take(120)
        }
        return n
    }

    fun components(path: String): List<String> {
        if (path.isEmpty() || path.length > 240 || path.startsWith("/") ||
            path.any { it == '\\' || it == ':' || it.code < 32 || it.code == 127 }) throw ProtocolError("unsafe path")
        val parts = path.split("/")
        if (parts.size > 32 || parts.any { it == "" || it == "." || it == ".." }) throw ProtocolError("unsafe path")
        return parts
    }

    fun pages(n: Int) = (n + PAGE - 1) / PAGE

    fun wire(e: Entry): Map<String, Any?> = mapOf("p" to e.path, "s" to e.size, "h" to e.hash)

    fun parse(raw: Any?): Entry {
        val m = raw as? Map<*, *> ?: throw ProtocolError("malformed manifest entry")
        if (m.keys != setOf("p", "s", "h")) throw ProtocolError("malformed manifest entry")
        val p = m["p"] as? String; val s = m["s"] as? Long; val h = m["h"] as? ByteArray
        if (p == null || s == null || h == null || h.size != 32 || s < -1) throw ProtocolError("malformed manifest entry")
        return Entry(p, s, h)
    }

    fun hash(entries: List<Entry>): ByteArray = sha256(
        "MEGALAN/1 manifest".toByteArray(), Codec.encode(entries.map { listOf(it.path, it.size, it.hash) }))

    /** Throws unless the received file list is safe and matches the offer. */
    fun validate(kind: String, entries: List<Entry>, size: Long, files: Long, dirs: Long) {
        val seen = HashSet<String>(); val fileKeys = HashSet<String>()
        var total = 0L; var nf = 0L; var nd = 0L
        val safe = entries.map { e -> components(e.path).map(::sanitize) }
        entries.forEachIndexed { i, e ->
            val key = safe[i].joinToString("/").lowercase()
            if (!seen.add(key)) throw ProtocolError("duplicate names")
            if (e.isDir) nd++ else { nf++; total += e.size; fileKeys.add(key) }
        }
        for (parts in safe) for (i in 1 until parts.size)
            if (parts.take(i).joinToString("/").lowercase() in fileKeys) throw ProtocolError("name conflict")
        if (nf != files || nd != dirs || total != size) throw ProtocolError("totals do not match")
        if (kind == "FILE" && (entries.size != 1 || entries[0].isDir || safe[0].size != 1))
            throw ProtocolError("invalid single file")
    }
}
