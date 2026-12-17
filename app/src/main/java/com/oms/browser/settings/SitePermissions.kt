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

internal enum class SensitiveSitePermission(val key: String, val label: String) {
    CAMERA("camera", "摄像头"),
    MICROPHONE("microphone", "麦克风"),
    GEOLOCATION("geolocation", "位置信息"),
    PROTECTED_MEDIA("protected_media", "受保护媒体播放");

    val allowPrefKey: String get() = "allowed_site_$key"
    val blockPrefKey: String get() = "blocked_site_$key"
}

internal enum class PermissionPolicy(val label: String) {
    ASK("每次询问"),
    ALLOW("始终允许"),
    BLOCK("已禁止")
}

internal class SitePermissions(private val prefs: SharedPreferences? = null) {
    private var blocked by mutableStateOf(SitePermission.entries.associateWith {
        prefs?.getStringSet(it.key, emptySet()).orEmpty().toSet()
    })

    private var sensitiveAllowed by mutableStateOf(SensitiveSitePermission.entries.associateWith {
        prefs?.getStringSet(it.allowPrefKey, emptySet()).orEmpty().toSet()
    })

    private var sensitiveBlocked by mutableStateOf(SensitiveSitePermission.entries.associateWith {
        prefs?.getStringSet(it.blockPrefKey, emptySet()).orEmpty().toSet()
    })

    val origins: Set<String>
        get() = (blocked.values.flatten() +
            sensitiveAllowed.values.flatten() +
            sensitiveBlocked.values.flatten()).toSet()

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

    fun policy(url: String, permission: SensitiveSitePermission): PermissionPolicy {
        val origin = siteOrigin(url) ?: return PermissionPolicy.ASK
        return when {
            origin in sensitiveBlocked.getValue(permission) -> PermissionPolicy.BLOCK
            origin in sensitiveAllowed.getValue(permission) -> PermissionPolicy.ALLOW
            else -> PermissionPolicy.ASK
        }
    }

    fun setPolicy(url: String, permission: SensitiveSitePermission, decision: PermissionPolicy) {
        val origin = siteOrigin(url) ?: return
        val curAllow = sensitiveAllowed.getValue(permission)
        val curBlock = sensitiveBlocked.getValue(permission)
        val nextAllow = if (decision == PermissionPolicy.ALLOW) curAllow + origin else curAllow - origin
        val nextBlock = if (decision == PermissionPolicy.BLOCK) curBlock + origin else curBlock - origin
        if (curAllow == nextAllow && curBlock == nextBlock) return
        sensitiveAllowed = sensitiveAllowed + (permission to nextAllow)
        sensitiveBlocked = sensitiveBlocked + (permission to nextBlock)
        prefs?.edit()
            ?.putStringSet(permission.allowPrefKey, nextAllow)
            ?.putStringSet(permission.blockPrefKey, nextBlock)
            ?.apply()
    }

    fun configuredSensitivePermissions(url: String): List<Pair<SensitiveSitePermission, PermissionPolicy>> {
        return SensitiveSitePermission.entries.mapNotNull { perm ->
            val p = policy(url, perm)
            if (p == PermissionPolicy.ASK) null else perm to p
        }
    }

    fun reset(origin: String) {
        SitePermission.entries.forEach { setAllowed(origin, it, true) }
        SensitiveSitePermission.entries.forEach { setPolicy(origin, it, PermissionPolicy.ASK) }
    }
}
