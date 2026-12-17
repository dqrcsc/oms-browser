package com.oms.browser.proxy

import com.oms.core.proxy.SmartRegionRouter
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class StreamingDownloadProxyTest {

    private class LocalHttpFixture(
        private val respond: (path: String, headers: Map<String, String>) -> ByteArray
    ) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: SocketException) { break }
                thread(isDaemon = true) {
                    socket.use { s ->
                        s.soTimeout = 5000
                        runCatching {
                            val reader = s.getInputStream().bufferedReader()
                            val reqLine = reader.readLine() ?: return@runCatching
                            val path = reqLine.substringAfter(' ').substringBefore(' ')
                            val headers = LinkedHashMap<String, String>()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                val idx = line.indexOf(':')
                                if (idx > 0) {
                                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                                }
                            }
                            s.getOutputStream().write(respond(path, headers))
                            s.getOutputStream().flush()
                        }
                    }
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(2000)
        }
    }

    private fun directClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Test
    fun streamingDownloadSendsSameOriginSessionHeadersAndStripsThemCrossOrigin() {
        val ruleEngine = StrictHostRuleEngine()
        val gateway = BrowserStrictProxyGateway(SmartRegionRouter(emptyList()), ruleEngine)
        val seenOriginHeaders = mutableListOf<Map<String, String>>()
        val seenCdnHeaders = mutableListOf<Map<String, String>>()

        LocalHttpFixture { _, headers ->
            seenCdnHeaders.add(headers)
            val body = "cdn-payload"
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/pdf\r\n" +
                "Content-Disposition: attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95.pdf\r\n" +
                "Content-Length: ${body.length}\r\n" +
                "Connection: close\r\n\r\n$body").toByteArray()
        }.use { cdn ->
            LocalHttpFixture { path, headers ->
                seenOriginHeaders.add(headers)
                if (path == "/redirect") {
                    ("HTTP/1.1 302 Found\r\nLocation: ${cdn.origin}/asset\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()
                } else {
                    val body = "direct-payload"
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body").toByteArray()
                }
            }.use { origin ->
                val out1 = ByteArrayOutputStream()
                val res1 = gateway.executeControlledStreamingDownload(
                    initialUrl = "${origin.origin}/file",
                    output = out1,
                    client = directClient(),
                    sessionCookies = { "sid=secret123" },
                    referer = "${origin.origin}/page",
                    userAgent = "OmsTestUA/1.5"
                )
                assertEquals("direct-payload", out1.toString("UTF-8"))
                assertEquals(14L, res1.bytesWritten)
                assertEquals("sid=secret123", seenOriginHeaders.last()["cookie"])
                assertEquals("${origin.origin}/page", seenOriginHeaders.last()["referer"])
                assertEquals("OmsTestUA/1.5", seenOriginHeaders.last()["user-agent"])

                val out2 = ByteArrayOutputStream()
                val res2 = gateway.executeControlledStreamingDownload(
                    initialUrl = "${origin.origin}/redirect",
                    output = out2,
                    client = directClient(),
                    sessionCookies = { "sid=secret123" },
                    referer = "${origin.origin}/page",
                    userAgent = "OmsTestUA/1.5"
                )
                assertEquals("cdn-payload", out2.toString("UTF-8"))
                assertTrue(res2.contentDisposition.contains("filename*=UTF-8''"))
                assertFalse("Cross-origin redirect must strip Cookie", seenCdnHeaders.last().containsKey("cookie"))
                assertFalse("Cross-origin redirect must strip Referer", seenCdnHeaders.last().containsKey("referer"))
                assertEquals("OmsTestUA/1.5", seenCdnHeaders.last()["user-agent"])
            }
        }
    }

    @Test
    fun streamingDownloadHonorsCancellationAndMaxBytesLimit() {
        val gateway = BrowserStrictProxyGateway(SmartRegionRouter(emptyList()), StrictHostRuleEngine())
        val payload = ByteArray(128 * 1024) { 'a'.code.toByte() }
        LocalHttpFixture { _, _ ->
            ("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray() + payload
        }.use { site ->
            val cancelled = AtomicBoolean(true)
            assertThrows(InterruptedIOException::class.java) {
                gateway.executeControlledStreamingDownload(
                    initialUrl = "${site.origin}/big.bin",
                    output = ByteArrayOutputStream(),
                    client = directClient(),
                    isCancelled = { cancelled.get() }
                )
            }

            assertThrows(IOException::class.java) {
                gateway.executeControlledStreamingDownload(
                    initialUrl = "${site.origin}/big.bin",
                    output = ByteArrayOutputStream(),
                    maxBytes = 1024L,
                    client = directClient()
                )
            }
        }
    }
}
