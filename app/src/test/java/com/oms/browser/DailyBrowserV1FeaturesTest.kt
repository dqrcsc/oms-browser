package com.oms.browser

import android.content.Context
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class DailyBrowserV1FeaturesTest {

    private lateinit var app: OmsBrowserApplication
    private lateinit var runtime: BrowserRuntimeHub

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        // Clean prefs and state files for deterministic test isolation
        app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        File(app.filesDir, "state/tabs_state.json").delete()
        runtime = BrowserRuntimeHub(app)
        runtime.tabPool.tabs.clear()
        runtime.tabPool.activeTabId = null
        runtime.history.clear()
        runtime.bookmarks.clear()
    }

    @Test
    fun hostCompletionDoesNotInsertPathsOrQueries() {
        val items = listOf(com.oms.browser.ui.AddressSuggestion("Site", "https://www.example.org/path?key=value",
            com.oms.browser.ui.AddressSource.HISTORY))
        assertEquals("example.org", com.oms.browser.ui.completeHost("example.o", items))
        assertNull(com.oms.browser.ui.completeHost("example", items))
        assertNull(com.oms.browser.ui.completeHost("example.org/", items))
    }

    @Test
    fun plainAndPrivateSearchStayLocalAndAddressesAlwaysWin() = runBlocking {
        val tab = BrowserTabItem("detached", TabPlane.HUMAN, "")
        val privateTab = BrowserTabItem("private", TabPlane.HUMAN, "", isIncognito = true)
        val engine = com.oms.browser.ai.SearchEngineTarget.BING
        val query = "查找最近的人工智能论文"
        assertFalse(runtime.executeSmartSearch(query, engine, tab).usedAiModel)
        assertFalse(runtime.executeSmartSearch(query, engine, privateTab, android.os.CancellationSignal()).usedAiModel)
        assertEquals("https://example.org/a", runtime.executeSmartSearch("https://example.org/a", engine, tab).targetUrl)
    }

    @Test
    fun groupsAndRecentPagesSurviveRestartWithoutPrivateOrAgentData() {
        val pool = runtime.tabPool
        val a = pool.openHumanTab("https://docs.example.com/a")
        val b = pool.openHumanTab("https://docs.example.com/b")
        val privateTab = BrowserTabItem("secret", TabPlane.HUMAN, "https://private.test/", isIncognito = true)
        val agent = BrowserTabItem("agent", TabPlane.AGENT, "https://agent.test/")
        pool.tabs.addAll(listOf(privateTab, agent))
        pool.assignGroup(pool.tabs.toList(), "  Travel  ")
        b.pinned = true
        assertEquals("", privateTab.groupName)
        assertEquals("", agent.groupName)
        a.lastScrollY = 432
        pool.closeTab(a.tabId)
        pool.closeTab(agent.tabId)
        pool.closeTab(privateTab.tabId)
        runtime.persistTabsStateNow()
        val saved = File(app.filesDir, "state/tabs_state.json").readText()
        val fresh = BrowserRuntimeHub(app)
        fresh.restoreTabsStateFromCandidates(listOf(saved))
        assertTrue(fresh.tabPool.tabs.first { it.tabId == b.tabId }.pinned)
        assertEquals("Travel", fresh.tabPool.tabs.first { it.tabId == b.tabId }.groupName)
        val closed = fresh.tabPool.recentlyClosedTabs.single()
        assertEquals(a.url, closed.url)
        assertNull(closed.navigation)
        val reopened = requireNotNull(fresh.tabPool.reopenClosedTab(closed))
        assertEquals(432, reopened.pendingRestoreScrollY)
        assertEquals("Travel", reopened.groupName)
        assertTrue(BrowserRuntimeHub(app).tabPool.recentlyClosedTabs.isEmpty())
        fresh.tabPool.closeTab(reopened.tabId)
        fresh.clearHistory()
        assertTrue(BrowserRuntimeHub(app).tabPool.recentlyClosedTabs.isEmpty())
    }

    @Test
    fun childRestoresToSourceAndBulkClosePreservesPins() {
        val pool = runtime.tabPool
        val parent = pool.openHumanTab("https://example.test/")
        parent.pinned = true
        val child = requireNotNull(pool.openLinkFrom(parent, "https://example.test/detail", true))
        runtime.persistTabsStateNow()
        val fresh = BrowserRuntimeHub(app)
        fresh.restoreTabsStateFromCandidates(listOf(File(app.filesDir, "state/tabs_state.json").readText()))
        val restored = fresh.tabPool
        val detail = requireNotNull(restored.activeTab)
        assertEquals(parent.tabId, detail.openerId)
        assertTrue(restored.goBackOrHome(detail))
        assertEquals(parent.tabId, restored.activeTabId)
        pool.closeConfirmedGroup(listOf(parent, child), false)
        assertSame(parent, pool.activeTab)
        assertEquals(listOf(parent), pool.humanTabs)
    }

    @Test
    fun closedPagesRemainBoundedAndGroupChangesStayScoped() {
        val pool = runtime.tabPool
        val keep = pool.openHumanTab("")
        val pages = (1..12).map { pool.openHumanTab("https://example.test/$it", false) }
        pool.assignGroup(pages, "Notes")
        pool.assignGroup(listOf(pages.first()), "")
        assertEquals("", keep.groupName)
        assertEquals("", pages.first().groupName)
        assertEquals("Notes", pages.last().groupName)
        pool.closeConfirmedGroup(pages, false)
        assertSame(keep, pool.activeTab)
        assertEquals(10, BrowserRuntimeHub(app).tabPool.recentlyClosedTabs.size)
    }

    @Test
    fun readerSettingsAreBoundedAndPersistAcrossInstances() {
        runtime.settings.updateReaderStyle(21, 200)
        val reloaded = com.oms.browser.settings.BrowserSettingsStore(app)
        assertEquals(21, reloaded.readerSize)
        assertEquals(200, reloaded.readerSpacing)
        reloaded.updateReaderStyle(99, 0)
        assertEquals(26, reloaded.readerSize)
        assertEquals(135, reloaded.readerSpacing)
    }

    @Test
    fun readingDragRequiresDistanceAndReversingOrReachingTopRestoresDock() {
        val tab = BrowserTabItem("a", TabPlane.HUMAN, "https://docs.test/")
        tab.trackReadingDrag(24f, 36f)
        tab.trackReadingDrag(-8f, 36f)
        tab.trackReadingDrag(20f, 36f)
        assertFalse(tab.dockCollapsed)
        tab.trackReadingDrag(17f, 36f)
        assertTrue(tab.dockCollapsed)
        tab.trackReadingDrag(-40f, 36f)
        assertFalse(tab.dockCollapsed)
        tab.trackReadingDrag(40f, 36f)
        tab.updateReadingProgress(0, 4000, 1000)
        assertFalse(tab.dockCollapsed)
    }

    @Test
    fun activeAndRecentlyReadTabsSurviveTheSessionLimit() {
        val pool = runtime.tabPool
        val privateTab = BrowserTabItem("private", TabPlane.HUMAN, "https://private.example/", isIncognito = true)
        pool.tabs.add(privateTab)
        pool.tabs.add(BrowserTabItem("home", TabPlane.HUMAN, ""))
        for (n in 1..30) {
            pool.tabs.add(BrowserTabItem("tab$n", TabPlane.HUMAN, "https://example.org/$n").apply {
                lastSelectedAt = n.toLong()
            })
        }
        pool.activeTabId = "tab1"
        runtime.persistTabsStateNow()
        val file = File(app.filesDir, "state/tabs_state.json")
        val state = JSONObject(file.readText())
        assertFalse(file.readText().contains("private.example"))
        assertEquals("tab1", state.getString("activeTabId"))
        val tabs = state.getJSONArray("tabs")
        val ids = (0 until tabs.length()).map { tabs.getJSONObject(it).getString("tabId") }
        assertEquals(listOf("tab1") + (8..30).map { "tab$it" }, ids)
    }

    @Test
    fun oldUrlOnlySessionRestoresItsReadingOffsetAndDormantTabs() {
        File(app.filesDir, "state/tabs_state.json").writeText(
            """{"activeTabId":"b","tabs":[{"tabId":"a","url":"https://example.org/a"},
                {"tabId":"b","url":"https://example.org/b","scrollY":640}]}"""
        )
        runtime.restoreTabsStateFromCandidates(listOf(File(app.filesDir, "state/tabs_state.json").readText()))
        assertEquals("b", runtime.tabPool.activeTabId)
        val current = requireNotNull(runtime.tabPool.activeTab)
        assertEquals(640, current.pendingRestoreScrollY)
        assertNull(current.savedNavigation)
        assertTrue(runtime.tabPool.tabs.first().awaitingRestore)
        runtime.persistTabsStateNow()
        assertEquals(640, JSONObject(File(app.filesDir, "state/tabs_state.json").readText())
            .getJSONArray("tabs").getJSONObject(1).getInt("scrollY"))
    }

    @Test
    fun incognitoTabSkipsHistoryPersistenceAndAmbientCapture() = runBlocking {
        val normalTab = runtime.tabPool.openHumanTab("https://example.com/normal", switchToTab = true)
        normalTab.title = "Normal Page"
        val incognitoTab = BrowserTabItem("private", TabPlane.HUMAN, "https://secret.example.com/private", isIncognito = true)
        runtime.tabPool.tabs.add(incognitoTab)
        incognitoTab.title = "Private Page"

        assertFalse(normalTab.isIncognito)
        assertTrue(incognitoTab.isIncognito)

        // Persist tabs state -> normal tab is saved, incognito tab MUST be excluded
        runtime.persistTabsStateNow()
        val stateFile = File(app.filesDir, "state/tabs_state.json")
        assertTrue("tabs_state.json should exist", stateFile.exists())
        val parsed = JSONObject(stateFile.readText(Charsets.UTF_8))
        val tabsArr = parsed.getJSONArray("tabs")
        val savedUrls = (0 until tabsArr.length()).map { tabsArr.getJSONObject(it).getString("url") }
        assertTrue(savedUrls.contains("https://example.com/normal"))
        assertFalse("Incognito tab must never be persisted to tabs_state.json", savedUrls.contains("https://secret.example.com/private"))

        // Simulate page finish history recording invariant on incognito vs normal
        val historyBefore = runtime.history.size
        runtime.tabPool.recordPageVisitIfAllowed(incognitoTab, "https://secret.example.com/private", "Private Page")
        assertEquals("Incognito tab must not record history", historyBefore, runtime.history.size)

        runtime.tabPool.recordPageVisitIfAllowed(normalTab, "https://example.com/normal", "Normal Page")
        assertEquals(historyBefore + 1, runtime.history.size)
        assertEquals("https://example.com/normal", runtime.history.first().url)

        // Ambient capture (forceManual = false) MUST skip incognito tabs
        val pendingBefore = runtime.ambientVault.items.size
        runtime.tabPool.captureTabForAmbientOrManualReview(incognitoTab, forceManual = false)
        assertEquals("Ambient capture must skip incognito tab", pendingBefore, runtime.ambientVault.items.size)
    }

    @Test
    fun undoCloseTabRestoresNormalTabAndSkipsIncognitoTab() {
        val t1 = runtime.tabPool.openHumanTab("https://docs.example.com/guide", switchToTab = true)
        t1.title = "Developer Guide"
        t1.pendingRestoreScrollY = 512

        runtime.tabPool.closeTab(t1.tabId)
        assertEquals(1, runtime.tabPool.recentlyClosedTabs.size)
        assertNotNull(runtime.tabPool.lastUndoableClosedTab)
        assertEquals("https://docs.example.com/guide", runtime.tabPool.lastUndoableClosedTab?.url)
        assertEquals("Developer Guide", runtime.tabPool.lastUndoableClosedTab?.title)

        val restored = runtime.tabPool.undoCloseLastTab()
        assertNotNull(restored)
        assertEquals("https://docs.example.com/guide", restored!!.url)
        assertEquals("Developer Guide", restored.title)
        assertEquals(512, restored.pendingRestoreScrollY)
        assertEquals(restored.tabId, runtime.tabPool.activeTabId)
        assertFalse(restored.isIncognito)
        assertNull(runtime.tabPool.lastUndoableClosedTab)

        // Closing an incognito tab must NOT push onto recentlyClosedTabs
        val inc = BrowserTabItem("private", TabPlane.HUMAN, "https://private.example.com/secret", isIncognito = true)
        runtime.tabPool.tabs.add(inc)
        inc.title = "Secret"
        runtime.tabPool.closeTab(inc.tabId)
        assertTrue("Closing incognito tab must not push to recentlyClosedTabs", runtime.tabPool.recentlyClosedTabs.isEmpty())
        assertNull(runtime.tabPool.lastUndoableClosedTab)
    }

    @Test
    fun reopenSpecificClosedPageOnceAndForgetClosedPagesWhenClearingHistory() {
        val pool = runtime.tabPool
        for (offset in listOf(900, 1800)) {
            val tab = pool.openHumanTab("https://docs.example.com/guide")
            tab.lastScrollY = offset
            pool.closeTab(tab.tabId)
        }
        val older = pool.recentlyClosedTabs.last()
        val newer = pool.lastUndoableClosedTab
        assertEquals(900, pool.reopenClosedTab(older)?.pendingRestoreScrollY)
        assertNull(pool.reopenClosedTab(older))
        assertEquals(newer, pool.lastUndoableClosedTab)
        runtime.clearHistory()
        assertTrue(pool.recentlyClosedTabs.isEmpty())
        assertNull(pool.lastUndoableClosedTab)
        assertNull(pool.undoCloseLastTab())
    }

    @Test
    fun groupCloseTargetsOnlyConfirmedTabsAndLeavesActivePageFirstForUndo() {
        val pool = runtime.tabPool
        val first = pool.openHumanTab("https://first.example.test")
        val second = pool.openHumanTab("https://second.example.test", switchToTab = false)
        val privateTab = BrowserTabItem("private", TabPlane.HUMAN, "https://private.example.test", isIncognito = true)
        val agent = BrowserTabItem("agent", TabPlane.AGENT, "https://agent.example.test")
        pool.tabs.addAll(listOf(privateTab, agent))
        val confirmed = pool.tabs.toList()
        val incoming = pool.openHumanTab("", switchToTab = false)
        pool.closeConfirmedGroup(confirmed, incognito = false)
        assertEquals(listOf(privateTab, agent, incoming), pool.tabs.toList())
        assertEquals(incoming.tabId, pool.activeTabId)
        assertEquals(listOf(first.url, second.url), pool.recentlyClosedTabs.map { it.url })
        pool.closeConfirmedGroup(confirmed, incognito = true)
        assertEquals(listOf(agent, incoming), pool.tabs.toList())
        assertEquals(2, pool.recentlyClosedTabs.size)
    }

    @Test
    fun swipingStaysWithinTheCurrentPrivacyGroup() {
        val pool = runtime.tabPool
        val a = pool.openHumanTab("")
        val privateTab = BrowserTabItem("private", TabPlane.HUMAN, "", isIncognito = true)
        pool.tabs.add(privateTab)
        val b = pool.openHumanTab("", switchToTab = false)
        assertEquals(b, pool.switchAdjacentHumanTab(1))
        assertEquals(a, pool.switchAdjacentHumanTab(-1))
        pool.activeTabId = privateTab.tabId
        assertEquals(privateTab, pool.switchAdjacentHumanTab(1))
    }

    @Test
    fun readingProgressUsesScrollableDistanceAndStaysOffShortPages() {
        val tab = BrowserTabItem("read", TabPlane.HUMAN, "")
        tab.updateReadingProgress(600, 1200, 600)
        assertEquals(50, tab.readingPercent)
        assertTrue(tab.canJumpToTop)
        tab.updateReadingProgress(3000, 2600, 600)
        assertEquals(100, tab.readingPercent)
        tab.updateReadingProgress(400, 800, 600)
        assertEquals(0, tab.readingPercent)
        assertFalse(tab.canJumpToTop)
        tab.updateReadingProgress(0, 0, 0)
        assertFalse(tab.canJumpToTop)
    }

    @Test
    fun closingActiveTabSelectsLastReadNormalTab() {
        val pool = runtime.tabPool
        val first = pool.openHumanTab("")
        val second = pool.openHumanTab("")
        pool.openHumanTab("")
        pool.activeTabId = first.tabId
        pool.activeTabId = second.tabId
        pool.closeTab(second.tabId)
        assertEquals(first.tabId, pool.activeTabId)
    }

    @Test
    fun switchAdjacentHumanTabCyclesCleanlyAndHandlesZeroOrOneTab() {
        // 0 tabs: no crash
        assertNull(runtime.tabPool.switchAdjacentHumanTab(+1))
        assertNull(runtime.tabPool.switchAdjacentHumanTab(-1))

        // 1 tab: stays on the single tab without crashing
        val t1 = runtime.tabPool.openHumanTab("https://one.example.com", switchToTab = true)
        assertEquals(t1.tabId, runtime.tabPool.switchAdjacentHumanTab(+1)?.tabId)
        assertEquals(t1.tabId, runtime.tabPool.switchAdjacentHumanTab(-1)?.tabId)

        // 3 human tabs (+ 1 agent tab that must be ignored during human swipe)
        val t2 = runtime.tabPool.openHumanTab("https://two.example.com", switchToTab = false)
        val t3 = runtime.tabPool.openHumanTab("https://three.example.com", switchToTab = false)
        runtime.tabPool.tabs.add(
            BrowserTabItem(
                tabId = "agent_bg_1",
                plane = TabPlane.AGENT,
                initialUrl = "https://agent.example.com"
            )
        )
        runtime.tabPool.activeTabId = t1.tabId

        assertEquals(t2.tabId, runtime.tabPool.switchAdjacentHumanTab(+1)?.tabId)
        assertEquals(t2.tabId, runtime.tabPool.activeTabId)

        assertEquals(t3.tabId, runtime.tabPool.switchAdjacentHumanTab(+1)?.tabId)
        assertEquals(t3.tabId, runtime.tabPool.activeTabId)

        // Wrap around forward: t3 -> t1
        assertEquals(t1.tabId, runtime.tabPool.switchAdjacentHumanTab(+1)?.tabId)
        assertEquals(t1.tabId, runtime.tabPool.activeTabId)

        // Wrap around backward: t1 -> t3
        assertEquals(t3.tabId, runtime.tabPool.switchAdjacentHumanTab(-1)?.tabId)
        assertEquals(t3.tabId, runtime.tabPool.activeTabId)
    }

    @Test
    fun customizableQuickSitesPersistAcrossReload() {
        // Starts with the 8 default quick sites
        assertEquals(8, runtime.quickSites.size)

        runtime.addQuickSite("Claude", "https://claude.ai")
        assertTrue(runtime.quickSites.any { it.label == "Claude" && it.url == "https://claude.ai" })

        runtime.removeQuickSite("https://www.zhihu.com")
        assertFalse(runtime.quickSites.any { it.url == "https://www.zhihu.com" })

        // Reload in a brand new BrowserRuntimeHub instance against the same SharedPreferences
        val reloaded = BrowserRuntimeHub(app)
        assertTrue("Added quick site should survive reload", reloaded.quickSites.any { it.label == "Claude" && it.url == "https://claude.ai" })
        assertFalse("Removed quick site should stay removed after reload", reloaded.quickSites.any { it.url == "https://www.zhihu.com" })

        reloaded.resetDefaultQuickSites()
        assertEquals(8, reloaded.quickSites.size)
        assertTrue(reloaded.quickSites.any { it.url == "https://www.zhihu.com" })
    }

    @Test
    fun bookmarkUpdateDeleteAndSearchSyncObservableListAndDb() = runBlocking {
        val url = "https://kotlinlang.org/docs/home.html"
        runtime.addBookmark(url, "Kotlin Docs")
        assertTrue(runtime.bookmarks.any { it.url == url && it.title == "Kotlin Docs" })

        runtime.updateBookmarkTitle(url, "Kotlin Official Guide")
        assertEquals("Kotlin Official Guide", runtime.bookmarks.first { it.url == url }.title)

        // Wait briefly for IO coroutine to flush to SQLite
        waitUntil {
            runtime.db.listBookmarks().any { it.url == url && it.title == "Kotlin Official Guide" }
        }
        assertTrue(
            "Updated title must persist in OmsBrowserDb",
            runtime.db.listBookmarks().any { it.url == url && it.title == "Kotlin Official Guide" }
        )

        runtime.removeBookmark(url)
        assertFalse(runtime.bookmarks.any { it.url == url })
        waitUntil {
            runtime.db.listBookmarks().none { it.url == url }
        }
        assertTrue(
            "Deleted bookmark must be removed from OmsBrowserDb",
            runtime.db.listBookmarks().none { it.url == url }
        )
    }

    private fun waitUntil(timeoutMs: Long = 2000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25L)
        }
    }
}
