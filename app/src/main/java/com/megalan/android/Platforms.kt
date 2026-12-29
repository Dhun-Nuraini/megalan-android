package com.megalan.android

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What kind of device each contact uses ("android" or "pc"), learned from the profile they send over the authenticated
 * connection and remembered across restarts. [tcpVoice] says the other phone can carry a call's voice on the open connection.
 */
object Platforms {
    private const val PREFS = "plat"
    val map = MutableStateFlow<Map<String, String>>(emptyMap())
    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        map.value = p.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
    }

    fun of(id: String): String? = map.value[id]?.takeIf { it == "android" || it == "pc" }

    fun tcpVoice(id: String): Boolean = map.value["$id#v"] == "1"

    /** Updates what is known about a contact; a profile without a platform (an older app) changes nothing. */
    @Synchronized fun set(id: String, platform: String?, tcpVoice: Boolean) {
        if (platform != "android" && platform != "pc") return
        val edit = prefs?.edit() ?: return
        edit.putString(id, platform).putString("$id#v", if (tcpVoice) "1" else "0").apply()
        map.value = map.value + (id to platform) + ("$id#v" to if (tcpVoice) "1" else "0")
    }

    fun label(id: String): String? = when (of(id)) { "android" -> "Android phone"; "pc" -> "Windows PC"; else -> null }
}
