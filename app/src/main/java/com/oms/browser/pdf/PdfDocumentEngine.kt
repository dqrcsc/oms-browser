package com.oms.browser.pdf

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.zip.DataFormatException
import java.util.zip.Inflater

data class PdfTabState(
    val file: File,
    val title: String,
    val sourceUrl: String,
    val pageCount: Int,
    val pagesText: List<String>,
    val snapshot: LReadSnapshot
)

/**
 * Pure-Kotlin PDF detector, content-stream text extractor (uncompressed + zlib FlateDecode),
 * `LReadSnapshot` builder (`p001..pNNN` page anchors), and Android platform `PdfRenderer` helper.
 * Zero third-party dependencies.
 */
object PdfDocumentEngine {

    const val MAX_EXTRACTED_CHARS = 160_000
    const val EMPTY_TEXT_LAYER_NOTE = "PDF_IMAGE_OR_ENCODED_TEXT"

    private const val MAX_INFLATED_STREAM_BYTES = 4 * 1024 * 1024
    private val STREAM_KEYWORD = "stream".toByteArray(Charsets.US_ASCII)
    private val ENDSTREAM_KEYWORD = "endstream".toByteArray(Charsets.US_ASCII)
    private val DIRECT_LENGTH_REGEX = Regex("""/Length\s+(\d+)(?!\s+\d+\s+R\b)""")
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

