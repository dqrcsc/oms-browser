package com.oms.browser

import com.oms.browser.page.ContentCompleteness
import com.oms.browser.pdf.PdfDocumentEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PdfDocumentEngineTest {
    private val context get() = RuntimeEnvironment.getApplication()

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
            <636166E9> Tj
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

        val pages = PdfDocumentEngine.extractPagesTextFromBytes(context, syntheticPdf).pages

        assertEquals(2, pages.size)
        assertTrue("Page 1 should contain literal Tj text: ${pages[0]}", pages[0].contains("Hello ArXiv PDF"))
        assertTrue("Page 1 should contain TJ array text: ${pages[0]}", pages[0].contains("KV Cache"))
        assertTrue("Page 1 should unescape parens and backslash: ${pages[0]}", pages[0].contains("Escaped (parens) and \\ slash"))
        assertTrue("Page 1 should preserve escaped newline text: ${pages[0]}", pages[0].contains("Line Two"))

        assertTrue("Page 2 should decompress FlateDecode stream: ${pages[1]}", pages[1].contains("Compressed FlateDecode Page"))
        assertTrue("Page 2 should decode ASCII hex string: ${pages[1]}", pages[1].contains("ASCII Hex"))
        assertTrue("Page 2 should decode the declared font encoding: ${pages[1]}", pages[1].contains("café"))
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
        val bytes = "BT /F1 12 Tf (ABCDEFGHIJ) Tj ET".toByteArray()
        val stream = SyntheticStream("<< /Length ${bytes.size} >>", bytes)
        val result = PdfDocumentEngine.extractPagesTextFromBytes(context, buildSyntheticPdf(List(3) { stream }), maxChars = 16)
        assertEquals(16, result.pages.sumOf { it.length })
        assertTrue(result.incomplete)
        val snap = PdfDocumentEngine.buildLReadSnapshotFromPdf("https://example.com/book.pdf", "Book", result.pages, incomplete = result.incomplete)
        assertEquals(ContentCompleteness.PARTIAL_PREVIEW, snap.completeness)
    }

    @Test
    fun physicalPagesIncludeBlankCoverAndMergeStreamsInDeclaredOrder() {
        fun text(value: String, y: Int): SyntheticStream {
            val bytes = "BT /F1 12 Tf 10 $y Td ($value) Tj ET".toByteArray()
            return SyntheticStream("<< /Length ${bytes.size} >>", bytes)
        }
        val pdf = buildSyntheticPdf(
            listOf(text("Second line", 70), text("First line", 94)),
            pageStreams = listOf(emptyList(), listOf(1, 0))
        )
        val extracted = PdfDocumentEngine.extractPagesTextFromBytes(context, pdf)
        assertEquals(2, extracted.pages.size)
        assertEquals("", extracted.pages[0])
        assertTrue(extracted.pages[1].indexOf("First line") in 0 until extracted.pages[1].indexOf("Second line"))
        val snapshot = PdfDocumentEngine.buildLReadSnapshotFromPdf(
            "https://example.com/report.pdf", "Report", extracted.pages, incomplete = extracted.incomplete
        )
        assertEquals("p002", snapshot.blocks.single().anchorId)
        assertEquals(ContentCompleteness.PARTIAL_PREVIEW, snapshot.completeness)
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

    private fun buildSyntheticPdf(
        streams: List<SyntheticStream>,
        pageStreams: List<List<Int>> = streams.indices.map { listOf(it) }
    ): ByteArray {
        val objects = mutableListOf<ByteArray>()
        val streamOffset = 4 + pageStreams.size
        objects += "<< /Type /Catalog /Pages 2 0 R >>".toByteArray()
        val kids = pageStreams.indices.joinToString(" ") { "${4 + it} 0 R" }
        objects += "<< /Type /Pages /Kids [$kids] /Count ${pageStreams.size} >>".toByteArray()
        objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>".toByteArray()
        pageStreams.forEach { indices ->
            val contents = indices.joinToString(" ") { "${streamOffset + it} 0 R" }
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents [$contents] >>".toByteArray()
        }
        streams.forEach { objects += "${it.dict}\nstream\n".toByteArray() + it.data + "\nendstream".toByteArray() }
        return ByteArrayOutputStream().use { out ->
            out.write("%PDF-1.4\n".toByteArray())
            val offsets = objects.mapIndexed { idx, obj ->
                val pos = out.size()
                out.write("${idx + 1} 0 obj\n".toByteArray())
                out.write(obj)
                out.write("\nendobj\n".toByteArray())
                pos
            }
            val xref = out.size()
            out.write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n".toByteArray())
            offsets.forEach { out.write("${it.toString().padStart(10, '0')} 00000 n \n".toByteArray()) }
            out.write("trailer\n<< /Root 1 0 R /Size ${offsets.size + 1} >>\nstartxref\n$xref\n%%EOF\n".toByteArray())
            out.toByteArray()
        }
    }
}
