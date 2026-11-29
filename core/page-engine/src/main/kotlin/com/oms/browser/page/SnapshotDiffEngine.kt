package com.oms.browser.page

data class TableCellDiff(
    val tableLabel: String,
    val rowLabel: String,
    val columnHeader: String,
    val beforeValue: String,
    val afterValue: String
)

data class SnapshotDiffReport(
    val baselineTitle: String,
    val url: String,
    val baselineCapturedAtMs: Long,
    val currentCapturedAtMs: Long,
    val addedBlocks: List<String>,
    val removedBlocks: List<String>,
    val changedTableCells: List<TableCellDiff>
) {
    val hasChanges: Boolean
        get() = addedBlocks.isNotEmpty() || removedBlocks.isNotEmpty() || changedTableCells.isNotEmpty()

    fun toMarkdownSummary(): String = buildString {
        val displayTitle = baselineTitle.ifBlank { url }.ifBlank { "未命名网页" }
        val cleanUrl = UaAndUrlSanitizer.redactShareableUrl(url).ifEmpty { url }
        appendLine("# 网页快照变更报告：$displayTitle")
        if (cleanUrl.isNotBlank()) {
            appendLine("- 来源：$cleanUrl")
        }
        appendLine(
            "- 变更概览：新增 ${addedBlocks.size} 段 · 删除 ${removedBlocks.size} 段 · 表格数值变动 ${changedTableCells.size} 处"
        )
        appendLine()
        if (!hasChanges) {
            appendLine("> 未检测到实质性正文或表格内容变更。")
            return@buildString
        }
        if (changedTableCells.isNotEmpty()) {
            appendLine("## 表格数值变动 (${changedTableCells.size})")
            appendLine("| 表格 | 行 | 列 | 变更前 | 变更后 |")
            appendLine("| --- | --- | --- | --- | --- |")
            for (cell in changedTableCells) {
                appendLine(
                    "| ${escapeCell(cell.tableLabel)} | ${escapeCell(cell.rowLabel)} | ${escapeCell(cell.columnHeader)} | ${escapeCell(cell.beforeValue.ifEmpty { "—" })} | ${escapeCell(cell.afterValue.ifEmpty { "—" })} |"
                )
            }
            appendLine()
        }
        if (addedBlocks.isNotEmpty()) {
            appendLine("## 新增正文 (${addedBlocks.size})")
            for (block in addedBlocks) {
                appendLine("- + $block")
            }
            appendLine()
        }
        if (removedBlocks.isNotEmpty()) {
            appendLine("## 删除正文 (${removedBlocks.size})")
            for (block in removedBlocks) {
                appendLine("- - $block")
            }
        }
    }.trim()

    private fun escapeCell(value: String): String = value.replace("|", "\\|").replace("\n", " ")
}

object SnapshotDiffEngine {

    fun diff(baseline: LReadSnapshot, current: LReadSnapshot): SnapshotDiffReport {
        val (addedBlocks, removedBlocks) = diffProseBlocks(baseline.blocks, current.blocks)
        val changedTableCells = diffTables(baseline.tables, current.tables)
        return SnapshotDiffReport(
            baselineTitle = baseline.title.ifBlank { current.title },
            url = baseline.canonicalUrl.ifBlank { current.canonicalUrl },
            baselineCapturedAtMs = baseline.capturedAtMs,
            currentCapturedAtMs = current.capturedAtMs,
            addedBlocks = addedBlocks,
            removedBlocks = removedBlocks,
            changedTableCells = changedTableCells
        )
    }

    private fun diffProseBlocks(
        baselineBlocks: List<PageBlock>,
        currentBlocks: List<PageBlock>
    ): Pair<List<String>, List<String>> {
        val baseTexts = baselineBlocks
            .filterNot { it.tag.equals("table", ignoreCase = true) }
            .map { TextQuoteLocator.normalizeWhitespace(it.plainText) }
            .filter { it.isNotEmpty() }
        val currTexts = currentBlocks
            .filterNot { it.tag.equals("table", ignoreCase = true) }
            .map { TextQuoteLocator.normalizeWhitespace(it.plainText) }
            .filter { it.isNotEmpty() }

        val baseCounts = HashMap<String, Int>()
        for (text in baseTexts) {
            baseCounts[text] = (baseCounts[text] ?: 0) + 1
        }
        val currCounts = HashMap<String, Int>()
        for (text in currTexts) {
            currCounts[text] = (currCounts[text] ?: 0) + 1
        }

        val added = ArrayList<String>()
        val baseRemaining = HashMap(baseCounts)
        for (text in currTexts) {
            val rem = baseRemaining[text] ?: 0
            if (rem > 0) {
                baseRemaining[text] = rem - 1
            } else {
                added.add(text)
            }
        }

        val removed = ArrayList<String>()
        val currRemaining = HashMap(currCounts)
        for (text in baseTexts) {
            val rem = currRemaining[text] ?: 0
            if (rem > 0) {
                currRemaining[text] = rem - 1
            } else {
                removed.add(text)
            }
        }

        return added to removed
    }

