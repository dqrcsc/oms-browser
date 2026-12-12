package com.oms.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.protocol.BrowserAgentEngine
import com.oms.browser.protocol.DEFAULT_ACTIVE_SNAPSHOT_TTL_MS
import com.oms.browser.protocol.DurableProtocolStoreIo
import com.oms.browser.protocol.ScopePolicy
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

/** Regression tests for the 1.2.0 startup, persistence, and PDF memory optimizations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class PerformanceOptimizationTest {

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
    fun coldExternalTabStaysActiveAndDoesNotOverwriteUnloadedSession() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val fresh = BrowserRuntimeHub(app)
        val file = File(app.filesDir, "state/tabs_state.json")
        val previous = """{"activeTabId":"old","tabs":[{"tabId":"old","url":"https://example.org/old","scrollY":88}]}"""
        file.writeText(previous)
        fresh.initializeAsync()
        val incoming = fresh.tabPool.openHumanTab("https://example.org/new", switchToTab = true)
        fresh.flushTabsStateAsync()
        assertEquals(previous, file.readText())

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
