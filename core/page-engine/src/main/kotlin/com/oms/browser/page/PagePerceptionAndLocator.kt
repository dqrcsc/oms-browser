package com.oms.browser.page

import java.security.MessageDigest

enum class ContentCompleteness {
    FULL,
    SELECTION_ONLY,
    PARTIAL_PREVIEW,
    SUBRESOURCE_MISSING,
    LOGIN_REQUIRED
}

enum class PageSearchMode {
    KEYWORD,
    TABLE,
    LINKS
}

data class PageBlock(
    val anchorId: String, // e.g. "b001"
    val tag: String,      // "h1", "h2", "p", "li", "pre", "blockquote", "table", "figcaption"
    val plainText: String,
    val markdown: String = plainText
)

data class ExtractedTable(
    val anchorId: String,
    val caption: String,
    val headers: List<String>,
    val rows: List<List<String>>,
    val footnote: String = "",
    val rowHeaderColumns: List<List<Int>> = emptyList()
) {
    fun labelColumns(row: Int): List<Int> = rowHeaderColumns.getOrNull(row)?.takeIf { it.isNotEmpty() } ?: listOf(0)
    fun rowLabel(row: Int): String = labelColumns(row).map { rows[row].getOrNull(it).orEmpty() }.distinct().joinToString(" / ")

    fun toMarkdownTable(): String = buildString {
        if (caption.isNotBlank()) appendLine("**$caption**")
        val cols = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
        if (cols == 0) return@buildString
        val paddedHeaders = (0 until cols).map { headers.getOrNull(it)?.replace("|", "\\|").orEmpty() }
        appendLine("| " + paddedHeaders.joinToString(" | ") + " |")
        appendLine("| " + (0 until cols).joinToString(" | ") { "---" } + " |")
        for (r in rows) {
            val paddedRow = (0 until cols).map { r.getOrNull(it)?.replace("|", "\\|").orEmpty() }
            appendLine("| " + paddedRow.joinToString(" | ") + " |")
        }
        if (footnote.isNotBlank()) appendLine("_${footnote}_")
    }.trim()
}

data class ExtractedLink(
    val text: String,
    val href: String,
    val blockAnchor: String
)

/**
 * `L-Read` structured document snapshot shared between Reader Mode and QingJian (L0/L1).
 */
data class LReadSnapshot(
    val snapshotId: String,
    val canonicalUrl: String,
    val title: String,
    val author: String = "",
    val publishedTime: String = "",
    val capturedAtMs: Long = System.currentTimeMillis(),
    val completeness: ContentCompleteness = ContentCompleteness.FULL,
    val completenessNote: String = "",
    val blocks: List<PageBlock>,
    val tables: List<ExtractedTable> = emptyList(),
    val links: List<ExtractedLink> = emptyList()
) {
    fun toAnchoredMarkdown(maxChars: Int = 256 * 1024): String {
        val sb = StringBuilder()
        sb.appendLine("# $title")
        sb.appendLine("- Source: ${UaAndUrlSanitizer.redactShareableUrl(canonicalUrl).ifEmpty { canonicalUrl }}")
        if (author.isNotBlank()) sb.appendLine("- Author: $author")
        if (publishedTime.isNotBlank()) sb.appendLine("- Published: $publishedTime")
        sb.appendLine("- Completeness: ${completeness.name}${if (completenessNote.isNotBlank()) " ($completenessNote)" else ""}")
        sb.appendLine()
        for (b in blocks) {
            val chunk = "[#${b.anchorId}] ${b.markdown}\n\n"
            if (sb.length + chunk.length > maxChars) {
                sb.appendLine("\n> [TRUNCATED_AT_BUDGET: 后续块可通过 searchInPage 检索]")
                break
            }
            sb.append(chunk)
        }
        return sb.toString().trim()
    }
}

/**
 * `L-Interact` semantic interactive element for L2/L3 controlled navigation & form prefill.
 */
data class InteractiveNode(
    val elementId: String, // e.g. "@e1"
    val tag: String,
    val role: String,
    val label: String,
    val href: String = "",
    val currentValue: String = "",
    val inViewport: Boolean = true,
    val isSensitiveL3Action: Boolean = isSensitiveActionLabel(label, tag)
) {
    companion object {
        private val SENSITIVE_L3_REGEX = Regex(
            """(提交|发布|发送|删除|移除|注销|支付|付款|确认转账|立即购买|下单|授权登录|允许访问|submit|publish|delete|remove|pay\b|checkout|purchase|authorize)""",
            RegexOption.IGNORE_CASE
        )

        fun isSensitiveActionLabel(label: String, tag: String): Boolean {
            if (tag.equals("input", ignoreCase = true) && label.contains("password", ignoreCase = true)) {
                return true
            }
            return SENSITIVE_L3_REGEX.containsMatchIn(label)
        }
    }
}

