package com.oms.browser

import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.protocol.*
import java.io.DataInputStream
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import android.test.InstrumentationTestCase

@Suppress("DEPRECATION")
class TabComparisonModelTest : InstrumentationTestCase() {
    fun testSendsOnlyFrozenEvidenceToApprovedEndpointAndChecksReturnedReferences() {
        // The legacy runner can start its test thread before Application.onCreate returns.
        instrumentation.waitForIdleSync()
        val app = instrumentation.targetContext.applicationContext as OmsBrowserApplication
        val client = app.runtime.aiClient
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val requests = CopyOnWriteArrayList<String>()
        val model = """{"rows":[{"dimension":"最低 Android","judgment":"CONFLICT","refs":{"A":"A_1","B":"B_2"}}]}"""
        val responder = thread(isDaemon = true) {
            server.accept().use { socket ->
                val input = DataInputStream(socket.getInputStream().buffered())
                @Suppress("DEPRECATION")
                val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                val length = headers.first { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
                val body = ByteArray(length)
                input.readFully(body)
                requests.add(body.toString(Charsets.UTF_8))
                val response = """{"choices":[{"message":{"content":${JSONObject.quote(model)}}}]}""".toByteArray()
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(response)
                    flush()
                }
            }
        }
        val before = client.loadConfig()
        try {
            val cfg = AiEndpointConfig(AiProviderKind.OPENAI_COMPAT, "test-only", "http://127.0.0.1:${server.localPort}/v1", "fixture-model")
            client.saveConfig(cfg)
            val targets = linkedMapOf("A" to "https://example.test/a","B" to "https://example.test/b")
            val snaps = targets.mapValues { (p, url) ->
                LReadSnapshot("s$p",url,p,blocks = emptyList(), tables = listOf(
                    ExtractedTable("b002","",listOf("项目","要求"),listOf(listOf("最低 Android",if (p=="A") "12" else "13")))))
            }
            val task = TaskRecord("t", scenario = TaskScenario.MULTI_PAGE_VERIFY, question = "最低版本？",
                scopePolicy = ScopePolicy(allowedHosts = setOf("example.test"), allowedProcessingTargets = setOf(ProcessingTarget.CLOUD_PROVIDER)),
                requestedTarget = ProcessingTarget.CLOUD_PROVIDER, pageTargets = targets, adoptedSnapshots = LinkedHashMap(snaps), frozenEvidencePageIds = snaps.keys, taskVersion = 1, state = TaskState.GENERATING)
            val offline = task.copy(requestedTarget = ProcessingTarget.ON_DEVICE,
                scopePolicy = task.scopePolicy.copy(allowedProcessingTargets = setOf(ProcessingTarget.ON_DEVICE)))
            assertEquals(ProcessingTarget.ON_DEVICE, client.compareSelectedTabs(offline,snaps,emptyList(),null).processingTargetUsed)
            assertTrue(requests.isEmpty())
            assertTrue(runCatching { client.compareSelectedTabs(task,snaps,emptyList(),cfg.copy(modelName="other")) }.isFailure)
            assertTrue(requests.isEmpty())
            val withUnselected = snaps + ("C" to snaps.getValue("A").copy(snapshotId = "sC", title = "NEVER_SHARE_C_719"))
            assertTrue(runCatching { client.compareSelectedTabs(task,withUnselected,emptyList(),cfg) }.isFailure)
            assertTrue(requests.isEmpty())
            val cancelled = android.os.CancellationSignal().apply { cancel() }
            assertTrue(runCatching { client.compareSelectedTabs(task, snaps, emptyList(), cfg, cancelled) }
                .exceptionOrNull() is android.os.OperationCanceledException)
            assertTrue(requests.isEmpty())
            val answer = client.compareSelectedTabs(task,snaps,emptyList(),cfg)
            val input = JSONObject(requests.single()).getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(input.contains("最低 Android"))
            assertTrue(input.contains("A_1") && input.contains("B_2"))
            assertEquals(ClaimJudgment.CONFLICT, answer.claims.single().judgment)
            assertEquals(listOf("12","13"), answer.claims.single().citations.map { it.selector.exact })
        } finally {
            server.close()
            responder.join(1000)
            client.saveConfig(before)
        }
    }
}
