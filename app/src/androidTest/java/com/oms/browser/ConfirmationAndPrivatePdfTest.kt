package com.oms.browser

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.test.ActivityInstrumentationTestCase2
import com.oms.browser.pdf.PdfPreviewFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class ConfirmationAndPrivatePdfTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testConfirmedActionUsesTheDocumentShownAndRunsOnlyOnce() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        val control = runtime.exploreController
        runBlocking(Dispatchers.Main) {
            val url = "https://confirmation.invalid/fixture"
            val request = JSONObject()
                .put("verificationOwner", "fixture")
                .put("requestId", UUID.randomUUID().toString())
                .put("startUrl", url)
                .put("allowedHosts", JSONArray(listOf("confirmation.invalid")))
                .put("question", "请本人确认本地反馈")
                .put("capabilityLevel", "L3_GUARDED_ACT")
            val id = control.rpcAsync(115, request).getString("taskId")
            assertTrue(control.approveExplore(id))
            val tab = pool.tabs.single { it.boundTaskId == id }
            val web = pool.ensureWebViewCreated(tab)
            val rpc = JSONObject().put("verificationOwner", "fixture").put("taskId", id)
            suspend fun load(title: String) {
                web.loadDataWithBaseURL(url,
                    "<title>$title</title><button onclick='window.count++'>提交反馈</button><script>window.count=0</script>",
                    "text/html", "UTF-8", null)
                withTimeout(15_000) {
                    while (tab.isLoading || pool.evaluateJs(tab, "document.title") != title) delay(50)
                }
            }
            suspend fun prepare(): String {
                val observed = control.rpcAsync(106, rpc).getJSONObject("observation")
                val node = observed.getJSONArray("nodes").getJSONObject(0)
                val act = JSONObject(rpc.toString()).put("actionType", "CLICK")
                    .put("elementId", node.getString("elementId")).put("expectedRevision", observed.getLong("snapshotRevision"))
                val result = control.rpcAsync(107, act)
                assertEquals(result.toString(), "AWAITING_L3_CONFIRM", result.optString("status"))
                return control.pendingL3Confirmations.getValue(id).confirmationId
            }
            try {
                load("A")
                val old = prepare()
                load("B")
                assertEquals("STALE_CONFIRMATION", control.confirmL3ActionAsync(id, old).getString("code"))
                assertEquals("0", pool.evaluateJs(tab, "String(window.count)"))
                val fresh = prepare()
                assertFalse(control.confirmL3ActionAsync(id, old).getBoolean("ok"))
                val result = control.confirmL3ActionAsync(id, fresh)
                assertTrue(result.toString(), result.getBoolean("ok"))
                assertFalse(control.confirmL3ActionAsync(id, fresh).getBoolean("ok"))
                assertEquals("1", pool.evaluateJs(tab, "String(window.count)"))
            } finally {
                control.stopExplore(id)
                pool.closeTab(tab.tabId)
            }
        }
    }

    fun testPrivatePdfHasNoDownloadUntilExplicitSave() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        if (!com.oms.browser.tabs.IncognitoWebProfile.isolationAvailable) {
            runBlocking(Dispatchers.Main) { assertNull(pool.openPrivateTab("")) }
            return
        }
        val bytes = ByteArrayOutputStream().also { output ->
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(300, 300, 1).create())
                page.canvas.drawText("Private preview fixture", 10f, 50f, Paint())
                document.finishPage(page)
                document.writeTo(output)
            } finally {
                document.close()
            }
        }.toByteArray()
        val name = "private-${UUID.randomUUID()}.pdf"
        ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            val responder = thread(isDaemon = true) {
                repeat(2) {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (reader.readLine()?.isNotEmpty() == true) { /* read request headers */ }
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
            runBlocking(Dispatchers.Main) {
                fun copies() = runtime.downloadsDir.listFiles().orEmpty().filter { it.name.contains(name.removeSuffix(".pdf")) }
                for (save in listOf(false, true)) {
                    val tab = requireNotNull(pool.openPrivateTab(""))
                    var saved: File? = null
                    try {
                        pool.openPdfInTab(tab, "http://127.0.0.1:${server.localPort}/$name")
                        withTimeout(30_000) { while (tab.isPdfLoading) delay(100) }
                        val pdf = requireNotNull(tab.pdfState) { tab.loadError?.description ?: "missing PDF" }
                        assertTrue(pdf.preview is PdfPreviewFile.Private)
                        assertEquals(1, pdf.pageCount)
                        assertTrue(copies().isEmpty())
                        if (save) {
                            pool.savePrivatePdf(pdf)
                            saved = copies().single()
                            assertTrue(bytes.contentEquals(saved.readBytes()))
                        }
                        pool.closeTab(tab.tabId)
                        assertNull(tab.pdfState)
                        assertTrue(runCatching { pdf.preview.openForRead().close() }.isFailure)
                        assertEquals(if (save) 1 else 0, copies().size)
                    } finally {
                        pool.closeTab(tab.tabId)
                        saved?.delete()
                    }
                }
            }
            responder.join(1000)
        }
    }
}
