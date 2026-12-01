package com.oms.browser.pdf

import android.content.Context
import android.graphics.pdf.PdfRenderer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.page.TextQuoteLocator
import java.io.IOException
import java.io.StringWriter
import java.net.URI
import java.net.URLDecoder

data class PdfTabState(
    val preview: PdfPreviewFile,
    val title: String,
    val sourceUrl: String,
    val pageCount: Int,
    val pagesText: List<String>,
    val snapshot: LReadSnapshot
) {
    var pendingCitationPage by mutableStateOf<Int?>(null)
        private set

    fun showCitation(anchor: String, exactQuote: String): Boolean {
        if (snapshot.completenessNote == PdfDocumentEngine.EMPTY_TEXT_LAYER_NOTE) return false
        val block = snapshot.blocks.singleOrNull { it.anchorId == anchor } ?: return false
        val quote = TextQuoteLocator.normalizeWhitespace(exactQuote)
        if (quote.isBlank() || !TextQuoteLocator.normalizeWhitespace(block.plainText).contains(quote)) return false
        val n = anchor.removePrefix("p").toIntOrNull() ?: return false
        if (n !in 1..pageCount) return false
        pendingCitationPage = n
        return true
    }

    fun consumeCitation(page: Int) {
        if (pendingCitationPage == page) pendingCitationPage = null
    }
}

internal data class ExtractedPdfText(val pages: List<String>, val incomplete: Boolean)

object PdfDocumentEngine {
    const val MAX_EXTRACTED_CHARS = 160_000
    const val EMPTY_TEXT_LAYER_NOTE = "PDF_IMAGE_OR_ENCODED_TEXT"

    private val ARXIV_PDF_REGEX = Regex("""arxiv\.org/pdf/([^/?#]+)""", RegexOption.IGNORE_CASE)

    /**
     * Identifies HTTP(S) URLs that directly target a PDF document (including arXiv `/pdf/<id>` routes
     * and `.pdf` paths with query parameters), rejecting HTML pages and non-HTTP schemes.
     */
    fun isLikelyPdfUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false

        val parsed = runCatching { URI(trimmed) }.getOrNull()
        val host = parsed?.host?.lowercase()
            ?: trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        val path = parsed?.path?.lowercase()
            ?: run {
                val afterScheme = trimmed.substringAfter("://")
                val slashIdx = afterScheme.indexOf('/')
                if (slashIdx < 0) "" else afterScheme.substring(slashIdx).substringBefore('?').substringBefore('#').lowercase()
            }

