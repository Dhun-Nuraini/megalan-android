package com.megalan.android

/** Name-based warning for received files. MegaLAN never looks inside a file, so this only catches types that can run code. */
object Risk {
    private val RISKY = setOf(".exe", ".bat", ".cmd", ".com", ".msi", ".scr", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh", ".lnk", ".jar", ".reg", ".hta", ".cpl", ".dll", ".appx", ".msix", ".pif", ".gadget", ".inf",
        ".apk", ".apks", ".xapk", ".aab", ".sh", ".php", ".phtml", ".py", ".pyw", ".pl", ".rb", ".iso", ".img", ".vhd", ".vhdx", ".dmg", ".pkg", ".deb", ".rpm", ".app", ".command",
        ".docm", ".xlsm", ".pptm", ".dotm", ".xlam", ".ppam", ".slk", ".chm", ".one")
    private val DOUBLE = setOf(".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".jpg", ".jpeg", ".png", ".gif", ".mp3", ".mp4", ".zip", ".rar")
    private const val BIDI = "\u202e\u202d\u202b\u202a\u2066\u2067\u2068\u2069"

    private fun ext(s: String): String { val i = s.lastIndexOf('.'); return if (i <= 0) "" else s.substring(i) }

    fun reason(name: String): String? {
        val n = name.lowercase()
        if (n.any { it in BIDI }) return "The file name contains hidden direction characters, used to make a program look like a picture or document"
        val e = ext(n)
        if (e !in RISKY) return null
        val inner = ext(n.substring(0, n.length - e.length))
        return when {
            inner in DOUBLE -> "It pretends to be a ${inner.drop(1).uppercase()} file but is really a ${e.drop(1).uppercase()} file"
            e in setOf(".apk", ".apks", ".xapk", ".aab") -> "An Android app can access your phone once installed"
            e in setOf(".php", ".phtml", ".sh", ".py", ".pyw", ".pl", ".rb") -> "A script file runs commands when it is run by a server or interpreter"
            e in setOf(".docm", ".xlsm", ".pptm", ".dotm", ".xlam", ".ppam") -> "An Office file with macros can run programs when macros are enabled"
            else -> "This type of file can run programs"
        }
    }
}
