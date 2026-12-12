package com.oms.browser.ui

import com.oms.browser.BookmarkEntry
import com.oms.browser.HistoryEntry
import com.oms.browser.QuickLaunchSiteEntry
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class AddressSource(val label: String) {
    OPEN("切换标签"), BOOKMARK("书签"), QUICK_SITE("常用"), HISTORY("历史")
}

internal data class AddressSuggestion(
    val title: String,
    val url: String,
    val source: AddressSource,
    val tabId: String? = null
)

internal fun addressSuggestions(
    input: String,
    active: BrowserTabItem?,
    tabs: List<BrowserTabItem>,
    bookmarks: List<BookmarkEntry>,
    quickSites: List<QuickLaunchSiteEntry>,
    history: List<HistoryEntry>
): List<AddressSuggestion> {
    if (active?.plane == TabPlane.AGENT) return emptyList()
    val privateMode = active?.isIncognito == true
    val query = input.trim()
    val open = tabs.filter {
        it.plane == TabPlane.HUMAN && it.isIncognito == privateMode && it !== active && it.url.isNotBlank()
    }.sortedByDescending { it.lastSelectedAt }.distinctBy { it.url }.associateBy { it.url }

    val matches = mutableListOf<Pair<Int, AddressSuggestion>>()
    fun add(title: String, url: String, source: AddressSource) {
        if (query.isEmpty() && matches.size >= 6) return
        if (url == active?.url) return
        if (!title.contains(query, true) && !url.contains(query, true)) return
        val parsed = url.toHttpUrlOrNull() ?: return
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return
        val score = when {
            query.isEmpty() -> 0
            url == query || parsed.host.equals(query, true) || title.equals(query, true) -> 0
            parsed.host.removePrefix("www.").startsWith(query, true) ||
                title.startsWith(query, true) || url.startsWith(query, true) -> 1
            else -> 2
        }
        val target = open[url]
        if (query.isEmpty() && target != null && source != AddressSource.OPEN) return
        val kind = if (target != null) AddressSource.OPEN else source
        matches.add(score to AddressSuggestion(title.ifBlank { parsed.host }, url, kind, target?.tabId))
    }

    open.values.forEach { add(it.title, it.url, AddressSource.OPEN) }
    if (!privateMode) {
        if (query.isNotEmpty()) {
            bookmarks.forEach { add(it.title, it.url, AddressSource.BOOKMARK) }
            quickSites.forEach { add(it.label, it.url, AddressSource.QUICK_SITE) }
        }
        history.forEach { add(it.title, it.url, AddressSource.HISTORY) }
    }
    return matches.sortedWith(compareBy({ it.first }, { it.second.source }))
        .map { it.second }.distinctBy { it.url }.take(6)
}

// Only complete a host. Never insert an old path, query string, or credential into the editor.
internal fun completeHost(typed: String, suggestions: List<AddressSuggestion>): String? {
    if (typed.length < 3 || '.' !in typed || typed.any { it.isWhitespace() }) return null
    return suggestions.asSequence().mapNotNull { it.url.toHttpUrlOrNull()?.host }
        .map { if (typed.startsWith("www.", true)) it else it.removePrefix("www.") }
        .firstOrNull { it.length > typed.length && it.startsWith(typed, true) }
}