        if (host.isBlank() || path.isBlank()) return false
        if (path.endsWith(".pdf")) return true
        if ((host == "arxiv.org" || host.endsWith(".arxiv.org")) &&
            path.startsWith("/pdf/") &&
            path.length > "/pdf/".length
        ) {
            return true
        }
        if ((host == "openreview.net" || host.endsWith(".openreview.net")) && path == "/pdf") {
            return true
        }
        return false
    }

    fun hasPdfMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        val limit = minOf(bytes.size - 4, 1024)
        for (i in 0 until limit) {
            if (bytes[i] == '%'.code.toByte() &&
                bytes[i + 1] == 'P'.code.toByte() &&
                bytes[i + 2] == 'D'.code.toByte() &&
                bytes[i + 3] == 'F'.code.toByte() &&
                bytes[i + 4] == '-'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    fun deriveTitleFromUrl(rawUrl: String): String {
        val arxivMatch = ARXIV_PDF_REGEX.find(rawUrl)
        if (arxivMatch != null) {
            val id = arxivMatch.groupValues[1].removeSuffix(".pdf")
            if (id.isNotBlank()) return "arXiv $id"
        }
        val path = runCatching { URI(rawUrl.trim()).path.orEmpty() }
            .getOrElse { rawUrl.substringBefore('?').substringBefore('#') }
        val rawSeg = path.trimEnd('/').substringAfterLast('/')
        if (rawSeg.isNotBlank()) {
            val decoded = runCatching { URLDecoder.decode(rawSeg, "UTF-8") }.getOrDefault(rawSeg)
            if (decoded.isNotBlank()) return decoded
        }
        return "PDF 文档"
    }

    /** Preserve the PDF page-tree order, including blank pages and pages with several content streams. */
    internal fun extractPagesTextFromBytes(
        context: Context,
        pdfBytes: ByteArray,
        maxChars: Int = MAX_EXTRACTED_CHARS
    ): ExtractedPdfText {
        PDFBoxResourceLoader.init(context.applicationContext)
        val pages = mutableListOf<String>()
        var incomplete = false
        try {
            PDDocument.load(pdfBytes).use { document ->
                if (!document.currentAccessPermission.canExtractContent()) return ExtractedPdfText(emptyList(), true)
                val buffer = StringWriter()
                var remaining = maxChars
                val stripper = object : PDFTextStripper() {
                    var pageChars = 0

                    override fun startPage(page: PDPage) {
                        pageChars = 0
                        buffer.buffer.setLength(0)
                    }

                    override fun processTextPosition(text: TextPosition) {
                        // Bound the number of glyphs retained by PDFTextStripper even on one very large page.
                        if (pageChars < remaining) {
                            pageChars += text.unicode?.length?.coerceAtLeast(1) ?: 1
                            super.processTextPosition(text)
                        } else {
                            incomplete = true
                        }
                    }

                    override fun endPage(page: PDPage) {
                        val raw = buffer.toString().trim()
                        val kept = raw.take(remaining)
                        while (pages.size < currentPageNo - 1) pages.add("")
                        pages.add(kept)
                        remaining -= kept.length
                        if (kept.length < raw.length) incomplete = true
                        if (incomplete || remaining == 0) endPage = currentPageNo
                    }
                }
                stripper.writeText(document, buffer)
                if (pages.size < document.numberOfPages) incomplete = true
            }
        } catch (_: IOException) {
            incomplete = true
        } catch (_: RuntimeException) {
            // Keep visual reading and any already extracted physical pages available.
            incomplete = true
        }
        return ExtractedPdfText(pages, incomplete || pages.any { it.isBlank() })
    }

    /**
     * Converts extracted PDF pages into an `LReadSnapshot` with page anchors (`p001`, `p002`, ...)
     * so Companion Chat, Ambient Vault capture, and Multi-Tab Verification work natively on PDFs.
     */
    fun buildLReadSnapshotFromPdf(
        url: String,
        title: String,
        pagesText: List<String>,
        snapshotId: String = "snap_pdf_${System.currentTimeMillis()}",
        incomplete: Boolean = false
    ): LReadSnapshot {
        val cleanTitle = title.trim().ifBlank { deriveTitleFromUrl(url) }
        val blocks = ArrayList<PageBlock>()
        pagesText.forEachIndexed { idx, rawPage ->
            val trimmed = rawPage.trim()
            if (trimmed.isNotEmpty()) {
                val pageNum = idx + 1
                val anchor = "p" + pageNum.toString().padStart(3, '0')
                blocks.add(
                    PageBlock(
                        anchorId = anchor,
                        tag = "p",
                        plainText = trimmed,
                        markdown = "### Page $pageNum\n\n$trimmed"
                    )
                )
            }
        }

        if (blocks.isEmpty()) {
            val note = "该 PDF 暂未检测到可直接提取的文本层（可能为扫描图片或自定义字体编码），请结合视觉原页阅读。"
            return LReadSnapshot(
                snapshotId = snapshotId,
                canonicalUrl = url,
                title = cleanTitle,
                completeness = ContentCompleteness.PARTIAL_PREVIEW,
                completenessNote = EMPTY_TEXT_LAYER_NOTE,
                blocks = listOf(
                    PageBlock(
                        anchorId = "p001",
                        tag = "p",
                        plainText = note,
                        markdown = "> $note"
                    )
                )
            )
        }

        return LReadSnapshot(
            snapshotId = snapshotId,
            canonicalUrl = url,
            title = cleanTitle,
            completeness = if (incomplete) ContentCompleteness.PARTIAL_PREVIEW else ContentCompleteness.FULL,
            completenessNote = if (incomplete) "部分页面未提取到文字或已达到摘录上限，请核对 PDF 原页。" else "",
            blocks = blocks
        )
    }

    /**
     * Safely reads the page count of a local PDF file using Android's platform [PdfRenderer].
     */
    fun openPdfPageCount(preview: PdfPreviewFile): Int {
        return runCatching {
            preview.openForRead().use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }.getOrDefault(0)
    }

}
