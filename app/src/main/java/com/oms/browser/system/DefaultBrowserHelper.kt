package com.oms.browser.system

import android.app.SearchManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Helper for checking Default Browser status (`RoleManager.ROLE_BROWSER`), launching one-tap
 * native system role acquisition, falling back to Default Apps settings when Xiaomi HyperOS / MIUI
 * silently suppresses the role dialog, and extracting incoming `ACTION_WEB_SEARCH` queries.
 */
object DefaultBrowserHelper {
    private const val PREFS_NAME = "oms_default_browser_prefs"
    private const val KEY_HOME_BANNER_DISMISSED = "home_banner_dismissed_v1"
    private const val PROBE_URL = "https://www.example.com"

    /**
     * Checks whether `com.oms.browser` currently holds the system Default Browser role.
     */
    fun isDefaultBrowser(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = runCatching { context.getSystemService(RoleManager::class.java) }.getOrNull()
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                return true
            }
        }
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse(PROBE_URL)).addCategory(Intent.CATEGORY_BROWSABLE)
        val resolved = runCatching {
            context.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        return resolved?.activityInfo?.packageName == context.packageName
    }

    /**
     * Creates the Android 10+ native `RoleManager.ROLE_BROWSER` request intent if available.
     */
    fun createRoleRequestIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = runCatching { context.getSystemService(RoleManager::class.java) }.getOrNull()
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && !rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                return runCatching { rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER) }.getOrNull()
            }
        }
        return null
    }

    /**
     * Fallback intent opening the system "Default apps" settings page (reliable on Xiaomi HyperOS / MIUI).
     */
    fun createDefaultAppsSettingsIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Opens system Default Apps settings safely, with fallback to Application Details if a custom ROM
     * removes `ACTION_MANAGE_DEFAULT_APPS_SETTINGS`.
     */
    fun openDefaultAppsSettingsFallback(context: Context) {
        runCatching {
            context.startActivity(createDefaultAppsSettingsIntent())
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    /**
     * On some Xiaomi HyperOS / MIUI builds, `RoleManager` role request returns `RESULT_CANCELED`
     * instantaneously (`< 320ms`) without displaying a dialog. In that case we automatically route
     * the user straight to the Default Apps settings page.
     */
    fun shouldFallbackToSystemDefaultSettings(elapsedMs: Long, isNowDefault: Boolean): Boolean {
        return !isNowDefault && elapsedMs in 0L..320L
    }

    fun isHomePromptDismissed(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_HOME_BANNER_DISMISSED, false)
    }

    fun setHomePromptDismissed(context: Context, dismissed: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HOME_BANNER_DISMISSED, dismissed)
            .apply()
    }

    // Share text often wraps a URL in punctuation, including Chinese quotation marks.
    private val sharedUrl = Regex("""https?://[^\s\p{Z}<>"“”‘’《》「」【】]+""", RegexOption.IGNORE_CASE)

    fun extractSharedUrl(text: String): String? {
        for (match in sharedUrl.findAll(text)) {
            var url = match.value
            val inSentence = match.range.first > 0 || match.range.last < text.lastIndex
            val prosePunctuation = "、，。；！？"
            val closingQuote = when (text.getOrNull(match.range.first - 1)) {
                '《' -> '》'
                '“' -> '”'
                '「' -> '」'
                '【' -> '】'
                '<' -> '>'
                '"' -> '"'
                else -> null
            }
            val quoted = closingQuote != null && text.getOrNull(match.range.last + 1) == closingQuote
            if (!quoted) {
                if (inSentence) {
                    val end = url.indexOfAny(prosePunctuation.toCharArray())
                    if (end >= 0) url = url.substring(0, end)
                    url = url.trimEnd('.', ',', ';', '!', ':')
                } else {
                    url = url.trimEnd { it in prosePunctuation }
                }
                for ((open, close) in listOf('(' to ')', '（' to '）', '[' to ']')) {
                    val unmatched = url.count { it == close } - url.count { it == open }
                    url = url.dropLast(minOf(unmatched.coerceAtLeast(0), url.takeLastWhile { it == close }.length))
                }
            }
            if (!android.net.Uri.parse(url).host.isNullOrBlank()) return url
        }
        return null
    }

    /**
     * Extracts search query or URL from `ACTION_WEB_SEARCH` or `ACTION_SEND` intents.
     */
    fun extractWebSearchQuery(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_WEB_SEARCH -> {
                intent.getStringExtra(SearchManager.QUERY)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
            }
            else -> null
        }
    }
}
