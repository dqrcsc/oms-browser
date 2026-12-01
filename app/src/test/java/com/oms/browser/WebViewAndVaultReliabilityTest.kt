package com.oms.browser

import android.content.ComponentCallbacks2
import android.os.Looper
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import com.oms.browser.tabs.WebViewRetentionPolicy
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultReviewStatus
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** Regression tests for WebView memory management, shared HTTP client and ordered vault writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class WebViewAndVaultReliabilityTest {

    private fun pumpMain(totalMs: Long = 600L) {
        val deadline = System.currentTimeMillis() + totalMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun retentionPolicyDiscardsOldestEligibleAndIgnoresAppSwitches() {
        val candidates = listOf(
            WebViewRetentionPolicy.Candidate("a", lastActiveAtMs = 100, eligible = true),
            WebViewRetentionPolicy.Candidate("b", lastActiveAtMs = 400, eligible = true),
            WebViewRetentionPolicy.Candidate("c", lastActiveAtMs = 300, eligible = true),
            WebViewRetentionPolicy.Candidate("pinned", lastActiveAtMs = 1, eligible = false)
        )
        assertEquals(listOf("c", "a"), WebViewRetentionPolicy.selectDiscards(candidates, keepLive = 1))
        assertEquals(emptyList<String>(), WebViewRetentionPolicy.selectDiscards(candidates, keepLive = 3))
        assertEquals(listOf("b", "c", "a"), WebViewRetentionPolicy.selectDiscards(candidates, keepLive = 0))

        @Suppress("DEPRECATION")
        run {
            assertNull(WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
            assertNull(WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
            assertEquals(1, WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
            assertEquals(0, WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
            assertEquals(0, WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
            assertEquals(0, WebViewRetentionPolicy.keepLiveForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
        }
    }

    @Test
    fun tabPoolDiscardsLeastRecentWebViewsAndReloadsThemWhenShown() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        val pool = runtime.tabPool
        pool.tabs.clear()
        pool.activeTabId = null

        fun liveTab(id: String, lastActive: Long, incognito: Boolean = false): BrowserTabItem {
            val tab = BrowserTabItem(id, TabPlane.HUMAN, "https://site.example.com/$id", isIncognito = incognito)
            pool.tabs.add(tab)
            pool.ensureWebViewCreated(tab)
            tab.lastActiveAtMs = lastActive
            tab.lastScrollY = lastActive.toInt()
            return tab
        }

        val tabs = (1..6).map { liveTab("t$it", lastActive = it * 100L) }
        val incognito = liveTab("private", lastActive = 1L, incognito = true)
        val agent = BrowserTabItem("agent", TabPlane.AGENT, "https://site.example.com/agent").also {
            pool.tabs.add(it)
            pool.ensureWebViewCreated(it)
            it.lastActiveAtMs = 0L
        }
        pool.activeTabId = "t1" // oldest human tab is in the foreground and must survive
        tabs[0].lastActiveAtMs = 50L

        pool.enforceWebViewBudget(keepLive = 2)

        assertNotNull("Foreground tab keeps its WebView", tabs[0].webView)
        assertNotNull("Incognito state cannot be rebuilt, so it is kept", incognito.webView)
        assertNotNull("Agent tabs run background reads and are kept", agent.webView)
        assertNotNull(tabs[5].webView) // t6 most recent background
        assertNotNull(tabs[4].webView) // t5 second most recent
        for (discarded in listOf(tabs[1], tabs[2], tabs[3])) {
            assertNull("${discarded.tabId} should be discarded", discarded.webView)
            assertTrue(discarded.needsReloadOnShow)
            assertEquals(discarded.lastScrollY, discarded.pendingRestoreScrollY)
        }

        // Showing a discarded tab recreates its WebView and navigates back to its URL.
        val t2 = tabs[1]
        pool.activeTabId = t2.tabId
        pool.ensureWebViewCreated(t2)
        pumpMain(200L)
        assertNotNull(t2.webView)
        assertFalse("Reload must be issued exactly once", t2.needsReloadOnShow)
        assertEquals("https://site.example.com/t2", t2.url)

        // Severe memory pressure keeps no background WebViews besides the protected ones.
        pool.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertNotNull(t2.webView)
        assertNull(tabs[5].webView)
        assertNotNull(incognito.webView)
        assertNotNull(agent.webView)
    }

    private fun sampleItem(id: String) = PendingVaultReviewItem(
        captureId = id,
        sourceKind = VaultSourceKind.PAPER,
        canonicalUrl = "https://arxiv.org/abs/$id",
        title = "Paper $id",
        authorOrChannel = "Author",
        englishSlug = "paper_$id",
        rawBodyMarkdown = "Body of $id",
        takeaways = listOf("point"),
        triage = VaultTriageChoice.PROCESS_LATER
    )

    @Test
    fun vaultWritesApplyInIssueOrderSoDismissAndApproveAreNeverOverwritten() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val db = OmsBrowserDb(app, dbName = null)
        val manager = AmbientVaultManager(
            appContext = app,
            scope = app.runtime.scope,
            settings = app.runtime.settings,
            aiClient = app.runtime.aiClient,
            onRecordLocalCuratedNote = { _, _, _ -> },
            db = db,
            bridgeCall = { _, _ ->
                JSONObject().put("ok", true).put("deposited", true)
                    .put("depositedRelativePaths", JSONArray().put("01_inputs/papers/x.md"))
            },
            loadOnInit = false
        )

        // Dismissing right after edits must not let an earlier upsert resurrect the row.
        repeat(20) { i ->
            val item = sampleItem("dismiss_$i")
            manager.items.add(item)
            manager.updateDraftReviewFields(item.captureId, personalThought = "draft $i")
            manager.dismissReviewItem(item.captureId)
        }
        // A draft edit immediately followed by approval must keep the approved state on disk.
        val approved = sampleItem("approve_1")
        manager.items.add(approved)
        manager.updateDraftReviewFields(approved.captureId, personalThought = "late draft")
        assertTrue(manager.approveAndDeposit(approved.captureId))

        pumpMain(700L) // past the 300 ms draft debounce
        manager.awaitPendingDbWrites()

        val rows = db.listAmbientItems()
        assertTrue("Dismissed items must stay deleted", rows.none { it.captureId.startsWith("dismiss_") })
        assertEquals(20, db.listDismissedAmbientUrls().count { it.contains("dismiss_") })
        val persisted = rows.single { it.captureId == "approve_1" }
        assertEquals(VaultReviewStatus.APPROVED_DEPOSITED, persisted.status)
    }

    @Test
    fun bookmarkAndHistoryWritesApplyInIssueOrder() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        runtime.awaitUserDataWrites()

        repeat(30) { i ->
            val url = "https://order.example.com/$i"
            runtime.addBookmark(url, "Original $i")
            runtime.updateBookmarkTitle(url, "Renamed $i")
            if (i % 3 == 0) runtime.removeBookmark(url)
            runtime.recordHistory("https://history.example.com/$i", "Visit $i")
        }
        runtime.clearHistory()
        runtime.recordHistory("https://history.example.com/after-clear", "After clear")
        runtime.awaitUserDataWrites()

        val saved = runtime.db.listBookmarks().filter { it.url.startsWith("https://order.example.com/") }
            .associateBy { it.url }
        repeat(30) { i ->
            val url = "https://order.example.com/$i"
            if (i % 3 == 0) {
                assertNull("Deleted bookmark $i must stay deleted", saved[url])
            } else {
                assertEquals("Rename must win over the earlier add", "Renamed $i", saved[url]?.title)
            }
        }
        val history = runtime.db.listHistory().map { it.url }
        assertEquals(listOf("https://history.example.com/after-clear"), history.filter { it.contains("history.example.com") })
    }

    @Test
    fun gatewayClientsShareOneConnectionPool() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val gw = app.runtime.proxyGateway
        val a = gw.createAuthenticatedGatewayClient(connectTimeoutSec = 10, readTimeoutSec = 15)
        val b = gw.createAuthenticatedGatewayClient(connectTimeoutSec = 10, readTimeoutSec = 90)
        assertSame(a.connectionPool, b.connectionPool)
        assertSame(a.dispatcher, b.dispatcher)
        assertEquals(15_000, a.readTimeoutMillis)
        assertEquals(90_000, b.readTimeoutMillis)
        assertFalse(a.followRedirects)
    }
}
