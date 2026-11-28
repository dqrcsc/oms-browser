package com.oms.browser.page

import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

data class AdFilterRule(
    val ruleId: String,
    val version: String,
    val hostPattern: String,
    val includeSubdomains: Boolean = true,
    val requiredPathPrefix: String? = null,
    val siteScopeHost: String? = null,
    val description: String = ""
)

sealed class RequestFilterVerdict {
    data object AllowToKernel : RequestFilterVerdict()
    data class BlockEmptyResponse(
        val ruleId: String,
        val ruleVersion: String,
        val requestHost: String,
        val reason: String
    ) : RequestFilterVerdict()
}

sealed class NavigationSchemeVerdict {
    data object AllowInBrowser : NavigationSchemeVerdict()
    data class PromptSystemAction(val scheme: String, val rawUrl: String) : NavigationSchemeVerdict()
    data class AllowExternalAppOnce(val scheme: String, val rawUrl: String) : NavigationSchemeVerdict()
    data class BlockAppHijack(
        val scheme: String,
        val appDisplayName: String,
        val rawUrl: String
    ) : NavigationSchemeVerdict()
}

object UaAndUrlSanitizer {
    private val SENSITIVE_QUERY_KEYS = setOf(
        "access_token", "id_token", "refresh_token", "auth_token", "token",
        "code", "ticket", "session_id", "sessionid", "phpsessid",
        "api_key", "apikey", "signature", "sig", "x-amz-signature"
    )

