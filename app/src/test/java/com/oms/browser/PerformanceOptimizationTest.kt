package com.oms.browser

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.webkit.WebView
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.protocol.BrowserAgentEngine
import com.oms.browser.protocol.DEFAULT_ACTIVE_SNAPSHOT_TTL_MS
import com.oms.browser.protocol.DurableProtocolStoreIo
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.proxy.RouteAction
import com.oms.browser.tabs.TouchUnimpededWebView
import com.oms.browser.ui.PdfBitmapCache
import com.oms.browser.ui.defaultPdfBitmapCacheBudgetBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWebView
import java.io.File
import java.security.Security
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Regression tests for the 1.2.0 startup, persistence, and PDF memory optimizations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class PerformanceOptimizationTest {
    @Implements(WebView::class)
    class DrawingWebViewShadow : ShadowWebView() {
        var pageHeight = 0
        var draws = 0

        @Implementation
        protected fun getContentHeight(): Int = pageHeight

        @Implementation
        @Suppress("UNUSED_PARAMETER")
        protected fun onDraw(canvas: Canvas) {
            draws++
        }
    }

    @Implements(WebView::class)
    class ProviderLoaderShadow : ShadowWebView() {
        companion object {
            val backgroundLookup = CountDownLatch(1)

            @JvmStatic
            @Implementation
            fun getWebViewClassLoader(): ClassLoader {
                if (Thread.currentThread() !== Looper.getMainLooper().thread) backgroundLookup.countDown()
                return WebView::class.java.classLoader!!
            }
        }
    }

    @Test
    fun restoredWindowCancelsOnlyTheEmptyDrawAndInstallsContentOnce() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val decor = controller.get().window.decorView
            var installed = 0
            decor.installAfterFirstTraversal { installed++ }
            assertTrue(decor.viewTreeObserver.dispatchOnPreDraw())
            assertEquals(0, installed)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, installed)
            assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, installed)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(shadows = [ProviderLoaderShadow::class])
    fun applicationLoadsWebViewProviderOffMainBeforeOpeningAnActivity() {
        RuntimeEnvironment.getApplication()
        assertTrue(ProviderLoaderShadow.backgroundLookup.await(3, TimeUnit.SECONDS))
    }

    @Test
    fun readingStartupDoesNotInitializeTlsForUpdatesOrSubscriptionDownloads() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        // Building an OkHttp TLS client consults the platform default trust manager.
        // Make an eager lookup observable without relying on a timing threshold.
        val key = "ssl.TrustManagerFactory.algorithm"
        val original = Security.getProperty(key)
        try {
            Security.setProperty(key, "unavailable-during-reading-startup")
            val runtime = BrowserRuntimeHub(app)
            runtime.otaManager.onActivityResumed()
            assertEquals(BrowserOtaUiState.Idle, runtime.otaManager.uiState)
        } finally {
            Security.setProperty(key, original)
        }
    }

    @Test
    @Config(shadows = [DrawingWebViewShadow::class])
    fun emptyRestoredHardwareFrameIsSkippedOnlyOnce() {
        val view = TouchUnimpededWebView(RuntimeEnvironment.getApplication())
        val kernel = Shadow.extract<DrawingWebViewShadow>(view)
        val hardware = object : Canvas() { override fun isHardwareAccelerated() = true }
        view.layout(0, 0, 100, 100)
        view.skipEmptyRestoreFrame = true
        view.draw(hardware)
        assertEquals(0, kernel.draws)
        view.draw(hardware)
        assertEquals(1, kernel.draws)
        view.destroy()
    }

    @Test
    @Config(shadows = [DrawingWebViewShadow::class])
    fun firstDrawIsPreservedForReadyContentSoftwareAndOrdinaryWebViews() {
        val view = TouchUnimpededWebView(RuntimeEnvironment.getApplication())
        val kernel = Shadow.extract<DrawingWebViewShadow>(view)
        val hardware = object : Canvas() { override fun isHardwareAccelerated() = true }
        view.layout(0, 0, 100, 100)
        view.draw(hardware)
        assertEquals(1, kernel.draws)
        view.skipEmptyRestoreFrame = true
        view.draw(Canvas())
        assertEquals(2, kernel.draws)
        kernel.pageHeight = 1200
        view.skipEmptyRestoreFrame = true
        view.draw(hardware)
        assertEquals(3, kernel.draws)
        view.destroy()
    }


    @Test
    fun pdfBitmapCacheEnforcesByteBudgetAndEvictsStaleZoomWidths() {
        assertEquals(8 * 1024 * 1024, defaultPdfBitmapCacheBudgetBytes(32L * 1024 * 1024))
        assertEquals(32 * 1024 * 1024, defaultPdfBitmapCacheBudgetBytes(256L * 1024 * 1024))
        assertEquals(48 * 1024 * 1024, defaultPdfBitmapCacheBudgetBytes(1024L * 1024 * 1024))

        // Each 200x200 ARGB_8888 bitmap is ~160 KiB; a 256 KiB cache can hold only 1 at a time.
        val cache = PdfBitmapCache(maxBytes = 256 * 1024)
        val b1 = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val b2 = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        cache.put("0_1000", b1)
        assertTrue(cache.sizeKb() <= cache.maxSizeKb())
        cache.put("1_1000", b2)
        assertTrue(cache.sizeKb() <= cache.maxSizeKb())
        assertNull("Older bitmap must be evicted when byte budget is exceeded", cache.get("0_1000"))
        assertNotNull(cache.get("1_1000"))

        // Larger budget to test evicting stale zoom-width entries.
        val zoomCache = PdfBitmapCache(maxBytes = 2 * 1024 * 1024)
        zoomCache.put("0_800", Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        zoomCache.put("1_800", Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        zoomCache.put("0_1200", Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888))
        zoomCache.evictOtherWidths(1200)
        assertNull(zoomCache.get("0_800"))
        assertNull(zoomCache.get("1_800"))
        assertNotNull(zoomCache.get("0_1200"))
        assertEquals(1, zoomCache.entryCount())
    }

    @Test
    fun persistTabsStateDebouncesWritesAndFallsBackToBackupOnCorruption() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val stateDir = File(app.filesDir, "state").apply { mkdirs() }
        val tabsFile = File(stateDir, "tabs_state.json")
        val bakFile = DurableProtocolStoreIo.backupFileFor(tabsFile)
        tabsFile.delete()
        bakFile.delete()

        val runtime = BrowserRuntimeHub(app).apply {
            tabsPersistDebounceMs = 80L
            tabPool.tabs.clear()
            tabPool.activeTabId = null
        }

        // Rapid consecutive calls coalesce onto a single off-main write with the latest state.
        runtime.tabPool.openHumanTab("https://example.com/one", switchToTab = true)
        runtime.tabPool.openHumanTab("https://example.com/two", switchToTab = true)
        runtime.persistTabsState()

        withTimeout(3_000L) {
            while (!tabsFile.exists()) delay(20L)
        }
        val coalesced = JSONObject(tabsFile.readText(Charsets.UTF_8)).getJSONArray("tabs")
        val urls = (0 until coalesced.length()).map { coalesced.getJSONObject(it).getString("url") }
        assertTrue(urls.contains("https://example.com/one"))
        assertTrue(urls.contains("https://example.com/two"))

        // Second write creates .bak; corrupting primary still allows recovery from .bak.
        runtime.tabPool.openHumanTab("https://example.com/three", switchToTab = true)
        runtime.persistTabsStateNow()
        assertTrue("Backup file should be preserved before replacing primary", bakFile.exists())

        tabsFile.writeText("{truncated-json", Charsets.UTF_8)
        val recovered = DurableProtocolStoreIo.readPrimaryThenBackup(tabsFile)
            .firstNotNullOfOrNull { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        assertNotNull("Reader should recover valid JSON from .bak", recovered)
        val recoveredUrls = recovered!!.getJSONArray("tabs").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("url") }
        }
        assertTrue(recoveredUrls.contains("https://example.com/two"))
    }

    @Test
    fun readingTabAndRoutingAreReadyWhileLibraryDatabaseIsBlocked() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        File(app.filesDir, "state/tabs_state.json").writeText(
            """{"activeTabId":"article","tabs":[{"tabId":"article","url":"https://reading.example.org/a","scrollY":320}]}"""
        )
        app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE).edit()
            .putString("cached_sub_raw", "proxies:\nrules:\n  - DOMAIN-SUFFIX,reading.example.org,PROXY")
            .putBoolean("sub_rules_enabled", true)
            .commit()

        runtime.db.migrateLegacyStorageIfNeeded(
            app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE),
            File(app.filesDir, "state/ambient_vault_queue.json")
        )

        // SQLiteOpenHelper takes this monitor when opening its database. Hold it while pumping
        // Main so the test checks ordering independently of disk speed.
        synchronized(runtime.db) {
            runtime.initializeAsync()
            val deadline = System.nanoTime() + 3_000_000_000L
            while (runtime.tabPool.activeTabId == null && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("article", runtime.tabPool.activeTabId)
            assertEquals(320, runtime.tabPool.activeTab?.pendingRestoreScrollY)
            assertEquals(RouteAction.STRICT_PROXY, runtime.ruleEngine.decide("reading.example.org").action)
            assertFalse(runtime.isPersistedStateLoaded)
        }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!runtime.isPersistedStateLoaded && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(runtime.isPersistedStateLoaded)
    }

    @Test
    fun pausingBeforeAgentStartupCompletesPreservesSavedTask() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        val file = File(app.filesDir, "state/coordinator_state.json")
        file.writeText("""{"tasks":[{"taskId":"existing","state":"COMPLETED"}]}""")
        runtime.flushProtocolStatesAsync()

        withTimeout(5000) {
            // The serializer writes taskVersion even when it was absent in the old file.
            while (!runCatching { file.readText().contains("taskVersion") }.getOrDefault(false)) delay(10)
        }
        val tasks = JSONObject(file.readText()).getJSONArray("tasks")
        assertEquals(1, tasks.length())
        assertEquals("existing", tasks.getJSONObject(0).getString("taskId"))
    }

    @Test
    fun readingTabCanRestoreWhileAgentHistoryIsLocked() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        File(app.filesDir, "state/tabs_state.json").writeText(
            """{"activeTabId":"article","tabs":[{"tabId":"article","url":"https://example.org/article"}]}"""
        )
        // Hold the same monitor the protocol store takes while loading persisted history.
        val lock = runtime.agentEngine.javaClass.getDeclaredField("lock").apply { isAccessible = true }
        synchronized(checkNotNull(lock.get(runtime.agentEngine))) {
            runtime.initializeAsync()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (runtime.tabPool.activeTabId == null && System.nanoTime() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("article", runtime.tabPool.activeTabId)
            assertFalse(runtime.isPersistedStateLoaded)
        }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!runtime.isPersistedStateLoaded && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(runtime.isPersistedStateLoaded)
    }

    @Test
    fun firstActivityCanConsumeReadySessionWithoutWaitingForAnotherMainLoopTurn() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = BrowserRuntimeHub(app)
        File(app.filesDir, "state/tabs_state.json").writeText(
            """{"activeTabId":"saved","tabs":[{"tabId":"saved","url":"https://example.org/saved"}]}"""
        )
        runtime.initializeAsync()
        // Simulate Activity.onCreate on the same main-loop turn, without draining posted callbacks.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (runtime.tabPool.activeTabId == null && System.nanoTime() < deadline) {
            runtime.applyPendingStartupNavigation()
            Thread.sleep(10)
        }
        assertEquals("saved", runtime.tabPool.activeTabId)
        val selected = runtime.tabPool.openHumanTab("", switchToTab = true)
        runtime.applyPendingStartupNavigation()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(selected.tabId, runtime.tabPool.activeTabId)
        assertEquals(1, runtime.tabPool.tabs.count { it.tabId == "saved" })
    }

    @Test
    @Config(application = android.app.Application::class)
    fun coldExternalTabStaysActiveAndDoesNotOverwriteUnloadedSession() {
        val app = RuntimeEnvironment.getApplication()
        val fresh = BrowserRuntimeHub(app)
        val file = File(app.filesDir, "state/tabs_state.json")
        val previous = """{"activeTabId":"old","tabs":[{"tabId":"old","url":"https://example.org/old","scrollY":88}]}"""
        file.writeText(previous)
        // First-run migration opens SQLite before reading the tab session. Hold that
        // monitor so this test always delivers the external intent during the disk read.
        val incoming = synchronized(fresh.db) {
            fresh.initializeAsync()
            fresh.tabPool.openHumanTab("https://example.org/new", switchToTab = true).also {
                fresh.flushTabsStateAsync()
                assertEquals(previous, file.readText())
            }
        }

        val deadline = System.currentTimeMillis() + 5_000L
        while (!fresh.isPersistedStateLoaded && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        assertTrue(fresh.isPersistedStateLoaded)
        assertEquals(incoming.tabId, fresh.tabPool.activeTabId)
        val restored = fresh.tabPool.tabs.single { it.tabId == "old" }
        assertTrue(restored.awaitingRestore)
        assertEquals(88, restored.pendingRestoreScrollY)
        fresh.persistTabsStateNow()
        assertEquals(2, JSONObject(file.readText()).getJSONArray("tabs").length())
    }

    @Test
    fun coldStartAsyncLoadMergesNewEntriesAndPurgesExpiredSnapshotFiles() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val stateDir = File(app.filesDir, "state").apply { mkdirs() }
        val agentFile = File(stateDir, "browser_agent_state.json")
        agentFile.delete()
        DurableProtocolStoreIo.backupFileFor(agentFile).delete()

        // Seed an expired agent snapshot + its markdown file on disk.
        val oldTs = System.currentTimeMillis() - DEFAULT_ACTIVE_SNAPSHOT_TTL_MS - 60_000L
        val seeder = BrowserAgentEngine(persistenceFile = agentFile, nowMs = { oldTs })
        val scopePolicy = ScopePolicy(allowedHosts = setOf("docs.example.com"))
        seeder.startRead("T-OLD", "P1", "https://docs.example.com/old", scopePolicy)
        val expiredSnap = LReadSnapshot(
            snapshotId = "snap_expired_cold_1",
            canonicalUrl = "https://docs.example.com/old",
            title = "Old",
            capturedAtMs = oldTs,
            blocks = listOf(PageBlock("b001", "p", "Expired body"))
        )
        seeder.sealPageSnapshot("T-OLD", "P1", expiredSnap.canonicalUrl, expiredSnap)
        val expiredMd = File(File(app.filesDir, "snapshots").apply { mkdirs() }, "snap_expired_cold_1.md")
        expiredMd.writeText("# Expired", Charsets.UTF_8)
        assertTrue(expiredMd.exists())

        // Seed a bookmark into SQLite.
        val seedRuntime = BrowserRuntimeHub(app)
        seedRuntime.db.upsertBookmark("https://persisted.example.com", "Persisted Bookmark")

        // Create a fresh runtime: constructor must NOT have synchronously populated bookmarks yet.
        val fresh = BrowserRuntimeHub(app)
        assertFalse(fresh.isPersistedStateLoaded)
        // Add a brand-new bookmark before async init finishes to verify merge safety.
        fresh.bookmarks.add(BookmarkEntry("https://fresh.example.com", "Fresh Bookmark"))

        fresh.initializeAsync()
        // Pump Robolectric's main looper while waiting so Dispatchers.Main resumes after IO finishes.
        val deadline = System.currentTimeMillis() + 5_000L
        while (!fresh.isPersistedStateLoaded && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(fresh.isPersistedStateLoaded)
        val urls = fresh.bookmarks.map { it.url }
        assertTrue("Persisted bookmark should be hydrated asynchronously", "https://persisted.example.com" in urls)
        assertTrue("Newly added bookmark must not be clobbered by async load", "https://fresh.example.com" in urls)
        assertFalse("Expired snapshot markdown file should be deleted during startup purge", expiredMd.exists())
        assertTrue("snap_expired_cold_1" in fresh.browserDisk.purgedSnapshotTombstones)
    }
}
