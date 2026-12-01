package com.oms.browser

import android.net.Uri
import com.oms.browser.diagnostics.DeviceForensicsAndReporter
import com.oms.browser.ipc.BrowserSnapshotProvider
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class BrowserAppSmokeTest {

    @Test
    fun `application initializes runtime, persists snapshot file, and serves read-only ParcelFileDescriptor via provider`() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        Robolectric.buildContentProvider(BrowserSnapshotProvider::class.java)
            .create("${app.packageName}.snapshots")
        assertNotNull(app.runtime)

        val snap = LReadSnapshot(
            snapshotId = "snap_robo_001",
            canonicalUrl = "https://release.example.com/v2?access_token=secret",
            title = "Robolectric 快照流验证",
            completeness = ContentCompleteness.FULL,
            blocks = listOf(
                PageBlock("b001", "h1", "发布说明"),
                PageBlock("b002", "p", "支持通过 ParcelFileDescriptor 零拷贝传输大体积页面快照。")
            )
        )
        val written = app.runtime.persistSnapshotFile(snap)
        assertTrue(written.exists())

        val uri = Uri.parse("content://${app.packageName}.snapshots/snapshot/snap_robo_001")
        app.contentResolver.openInputStream(uri).use { stream ->
            assertNotNull(stream)
            val text = stream!!.bufferedReader(Charsets.UTF_8).readText()
            assertTrue(text.contains("[#b002] 支持通过 ParcelFileDescriptor 零拷贝传输大体积页面快照。"))
            // Token must be stripped from persisted snapshot markdown!
            assertEquals(false, text.contains("access_token=secret"))
        }

        // Write mode must be rejected by immutable snapshot provider
        val rejectedWrite = runCatching { app.contentResolver.openOutputStream(uri, "w") }.isFailure
        assertTrue("Immutable snapshot provider must reject write mode", rejectedWrite)
    }

    @Test
    fun `zero-ADB redacted report generator and atomic tab session persistence work cleanly`() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.runtime.tabPool.openHumanTab("https://docs.example.com/guide", switchToTab = true)
        app.runtime.persistTabsStateNow()

        val tabsFile = java.io.File(java.io.File(app.filesDir, "state"), "tabs_state.json")
        assertTrue("Atomic tab state file should exist on disk", tabsFile.exists())
        val parsedTabs = org.json.JSONObject(tabsFile.readText()).getJSONArray("tabs")
        val savedUrls = (0 until parsedTabs.length()).map { parsedTabs.getJSONObject(it).getString("url") }
        assertTrue("Saved tab URLs should include opened human tab", "https://docs.example.com/guide" in savedUrls)

        val report = DeviceForensicsAndReporter.buildRedactedVerificationReport(app, app.runtime)
        assertTrue(report.contains("# 青简浏览器 P1–P4 真机脱敏验收报告"))
        assertTrue(report.contains("历史进程退出取证记录"))
        assertTrue(report.contains("持久化任务与页面快照计数"))
    }
}
