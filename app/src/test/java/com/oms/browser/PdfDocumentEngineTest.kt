package com.oms.browser

import com.oms.browser.page.ContentCompleteness
import com.oms.browser.pdf.PdfDocumentEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class PdfDocumentEngineTest {

    @Test
    fun isLikelyPdfUrlRecognizesArxivPdfAndPdfExtensionsAndRejectsNonPdf() {
        assertTrue(PdfDocumentEngine.isLikelyPdfUrl("https://arxiv.org/pdf/2501.00001"))
        assertTrue(PdfDocumentEngine.isLikelyPdfUrl("https://arxiv.org/pdf/2501.00001v2"))
        assertTrue(PdfDocumentEngine.isLikelyPdfUrl("https://example.com/report.pdf"))
        assertTrue(PdfDocumentEngine.isLikelyPdfUrl("https://example.com/files/spec.PDF?download=1"))

        assertFalse(PdfDocumentEngine.isLikelyPdfUrl("https://arxiv.org/abs/2501.00001"))
        assertFalse(PdfDocumentEngine.isLikelyPdfUrl("https://example.com/article.html"))
        assertFalse(PdfDocumentEngine.isLikelyPdfUrl(""))
        assertFalse(PdfDocumentEngine.isLikelyPdfUrl("   "))
        assertFalse(PdfDocumentEngine.isLikelyPdfUrl("file:///sdcard/doc.pdf"))
        assertFalse(PdfDocumentEngine.isLikelyPdfUrl("javascript:alert(1)"))
    }

    @Test
    fun extractPagesTextFromBytesHandlesUncompressedFlateDecodeTjArrayEscapesAndHex() {
        val page1Content = """
            BT
            /F1 12 Tf
            (Hello ArXiv PDF) Tj
            0 -14 Td
            [(KV ) -20 (Cache)] TJ
            0 -14 Td
            (Escaped \(parens\) and \\ slash\nLine Two) Tj
            ET
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)

        val page2Raw = """
            BT
            /F1 12 Tf
            (Compressed FlateDecode Page) Tj
            0 -14 Td
            <415343494920486578> Tj
            0 -14 Td
            <FEFF4E2D6587> Tj
            ET
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)
        val page2Compressed = deflateZlib(page2Raw)

        val syntheticPdf = buildSyntheticPdf(
            listOf(
                SyntheticStream(dict = "<< /Length ${page1Content.size} >>", data = page1Content),
                SyntheticStream(
                    dict = "<< /Filter /FlateDecode /Length ${page2Compressed.size} >>",
                    data = page2Compressed
                )
            )
        )

        val pages = PdfDocumentEngine.extractPagesTextFromBytes(syntheticPdf)

        assertEquals(2, pages.size)
        assertTrue("Page 1 should contain literal Tj text: ${pages[0]}", pages[0].contains("Hello ArXiv PDF"))
        assertTrue("Page 1 should contain TJ array text: ${pages[0]}", pages[0].contains("KV Cache"))
        assertTrue("Page 1 should unescape parens and backslash: ${pages[0]}", pages[0].contains("Escaped (parens) and \\ slash"))
        assertTrue("Page 1 should preserve escaped newline text: ${pages[0]}", pages[0].contains("Line Two"))

        assertTrue("Page 2 should decompress FlateDecode stream: ${pages[1]}", pages[1].contains("Compressed FlateDecode Page"))
        assertTrue("Page 2 should decode ASCII hex string: ${pages[1]}", pages[1].contains("ASCII Hex"))
        assertTrue("Page 2 should decode UTF-16BE BOM hex string: ${pages[1]}", pages[1].contains("中文"))
    }

    @Test
    fun buildLReadSnapshotFromPdfCreatesPageAnchorsAndFullCompleteness() {
        val snapshot = PdfDocumentEngine.buildLReadSnapshotFromPdf(
            url = "https://arxiv.org/pdf/2501.00001",
            title = "KV Cache Compression Survey",
            pagesText = listOf(
                "Abstract: We survey modern KV cache compression algorithms.",
                "Section 2: Eviction and quantization methods for long context."
            ),
            snapshotId = "snap_pdf_test_1"
        )

        assertEquals("snap_pdf_test_1", snapshot.snapshotId)
        assertEquals("https://arxiv.org/pdf/2501.00001", snapshot.canonicalUrl)
        assertEquals("KV Cache Compression Survey", snapshot.title)
        assertEquals(ContentCompleteness.FULL, snapshot.completeness)
        assertEquals(2, snapshot.blocks.size)
        assertEquals("p001", snapshot.blocks[0].anchorId)
        assertEquals("p002", snapshot.blocks[1].anchorId)
        assertTrue(snapshot.blocks[0].markdown.contains("KV cache compression"))
        assertTrue(snapshot.blocks[1].markdown.contains("Eviction and quantization"))
        val anchored = snapshot.toAnchoredMarkdown()
        assertTrue(anchored.contains("[#p001]"))
        assertTrue(anchored.contains("[#p002]"))
    }

    @Test
    fun buildLReadSnapshotFromPdfMarksPartialPreviewWhenNoExtractableTextLayer() {
        val snapshot = PdfDocumentEngine.buildLReadSnapshotFromPdf(
            url = "https://example.com/scanned.pdf",
            title = "Scanned Report",
            pagesText = emptyList(),
            snapshotId = "snap_pdf_empty"
        )

        assertEquals("snap_pdf_empty", snapshot.snapshotId)
        assertEquals(ContentCompleteness.PARTIAL_PREVIEW, snapshot.completeness)
        assertEquals("PDF_IMAGE_OR_ENCODED_TEXT", snapshot.completenessNote)
        assertTrue(snapshot.blocks.isNotEmpty())
        assertEquals("p001", snapshot.blocks.first().anchorId)
        assertTrue(snapshot.toAnchoredMarkdown().isNotBlank())
    }

    @Test
    fun extractPagesTextFromBytesCapsTotalCharactersToPreventOom() {
        val chunk = "A".repeat(40_000)
        val streamBytes = "BT /F1 12 Tf ($chunk) Tj ET".toByteArray(Charsets.ISO_8859_1)
        val streams = (1..6).map {
            SyntheticStream(dict = "<< /Length ${streamBytes.size} >>", data = streamBytes)
        }
        val pages = PdfDocumentEngine.extractPagesTextFromBytes(buildSyntheticPdf(streams))
        val totalChars = pages.sumOf { it.length }
        assertTrue("Expected extracted chars to be capped at MAX_EXTRACTED_CHARS, got $totalChars", totalChars <= PdfDocumentEngine.MAX_EXTRACTED_CHARS)
        assertEquals(PdfDocumentEngine.MAX_EXTRACTED_CHARS, totalChars)
    }

    private data class SyntheticStream(val dict: String, val data: ByteArray)

    private fun deflateZlib(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun buildSyntheticPdf(streams: List<SyntheticStream>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
        streams.forEachIndexed { idx, s ->
            val objId = idx + 1
            out.write("$objId 0 obj\n${s.dict}\nstream\n".toByteArray(Charsets.ISO_8859_1))
            out.write(s.data)
            out.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        }
        out.write("%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }
}
