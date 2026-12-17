package com.oms.browser.settings

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** WebChromeClient gives us the top-level WebView, not the origin of a requesting iframe. */
internal fun siteOrigin(url: String): String? = url.toHttpUrlOrNull()?.newBuilder()
    ?.username("")?.password("")?.encodedPath("/")?.query(null)?.fragment(null)
    ?.build()?.toString()?.removeSuffix("/")

internal enum class SitePermission(val key: String) {
    NEW_WINDOW("blocked_new_windows"),
    FILE_PICKER("blocked_file_pickers"),
    AUTO_DARK("blocked_auto_dark")
}

internal class SitePermissions(private val prefs: SharedPreferences? = null) {
    private var blocked by mutableStateOf(SitePermission.entries.associateWith {
        prefs?.getStringSet(it.key, emptySet()).orEmpty().toSet()
    })

    val origins: Set<String> get() = blocked.values.flatten().toSet()

    fun allows(url: String, permission: SitePermission) =
        siteOrigin(url) !in blocked.getValue(permission)

    fun setAllowed(url: String, permission: SitePermission, allowed: Boolean) {
        val origin = siteOrigin(url) ?: return
        val current = blocked.getValue(permission)
        val updated = if (allowed) current - origin else current + origin
        if (current == updated) return
        blocked = blocked + (permission to updated)
        prefs?.edit()?.putStringSet(permission.key, updated)?.apply()
    }

    fun reset(origin: String) {
        SitePermission.entries.forEach { setAllowed(origin, it, true) }
    }
}