    private fun diffTables(
        baselineTables: List<ExtractedTable>,
        currentTables: List<ExtractedTable>
    ): List<TableCellDiff> {
        if (baselineTables.isEmpty() && currentTables.isEmpty()) return emptyList()

        val diffs = ArrayList<TableCellDiff>()
        val matchedCurrIndices = HashSet<Int>()
        val matchedBaseIndices = HashSet<Int>()
        val pairs = ArrayList<Pair<Int, Int>>()

        // Pass 1: Match by normalized non-empty caption
        for (bIdx in baselineTables.indices) {
            val bCap = TextQuoteLocator.normalizeWhitespace(baselineTables[bIdx].caption)
            if (bCap.isEmpty()) continue
            val cIdx = currentTables.indices.firstOrNull { idx ->
                idx !in matchedCurrIndices &&
                    TextQuoteLocator.normalizeWhitespace(currentTables[idx].caption) == bCap
            }
            if (cIdx != null) {
                matchedBaseIndices.add(bIdx)
                matchedCurrIndices.add(cIdx)
                pairs.add(bIdx to cIdx)
            }
        }

        // Pass 2: Match remaining by normalized non-empty anchorId
        for (bIdx in baselineTables.indices) {
            if (bIdx in matchedBaseIndices) continue
            val bAnchor = TextQuoteLocator.normalizeWhitespace(baselineTables[bIdx].anchorId)
            if (bAnchor.isEmpty()) continue
            val cIdx = currentTables.indices.firstOrNull { idx ->
                idx !in matchedCurrIndices &&
                    TextQuoteLocator.normalizeWhitespace(currentTables[idx].anchorId) == bAnchor
            }
            if (cIdx != null) {
                matchedBaseIndices.add(bIdx)
                matchedCurrIndices.add(cIdx)
                pairs.add(bIdx to cIdx)
            }
        }

        // Pass 3: Match remaining by header signature or same index if unmatched
        for (bIdx in baselineTables.indices) {
            if (bIdx in matchedBaseIndices) continue
            val bHeaders = normalizedHeaderSignature(baselineTables[bIdx])
            val cIdx = currentTables.indices.firstOrNull { idx ->
                idx !in matchedCurrIndices &&
                    bHeaders.isNotEmpty() &&
                    normalizedHeaderSignature(currentTables[idx]) == bHeaders
            } ?: bIdx.takeIf { it < currentTables.size && it !in matchedCurrIndices }
            if (cIdx != null) {
                matchedBaseIndices.add(bIdx)
                matchedCurrIndices.add(cIdx)
                pairs.add(bIdx to cIdx)
            }
        }

        for ((bIdx, cIdx) in pairs) {
            val baseTable = baselineTables[bIdx]
            val currTable = currentTables[cIdx]
            val tableLabel = resolveTableLabel(baseTable, bIdx)
            diffSingleTable(tableLabel, baseTable, currTable, diffs)
        }

        // Removed tables
        for (bIdx in baselineTables.indices) {
            if (bIdx in matchedBaseIndices) continue
            val baseTable = baselineTables[bIdx]
            val tableLabel = resolveTableLabel(baseTable, bIdx)
            val baseRows = extractTableRows(baseTable)
            for (row in baseRows) {
                for ((colHeader, value) in row.cells) {
                    if (value.isNotEmpty()) {
                        diffs.add(
                            TableCellDiff(
                                tableLabel = tableLabel,
                                rowLabel = row.displayLabel,
                                columnHeader = colHeader,
                                beforeValue = value,
                                afterValue = ""
                            )
                        )
                    }
                }
            }
        }

        // Added tables
        for (cIdx in currentTables.indices) {
            if (cIdx in matchedCurrIndices) continue
            val currTable = currentTables[cIdx]
            val tableLabel = resolveTableLabel(currTable, cIdx)
            val currRows = extractTableRows(currTable)
            for (row in currRows) {
                for ((colHeader, value) in row.cells) {
                    if (value.isNotEmpty()) {
                        diffs.add(
                            TableCellDiff(
                                tableLabel = tableLabel,
                                rowLabel = row.displayLabel,
                                columnHeader = colHeader,
                                beforeValue = "",
                                afterValue = value
                            )
                        )
                    }
                }
            }
        }

        return diffs
    }

