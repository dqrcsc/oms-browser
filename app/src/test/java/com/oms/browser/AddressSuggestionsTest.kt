package com.oms.browser

import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import com.oms.browser.ui.AddressSource
import com.oms.browser.ui.addressSuggestions
import org.junit.Assert.*
import org.junit.Test

class AddressSuggestionsTest {
    private val current = BrowserTabItem("current", TabPlane.HUMAN, "https://docs.test/start")
    private val open = BrowserTabItem("open", TabPlane.HUMAN, "https://docs.test/page").apply { title = "指南" }
    private val privateTab = BrowserTabItem("private", TabPlane.HUMAN, "https://docs.test/private", isIncognito = true)
    private val agent = BrowserTabItem("agent", TabPlane.AGENT, "https://docs.test/agent")
    private val tabs = listOf(current, open, privateTab, agent)
    private val bookmarks = listOf(BookmarkEntry(open.url, "使用说明"), BookmarkEntry("https://docs.test/book", "手册"))
    private val quick = listOf(QuickLaunchSiteEntry("文档", "https://docs.test/", "D", 0L, false))
    private val visits = listOf(HistoryEntry(open.url, "指南"), HistoryEntry("https://docs.test/recent", "近期"))

    @Test fun sameAddressUsesExistingTabEvenWhenMatchingOnlyTheBookmarkAlias() {
        val result = addressSuggestions("  DOCS  ", current, tabs, bookmarks, quick, visits)
        assertEquals(AddressSource.entries.toList(), result.map { it.source })
        assertEquals(open.tabId, result.first().tabId)
        assertEquals(open.tabId, addressSuggestions("说明", current, tabs, bookmarks, quick, visits).single().tabId)
        assertEquals(quick.single().url, addressSuggestions("文档", current, tabs, bookmarks, quick, visits).single().url)
    }

    @Test fun privacyBoundaryAppliesToTypedAndEmptyInput() {
        val second = BrowserTabItem("second", TabPlane.HUMAN, "", isIncognito = true)
        for (input in listOf("docs", "")) {
            assertEquals(privateTab.tabId, addressSuggestions(input, second, tabs + second, bookmarks, quick, visits).single().tabId)
            assertTrue(addressSuggestions(input, agent, tabs, bookmarks, quick, visits).isEmpty())
            val ordinary = addressSuggestions(input, current, tabs, bookmarks, quick, visits)
            assertTrue(ordinary.none { it.url in setOf(current.url, agent.url, privateTab.url) })
        }
    }

    @Test fun exactMatchBeatsSubstringAndUnsafeAddressesAreOmitted() {
        val visits = (1..10).map { HistoryEntry("https://news.test/$it", "other docs $it") } +
            listOf("file:///docs", "https://user:pass@docs.test/", "javascript:docs").map { HistoryEntry(it, "docs") } +
            HistoryEntry("https://exact.test/", "docs")
        val result = addressSuggestions("docs", current, emptyList(), emptyList(), emptyList(), visits)
        assertEquals(6, result.size)
        assertEquals("https://exact.test/", result.first().url)
        assertEquals(visits.take(5).map { it.url }, result.drop(1).map { it.url })
    }

    @Test fun latestTabWinsAndDifferentQueriesRemainDistinct() {
        val copy = BrowserTabItem("copy", TabPlane.HUMAN, open.url).apply { lastSelectedAt = 22 }
        val variants = listOf("?p=1", "?p=2").map { HistoryEntry(open.url + it, "page") }
        val result = addressSuggestions("docs", current, tabs + copy, emptyList(), emptyList(), variants)
        assertEquals("copy", result.first().tabId)
        assertEquals(3, result.size)
    }
}
