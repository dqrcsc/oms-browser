package com.oms.browser.ota

import android.content.SharedPreferences
import com.oms.browser.BuildConfig
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Persist only an explicit install request, never a background download or a file path. */
internal class PendingOtaInstall(private val prefs: SharedPreferences) {
    private val key = "pending_install_permission"

    fun exists() = prefs.contains(key)

    // Commit on IO before leaving for Settings. Android may kill the process on grant.
    fun save(meta: OtaReleaseMetadata, now: Long = System.currentTimeMillis()) {
        meta.validate()
        val value = JSONObject()
            .put("requestedAt", now)
            .put("fromVersion", BuildConfig.VERSION_CODE)
            .put("source", meta.source.name)
            .put("versionName", meta.versionName)
            .put("versionCode", meta.versionCode)
            .put("downloadUrl", meta.downloadUrl)
            .put("sha256", meta.sha256)
            .put("sizeBytes", meta.sizeBytes)
        check(prefs.edit().putString(key, value.toString()).commit()) { "无法保存安装请求，请重试" }
    }

    // Consume once even on denial, expiration or malformed metadata. Never replay an old request.
    fun take(now: Long = System.currentTimeMillis()): OtaReleaseMetadata? {
        val raw = prefs.getString(key, null) ?: return null
        check(prefs.edit().remove(key).commit()) { "无法清除安装请求，请重试" }
        return runCatching {
            val value = JSONObject(raw)
            if (value.getInt("fromVersion") != BuildConfig.VERSION_CODE ||
                now - value.getLong("requestedAt") !in 0..TimeUnit.MINUTES.toMillis(10)
            ) return null
            BrowserOtaPolicy.parseManifestJson(raw, OtaSource.valueOf(value.getString("source")))
        }.getOrNull()
    }
}
