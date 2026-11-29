package com.oms.browser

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
}
