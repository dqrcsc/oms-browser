package com.oms.browser.protocol

import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.TextQuoteSelector

/** References are minted from the exact bounded evidence sent for this generation. */
class TabComparisonEvidence(
    private val snapshots: Map<String, LReadSnapshot>,
    private val pageIds: Set<String>,
    private val budgetPerPage: Int = 24_000
) {
    private data class Entry(
        val id: String, val dimension: String, val citation: CitationItem
    )
    private val entries = linkedMapOf<String, Entry>()
    val limitedPages = mutableSetOf<String>()
    val prompt: String = buildString {
        snapshots.forEach { (page, snap) ->
            val start = length
            appendLine(SimpleJsonCodec.stringify(mapOf("page" to page, "title" to snap.title.take(200))))
            fun add(anchor: String, exact: String, dimension: String, row: Int? = null, col: Int? = null) {
                if (exact.isBlank()) return
                val id = "${page}_${entries.size + 1}"
                val line = SimpleJsonCodec.stringify(mapOf("id" to id, "dimension" to dimension, "text" to exact))
                if (length - start + line.length + 1 > budgetPerPage) {
                    limitedPages.add(page)
                    return
                }
                appendLine(line)
                entries[id] = Entry(id, dimension, CitationItem(page, snap.snapshotId,
                    TextQuoteSelector(id, anchor, exact), row, col))
            }
            for (table in snap.tables) {
                for ((rowIndex, cells) in table.rows.withIndex()) {
                    val label = table.rowLabel(rowIndex)
                    if (label.isBlank()) continue
                    val labelColumns = table.labelColumns(rowIndex)
                    for (column in cells.indices) {
                        if (column in labelColumns) continue
                        val header = table.headers.getOrNull(column).orEmpty().ifBlank { "第${column + 1}列" }
                        val dimension = listOf(table.caption, label, header).filter(String::isNotBlank).joinToString(" · ")
                        add(table.anchorId, cells[column], dimension, rowIndex, column)
                    }
                }
            }
            for (block in snap.blocks.filter { it.tag != "table" }) {
                add(block.anchorId, block.plainText.take(480), "")
                if (block.plainText.length > 480) limitedPages.add(page)
            }
        }
    }

    /** On-device mode only aligns exact field names; prose below is always labelled as an excerpt. */
    fun localRows(): List<ClaimItem> {
        val fields = entries.values.filter { it.dimension.isNotBlank() }.groupBy { it.dimension }
        val rows = fields.entries.take(32).map { (name, values) ->
            val unique = values.groupBy { it.citation.pageId }.values.mapNotNull { it.singleOrNull() }
            row(name, unique, null)
        }.toMutableList()
        if (rows.isEmpty()) {
            val excerpts = entries.values.filter { it.dimension.isBlank() }.groupBy { it.citation.pageId }
                .values.mapNotNull { it.firstOrNull() }
            rows.add(ClaimItem("各页原文摘录", ClaimJudgment.UNVERIFIED, excerpts.map { it.citation }))
        }
        return rows
    }

    fun modelRows(json: String): List<ClaimItem> {
        val obj = SimpleJsonCodec.parseObject(json.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
        val rows = obj["rows"] as? List<*> ?: error("模型未返回比较行")
        return rows.take(32).mapNotNull { raw ->
            val item = raw as? Map<*, *> ?: return@mapNotNull null
            val name = (item["dimension"] as? String)?.take(120)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val refs = item["refs"] as? Map<*, *> ?: emptyMap<Any, Any>()
            val selected = pageIds.mapNotNull { page ->
                (refs[page] as? String)?.let(entries::get)?.takeIf { it.citation.pageId == page }
            }
            val judgment = ClaimJudgment.entries.find { it.name == item["judgment"] } ?: ClaimJudgment.UNVERIFIED
            val dimensions = selected.map { it.dimension }.distinct()
            // A model may nickname a column or cite Basic on A and Pro on B. Publish a
            // table comparison under the frozen field name, with only matching evidence.
            if (selected.isNotEmpty() && dimensions.all(String::isNotEmpty)) {
                val field = dimensions.singleOrNull() ?: name
                row(field, selected.filter { it.dimension == field }, judgment)
            } else row(name, selected, judgment)
        }.also { require(it.isNotEmpty()) { "模型未生成有效的比较行" } }
    }

    private fun row(name: String, selected: List<Entry>, suggested: ClaimJudgment?): ClaimItem {
        val values = selected.map { it.citation.selector.exact }.distinct()
        val judgment = when {
            selected.size != pageIds.size || selected.size < 2 -> ClaimJudgment.UNVERIFIED
            suggested == null -> if (values.size == 1) ClaimJudgment.SUPPORTED else ClaimJudgment.RESTRICTED
            suggested == ClaimJudgment.CONFLICT && values.size == 1 -> ClaimJudgment.UNVERIFIED
            suggested == ClaimJudgment.SUPPORTED && values.size > 1 && selected.all { it.citation.tableRow != null } ->
                ClaimJudgment.UNVERIFIED
            selected.all { it.dimension.isNotBlank() } && selected.map { it.dimension }.distinct().size > 1 -> ClaimJudgment.UNVERIFIED
            else -> suggested
        }
        return ClaimItem(name, judgment, selected.map { it.citation })
    }
}
