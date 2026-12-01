package com.oms.browser

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.test.ActivityInstrumentationTestCase2
import com.oms.browser.page.ContentCompleteness
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@Suppress("DEPRECATION")
class PdfCitationDeviceTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testBlankCoverCitationOpensSecondVisualPage() = runBlocking {
        val activity = activity
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val fixture = File.createTempFile("physical-pages-", ".pdf", activity.cacheDir)
        var tabId: String? = null
        try {
            val doc = PdfDocument()
            try {
                for (number in 1..3) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(240, 500, number).create())
                    if (number == 2) page.canvas.drawText("Only on physical page two", 10f, 30f, Paint().apply { textSize = 14f })
                    doc.finishPage(page)
                }
                fixture.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            withContext(Dispatchers.Main) {
                val tab = checkNotNull(runtime.tabPool.openLocalPdfFile(fixture))
                tabId = tab.tabId
                withTimeout(20_000) { while (tab.isPdfLoading) delay(50) }
                val pdf = checkNotNull(tab.pdfState)
                assertEquals(3, pdf.pageCount)
                assertEquals("p002", pdf.snapshot.blocks.single().anchorId)
                assertEquals(ContentCompleteness.PARTIAL_PREVIEW, pdf.snapshot.completeness)
                assertTrue(pdf.snapshot.blocks.single().plainText.contains("page two"))
                val phrase = pdf.snapshot.blocks.single().plainText
                assertEquals("NOT_FOUND", runtime.tabPool.highlightQuoteInTab(tab, phrase, "p001", tab.url))
                assertEquals("LOCATED_UNIQUE", runtime.tabPool.highlightQuoteInTab(tab, phrase, "p002", tab.url))
                withTimeout(10_000) { while (pdf.pendingCitationPage != null) delay(50) }
            }
        } finally {
            withContext(Dispatchers.Main) { tabId?.let { runtime.tabPool.closeTab(it) } }
            fixture.delete()
        }
        Unit
    }
}