    private data class NormalizedTableRow(
        val key: String,
        val displayLabel: String,
        val cells: LinkedHashMap<String, String>
    )

    private fun diffSingleTable(
        tableLabel: String,
        baseTable: ExtractedTable,
        currTable: ExtractedTable,
        out: MutableList<TableCellDiff>
    ) {
        val baseRows = extractTableRows(baseTable)
        val currRows = extractTableRows(currTable)

        val baseByKey = LinkedHashMap<String, NormalizedTableRow>()
        for (row in baseRows) {
            baseByKey[row.key] = row
        }
        val currByKey = LinkedHashMap<String, NormalizedTableRow>()
        for (row in currRows) {
            currByKey[row.key] = row
        }

        val allKeys = LinkedHashSet<String>()
        allKeys.addAll(baseByKey.keys)
        allKeys.addAll(currByKey.keys)

        for (key in allKeys) {
            val baseRow = baseByKey[key]
            val currRow = currByKey[key]
            val rowLabel = baseRow?.displayLabel ?: currRow?.displayLabel ?: key

            val allColumns = LinkedHashSet<String>()
            baseRow?.cells?.keys?.let { allColumns.addAll(it) }
            currRow?.cells?.keys?.let { allColumns.addAll(it) }

            for (colHeader in allColumns) {
                val beforeVal = baseRow?.cells?.get(colHeader).orEmpty()
                val afterVal = currRow?.cells?.get(colHeader).orEmpty()
                if (beforeVal != afterVal) {
                    out.add(
                        TableCellDiff(
                            tableLabel = tableLabel,
                            rowLabel = rowLabel,
                            columnHeader = colHeader,
                            beforeValue = beforeVal,
                            afterValue = afterVal
                        )
                    )
                }
            }
        }
    }

    private fun extractTableRows(table: ExtractedTable): List<NormalizedTableRow> {
        val result = ArrayList<NormalizedTableRow>(table.rows.size)
        val labelOccurrences = HashMap<String, Int>()

        for (r in table.rows.indices) {
            val row = table.rows[r]
            val labelCols = table.labelColumns(r).toSet()
            val rawLabel = TextQuoteLocator.normalizeWhitespace(table.rowLabel(r))
                .ifEmpty { "第${r + 1}行" }
            val count = (labelOccurrences[rawLabel] ?: 0) + 1
            labelOccurrences[rawLabel] = count
            val rowKey = if (count == 1) rawLabel else "$rawLabel#$count"
            val displayLabel = if (count == 1) rawLabel else "$rawLabel (#$count)"

            val cells = LinkedHashMap<String, String>()
            val colHeaderOccurrences = HashMap<String, Int>()
            val colCount = maxOf(row.size, table.headers.size)
            for (c in 0 until colCount) {
                if (colCount > 1 && c in labelCols) continue
                val baseHeader = TextQuoteLocator.normalizeWhitespace(table.headers.getOrNull(c).orEmpty())
                    .ifEmpty { "列${c + 1}" }
                val hCount = (colHeaderOccurrences[baseHeader] ?: 0) + 1
                colHeaderOccurrences[baseHeader] = hCount
                val headerKey = if (hCount == 1) baseHeader else "$baseHeader (#$hCount)"
                val cellVal = TextQuoteLocator.normalizeWhitespace(row.getOrNull(c).orEmpty())
                cells[headerKey] = cellVal
            }

            result.add(NormalizedTableRow(key = rowKey, displayLabel = displayLabel, cells = cells))
        }
        return result
    }

    private fun resolveTableLabel(table: ExtractedTable, index: Int): String {
        val cap = TextQuoteLocator.normalizeWhitespace(table.caption)
        if (cap.isNotEmpty()) return cap
        val anchor = TextQuoteLocator.normalizeWhitespace(table.anchorId)
        if (anchor.isNotEmpty()) return anchor
        return "表格 ${index + 1}"
    }

    private fun normalizedHeaderSignature(table: ExtractedTable): List<String> =
        table.headers.map { TextQuoteLocator.normalizeWhitespace(it) }.filter { it.isNotEmpty() }
}
