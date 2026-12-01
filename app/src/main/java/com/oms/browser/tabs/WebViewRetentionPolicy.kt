package com.oms.browser.tabs

import android.content.ComponentCallbacks2

/**
 * Decides which background WebViews may be destroyed to save memory. A discarded tab keeps its
 * URL and scroll position and reloads the next time it is shown.
 *
 * Only plain human-plane web tabs are eligible: the active tab, agent tabs, incognito tabs (whose
 * state cannot be recovered), PDFs, loading pages and tabs taking part in comparison, reader or
 * translation features are always kept.
 */
internal object WebViewRetentionPolicy {
    /** Live background human WebViews kept during normal use. */
    const val MAX_LIVE_BACKGROUND_WEBVIEWS = 4

    data class Candidate(
        val tabId: String,
        val lastActiveAtMs: Long,
        val eligible: Boolean
    )

    fun isEligible(tab: BrowserTabItem, activeTabId: String?): Boolean =
        tab.tabId != activeTabId &&
            tab.plane == TabPlane.HUMAN &&
            !tab.isIncognito &&
            tab.webView != null &&
            !tab.isLoading &&
            tab.pdfState == null &&
            !tab.isPdfLoading &&
            tab.boundTaskId == null &&
            tab.comparisonReturnTaskId == null &&
            tab.comparisonDocument == null &&
            !tab.readerModeActive &&
            !tab.bilingualActive &&
            (tab.url.startsWith("http://", ignoreCase = true) || tab.url.startsWith("https://", ignoreCase = true))

    /** Returns the tab ids to discard so that at most [keepLive] eligible WebViews remain, oldest first. */
    fun selectDiscards(candidates: List<Candidate>, keepLive: Int): List<String> {
        val eligible = candidates.filter { it.eligible }.sortedByDescending { it.lastActiveAtMs }
        if (eligible.size <= keepLive) return emptyList()
        return eligible.drop(keepLive.coerceAtLeast(0)).map { it.tabId }
    }

    /** How many eligible background WebViews to keep for a given `onTrimMemory` level, or null to ignore. */
    @Suppress("DEPRECATION")
    fun keepLiveForTrimLevel(level: Int): Int? = when {
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 0
        // UI_HIDDEN fires on every app switch; it is not memory pressure.
        level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> null
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> 0
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> 1
        else -> null
    }
}
