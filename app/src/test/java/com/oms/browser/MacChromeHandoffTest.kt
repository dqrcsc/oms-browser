package com.oms.browser

import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class MacChromeHandoffTest {

    @Test
    fun rejectsNonHttpAndBlankUrlsWithoutCallingBridgeOrQueueing() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "handoff_invalid_${System.nanoTime()}.db")
        var bridgeCalls = 0
        val mgr = MacChromeHandoffManager(
            db = db,
            bridgeCall = { _, _ ->
                bridgeCalls++
                JSONObject().put("ok", true).put("status", "OPENED_IN_CHROME")
            }
        )

        val badUrls = listOf(
            "javascript:alert(1)",
            "file:///etc/hosts",
            "",
            "   ",
            "chrome://settings",
            "ftp://example.com/file.zip"
        )
        for (bad in badUrls) {
            val outcome = mgr.sendUrlToMacChrome(bad, "Bad", openInBackground = false)
            assertEquals("Expected REJECTED_INVALID_URL for $bad", MacHandoffStatus.REJECTED_INVALID_URL, outcome.status)
        }

        assertEquals(0, bridgeCalls)
        assertEquals(0, db.listPendingMacHandoffs().size)
        assertEquals(0, mgr.pendingOfflineCount)
        db.close()
    }

    @Test
    fun sendsOnlineForegroundAndBackgroundUrlsViaOpenUrlRpc() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "handoff_online_${System.nanoTime()}.db")
        val calls = mutableListOf<Pair<String, JSONObject>>()
        val mgr = MacChromeHandoffManager(
            db = db,
            bridgeCall = { method, params ->
                calls.add(method to JSONObject(params.toString()))
                val bg = params.optBoolean("openInBackground", false)
                JSONObject()
                    .put("ok", true)
                    .put("status", if (bg) "OPENED_IN_CHROME_BACKGROUND" else "OPENED_IN_CHROME")
                    .put("peerName", "StudioMac")
            }
        )

        val fg = mgr.sendUrlToMacChrome("https://arxiv.org/abs/2501.00001", "Paper", openInBackground = false)
        assertEquals(MacHandoffStatus.OPENED_ON_MAC, fg.status)
        assertEquals("StudioMac", fg.peerName)
        assertEquals("mac.chrome.open_url", calls[0].first)
        assertFalse(calls[0].second.optBoolean("openInBackground"))
        assertEquals("https://arxiv.org/abs/2501.00001", calls[0].second.optString("url"))
        assertTrue(calls[0].second.optString("requestId").isNotBlank())

        val bg = mgr.sendUrlToMacChrome("https://github.com/dqrcsc/oms-browser", "Repo", openInBackground = true)
        assertEquals(MacHandoffStatus.OPENED_ON_MAC_BACKGROUND, bg.status)
        assertEquals("StudioMac", bg.peerName)
        assertEquals("mac.chrome.open_url", calls[1].first)
        assertTrue(calls[1].second.optBoolean("openInBackground"))

        assertEquals(0, db.listPendingMacHandoffs().size)
        db.close()
    }

    @Test
    fun queuesOfflineOnMacOfflineOrHostUnavailableAndFlushesViaEnqueueOfflineOnly() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "handoff_offline_${System.nanoTime()}.db")
        var mode = "MAC_OFFLINE"
        val calledMethods = mutableListOf<String>()
        val flushedRequestIds = mutableListOf<String>()

        val mgr = MacChromeHandoffManager(
            db = db,
            bridgeCall = { method, params ->
                calledMethods.add(method)
                when (mode) {
                    "MAC_OFFLINE" -> JSONObject().put("ok", false).put("code", "MAC_OFFLINE")
                    "HOST_UNAVAILABLE" -> JSONObject().put("ok", false).put("code", "HOST_UNAVAILABLE")
                    else -> {
                        if (method == "mac.chrome.enqueue_offline") {
                            flushedRequestIds.add(params.optString("requestId"))
                            JSONObject().put("ok", true).put("status", "QUEUED_FOR_USER").put("peerName", "StudioMac")
                        } else {
                            JSONObject().put("ok", true).put("status", "OPENED_IN_CHROME").put("peerName", "StudioMac")
                        }
                    }
                }
            }
        )

        val q1 = mgr.sendUrlToMacChrome("https://arxiv.org/abs/2501.00001", "Paper 1", openInBackground = false)
        assertEquals(MacHandoffStatus.QUEUED_OFFLINE, q1.status)
        assertEquals(1, db.listPendingMacHandoffs().size)
        assertEquals(1, mgr.pendingOfflineCount)

        mode = "HOST_UNAVAILABLE"
        val q2 = mgr.sendUrlToMacChrome("https://docs.example.com/v2", "Docs 2", openInBackground = true)
        assertEquals(MacHandoffStatus.QUEUED_OFFLINE, q2.status)
        assertEquals(2, db.listPendingMacHandoffs().size)
        assertEquals(2, mgr.pendingOfflineCount)

        // Mac reconnects: flush must use mac.chrome.enqueue_offline (NEVER mac.chrome.open_url)
        calledMethods.clear()
        mode = "ONLINE"
        val flushed = mgr.flushOfflineQueue()
        assertEquals(2, flushed)
        assertEquals(0, db.listPendingMacHandoffs().size)
        assertEquals(0, mgr.pendingOfflineCount)
        assertEquals(listOf("mac.chrome.enqueue_offline", "mac.chrome.enqueue_offline"), calledMethods)
        assertEquals(listOf(q1.requestId, q2.requestId), flushedRequestIds)
        db.close()
    }

    @Test
    fun sendsBatchToMacChromeCleanlyOnlineAndOffline() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "handoff_batch_${System.nanoTime()}.db")
        var online = true
        val sentUrls = mutableListOf<String>()
        val mgr = MacChromeHandoffManager(
            db = db,
            bridgeCall = { method, params ->
                if (!online) {
                    JSONObject().put("ok", false).put("code", "MAC_OFFLINE")
                } else {
                    assertEquals("mac.chrome.open_url", method)
                    sentUrls.add(params.optString("url"))
                    val bg = params.optBoolean("openInBackground", false)
                    JSONObject()
                        .put("ok", true)
                        .put("status", if (bg) "OPENED_IN_CHROME_BACKGROUND" else "OPENED_IN_CHROME")
                        .put("peerName", "WorkMac")
                }
            }
        )

        val onlineBatch = mgr.sendBatchToMacChrome(
            items = listOf(
                "https://github.com/dqrcsc" to "GitHub",
                "javascript:void(0)" to "Bad",
                "https://arxiv.org/list/cs.AI/recent" to "arXiv AI"
            ),
            openInBackground = true
        )
        assertEquals(3, onlineBatch.totalRequested)
        assertEquals(2, onlineBatch.openedCount)
        assertEquals(0, onlineBatch.queuedCount)
        assertEquals(1, onlineBatch.rejectedCount)
        assertEquals("WorkMac", onlineBatch.peerName)
        assertEquals(
            listOf("https://github.com/dqrcsc", "https://arxiv.org/list/cs.AI/recent"),
            sentUrls
        )

        online = false
        val offlineBatch = mgr.sendBatchToMacChrome(
            items = listOf(
                "https://example.com/tab1" to "Tab 1",
                "https://example.com/tab2" to "Tab 2"
            ),
            openInBackground = false
        )
        assertEquals(2, offlineBatch.totalRequested)
        assertEquals(0, offlineBatch.openedCount)
        assertEquals(2, offlineBatch.queuedCount)
        assertEquals(2, db.listPendingMacHandoffs().size)
        assertEquals(2, mgr.pendingOfflineCount)
        db.close()
    }

    @Test
    fun persistsDefaultOpenInBackgroundPreference() {
        val app = RuntimeEnvironment.getApplication()
        val db = OmsBrowserDb(app, dbName = "handoff_pref_${System.nanoTime()}.db")
        val mgr1 = MacChromeHandoffManager(
            context = app,
            db = db,
            bridgeCall = { _, _ -> JSONObject().put("ok", true) }
        )
        mgr1.defaultOpenInBackground = true
        assertTrue(mgr1.defaultOpenInBackground)

        val mgr2 = MacChromeHandoffManager(
            context = app,
            db = db,
            bridgeCall = { _, _ -> JSONObject().put("ok", true) }
        )
        assertTrue(mgr2.defaultOpenInBackground)
        mgr2.defaultOpenInBackground = false
        db.close()
    }
}
