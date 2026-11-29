package com.oms.browser.protocol

import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class TabComparisonEvidenceTest {
    private fun snapshot(page: String, value: String) = LReadSnapshot("s$page", "https://test.example/same", page,
        blocks = listOf(PageBlock("b1", "p", "文档版次 v2")),
        tables = listOf(ExtractedTable("b2", "", listOf("字段", "要求"), listOf(listOf("最低 Android", value)))))
    private val a = snapshot("A", "12")
    private val b = snapshot("B", "13")
    private val pages = linkedMapOf("A" to a, "B" to b)
    private val evidence = TabComparisonEvidence(pages, pages.keys)

    @Test fun sameUrlTabsRemainDistinctAndPreserveCellCoordinates() {
        val row = evidence.localRows().single()
        assertEquals(ClaimJudgment.RESTRICTED, row.judgment)
        assertEquals(listOf("12", "13"), row.citations.map { it.selector.exact })
        assertEquals(listOf("sA", "sB"), row.citations.map { it.snapshotId })
        assertTrue(row.citations.all { it.tableRow == 0 && it.tableColumn == 1 })
    }

    @Test fun cloudCanOnlyCiteSuppliedReferencesAndCorrectPages() {
        fun response(aRef: String, bRef: String, judgment: String) =
            """{"rows":[{"dimension":"最低 Android","judgment":"$judgment","refs":{"A":"$aRef","B":"$bRef"}}]}"""
        val row = evidence.modelRows(response("A_1", "B_3", "CONFLICT")).single()
        assertEquals(ClaimJudgment.CONFLICT, row.judgment)
        assertEquals(listOf("12", "13"), row.citations.map { it.selector.exact })
        for (bad in listOf("fake", "A_1")) {
            val invalid = evidence.modelRows(response("A_1", bad, "SUPPORTED")).single()
            assertEquals(ClaimJudgment.UNVERIFIED, invalid.judgment)
            assertEquals(listOf("A"), invalid.citations.map { it.pageId })
        }
        assertEquals(ClaimJudgment.UNVERIFIED, evidence.modelRows(response("A_1", "B_3", "other")).single().judgment)
    }

    @Test fun modelCannotRetitleOrMixEditionColumnsEvenWhenValuesMatch() {
        val pro = a.copy(tables = listOf(ExtractedTable("t", "", listOf("专业版 / 容量", "指标", "标准版 / 容量"),
            listOf(listOf("16 GB", "内存", "16 GB")), rowHeaderColumns = listOf(listOf(1)))))
        val basic = b.copy(tables = listOf(ExtractedTable("t", "", listOf("指标", "标准版 / 容量"), listOf(listOf("内存", "16 GB")))))
        val data = TabComparisonEvidence(linkedMapOf("A" to pro, "B" to basic), setOf("A", "B"))
        fun claims(aRef: String) = data.modelRows("""{"rows":[{"dimension":"内存 · 专业版 / 容量","judgment":"SUPPORTED","refs":{"A":"$aRef","B":"B_4"}}]}""").single()
        val mixed = claims("A_1")
        assertEquals(ClaimJudgment.UNVERIFIED, mixed.judgment)
        assertEquals(listOf("A"), mixed.citations.map { it.pageId })
        assertEquals(0, mixed.citations.single().tableColumn)
        assertEquals("内存 · 标准版 / 容量", claims("A_2").statement)
    }

    @Test fun missingOrAmbiguousFieldsCannotImplyAgreement() {
        val partial = TabComparisonEvidence(mapOf("A" to a), pages.keys)
        assertEquals(ClaimJudgment.UNVERIFIED, partial.localRows().single().judgment)
        val duplicate = a.copy(tables = a.tables + a.tables.single().copy(anchorId = "b3"))
        val row = TabComparisonEvidence(mapOf("A" to duplicate, "B" to b), pages.keys).localRows().single()
        assertEquals(listOf("B"), row.citations.map { it.pageId })
        assertEquals(ClaimJudgment.UNVERIFIED, row.judgment)
    }

    @Test fun overBudgetTextIsNeitherSentNorAcceptedAsEvidence() {
        val long = a.copy(blocks = listOf(PageBlock("p", "p", "NEVER_SHARE".repeat(60))))
        val bounded = TabComparisonEvidence(mapOf("A" to long), setOf("A", "B"), budgetPerPage = 130)
        assertFalse(bounded.prompt.contains("NEVER_SHARE"))
        assertEquals(setOf("A"), bounded.limitedPages)
        assertFalse(bounded.prompt.contains("sB"))
    }

    @Test fun restartPreservesFrozenSourcesAndExactCellInsteadOfRepeatingComparison() {
        val store = Files.createTempFile("tab-compare", ".json").toFile()
        try {
            fun open() = QingJianTaskCoordinator(browserEngine = BrowserAgentEngine(), persistenceFile = store)
            val engine = open()
            val sources = mapOf("A" to SelectedTabSource("t1","d1"), "B" to SelectedTabSource("t2","d2"))
            engine.createMultiPageVerificationTask("t","compare",linkedMapOf("A" to a.canonicalUrl, "B" to b.canonicalUrl),
                ScopePolicy(allowedHosts = setOf("test.example")), selectedTabs = sources)
            val storedB = b.copy(tables = listOf(b.tables.single().copy(rowHeaderColumns = listOf(listOf(0)))))
            pages.forEach { (page, snap) -> engine.onPageEvidenceDelivered("t", page, if (page == "B") storedB else snap) }
            engine.generateAndCommitAnswer("t") { record, adopted, missing ->
                assertEquals(pages.keys, record.frozenEvidencePageIds)
                VerifiedAnswer("answer", "t", "本机摘录", evidence.localRows(), adopted.values.map { it.snapshotId },
                    missing, ProcessingTarget.ON_DEVICE)
            }
            val restarted = open()
            val record = restarted.generateAndCommitAnswer("t") { _,_,_ -> error("不应重复调用") }!!
            assertEquals(storedB.tables, record.adoptedSnapshots.getValue("B").tables)
            assertEquals(sources, record.selectedTabs)
            assertEquals(1, record.answerPublishCount)
            assertEquals(evidence.localRows(), record.finalAnswer!!.claims)
        } finally { store.delete() }
    }
}