data class InteractivePageObservation(
    val pageUrl: String,
    val title: String,
    val snapshotRevision: Long,
    val nodes: List<InteractiveNode>,
    val isLoginOrCaptchaWall: Boolean = false
)

/**
 * W3C-style TextQuoteSelector supporting cross-inline-tag (`<code>`, `<a>`, `<strong>`) matching.
 */
data class TextQuoteSelector(
    val quoteId: String,
    val blockAnchor: String,
    val exact: String,
    val prefix: String = "",
    val suffix: String = "",
    val normalizedHash: String = TextQuoteLocator.sha256Short(TextQuoteLocator.normalizeWhitespace(exact))
)

sealed class QuoteLocateOutcome {
    data class LocatedUnique(
        val blockAnchor: String,
        val startOffsetInNormalizedBlock: Int,
        val endOffsetInNormalizedBlock: Int,
        val matchedExact: String
    ) : QuoteLocateOutcome()

    enum class FallbackReason {
        CONTENT_CHANGED_NOT_FOUND,
        AMBIGUOUS_MULTIPLE_MATCHES,
        SOURCE_PURGED
    }

    data class FallbackHistoricalQuote(
        val reason: FallbackReason,
        val savedQuote: String,
        val capturedAtMs: Long
    ) : QuoteLocateOutcome()
}

data class PageSearchResult(
    val mode: PageSearchMode,
    val matchedBlocks: List<PageBlock> = emptyList(),
    val matchedTables: List<ExtractedTable> = emptyList(),
    val matchedLinks: List<ExtractedLink> = emptyList()
)

object TextQuoteLocator {
    private const val CONTEXT_CHARS = 32