    /**
     * Pure-Kotlin PDF stream parser extracting readable text per content stream.
     * Supports raw streams, `FlateDecode` zlib streams, `BT...ET`, `(...) Tj`, `[...] TJ`,
     * hex strings `<...>` (UTF-16BE BOM `FEFF` + ASCII), and standard PDF string escapes.
     * Caps total extracted text at [MAX_EXTRACTED_CHARS] to prevent OOM on large books.
     */
    fun extractPagesTextFromBytes(pdfBytes: ByteArray): List<String> {
        if (pdfBytes.isEmpty()) return emptyList()
        val pages = ArrayList<String>()
        var totalChars = 0
        var cursor = 0

        while (cursor < pdfBytes.size && totalChars < MAX_EXTRACTED_CHARS) {
            val streamPos = indexOfBytes(pdfBytes, STREAM_KEYWORD, cursor)
            if (streamPos < 0) break

            // Reject false matches such as "endstream" or embedded identifiers.
            if (streamPos > 0) {
                val prev = pdfBytes[streamPos - 1].toInt() and 0xFF
                val isDelimiterBefore = prev <= 0x20 || prev == '>'.code || prev == ']'.code || prev == ')'.code
                if (!isDelimiterBefore) {
                    cursor = streamPos + STREAM_KEYWORD.size
                    continue
                }
            }

            var dataStart = streamPos + STREAM_KEYWORD.size
            while (dataStart < pdfBytes.size && (pdfBytes[dataStart] == ' '.code.toByte() || pdfBytes[dataStart] == '\t'.code.toByte())) {
                dataStart++
            }
            if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\r'.code.toByte()) {
                dataStart++
                if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\n'.code.toByte()) {
                    dataStart++
                }
            } else if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\n'.code.toByte()) {
                dataStart++
            } else {
                cursor = streamPos + STREAM_KEYWORD.size
                continue
            }

            val dictStart = findDictionaryRegionStart(pdfBytes, streamPos)
            val dictStr = String(pdfBytes, dictStart, streamPos - dictStart, StandardCharsets.ISO_8859_1)

            // Locate endstream using direct /Length hint when valid to survive binary payloads.
            val declaredLength = DIRECT_LENGTH_REGEX.find(dictStr)?.groupValues?.get(1)?.toIntOrNull()
            var endStreamPos = -1
            var dataEnd = -1
            if (declaredLength != null && declaredLength >= 0 && dataStart + declaredLength <= pdfBytes.size) {
                val probeStart = dataStart + declaredLength
                val probeLimit = minOf(pdfBytes.size, probeStart + 16)
                val hintedEnd = indexOfBytes(pdfBytes, ENDSTREAM_KEYWORD, probeStart, probeLimit)
                if (hintedEnd >= 0) {
                    dataEnd = probeStart
                    endStreamPos = hintedEnd
                }
            }
            if (endStreamPos < 0) {
                endStreamPos = indexOfBytes(pdfBytes, ENDSTREAM_KEYWORD, dataStart)
                if (endStreamPos < 0) break
                dataEnd = trimStreamTrailingNewline(pdfBytes, dataStart, endStreamPos)
            }

            cursor = endStreamPos + ENDSTREAM_KEYWORD.size
            if (dataEnd <= dataStart) continue

            // Skip image XObjects and XRef streams which carry no BT...ET text operators.
            if (dictStr.contains("/Subtype /Image") ||
                dictStr.contains("/Subtype/Image") ||
                dictStr.contains("/Type /XRef") ||
                dictStr.contains("/Type/XRef")
            ) {
                continue
            }

            val rawSlice = pdfBytes.copyOfRange(dataStart, dataEnd)
            val isFlate = dictStr.contains("/FlateDecode") ||
                dictStr.contains("/Fl ") ||
                dictStr.contains("/Fl]") ||
                dictStr.contains("/Fl/")

            val decodedStream = if (isFlate) {
                inflateFlateStream(rawSlice) ?: continue
            } else {
                rawSlice
            }

            val extracted = extractTextFromContentStream(decodedStream)
            val cleaned = normalizeExtractedPageText(extracted)
            if (cleaned.isNotBlank()) {
                val remaining = MAX_EXTRACTED_CHARS - totalChars
                if (cleaned.length <= remaining) {
                    pages.add(cleaned)
                    totalChars += cleaned.length
                } else {
                    if (remaining > 0) {
                        val clipped = cleaned.substring(0, remaining).trimEnd()
                        if (clipped.isNotBlank()) {
                            pages.add(clipped)
                        }
                    }
                    break
                }
            }
        }
        return pages
    }

    /**
     * Converts extracted PDF pages into an `LReadSnapshot` with page anchors (`p001`, `p002`, ...)
     * so Companion Chat, Ambient Vault capture, and Multi-Tab Verification work natively on PDFs.
     */
    fun buildLReadSnapshotFromPdf(
        url: String,
        title: String,
        pagesText: List<String>,
        snapshotId: String = "snap_pdf_${System.currentTimeMillis()}"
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
            completeness = ContentCompleteness.FULL,
            completenessNote = "",
            blocks = blocks
        )
    }

    /**
     * Safely reads the page count of a local PDF file using Android's platform [PdfRenderer].
     */
    fun openPdfPageCount(file: File): Int {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return 0
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }.getOrDefault(0)
    }

    private fun findDictionaryRegionStart(bytes: ByteArray, streamPos: Int): Int {
        val lookbackLimit = maxOf(0, streamPos - 2048)
        var i = streamPos - 1
        while (i >= lookbackLimit) {
            if (i >= lookbackLimit + 5 &&
                bytes[i - 5] == 'e'.code.toByte() &&
                bytes[i - 4] == 'n'.code.toByte() &&
                bytes[i - 3] == 'd'.code.toByte() &&
                bytes[i - 2] == 'o'.code.toByte() &&
                bytes[i - 1] == 'b'.code.toByte() &&
                bytes[i] == 'j'.code.toByte()
            ) {
                return i + 1
            }
            i--
        }
        return lookbackLimit
    }

    private fun trimStreamTrailingNewline(bytes: ByteArray, dataStart: Int, endStreamPos: Int): Int {
        var end = endStreamPos
        if (end > dataStart && bytes[end - 1] == '\n'.code.toByte()) {
            end--
            if (end > dataStart && bytes[end - 1] == '\r'.code.toByte()) {
                end--
            }
        } else if (end > dataStart && bytes[end - 1] == '\r'.code.toByte()) {
            end--
        }
        return end
    }

    private fun inflateFlateStream(compressed: ByteArray): ByteArray? {
        if (compressed.isEmpty()) return null
        return inflateWithInflater(compressed, nowrap = false)
            ?: inflateWithInflater(compressed, nowrap = true)
    }

    private fun inflateWithInflater(compressed: ByteArray, nowrap: Boolean): ByteArray? {
        val inflater = Inflater(nowrap)
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(minOf(compressed.size * 2, 65_536).coerceAtLeast(256))
            val buf = ByteArray(8192)
            var total = 0
            while (!inflater.finished() && !inflater.needsInput()) {
                val n = inflater.inflate(buf)
                if (n > 0) {
                    val allowed = minOf(n, MAX_INFLATED_STREAM_BYTES - total)
                    if (allowed > 0) {
                        out.write(buf, 0, allowed)
                        total += allowed
                    }
                    if (total >= MAX_INFLATED_STREAM_BYTES) break
                } else {
                    if (inflater.needsDictionary() || inflater.needsInput()) break
                }
            }
            if (out.size() > 0) out.toByteArray() else null
        } catch (_: DataFormatException) {
            null
        } catch (_: Throwable) {
            null
        } finally {
            inflater.end()
        }
    }

    private sealed class PdfToken {
        data class Str(val value: String) : PdfToken()
        data class Arr(val text: String) : PdfToken()
        data class Num(val value: Double) : PdfToken()
    }

    private fun extractTextFromContentStream(streamBytes: ByteArray): String {
        val src = String(streamBytes, StandardCharsets.ISO_8859_1)
        if (!src.contains("BT")) return ""

        val out = StringBuilder()
        val operands = ArrayList<PdfToken>(8)
        var inText = false
        var lastTmY: Double? = null
        var i = 0
        val len = src.length

        while (i < len) {
            val ch = src[i]
            when {
                isPdfWhitespace(ch) -> i++
                ch == '%' -> {
                    while (i < len && src[i] != '\n' && src[i] != '\r') i++
                }
                ch == '(' -> {
                    val (decoded, nextIdx) = readLiteralString(src, i)
                    if (inText) operands.add(PdfToken.Str(decoded))
                    i = nextIdx
                }
                ch == '<' && i + 1 < len && src[i + 1] == '<' -> {
                    // Dictionary start delimiter; skip two chars
                    i += 2
                }
                ch == '>' && i + 1 < len && src[i + 1] == '>' -> {
                    i += 2
                }
                ch == '<' -> {
                    val (decoded, nextIdx) = readHexString(src, i)
                    if (inText) operands.add(PdfToken.Str(decoded))
                    i = nextIdx
                }
                ch == '[' -> {
                    val (joined, nextIdx) = readTextArray(src, i)
                    if (inText) operands.add(PdfToken.Arr(joined))
                    i = nextIdx
                }
                ch == '/' -> {
                    // PDF Name object, e.g. /F1
                    i++
                    while (i < len && !isPdfWhitespace(src[i]) && !isPdfDelimiter(src[i])) i++
                }
                ch == '\'' || ch == '"' -> {
                    if (inText) {
                        appendNewlineIfNeeded(out)
                        val str = operands.lastOrNull { it is PdfToken.Str } as? PdfToken.Str
                        if (str != null) out.append(str.value)
                    }
                    operands.clear()
                    i++
                }
                else -> {
                    val start = i
                    while (i < len && !isPdfWhitespace(src[i]) && !isPdfDelimiter(src[i])) i++
                    val word = src.substring(start, i)
                    if (word.isEmpty()) {
                        i++
                        continue
                    }
                    val numVal = word.toDoubleOrNull()
                    if (numVal != null) {
                        if (inText) operands.add(PdfToken.Num(numVal))
                    } else {
                        when (word) {
                            "BT" -> {
                                inText = true
                                lastTmY = null
                                operands.clear()
                            }
                            "ET" -> {
                                if (inText) {
                                    appendNewlineIfNeeded(out)
                                }
                                inText = false
                                lastTmY = null
                                operands.clear()
                            }
                            "Tj" -> {
                                if (inText) {
                                    val str = operands.lastOrNull { it is PdfToken.Str } as? PdfToken.Str
                                    if (str != null) out.append(str.value)
                                }
                                operands.clear()
                            }
                            "TJ" -> {
                                if (inText) {
                                    val arr = operands.lastOrNull { it is PdfToken.Arr } as? PdfToken.Arr
                                    if (arr != null) out.append(arr.text)
                                }
                                operands.clear()
                            }
                            "T*" -> {
                                if (inText) appendNewlineIfNeeded(out)
                                operands.clear()
                            }
                            "Td", "TD" -> {
                                if (inText && operands.size >= 2) {
                                    val dx = (operands[operands.size - 2] as? PdfToken.Num)?.value ?: 0.0
                                    val dy = (operands[operands.size - 1] as? PdfToken.Num)?.value ?: 0.0
                                    if (kotlin.math.abs(dy) > 0.5) {
                                        appendNewlineIfNeeded(out)
                                    } else if (dx > 1.0) {
                                        appendSpaceIfNeeded(out)
                                    }
                                }
                                operands.clear()
                            }
                            "Tm" -> {
                                if (inText && operands.size >= 6) {
                                    val ty = (operands[operands.size - 1] as? PdfToken.Num)?.value
                                    if (ty != null) {
                                        val prevY = lastTmY
                                        if (prevY != null && kotlin.math.abs(ty - prevY) > 1.0) {
                                            appendNewlineIfNeeded(out)
                                        } else if (prevY != null) {
                                            appendSpaceIfNeeded(out)
                                        }
                                        lastTmY = ty
                                    }
                                }
                                operands.clear()
                            }
                            else -> {
                                operands.clear()
                            }
                        }
                    }
                }
            }
        }
        return out.toString()
    }

    private fun readLiteralString(src: String, startIndex: Int): Pair<String, Int> {
        val raw = ByteArrayOutputStream()
        var i = startIndex + 1 // skip opening '('
        var depth = 1
        val len = src.length

        while (i < len && depth > 0) {
            val ch = src[i]
            when (ch) {
                '\\' -> {
                    i++
                    if (i >= len) break
                    when (val esc = src[i]) {
                        'n' -> { raw.write('\n'.code); i++ }
                        'r' -> { raw.write('\r'.code); i++ }
                        't' -> { raw.write('\t'.code); i++ }
                        'b' -> { raw.write('\b'.code); i++ }
                        'f' -> { raw.write(0x0C); i++ }
                        '(', ')', '\\' -> { raw.write(esc.code); i++ }
                        '\r' -> {
                            i++
                            if (i < len && src[i] == '\n') i++
                        }
                        '\n' -> i++
                        in '0'..'7' -> {
                            var oct = esc - '0'
                            i++
                            var count = 1
                            while (count < 3 && i < len && src[i] in '0'..'7') {
                                oct = (oct shl 3) + (src[i] - '0')
                                i++
                                count++
                            }
                            raw.write(oct and 0xFF)
                        }
                        else -> {
                            raw.write(esc.code and 0xFF)
                            i++
                        }
                    }
                }
                '(' -> {
                    depth++
                    raw.write('('.code)
                    i++
                }
                ')' -> {
                    depth--
                    if (depth > 0) raw.write(')'.code)
                    i++
                }
                else -> {
                    raw.write(ch.code and 0xFF)
                    i++
                }
            }
        }
        return decodePdfStringBytes(raw.toByteArray()) to i
    }

    private fun readHexString(src: String, startIndex: Int): Pair<String, Int> {
        var i = startIndex + 1 // skip '<'
        val len = src.length
        val hexDigits = StringBuilder()
        while (i < len && src[i] != '>') {
            val c = src[i]
            if ((c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')) {
                hexDigits.append(c)
            }
            i++
        }
        if (i < len && src[i] == '>') i++

        if (hexDigits.length % 2 == 1) {
            hexDigits.append('0')
        }
        val bytes = ByteArray(hexDigits.length / 2)
        var bIdx = 0
        var hIdx = 0
        while (hIdx < hexDigits.length) {
            val hi = Character.digit(hexDigits[hIdx], 16)
            val lo = Character.digit(hexDigits[hIdx + 1], 16)
            bytes[bIdx++] = ((hi shl 4) or lo).toByte()
            hIdx += 2
        }
        return decodePdfStringBytes(bytes) to i
    }

    private fun readTextArray(src: String, startIndex: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIndex + 1 // skip '['
        val len = src.length
        while (i < len && src[i] != ']') {
            val ch = src[i]
            when {
                isPdfWhitespace(ch) -> i++
                ch == '(' -> {
                    val (decoded, nextIdx) = readLiteralString(src, i)
                    sb.append(decoded)
                    i = nextIdx
                }
                ch == '<' && (i + 1 >= len || src[i + 1] != '<') -> {
                    val (decoded, nextIdx) = readHexString(src, i)
                    sb.append(decoded)
                    i = nextIdx
                }
                ch == '-' || ch == '+' || ch == '.' || ch in '0'..'9' -> {
                    val numStart = i
                    i++
                    while (i < len && (src[i] in '0'..'9' || src[i] == '.')) i++
                    val adjustment = src.substring(numStart, i).toDoubleOrNull()
                    // In PDF TJ arrays, large negative adjustments shift rightward to create word spacing.
                    if (adjustment != null && adjustment <= -180.0 && sb.isNotEmpty() && !sb.last().isWhitespace()) {
                        sb.append(' ')
                    }
                }
                else -> i++
            }
        }
        if (i < len && src[i] == ']') i++
        return sb.toString() to i
    }

    private fun decodePdfStringBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // UTF-16BE with BOM (0xFE 0xFF)
        if (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        // UTF-16LE with BOM (0xFF 0xFE)
        if (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xFE) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        // Standard ASCII / PDFDocEncoding single-byte characters
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            when {
                code == 0x0A || code == 0x0D || code == 0x09 -> sb.append(code.toChar())
                code in 0x20..0x7E -> sb.append(code.toChar())
                code >= 0xA0 -> sb.append(code.toChar())
            }
        }
        return sb.toString()
    }

    private fun normalizeExtractedPageText(raw: String): String {
        if (raw.isBlank()) return ""
        val unified = raw.replace("\r\n", "\n").replace('\r', '\n')
        val lines = unified.split('\n').map { line ->
            line.replace(Regex("""[ \t]+"""), " ").trim()
        }
        val sb = StringBuilder()
        var consecutiveBlanks = 0
        for (line in lines) {
            if (line.isEmpty()) {
                consecutiveBlanks++
                if (consecutiveBlanks <= 1 && sb.isNotEmpty()) {
                    sb.append('\n')
                }
            } else {
                consecutiveBlanks = 0
                if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                sb.append(line)
            }
        }
        val result = sb.toString().trim()
        // Reject streams with no meaningful printable characters (letters/digits/CJK).
        val hasReadable = result.any { it.isLetterOrDigit() }
        return if (hasReadable) result else ""
    }

    private fun appendNewlineIfNeeded(sb: StringBuilder) {
        if (sb.isNotEmpty() && sb.last() != '\n') {
            sb.append('\n')
        }
    }

    private fun appendSpaceIfNeeded(sb: StringBuilder) {
        if (sb.isNotEmpty() && !sb.last().isWhitespace()) {
            sb.append(' ')
        }
    }

    private fun isPdfWhitespace(ch: Char): Boolean {
        return ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' || ch == '\u000C' || ch == '\u0000'
    }

    private fun isPdfDelimiter(ch: Char): Boolean {
        return ch == '(' || ch == ')' || ch == '<' || ch == '>' ||
            ch == '[' || ch == ']' || ch == '{' || ch == '}' ||
            ch == '/' || ch == '%'
    }

    private fun indexOfBytes(
        haystack: ByteArray,
        needle: ByteArray,
        fromIndex: Int,
        endIndex: Int = haystack.size
    ): Int {
        if (needle.isEmpty()) return fromIndex
        val maxStart = minOf(endIndex, haystack.size) - needle.size
        if (maxStart < fromIndex) return -1
        val first = needle[0]
        var i = fromIndex
        while (i <= maxStart) {
            if (haystack[i] == first) {
                var match = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) {
                        match = false
                        break
                    }
                }
                if (match) return i
            }
            i++
        }
        return -1
    }
}