    /**
     * Strips `; wv` and `Version/x.x` from Android WebView default User-Agent so Google OAuth,
     * GitHub, Notion, etc. treat it as standard mobile Chrome instead of blocking embedded WebView login.
     */
    fun sanitizeStandardChromeUserAgent(rawUa: String): String {
        return rawUa
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(Regex("""\bVersion/\d+\.\d+\s*"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }

    /**
     * Strips temporary authentication/session query tokens before sharing URLs or persisting AI snapshots,
     * while preserving safe content locators like `?v=...`, `?id=...`, `?page=...`.
     */
    fun redactShareableUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") return@runCatching ""
            val rawQuery = uri.rawQuery
            val cleanQuery = if (rawQuery.isNullOrEmpty()) {
                null
            } else {
                rawQuery.split('&')
                    .mapNotNull { pair ->
                        val eq = pair.indexOf('=')
                        val key = (if (eq >= 0) pair.substring(0, eq) else pair).lowercase()
                        if (key in SENSITIVE_QUERY_KEYS) null else pair
                    }
                    .joinToString("&")
                    .ifEmpty { null }
            }
            URI(uri.scheme, null, uri.host, uri.port, uri.path, cleanQuery, null).toString()
        }.getOrDefault("")
    }
}

/**
 * Conservative explainable ad filter + external App scheme anti-hijacking guard (P2).
 *
 * Strictly obeys the WebView golden rule:
 * - Allowed requests ALWAYS return [RequestFilterVerdict.AllowToKernel] (`null` in `shouldInterceptRequest`),
 *   NEVER proxying ordinary requests via custom HTTP clients (preserving POST bodies, Cookies, and proxy routing).
 */
class AdAndSchemeGuard(
    initialRules: List<AdFilterRule> = defaultConservativeRules(),
    val rulesVersion: String = "2026.11.v1"
) {
    private val rules = CopyOnWriteRuleHolder(initialRules)
    private val siteFilterExceptions = ConcurrentHashMap.newKeySet<String>()
    private val temporaryRawLoadPages = ConcurrentHashMap.newKeySet<String>()
    private val oneShotAllowedExternalUris = ConcurrentHashMap.newKeySet<String>()

    private class CopyOnWriteRuleHolder(initial: List<AdFilterRule>) {
        @Volatile var list: List<AdFilterRule> = initial.toList()
    }

    companion object {
        private val KNOWN_SCHEME_APP_NAMES = mapOf(
            "zhihu" to "知乎",
            "xhsdiscover" to "小红书",
            "snssdk1128" to "抖音",
            "snssdk143" to "今日头条",
            "bilibili" to "哔哩哔哩",
            "weixin" to "微信",
            "tbopen" to "淘宝",
            "tmall" to "天猫",
            "openapp.jdmobile" to "京东",
            "baiduboxapp" to "百度 App",
            "tieba" to "百度贴吧",
            "weibo" to "微博",
            "pinduoduo" to "拼多多",
            "meituan" to "美团"
        )

        fun defaultConservativeRules(): List<AdFilterRule> = listOf(
            AdFilterRule("AD-001", "v1", "doubleclick.net", true, null, null, "Google DoubleClick 专用广告域"),
            AdFilterRule("AD-002", "v1", "googlesyndication.com", true, null, null, "AdSense 专用广告脚本域"),
            AdFilterRule("AD-003", "v1", "adservice.google.com", true, null, null, "专用广告投放服务"),
            AdFilterRule("AD-004", "v1", "pos.baidu.com", false, null, null, "百度联盟悬浮/嵌幅广告脚本"),
            AdFilterRule("AD-005", "v1", "cpro.baidustatic.com", false, null, null, "百度联盟推广脚本"),
            AdFilterRule("AD-006", "v1", "pangolin-sdk-toutiao.com", true, null, null, "穿山甲广告 SDK"),
            AdFilterRule("AD-007", "v1", "gdt.qq.com", true, "/gdt_mview", null, "广点通广告曝光接口")
        )

        private fun normalizeHost(raw: String?): String {
            return raw?.trim()?.trimEnd('.')?.lowercase().orEmpty()
        }

        private fun matchesHost(host: String, pattern: String, includeSubdomains: Boolean): Boolean {
            if (host.isEmpty() || pattern.isEmpty()) return false
            if (host == pattern) return true
            return includeSubdomains && host.length > pattern.length + 1 && host.endsWith(".$pattern")
        }
    }

    fun updateRules(newRules: List<AdFilterRule>) {
        rules.list = newRules.toList()
    }

    fun addSiteException(siteHost: String) {
        val norm = normalizeHost(siteHost)
        if (norm.isNotEmpty()) siteFilterExceptions.add(norm)
    }

    fun removeSiteException(siteHost: String): Boolean {
        return siteFilterExceptions.remove(normalizeHost(siteHost))
    }

    fun hasSiteException(siteHost: String): Boolean {
        val norm = normalizeHost(siteHost)
        return siteFilterExceptions.any { matchesHost(norm, it, includeSubdomains = true) }
    }

    fun listSiteExceptions(): Set<String> = siteFilterExceptions.toSet()

    /**
     * Activates one-time "本次按原样加载" bypass for a tab/page key without altering proxy rules.
     */
    fun enableTemporaryRawLoadForTab(tabId: String) {
        temporaryRawLoadPages.add(tabId)
    }

    fun clearTemporaryRawLoadForTab(tabId: String) {
        temporaryRawLoadPages.remove(tabId)
    }

    fun isTemporaryRawLoadEnabled(tabId: String): Boolean = temporaryRawLoadPages.contains(tabId)

    fun evaluateRequest(
        tabId: String,
        pageUrl: String?,
        requestUrl: String,
        isMainFrame: Boolean
    ): RequestFilterVerdict {
        // Golden boundary 1: Never block main document navigations
        if (isMainFrame) return RequestFilterVerdict.AllowToKernel
        if (temporaryRawLoadPages.contains(tabId)) return RequestFilterVerdict.AllowToKernel

        val reqUri = runCatching { URI(requestUrl.trim()) }.getOrNull() ?: return RequestFilterVerdict.AllowToKernel
        val scheme = reqUri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return RequestFilterVerdict.AllowToKernel

        val pageHost = runCatching { URI(pageUrl.orEmpty().trim()).host }.getOrNull().let(::normalizeHost)
        if (pageHost.isNotEmpty() && hasSiteException(pageHost)) {
            return RequestFilterVerdict.AllowToKernel
        }

        val reqHost = normalizeHost(reqUri.host)
        if (reqHost.isEmpty()) return RequestFilterVerdict.AllowToKernel
        val reqPath = reqUri.rawPath?.ifEmpty { "/" } ?: "/"

        for (rule in rules.list) {
            val scope = normalizeHost(rule.siteScopeHost)
            if (scope.isNotEmpty() && !matchesHost(pageHost, scope, includeSubdomains = true)) {
                continue
            }
            if (!matchesHost(reqHost, normalizeHost(rule.hostPattern), rule.includeSubdomains)) {
                continue
            }
            val prefix = rule.requiredPathPrefix
            if (!prefix.isNullOrEmpty() && !reqPath.startsWith(prefix)) {
                continue
            }
            return RequestFilterVerdict.BlockEmptyResponse(
                ruleId = rule.ruleId,
                ruleVersion = rule.version,
                requestHost = reqHost,
                reason = rule.description
            )
        }
        return RequestFilterVerdict.AllowToKernel
    }

    fun approveExternalLaunchOnce(rawUrl: String) {
        if (rawUrl.isNotBlank()) {
            oneShotAllowedExternalUris.add(rawUrl.trim())
        }
    }

    /**
     * Prevents webpages from forcibly launching third-party native apps (`intent://`, `zhihu://`, `tbopen://`)
     * unless the user explicitly clicked `[允许打开]` on the non-blocking bottom bar.
     */
    fun evaluateNavigationScheme(rawUrl: String): NavigationSchemeVerdict {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return NavigationSchemeVerdict.AllowInBrowser

        val colon = trimmed.indexOf(':')
        if (colon <= 0) return NavigationSchemeVerdict.AllowInBrowser
        val scheme = trimmed.substring(0, colon).lowercase()

        if (scheme in setOf("http", "https", "about", "blob", "data", "javascript")) {
            return NavigationSchemeVerdict.AllowInBrowser
        }

        if (oneShotAllowedExternalUris.remove(trimmed)) {
            return NavigationSchemeVerdict.AllowExternalAppOnce(scheme, trimmed)
        }

        if (scheme in setOf("mailto", "tel", "sms")) {
            return NavigationSchemeVerdict.PromptSystemAction(scheme, trimmed)
        }

        val appName = resolveAppDisplayName(scheme, trimmed)
        return NavigationSchemeVerdict.BlockAppHijack(
            scheme = scheme,
            appDisplayName = appName,
            rawUrl = trimmed
        )
    }

    private fun resolveAppDisplayName(scheme: String, rawUrl: String): String {
        KNOWN_SCHEME_APP_NAMES[scheme]?.let { return it }
        if (scheme == "intent") {
            val innerScheme = Regex("""(?:^|;)scheme=([^;]+)""", RegexOption.IGNORE_CASE)
                .find(rawUrl)?.groupValues?.getOrNull(1)?.lowercase()
            if (innerScheme != null) {
                KNOWN_SCHEME_APP_NAMES[innerScheme]?.let { return it }
            }
            val pkg = Regex("""(?:^|;)package=([^;]+)""", RegexOption.IGNORE_CASE)
                .find(rawUrl)?.groupValues?.getOrNull(1).orEmpty()
            if (pkg.isNotEmpty()) {
                return when {
                    pkg.contains("zhihu") -> "知乎"
                    pkg.contains("xingin") || pkg.contains("xhs") -> "小红书"
                    pkg.contains("ugc.aweme") -> "抖音"
                    pkg.contains("taobao") -> "淘宝"
                    pkg.contains("jingdong") -> "京东"
                    pkg.contains("bilibili") || pkg.contains("danmaku.bili") -> "哔哩哔哩"
                    else -> URLDecoder.decode(pkg, "UTF-8")
                }
            }
        }
        return "外部应用 ($scheme)"
    }
}
