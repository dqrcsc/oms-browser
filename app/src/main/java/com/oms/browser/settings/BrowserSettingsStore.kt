package com.oms.browser.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.ai.SearchEngineTarget

/**
 * First-class user preferences store for browsing, search defaults, ad filtering,
 * and zero-disruption ambient capture (`文章 / 论文 / 视频`).
 */
class BrowserSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("oms_browser_user_settings_v1", Context.MODE_PRIVATE)

    private val regularSites = SitePermissions(prefs)
    private var privateSites = SitePermissions()

    internal fun sitePermissions(incognito: Boolean) = if (incognito) privateSites else regularSites

    internal fun endPrivateSession() {
        privateSites = SitePermissions()
    }

    var defaultSearchEngine by mutableStateOf(loadEngine())
        private set

    var readerSize by mutableIntStateOf(prefs.getInt("reader_size", 17).coerceIn(14, 26))
        private set
    var readerSpacing by mutableIntStateOf(prefs.getInt("reader_spacing", 170).coerceIn(135, 210))
        private set

    fun updateReaderStyle(size: Int, spacing: Int) {
        readerSize = size.coerceIn(14, 26)
        readerSpacing = spacing.coerceIn(135, 210)
        prefs.edit().putInt("reader_size", readerSize).putInt("reader_spacing", readerSpacing).apply()
    }

    var webTextZoom by mutableIntStateOf(prefs.getInt("web_text_zoom", 100).coerceIn(85, 150))
        private set

    fun updateWebTextZoom(percent: Int) {
        webTextZoom = percent.coerceIn(85, 150)
        prefs.edit().putInt("web_text_zoom", webTextZoom).apply()
    }

    var webAutoDarkEnabled by mutableStateOf(prefs.getBoolean("web_auto_dark_enabled", true))
        private set

    fun updateWebAutoDarkEnabled(enabled: Boolean) {
        webAutoDarkEnabled = enabled
        prefs.edit().putBoolean("web_auto_dark_enabled", enabled).apply()
    }

    var adBlockEnabled by mutableStateOf(prefs.getBoolean("ad_block_enabled", true))
        private set

    var ambientCaptureEnabled by mutableStateOf(prefs.getBoolean("ambient_capture_enabled", true))
        private set

    var ambientDwellSeconds by mutableIntStateOf(prefs.getInt("ambient_dwell_sec", 25))
        private set

    var ambientVideoCaptureEnabled by mutableStateOf(prefs.getBoolean("ambient_video_enabled", true))
        private set

    var ambientAiPreDigestEnabled by mutableStateOf(prefs.getBoolean("ambient_ai_predigest", true))
        private set

    private fun loadEngine(): SearchEngineTarget {
        val raw = prefs.getString("default_search_engine", SearchEngineTarget.AUTO_AI.name).orEmpty()
        return runCatching { SearchEngineTarget.valueOf(raw) }.getOrDefault(SearchEngineTarget.AUTO_AI)
    }

    fun updateDefaultSearchEngine(engine: SearchEngineTarget) {
        defaultSearchEngine = engine
        prefs.edit().putString("default_search_engine", engine.name).apply()
    }

    fun updateAdBlockEnabled(enabled: Boolean) {
        adBlockEnabled = enabled
        prefs.edit().putBoolean("ad_block_enabled", enabled).apply()
    }

    fun updateAmbientCaptureEnabled(enabled: Boolean) {
        ambientCaptureEnabled = enabled
        prefs.edit().putBoolean("ambient_capture_enabled", enabled).apply()
    }

    fun updateAmbientDwellSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(10, 120)
        ambientDwellSeconds = clamped
        prefs.edit().putInt("ambient_dwell_sec", clamped).apply()
    }

    fun updateAmbientVideoCaptureEnabled(enabled: Boolean) {
        ambientVideoCaptureEnabled = enabled
        prefs.edit().putBoolean("ambient_video_enabled", enabled).apply()
    }

    fun updateAmbientAiPreDigestEnabled(enabled: Boolean) {
        ambientAiPreDigestEnabled = enabled
        prefs.edit().putBoolean("ambient_ai_predigest", enabled).apply()
    }
}
