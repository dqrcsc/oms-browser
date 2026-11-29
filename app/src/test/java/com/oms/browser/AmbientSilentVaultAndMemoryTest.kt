package com.oms.browser

import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultRelatedLookupManager
import com.oms.browser.vault.VaultReviewStatus
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class AmbientSilentVaultAndMemoryTest {

    private fun samplePaperItem(captureId: String = "cap_paper_kv_1"): PendingVaultReviewItem =
        PendingVaultReviewItem(
            captureId = captureId,
            sourceKind = VaultSourceKind.PAPER,
            canonicalUrl = "https://arxiv.org/abs/2601.11223",
            title = "KV Cache Compression via Block Anchors",
            authorOrChannel = "Alice et al.",
            englishSlug = "kv_cache_block_anchors",
            rawBodyMarkdown = "Abstract: Block-anchored KV compression cuts memory usage by 62%.",
            takeaways = listOf("块锚点压缩 KV Cache 显存", "长上下文推理精度保持无损"),
            triage = VaultTriageChoice.PROCESS_LATER,
            personalThought = "可以借鉴到浏览器本地快照缓存。"
        )

    @Test
    fun `approveAndDeposit delivers silently via mac_vault_deposit without launching ShareReceiverActivity`() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val db = OmsBrowserDb(app, dbName = null)
        val bridgeCalls = mutableListOf<Pair<String, JSONObject>>()
        val recordedLocalNotes = mutableListOf<Triple<String, String, String>>()

        val manager = AmbientVaultManager(
            appContext = app,
            scope = app.runtime.scope,
            settings = app.runtime.settings,
            aiClient = app.runtime.aiClient,
            onRecordLocalCuratedNote = { title, url, summary ->
                recordedLocalNotes.add(Triple(title, url, summary))
            },
            db = db,
            bridgeCall = { method, params ->
                bridgeCalls.add(method to params)
                JSONObject()
                    .put("ok", true)
                    .put("deposited", true)
                    .put(
                        "depositedRelativePaths",
                        JSONArray().put("01_inputs/papers/2026_11_29_kv.md")
                    )
            }
        )

        val item = samplePaperItem("cap_silent_online")
        manager.items.add(item)
        db.upsertAmbientItem(item)

        val ok = manager.approveAndDeposit(item.captureId)
        assertTrue(ok)

        assertEquals(1, bridgeCalls.size)
        assertEquals("mac.vault.deposit", bridgeCalls[0].first)
        val payload = bridgeCalls[0].second
        assertTrue(payload.getBoolean("approvedByUser"))
        assertEquals("PAPER", payload.getString("sourceKind"))
        assertTrue(payload.getString("rawSourceMarkdown").contains("Block-anchored KV compression"))
        assertTrue(payload.optString("companionNoteMarkdown").contains("type: source_note"))
        assertTrue(payload.optString("personalThoughtSeedMarkdown").contains("status: seed"))

        val updated = manager.items.first { it.captureId == item.captureId }
        assertEquals(VaultReviewStatus.APPROVED_DEPOSITED, updated.status)
        assertEquals("DEPOSITED", updated.deliveryState)
        assertEquals(listOf("01_inputs/papers/2026_11_29_kv.md"), updated.depositedPaths)

        // Persisted to SQLite DB
        val persisted = db.listAmbientItems().first { it.captureId == item.captureId }
        assertEquals(VaultReviewStatus.APPROVED_DEPOSITED, persisted.status)
        assertEquals("DEPOSITED", persisted.deliveryState)
        assertEquals(listOf("01_inputs/papers/2026_11_29_kv.md"), persisted.depositedPaths)

        // Local curated note recorded, and ZERO foreground ShareReceiverActivity started
        assertEquals(1, recordedLocalNotes.size)
        assertNull(Shadows.shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `approveAndDeposit queues when MAC_OFFLINE and flushPendingVaultDeposits delivers when Mac comes online`() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val db = OmsBrowserDb(app, dbName = null)
        var macOnline = false
        var callCount = 0

        val manager = AmbientVaultManager(
            appContext = app,
            scope = app.runtime.scope,
            settings = app.runtime.settings,
            aiClient = app.runtime.aiClient,
            onRecordLocalCuratedNote = { _, _, _ -> },
            db = db,
            bridgeCall = { method, _ ->
                callCount++
                assertEquals("mac.vault.deposit", method)
                if (!macOnline) {
                    JSONObject()
                        .put("ok", false)
                        .put("code", "MAC_OFFLINE")
                        .put("retryable", true)
                } else {
                    JSONObject()
                        .put("ok", true)
                        .put("deposited", true)
                        .put(
                            "depositedRelativePaths",
                            JSONArray()
                                .put("01_inputs/papers/2026_11_29_kv.md")
                                .put("01_inputs/papers/ai_readings/2026_11_29_kv_note.md")
                        )
                }
            }
        )

        val item = samplePaperItem("cap_offline_queue")
        manager.items.add(item)
        db.upsertAmbientItem(item)

        val approved = manager.approveAndDeposit(item.captureId)
        assertTrue(approved)
        assertEquals(1, callCount)
        assertNull(Shadows.shadowOf(app).nextStartedActivity)

        val queued = manager.items.first { it.captureId == item.captureId }
        assertEquals(VaultReviewStatus.APPROVED_DEPOSITED, queued.status)
        assertEquals("QUEUED_FOR_MAC", queued.deliveryState)
        assertTrue(queued.depositedPaths.isEmpty())

        // Still offline -> flush delivers 0
        assertEquals(0, manager.flushPendingVaultDeposits())

        // Mac comes back online -> flush delivers silently and updates receipts
        macOnline = true
        val flushed = manager.flushPendingVaultDeposits()
        assertEquals(1, flushed)

        val delivered = manager.items.first { it.captureId == item.captureId }
        assertEquals("DEPOSITED", delivered.deliveryState)
        assertEquals(
            listOf(
                "01_inputs/papers/2026_11_29_kv.md",
                "01_inputs/papers/ai_readings/2026_11_29_kv_note.md"
            ),
            delivered.depositedPaths
        )

        val persisted = db.listAmbientItems().first { it.captureId == item.captureId }
        assertEquals("DEPOSITED", persisted.deliveryState)
        assertEquals(delivered.depositedPaths, persisted.depositedPaths)
    }

    @Test
    fun `VaultRelatedLookupManager queries mac_vault_search_related, caches per normalized URL, and degrades gracefully offline`() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        var calls = 0
        var offline = false

        val lookup = VaultRelatedLookupManager(
            scope = app.runtime.scope,
            bridgeCall = { method, params ->
                calls++
                assertEquals("mac.vault.search_related", method)
                if (offline) {
                    JSONObject().put("ok", false).put("code", "MAC_OFFLINE")
                } else {
                    assertTrue(params.optString("title").contains("Ontology"))
                    JSONObject()
                        .put("ok", true)
                        .put(
                            "items",
                            JSONArray().put(
                                JSONObject()
                                    .put("relativePath", "02_notes/ontology_engineering.md")
                                    .put("title", "本体论与知识工程")
                                    .put("kind", "note")
                                    .put("excerpt", "系统梳理本体论建模与知识图谱落地方法")
                                    .put("score", 42.5)
                            )
                        )
                }
            }
        )

        val firstHits = lookup.lookupRelated(
            title = "Agentic Ontology Engineering",
            url = "https://example.com/posts/ontology/?utm_source=twitter#top"
        )
        assertEquals(1, calls)
        assertEquals(1, firstHits.size)
        assertEquals("02_notes/ontology_engineering.md", firstHits[0].relativePath)
        assertEquals("本体论与知识工程", firstHits[0].title)
        assertEquals("note", firstHits[0].kind)
        assertEquals(42.5, firstHits[0].score, 0.001)

        // Second call with equivalent normalized URL hits memory cache (0 additional bridge calls)
        val cachedHits = lookup.lookupRelated(
            title = "Agentic Ontology Engineering",
            url = "https://example.com/posts/ontology"
        )
        assertEquals(1, calls)
        assertEquals(firstHits, cachedHits)

        // Offline degrades gracefully to empty list without crashing
        offline = true
        val offlineHits = lookup.lookupRelated(
            title = "Another Uncached Topic",
            url = "https://example.com/posts/uncached"
        )
        assertEquals(2, calls)
        assertTrue(offlineHits.isEmpty())
    }

    @Test
    fun `shouldTriggerAmbientDwell enforces foreground and active scroll or video engagement`() {
        // Backgrounded -> always false even with scroll or video progress
        assertFalse(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 500,
                isAppInForeground = false,
                hasVideoProgress = false
            )
        )
        assertFalse(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 0,
                isAppInForeground = false,
                hasVideoProgress = true
            )
        )

        // Foreground but zero / insufficient engagement -> false
        assertFalse(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 0,
                isAppInForeground = true,
                hasVideoProgress = false
            )
        )
        assertFalse(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 119,
                isAppInForeground = true,
                hasVideoProgress = false
            )
        )

        // Foreground + scrolled >= 120px -> true
        assertTrue(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 120,
                isAppInForeground = true,
                hasVideoProgress = false
            )
        )

        // Foreground + video progress (>= 10s) -> true even without scroll
        assertTrue(
            AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = 0,
                isAppInForeground = true,
                hasVideoProgress = true
            )
        )
    }
}