    fun normalizeWhitespace(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        var lastWasSpace = true // trims leading whitespace
        for (ch in input) {
            if (ch.isWhitespace() || ch == '\u00A0') {
                if (!lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                sb.append(ch)
                lastWasSpace = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        return sb.toString()
    }

    /**
     * Flattens HTML fragment containing inline tags (`<code>`, `<a>`, `<strong>`, etc.) into
     * the exact visible text stream seen by a reader so cross-tag quotes match seamlessly.
     */
    fun flattenInlineHtmlToVisibleText(htmlFragment: String): String {
        val withoutScripts = htmlFragment
            .replace(Regex("""<(script|style)\b[\s\S]*?</\1>""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        val stripped = withoutScripts.replace(Regex("""<[^>]+>"""), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        return normalizeWhitespace(stripped)
    }

    fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun createSelectorFromBlock(
        quoteId: String,
        block: PageBlock,
        selectedText: String,
        occurrenceHintOffset: Int = 0
    ): TextQuoteSelector {
        val normBlock = normalizeWhitespace(block.plainText)
        val normExact = normalizeWhitespace(selectedText)
        require(normExact.isNotEmpty()) { "Selected quote cannot be empty" }

        val idx = normBlock.indexOf(normExact, startIndex = occurrenceHintOffset.coerceAtLeast(0))
            .takeIf { it >= 0 } ?: normBlock.indexOf(normExact)

        val prefix = if (idx > 0) {
            normBlock.substring((idx - CONTEXT_CHARS).coerceAtLeast(0), idx)
        } else ""
        val suffix = if (idx >= 0 && idx + normExact.length < normBlock.length) {
            normBlock.substring(idx + normExact.length, minOf(normBlock.length, idx + normExact.length + CONTEXT_CHARS))
        } else ""

        return TextQuoteSelector(
            quoteId = quoteId,
            blockAnchor = block.anchorId,
            exact = normExact,
            prefix = prefix,
            suffix = suffix
        )
    }

    /**
     * Two-stage quote locator required by P3-2:
     * 1. Checks [TextQuoteSelector.blockAnchor] if present and uniquely matching;
     * 2. Scans all blocks in [currentBlocks] verifying `prefix` and `suffix` context;
     * 3. NEVER highlights a guess when 0 matches or >1 indistinguishable matches exist!
     */
    fun locateInBlocks(
        currentBlocks: List<PageBlock>,
        selector: TextQuoteSelector,
        capturedAtMs: Long
    ): QuoteLocateOutcome {
        val targetExact = normalizeWhitespace(selector.exact)
        if (targetExact.isEmpty()) {
            return QuoteLocateOutcome.FallbackHistoricalQuote(
                QuoteLocateOutcome.FallbackReason.CONTENT_CHANGED_NOT_FOUND,
                selector.exact,
                capturedAtMs
            )
        }
        val targetPrefix = normalizeWhitespace(selector.prefix)
        val targetSuffix = normalizeWhitespace(selector.suffix)

        data class CandidateHit(
            val blockAnchor: String,
            val start: Int,
            val end: Int,
            val contextScore: Int,
            val anchorMatched: Boolean
        )

        val allExactHits = ArrayList<CandidateHit>()

        for (block in currentBlocks) {
            val normText = normalizeWhitespace(block.plainText)
            var searchFrom = 0
            while (searchFrom <= normText.length - targetExact.length) {
                val pos = normText.indexOf(targetExact, searchFrom)
                if (pos < 0) break
                val end = pos + targetExact.length

                var prefixOk = true
                var suffixOk = true
                var score = 0
                if (targetPrefix.isNotEmpty()) {
                    val actualBefore = normText.substring(0, pos)
                    if (actualBefore.endsWith(targetPrefix)) {
                        score += 2
                    } else {
                        prefixOk = false
                    }
                }
                if (targetSuffix.isNotEmpty()) {
                    val actualAfter = normText.substring(end)
                    if (actualAfter.startsWith(targetSuffix)) {
                        score += 2
                    } else {
                        suffixOk = false
                    }
                }

                // If prefix/suffix were recorded, require context consistency when disambiguating
                if ((targetPrefix.isEmpty() || prefixOk) && (targetSuffix.isEmpty() || suffixOk)) {
                    allExactHits.add(
                        CandidateHit(
                            blockAnchor = block.anchorId,
                            start = pos,
                            end = end,
                            contextScore = score,
                            anchorMatched = block.anchorId == selector.blockAnchor
                        )
                    )
                }
                searchFrom = pos + 1
            }
        }

        if (allExactHits.isEmpty()) {
            return QuoteLocateOutcome.FallbackHistoricalQuote(
                reason = QuoteLocateOutcome.FallbackReason.CONTENT_CHANGED_NOT_FOUND,
                savedQuote = selector.exact,
                capturedAtMs = capturedAtMs
            )
        }

        if (allExactHits.size == 1) {
            val only = allExactHits.first()
            return QuoteLocateOutcome.LocatedUnique(only.blockAnchor, only.start, only.end, targetExact)
        }

        // Multiple hits: check if exact context + original blockAnchor uniquely disambiguates ONLY when
        // prefix/suffix exists; if the exact same full paragraph appears twice with identical prefix/suffix
        // on a rebuilt page where blockAnchor is just positional, be conservative!
        val bestScore = allExactHits.maxOf { it.contextScore }
        val topScored = allExactHits.filter { it.contextScore == bestScore }
        if (topScored.size == 1 && bestScore > 0) {
            val win = topScored.first()
            return QuoteLocateOutcome.LocatedUnique(win.blockAnchor, win.start, win.end, targetExact)
        }

        return QuoteLocateOutcome.FallbackHistoricalQuote(
            reason = QuoteLocateOutcome.FallbackReason.AMBIGUOUS_MULTIPLE_MATCHES,
            savedQuote = selector.exact,
            capturedAtMs = capturedAtMs
        )
    }

    /**
     * Implements `L-Search` (`searchInPage`) over an immutable [LReadSnapshot].
     */
    fun searchInSnapshot(
        snapshot: LReadSnapshot,
        query: String,
        mode: PageSearchMode = PageSearchMode.KEYWORD,
        neighborRadius: Int = 1
    ): PageSearchResult {
        val q = normalizeWhitespace(query).lowercase()
        return when (mode) {
            PageSearchMode.TABLE -> {
                val tables = if (q.isEmpty()) {
                    snapshot.tables
                } else {
                    snapshot.tables.filter { t ->
                        t.caption.lowercase().contains(q) ||
                            t.headers.any { it.lowercase().contains(q) } ||
                            t.rows.any { row -> row.any { cell -> cell.lowercase().contains(q) } }
                    }
                }
                PageSearchResult(mode, matchedTables = tables)
            }
            PageSearchMode.LINKS -> {
                val links = if (q.isEmpty()) {
                    snapshot.links
                } else {
                    snapshot.links.filter {
                        it.text.lowercase().contains(q) || it.href.lowercase().contains(q)
                    }
                }
                PageSearchResult(mode, matchedLinks = links)
            }
            PageSearchMode.KEYWORD -> {
                if (q.isEmpty()) {
                    return PageSearchResult(mode, matchedBlocks = snapshot.blocks.take(5))
                }
                val hitIndices = LinkedHashSet<Int>()
                snapshot.blocks.forEachIndexed { idx, b ->
                    if (b.plainText.lowercase().contains(q)) {
                        for (n in (idx - neighborRadius).coerceAtLeast(0)..minOf(snapshot.blocks.lastIndex, idx + neighborRadius)) {
                            hitIndices.add(n)
                        }
                    }
                }
                PageSearchResult(
                    mode = mode,
                    matchedBlocks = hitIndices.map { snapshot.blocks[it] }
                )
            }
        }
    }
}
