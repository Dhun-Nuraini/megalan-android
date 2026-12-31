package com.megalan.android

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Web links in chat messages (port of messaging/links.py): which parts of a message are links, whether they look like a trick, and what may be opened.
 *  Only http and https addresses count. Nothing is looked up on the internet: the checks work on the address alone. */
object Links {
    const val MAX_URL = 2000
    private const val MAX_PER_MESSAGE = 20
    private const val MAX_TRUSTED = 100
    private val CAND = Regex("(?i)(?<![\\w/@.-])(?:https?://|www\\.)[^\\s<>\"'`\\u0000-\\u001f\\u007f]+")
    private const val TRAIL = ".,;:!?'\"*_~"
    private val PAIRS = mapOf(')' to '(', ']' to '[', '}' to '{')
    private val CTRL = Regex("[\\u0000-\\u0020\\u007f-\\u009f\\\\]")

    class Link(val start: Int, val end: Int, val text: String, val url: String)
    class Assessment(val url: String, val host: String, val asciiHost: String, val suspicious: List<String>, val notes: List<String>)

    /** Removes the invisible direction-changing characters people use to make text read differently from what it is. */
    fun clean(text: String) = text.filter { c -> c.code !in 0x200B..0x200F && c.code !in 0x202A..0x202E && c.code !in 0x2060..0x2069 && c.code != 0xFEFF }

    private fun trim(u: String): String {
        val count = HashMap<Char, Int>().apply { for (c in "()[]{}") put(c, u.count { it == c }) }
        var end = u.length
        while (end > 0) {
            val c = u[end - 1]
            if (c in TRAIL) end--
            else if (c in PAIRS && count.getValue(c) > count.getValue(PAIRS.getValue(c))) { count[c] = count.getValue(c) - 1; end-- }
            else break
        }
        return u.substring(0, end)
    }

    /** The address to open, or null if it is not an acceptable web address. */
    fun normalize(url: String): String? {
        if (url.isEmpty() || url.length > MAX_URL || CTRL.containsMatchIn(url)) return null
        val u = if (url.startsWith("www.", true)) "https://$url" else url
        val uri = try { java.net.URI(u) } catch (e: Exception) { return null }
        val host = uri.host ?: return null
        if (uri.scheme?.lowercase() !in listOf("http", "https") || '%' in host) return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        if (host.startsWith(".") || ".." in host) return null
        if ('.' !in host && ':' !in host && !url.startsWith("http", true)) return null
        return u
    }

    fun find(text: String): List<Link> {
        val out = ArrayList<Link>()
        for (m in CAND.findAll(text)) {
            if (m.value.length > MAX_URL + 100) continue
            val raw = trim(m.value)
            val url = normalize(raw) ?: continue
            out.add(Link(m.range.first, m.range.first + raw.length, raw, url))
            if (out.size >= MAX_PER_MESSAGE) break
        }
        return out
    }

    // ---- phishing hints
    private val SHORTENERS = setOf("bit.ly", "tinyurl.com", "t.co", "goo.gl", "ow.ly", "is.gd", "buff.ly", "rebrand.ly", "cutt.ly", "shorturl.at", "tiny.cc", "rb.gy", "t.ly", "s.id")
    private val BRANDS = mapOf("paypal" to "paypal.com", "google" to "google.com", "gmail" to "gmail.com", "facebook" to "facebook.com", "instagram" to "instagram.com",
        "whatsapp" to "whatsapp.com", "microsoft" to "microsoft.com", "office365" to "office.com", "outlook" to "outlook.com", "apple" to "apple.com", "icloud" to "icloud.com",
        "amazon" to "amazon.com", "netflix" to "netflix.com", "github" to "github.com", "dropbox" to "dropbox.com", "twitter" to "twitter.com", "linkedin" to "linkedin.com",
        "telegram" to "telegram.org", "binance" to "binance.com", "coinbase" to "coinbase.com", "paystack" to "paystack.com", "flutterwave" to "flutterwave.com",
        "opay" to "opayweb.com", "gtbank" to "gtbank.com", "zenithbank" to "zenithbank.com", "firstbank" to "firstbanknigeria.com", "accessbank" to "accessbankplc.com", "uba" to "ubagroup.com")
    private val RISKY_TLDS = setOf("zip", "mov", "tk", "ml", "ga", "cf", "gq", "top", "xyz", "click", "country", "kim", "work", "loan", "icu", "cyou", "rest")
    private val SLD2 = setOf("co", "com", "org", "net", "gov", "edu", "ac")
    private val BAIT = Regex("(login|log-in|signin|sign-in|verify|secure|account|update|wallet|password|confirm|bonus|giveaway|prize|claim)", RegexOption.IGNORE_CASE)
    private fun leet(s: String) = s.map { when (it) { '0' -> 'o'; '1' -> 'l'; '3' -> 'e'; '4' -> 'a'; '5' -> 's'; '7' -> 't'; '8' -> 'b'; '$' -> 's'; else -> it } }.joinToString("")

