package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.protocol.TaskState
import com.oms.browser.tabs.BrowserTabItem
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID

@Suppress("DEPRECATION")
class VerificationRevocationTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testRevokeDuringCaptureAndDuringModelResponseKeepsCompletedHistory() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val sharing = runtime.externalVerification
        val comparison = runtime.tabComparison
        val tabs = mutableListOf<BrowserTabItem>()
        val client = runtime.aiClient
        val original = client.loadConfig()
        ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            val config = AiEndpointConfig(AiProviderKind.OPENAI_COMPAT, "test-only", "http://127.0.0.1:${server.localPort}/v1", "fixture")
            client.saveConfig(config)
            runBlocking(Dispatchers.Main) {
                fun start(target: String): String {
                    val req = JSONObject().put("requestId", UUID.randomUUID().toString())
                        .put("verificationOwner", "test/session").put("question", "Compare RAM").put("target", target)
                    val id = sharing.rpc(111, req).getString("taskId")
                    assertTrue(sharing.approve(id, tabs, true, config))
                    return id
                }
                suspend fun idle() = withTimeout(10_000) { while (comparison.busy) delay(25) }
                fun assertCancelled(id: String) {
                    val record = runtime.localCoordinator.getTask(id)!!
                    assertEquals(TaskState.CANCELLED, record.state)
                    assertEquals(0, record.answerPublishCount)
                    assertNull(record.finalAnswer)
                    val req = JSONObject().put("taskId", id).put("verificationOwner", "test/session")
                    assertEquals("REVOKED", sharing.rpc(112, req).getString("phase"))
                    assertEquals("SCOPE_DENIED", sharing.rpc(103, req).getString("code"))
                }
                try {
                    for (name in listOf("A", "B")) {
                        val tab = runtime.tabPool.openHumanTab("")
                        tabs.add(tab)
                        val url = "https://fixtures.invalid/$name"
                        runtime.tabPool.ensureWebViewCreated(tab).loadDataWithBaseURL(url,
                            "<title>$name</title><main><table><tr><th>Field</th><th>Pro</th></tr><tr><th>RAM</th><td>16 GB</td></tr></table></main>",
                            "text/html", "UTF-8", null)
                        withTimeout(10_000) { while (tab.url != url || tab.isLoading || runtime.tabPool.evaluateJs(tab,"document.title") != name) delay(50) }
                    }
                    // Same main-loop turn: no capture callback can complete before revocation.
                    val before = start("CLOUD_PROVIDER")
                    sharing.stopSharing(before)
                    idle()
                    assertCancelled(before)
                    assertEquals(0, runtime.localCoordinator.getTask(before)!!.modelInvocationCount)
                    withContext(Dispatchers.IO) {
                        server.soTimeout = 400
                        try { server.accept().use { fail("A revoked task reached the model") } }
                        catch (_: SocketTimeoutException) { /* No request. */ }
                    }

                    val after = start("CLOUD_PROVIDER")
                    val socket = withContext(Dispatchers.IO) {
                        server.soTimeout = 12_000
                        server.accept().apply {
                            soTimeout = 5000
                            val input = DataInputStream(getInputStream().buffered())
                            val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                            val length = headers.first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                            val body = ByteArray(length)
                            input.readFully(body)
                            assertTrue(body.toString(Charsets.UTF_8).contains("16 GB"))
                        }
                    }
                    socket.use {
                        // The fixture holds its response until the handset cancels the HTTP transport.
                        sharing.stopSharing(after)
                        withContext(Dispatchers.IO) {
                            try { assertEquals(-1, it.getInputStream().read()) } catch (_: SocketException) { }
                            val model = """{"rows":[{"dimension":"RAM","judgment":"SUPPORTED","refs":{"A":"A_1","B":"B_2"}}]}"""
                            val payload = """{"choices":[{"message":{"content":${JSONObject.quote(model)}}}]}"""
                            try { it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${payload.length}\r\n\r\n$payload".toByteArray()) }
                            catch (_: SocketException) { }
                        }
                    }
                    idle()
                    assertCancelled(after)
                    assertEquals(1, runtime.localCoordinator.getTask(after)!!.modelInvocationCount)

                    val done = start("ON_DEVICE")
                    idle()
                    val answerId = runtime.localCoordinator.getTask(done)!!.finalAnswer!!.answerId
                    sharing.stopSharing(done)
                    val record = runtime.localCoordinator.getTask(done)!!
                    assertEquals(TaskState.COMPLETED, record.state)
                    assertEquals(answerId, record.finalAnswer!!.answerId)
                    assertEquals(1, record.answerPublishCount)
                } finally {
                    tabs.forEach { runtime.tabPool.closeTab(it.tabId) }
                    client.saveConfig(original)
                }
            }
        }
    }
}
