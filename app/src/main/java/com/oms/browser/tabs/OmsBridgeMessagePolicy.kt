package com.oms.browser.tabs

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Trust rules for messages posted to the `omsBridge` WebMessageListener.
 *
 * The listener is installed for every origin (the bootstrap script runs everywhere), so each
 * message must prove it comes from the top-level document of the page the tab is showing.
 * Third-party iframes (ads, embeds) are rejected, and page-supplied identity fields such as
 * `url` are only kept when same-origin with the tab's own URL.
 */
internal object OmsBridgeMessagePolicy {
    const val MAX_SELECTION_CHARS = 20_000
    const val MAX_TITLE_CHARS = 512
    const val MAX_DESCRIPTION_CHARS = 8_000
    const val MAX_TRANSCRIPT_CHARS = 48_000

    fun acceptsSource(tabUrl: String?, sourceOrigin: String?, isMainFrame: Boolean): Boolean {
        if (!isMainFrame) return false
        val page = tabUrl?.toHttpUrlOrNull() ?: return false
        val origin = sourceOrigin?.trim()?.trimEnd('/')?.toHttpUrlOrNull() ?: return false
        return page.scheme == origin.scheme && page.host == origin.host && page.port == origin.port
    }

    /** Keeps a page-reported URL (e.g. a fresher SPA `location.href`) only if it is same-origin
     * with the tab; otherwise falls back to the tab's own URL. */
    fun trustedPageUrl(tabUrl: String, reported: String?): String {
        val page = tabUrl.toHttpUrlOrNull() ?: return tabUrl
        val candidate = reported?.toHttpUrlOrNull() ?: return tabUrl
        val same = page.scheme == candidate.scheme && page.host == candidate.host && page.port == candidate.port
        return if (same) candidate.toString() else tabUrl
    }

    fun clip(value: String, max: Int): String = if (value.length <= max) value else value.substring(0, max)
}