    private fun registrable(host: String): String {
        val p = host.split(".")
        return if (p.size >= 3 && p[p.size - 2] in SLD2 && p.last().length == 2) p.takeLast(3).joinToString(".") else p.takeLast(2).joinToString(".")
    }

    fun assess(url: String): Assessment? {
        val n = normalize(url) ?: return null
        val uri = java.net.URI(n)
        val host = uri.host.lowercase()
        val bad = ArrayList<String>(); val notes = ArrayList<String>()
        var ascii = host
        if (uri.userInfo != null || '@' in (uri.rawAuthority ?: "")) bad.add("It has a name or '@' in front of the real site, a common way to disguise where a link goes")
        if (host.any { it.code > 127 }) {
            ascii = runCatching { java.net.IDN.toASCII(host) }.getOrDefault(host)
            bad.add("The site name uses letters from other alphabets that can look like ordinary ones")
        } else if (host.split(".").any { it.startsWith("xn--") }) bad.add("The site name is written in a way that can hide look-alike letters (xn--)")
        val isIp = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host) || ':' in host
        if (!isIp) extra(host, bad, notes)
        if (isIp) notes.add("The address is a number, not a site name")
        if (uri.scheme.equals("http", true)) notes.add("The connection is not encrypted (http)")
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) notes.add("It uses an unusual port (${uri.port})")
        return Assessment(n, host, ascii, bad, notes)
    }

    private fun extra(host: String, bad: MutableList<String>, notes: MutableList<String>) {
        val reg = registrable(host); val label = reg.substringBefore('.'); val tld = reg.substringAfterLast('.')
        if (reg in SHORTENERS) notes.add("This is a shortened link: you cannot see where it really goes")
        val known = label in BRANDS || reg in BRANDS.values
        if (!known) for ((brand, real) in BRANDS) {
            if (reg == real || reg.endsWith(".$real")) break
            val words = (if (host.any { it.code > 127 } || label.any { it.isDigit() }) leet(host) else host).split('.', '-')
            val spelled = leet(label); val squashed = leet(host).filter { it in 'a'..'z' }
            if (brand in words || spelled == brand || (brand in squashed && brand in host.replace("-", "")) || (brand in spelled && spelled.length <= brand.length + 8)) {
                bad.add("The address mentions ${brand.replaceFirstChar { it.uppercase() }} but it is not $real"); break
            }
        }
        if (tld in RISKY_TLDS) notes.add("Addresses ending in .$tld are often used for scams")
        if (host.count { it == '.' } >= 4) notes.add("The address has many parts before the main site name")
        if (BAIT.containsMatchIn(host) && bad.isEmpty() && !known) notes.add("The address uses words such as login, verify or secure, common in phishing")
    }

    // ---- sites the person chose to always open
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun trusted(c: Context): Set<String> = prefs(c).getString("links_trusted", "").orEmpty().split('\n').filter { it.isNotBlank() }.take(MAX_TRUSTED).toSet()
    fun trust(c: Context, host: String) { prefs(c).edit().putString("links_trusted", (trusted(c) + host).take(MAX_TRUSTED).joinToString("\n")).apply() }
    fun forget(c: Context, host: String) { prefs(c).edit().putString("links_trusted", (trusted(c) - host).joinToString("\n")).apply() }

    fun mayOpenDirectly(c: Context, a: Assessment) = a.suspicious.isEmpty() && a.asciiHost in trusted(c)

    fun open(c: Context, url: String) {
        val safe = normalize(url) ?: return
        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { android.widget.Toast.makeText(c, "No app can open this link", android.widget.Toast.LENGTH_SHORT).show() }
    }
}

/** Where a tapped link goes: straight to the browser for a site the person trusts, otherwise through a confirmation that shows the real address. */
object LinkOpener {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<Links.Assessment?>(null)
    fun request(c: Context, url: String) {
        val a = Links.assess(url) ?: return
        if (Links.mayOpenDirectly(c, a)) Links.open(c, a.url) else pending.value = a
    }
}
