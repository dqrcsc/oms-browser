package com.oms.browser.page

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotDiffTest {

    private fun baseSnapshot(): LReadSnapshot = LReadSnapshot(
        snapshotId = "base_1",
        canonicalUrl = "https://pricing.example.com/models?utm_source=test",
        title = "LLM API Pricing",
        capturedAtMs = 1_700_000_000_000L,
        blocks = listOf(
            PageBlock("b001", "h1", "API Pricing Overview"),
            PageBlock("b002", "p", "All prices are listed per million tokens."),
            PageBlock("b003", "p", "Legacy tier will be deprecated in Q4."),
            PageBlock("b004", "table", "Model Input Output Pro $5.00 $15.00")
        ),
        tables = listOf(
            ExtractedTable(
                anchorId = "b004",
                caption = "Token Pricing",
                headers = listOf("Model", "Input", "Output"),
                rows = listOf(
                    listOf("Pro", "$5.00", "$15.00"),
                    listOf("Flash", "$0.30", "$1.20")
                ),
                rowHeaderColumns = listOf(listOf(0), listOf(0))
            )
        )
    )

    @Test
    fun identicalSnapshotsHaveNoChanges() {
        val baseline = baseSnapshot()
        val current = baseline.copy(
            snapshotId = "revisit_1",
            capturedAtMs = 1_700_000_060_000L
        )

        val report = SnapshotDiffEngine.diff(baseline, current)

        assertFalse(report.hasChanges)
        assertTrue(report.addedBlocks.isEmpty())
        assertTrue(report.removedBlocks.isEmpty())
        assertTrue(report.changedTableCells.isEmpty())
        assertEquals("LLM API Pricing", report.baselineTitle)
        assertEquals(baseline.canonicalUrl, report.url)
        assertEquals(baseline.capturedAtMs, report.baselineCapturedAtMs)
        assertEquals(current.capturedAtMs, report.currentCapturedAtMs)
    }

    @Test
    fun detectsAddedAndRemovedProseBlocksIgnoringWhitespaceOnlyNoise() {
        val baseline = baseSnapshot()
        val current = baseline.copy(
            snapshotId = "revisit_2",
            capturedAtMs = 1_700_000_120_000L,
            blocks = listOf(
                PageBlock("b001", "h1", "  API   Pricing\nOverview  "),
                PageBlock("b002", "p", "All prices are listed\tper million   tokens."),
                PageBlock("b003", "p", "Batch API offers 50% discount for async jobs."),
                PageBlock("b004", "table", "Model Input Output Pro $5.00 $15.00")
            )
        )

        val report = SnapshotDiffEngine.diff(baseline, current)

        assertTrue(report.hasChanges)
        assertEquals(listOf("Batch API offers 50% discount for async jobs."), report.addedBlocks)
        assertEquals(listOf("Legacy tier will be deprecated in Q4."), report.removedBlocks)
        assertTrue(report.changedTableCells.isEmpty())
    }

    @Test
    fun detectsModifiedTableCellsByTableLabelRowLabelAndColumnHeader() {
        val baseline = baseSnapshot()
        val current = baseline.copy(
            snapshotId = "revisit_3",
            capturedAtMs = 1_700_000_180_000L,
            blocks = listOf(
                PageBlock("b001", "h1", "API Pricing Overview"),
                PageBlock("b002", "p", "All prices are listed per million tokens."),
                PageBlock("b003", "p", "Legacy tier will be deprecated in Q4."),
                PageBlock("b005", "table", "Model Input Output Pro $2.50 $10.00")
            ),
            tables = listOf(
                ExtractedTable(
                    anchorId = "b005",
                    caption = "Token Pricing",
                    headers = listOf("Model", "Input", "Output"),
                    rows = listOf(
                        listOf("Pro", "$2.50", "$10.00"),
                        listOf("Flash", "$0.30", "$1.20")
                    ),
                    rowHeaderColumns = listOf(listOf(0), listOf(0))
                )
            )
        )

        val report = SnapshotDiffEngine.diff(baseline, current)

        assertTrue(report.hasChanges)
        assertTrue(report.addedBlocks.isEmpty())
        assertTrue(report.removedBlocks.isEmpty())
        assertEquals(
            listOf(
                TableCellDiff(
                    tableLabel = "Token Pricing",
                    rowLabel = "Pro",
                    columnHeader = "Input",
                    beforeValue = "$5.00",
                    afterValue = "$2.50"
                ),
                TableCellDiff(
                    tableLabel = "Token Pricing",
                    rowLabel = "Pro",
                    columnHeader = "Output",
                    beforeValue = "$15.00",
                    afterValue = "$10.00"
                )
            ),
            report.changedTableCells
        )
    }

    @Test
    fun fallsBackToAnchorIdWhenTableCaptionIsBlankAndSupportsMultiColumnRowLabels() {
        val baseline = LReadSnapshot(
            snapshotId = "base_tbl",
            canonicalUrl = "https://bench.example.com/scores",
            title = "Benchmarks",
            capturedAtMs = 1000L,
            blocks = emptyList(),
            tables = listOf(
                ExtractedTable(
                    anchorId = "b010",
                    caption = "",
                    headers = listOf("Suite", "Split", "Accuracy"),
                    rows = listOf(listOf("MMLU", "Zero-shot", "84.2%")),
                    rowHeaderColumns = listOf(listOf(0, 1))
                )
            )
        )
        val current = baseline.copy(
            snapshotId = "curr_tbl",
            capturedAtMs = 2000L,
            tables = listOf(
                ExtractedTable(
                    anchorId = "b010",
                    caption = "",
                    headers = listOf("Suite", "Split", "Accuracy"),
                    rows = listOf(listOf("MMLU", "Zero-shot", "88.7%")),
                    rowHeaderColumns = listOf(listOf(0, 1))
                )
            )
        )

        val report = SnapshotDiffEngine.diff(baseline, current)

        assertTrue(report.hasChanges)
        assertEquals(1, report.changedTableCells.size)
        val cell = report.changedTableCells.first()
        assertEquals("b010", cell.tableLabel)
        assertEquals("MMLU / Zero-shot", cell.rowLabel)
        assertEquals("Accuracy", cell.columnHeader)
        assertEquals("84.2%", cell.beforeValue)
        assertEquals("88.7%", cell.afterValue)
    }

    @Test
    fun toMarkdownSummaryFormatsChineseReportWithTableAndBlockChanges() {
        val report = SnapshotDiffReport(
            baselineTitle = "LLM API Pricing",
            url = "https://pricing.example.com/models?token=secret123",
            baselineCapturedAtMs = 1_700_000_000_000L,
            currentCapturedAtMs = 1_700_000_180_000L,
            addedBlocks = listOf("Batch API offers 50% discount."),
            removedBlocks = listOf("Legacy tier deprecated."),
            changedTableCells = listOf(
                TableCellDiff("Token Pricing", "Pro", "Input", "$5.00", "$2.50")
            )
        )

        val md = report.toMarkdownSummary()

        assertTrue(md.contains("LLM API Pricing"))
        assertTrue(md.contains("https://pricing.example.com/models"))
        assertFalse(md.contains("secret123"))
        assertTrue(md.contains("表格数值变动"))
        assertTrue(md.contains("Token Pricing"))
        assertTrue(md.contains("Pro"))
        assertTrue(md.contains("Input"))
        assertTrue(md.contains("$5.00"))
        assertTrue(md.contains("$2.50"))
        assertTrue(md.contains("新增"))
        assertTrue(md.contains("Batch API offers 50% discount."))
        assertTrue(md.contains("删除"))
        assertTrue(md.contains("Legacy tier deprecated."))
    }
}
