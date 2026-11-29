package com.oms.browser

import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.ai.CompanionChatMessage
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.page.TextQuoteSelector
import com.oms.browser.protocol.ClaimItem
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.CitationItem
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.protocol.SelectedTabSource
import com.oms.browser.protocol.TaskRecord
import com.oms.browser.protocol.TaskScenario
import com.oms.browser.protocol.TaskState
import com.oms.browser.protocol.VerifiedAnswer
import com.oms.browser.tabs.MobileTabComparison
import com.oms.browser.ui.extractBlockAnchors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class StreamingAndComparisonM1Test {

    private fun sampleTaskRecord(
        taskId: String = "tabs_test_1",
        state: TaskState = TaskState.COMPLETED,
        adoptedCount: Int = 2,
        includeAnswer: Boolean = true
    ): TaskRecord {
        val snapA = LReadSnapshot(
            snapshotId = "snap_a",
            canonicalUrl = "https://docs.alpha.example/specs",
            title = "Alpha Specs",
            completeness = ContentCompleteness.FULL,
            blocks = listOf(PageBlock("b1", "p", "Alpha body"))
        )
        val snapB = LReadSnapshot(
            snapshotId = "snap_b",
            canonicalUrl = "https://docs.beta.example/specs",
            title = "Beta Specs",
            completeness = ContentCompleteness.FULL,
            blocks = listOf(PageBlock("b1", "p", "Beta body"))
        )
        val adopted = linkedMapOf<String, LReadSnapshot>().apply {
            if (adoptedCount >= 1) put("A", snapA)
            if (adoptedCount >= 2) put("B", snapB)
        }
        val targets = linkedMapOf(
            "A" to snapA.canonicalUrl,
            "B" to snapB.canonicalUrl
        )
        val claims = listOf(
            ClaimItem(
                statement = "最低 Android 版本",
                judgment = ClaimJudgment.RESTRICTED,
                citations = listOf(
                    CitationItem("A", "snap_a", TextQuoteSelector("q1", "b1", "Android 12")),
                    CitationItem("B", "snap_b", TextQuoteSelector("q2", "b1", "Android 13"))
                )
            ),
            ClaimItem(
                statement = "内存容量",
                judgment = ClaimJudgment.SUPPORTED,
                citations = listOf(
                    CitationItem("A", "snap_a", TextQuoteSelector("q3", "b1", "16 GB")),
                    CitationItem("B", "snap_b", TextQuoteSelector("q4", "b1", "16 GB"))
                )
            ),
            ClaimItem(
                statement = "离线模式支持",
                judgment = ClaimJudgment.CONFLICT,
                citations = listOf(
                    CitationItem("A", "snap_a", TextQuoteSelector("q5", "b1", "支持")),
                    CitationItem("B", "snap_b", TextQuoteSelector("q6", "b1", "不支持"))
                )
            ),
            ClaimItem(
                statement = "保修期限",
                judgment = ClaimJudgment.UNVERIFIED,
                citations = emptyList()
            )
        )
        val answer = if (includeAnswer) {
            VerifiedAnswer(
                answerId = "ans_1",
                taskId = taskId,
                markdownSummary = "已完成两页规格对照。",
                claims = claims,
                adoptedSnapshotIds = listOf("snap_a", "snap_b"),
                processingTargetUsed = ProcessingTarget.ON_DEVICE
            )
        } else null

        return TaskRecord(
            taskId = taskId,
            scenario = TaskScenario.MULTI_PAGE_VERIFY,
            question = "对比两款产品的系统与硬件要求",
            scopePolicy = ScopePolicy(allowedHosts = setOf("docs.alpha.example", "docs.beta.example")),
            requestedTarget = ProcessingTarget.ON_DEVICE,
            pageTargets = targets,
            taskVersion = 2L,
            state = state,
            adoptedSnapshots = adopted,
            finalAnswer = answer,
            selectedTabs = mapOf(
                "A" to SelectedTabSource("tab_a", "doc_a"),
                "B" to SelectedTabSource("tab_b", "doc_b")
            )
        )
    }

    @Test
    fun exportTaskAsMarkdownRendersTableWithJudgmentsCellValuesAndSourceUrls() {
        val record = sampleTaskRecord()
        val md = MobileTabComparison.exportTaskAsMarkdown(record)

        assertTrue("Expected question in Markdown:\n$md", md.contains("对比两款产品的系统与硬件要求"))
        assertTrue("Expected SUPPORTED label '一致':\n$md", md.contains("一致"))
        assertTrue("Expected CONFLICT label '冲突':\n$md", md.contains("冲突"))
        assertTrue("Expected RESTRICTED label '条件不同':\n$md", md.contains("条件不同"))
        assertTrue("Expected UNVERIFIED label '待核实':\n$md", md.contains("待核实"))
        assertTrue("Expected cell value Android 12:\n$md", md.contains("Android 12"))
        assertTrue("Expected cell value Android 13:\n$md", md.contains("Android 13"))
        assertTrue("Expected cell value 16 GB:\n$md", md.contains("16 GB"))
        assertTrue("Expected source URL A:\n$md", md.contains("https://docs.alpha.example/specs"))
        assertTrue("Expected source URL B:\n$md", md.contains("https://docs.beta.example/specs"))
        assertTrue("Expected Markdown table header separator:\n$md", md.contains("| --- |"))
    }

    @Test
    fun formatProgressBadgeShowsFractionWhileCollectingAndNullWhenCompletedOrIdle() {
        val collecting = sampleTaskRecord(state = TaskState.COLLECTING, adoptedCount = 1, includeAnswer = false)
        assertEquals("1/2", MobileTabComparison.formatProgressBadge(collecting, true))
        assertNull(MobileTabComparison.formatProgressBadge(collecting, false))

        val completed = sampleTaskRecord(state = TaskState.COMPLETED, adoptedCount = 2, includeAnswer = true)
        assertNull(MobileTabComparison.formatProgressBadge(completed, true))
        assertNull(MobileTabComparison.formatProgressBadge(completed, false))

        val cancelled = sampleTaskRecord(state = TaskState.CANCELLED, adoptedCount = 1, includeAnswer = false)
        assertNull(MobileTabComparison.formatProgressBadge(cancelled, true))

        assertNull(MobileTabComparison.formatProgressBadge(null, true))
    }

    @Test
    fun perTaskTrackingAllowsConcurrentDistinctTasksAndIndependentCancellation() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val runtime = app.runtime
        val pool = runtime.tabPool
        val comparison = runtime.tabComparison

        val tabA = pool.openHumanTab("https://alpha.example/p1", switchToTab = false)
        val tabB = pool.openHumanTab("https://beta.example/p2", switchToTab = false)
        val id1 = "tabs_concurrent_1"
        val id2 = "tabs_concurrent_2"

        try {
            assertTrue("First task should start", comparison.start(listOf(tabA, tabB), "Compare 1", null, id = id1))
            assertTrue("Second distinct task should start concurrently without global busy lock",
                comparison.start(listOf(tabA, tabB), "Compare 2", null, id = id2))

            assertTrue("Task 1 should be tracked as busy", comparison.isTaskBusy(id1))
            assertTrue("Task 2 should be tracked as busy", comparison.isTaskBusy(id2))
            assertTrue("Aggregate busy flag should be true while tasks run", comparison.busy)
            assertFalse("Same taskId cannot start twice concurrently",
                comparison.start(listOf(tabA, tabB), "Duplicate", null, id = id1))

            // Cancelling task 1 must NOT cancel task 2
            comparison.cancelTask(id1, "USER_CANCELLED")
            assertEquals(TaskState.CANCELLED, runtime.localCoordinator.getTask(id1)?.state)
            assertTrue("Task 2 must remain running after cancelling task 1", comparison.isTaskBusy(id2))
            assertTrue("Aggregate busy flag must remain true while task 2 is active", comparison.busy)

            // Cancelling task 2 clears the remaining task
            comparison.cancelTask(id2, "USER_CANCELLED")
            assertEquals(TaskState.CANCELLED, runtime.localCoordinator.getTask(id2)?.state)
            assertTrue("History should contain both tasks sorted descending",
                comparison.historyTasks.map { it.taskId }.containsAll(listOf(id1, id2)))
        } finally {
            pool.closeTab(tabA.tabId)
            pool.closeTab(tabB.tabId)
        }
    }

    @Test
    fun parseSseGeminiDeltaSkipsThoughtPartsAndExtractsText() {
        val thoughtOnly = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"internal chain of thought"}]}}]}"""
        assertEquals("", BrowserAiClient.parseSseGeminiDelta(thoughtOnly))

        val mixed = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"核心结论 "},{"text":"[#b001]"}]}}]}"""
        assertEquals("核心结论 [#b001]", BrowserAiClient.parseSseGeminiDelta(mixed))

        val withDataPrefix = """data: {"candidates":[{"content":{"parts":[{"text":"增量输出"}]}}]}"""
        assertEquals("增量输出", BrowserAiClient.parseSseGeminiDelta(withDataPrefix))

        assertEquals("", BrowserAiClient.parseSseGeminiDelta("[DONE]"))
        assertEquals("", BrowserAiClient.parseSseGeminiDelta(""))
        assertEquals("", BrowserAiClient.parseSseGeminiDelta("{not-valid-json"))
    }

    @Test
    fun parseSseOpenAiDeltaHandlesChatCompletionsAndResponsesApi() {
        val chatChunk = """{"choices":[{"delta":{"content":"KV Cache 压缩"}}]}"""
        assertEquals("KV Cache 压缩", BrowserAiClient.parseSseOpenAiDelta(chatChunk))

        val chatRoleOnly = """{"choices":[{"delta":{"role":"assistant"}}]}"""
        assertEquals("", BrowserAiClient.parseSseOpenAiDelta(chatRoleOnly))

        val responsesDelta = """{"type":"response.output_text.delta","delta":"[#b002] 内存降低 60%"}"""
        assertEquals("[#b002] 内存降低 60%", BrowserAiClient.parseSseOpenAiDelta(responsesDelta))

        val responsesOther = """{"type":"response.completed","response":{"id":"resp_1"}}"""
        assertEquals("", BrowserAiClient.parseSseOpenAiDelta(responsesOther))

        assertEquals("", BrowserAiClient.parseSseOpenAiDelta("[DONE]"))
        assertEquals("", BrowserAiClient.parseSseOpenAiDelta("data: [DONE]"))
        assertEquals("", BrowserAiClient.parseSseOpenAiDelta("   "))
        assertEquals("", BrowserAiClient.parseSseOpenAiDelta("invalid-json"))
    }

    @Test
    fun streamCompanionChatOnDeviceStaysStrictlyLocalEvenWithUnreachableCloudConfig() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val aiClient = app.runtime.aiClient
        val previousCfg = aiClient.loadConfig()
        try {
            // Configure a live cloud provider pointing to an unreachable port to prove zero HTTP calls occur
            aiClient.saveConfig(
                AiEndpointConfig(
                    provider = AiProviderKind.GEMINI,
                    apiKey = "AIzaFakeKeyForIsolationTest123456",
                    baseUrl = "http://127.0.0.1:1/v1beta",
                    modelName = "gemini-4-hydrogen"
                )
            )
            val snap = LReadSnapshot(
                snapshotId = "snap_local_iso",
                canonicalUrl = "https://arxiv.org/abs/2501.99999",
                title = "KV Cache Pruning Study",
                completeness = ContentCompleteness.FULL,
                blocks = listOf(
                    PageBlock("b001", "h1", "KV Cache Pruning Study"),
                    PageBlock("b002", "p", "Our token pruning method reduces KV cache memory by 60% without accuracy loss."),
                    PageBlock("b003", "p", "Limitations: evaluated only on English benchmarks up to 32k context.")
                )
            )
            val deltas = mutableListOf<String>()
            val result = aiClient.streamCompanionChatBlocking(
                snapshot = snap,
                history = listOf(CompanionChatMessage(role = "user", content = "Earlier turn")),
                question = "KV cache memory pruning",
                target = ProcessingTarget.ON_DEVICE,
                onDelta = { deltas.add(it) }
            )
            assertTrue("Expected onDelta callback to fire", deltas.isNotEmpty())
            assertEquals(deltas.joinToString(""), result)
            assertTrue("Expected honest on-device label:\n$result", result.contains("本机检索与原文摘录 · 未外发云端"))
            assertTrue("Expected matched block anchor [#b002] in local excerpt:\n$result", result.contains("[#b002]"))
            assertTrue("Expected matched block text in local excerpt:\n$result", result.contains("60%"))
        } finally {
            aiClient.saveConfig(previousCfg)
        }
    }

    @Test
    fun extractBlockAnchorsReturnsUniqueOrderedAnchors() {
        val md = """
            ## 核心结论
            - 内存降低 60% [#b002]，详见引言 [#b001]。
            - 再次引用 [#b002] 与段落 [#p3] 以及选区 [#sel_1]。
            - 忽略非法格式 [#abc] 或 [b004]。
        """.trimIndent()
        assertEquals(
            listOf("b002", "b001", "p3", "sel_1"),
            extractBlockAnchors(md)
        )
        assertEquals(emptyList<String>(), extractBlockAnchors("无锚点纯文本"))
    }
}
