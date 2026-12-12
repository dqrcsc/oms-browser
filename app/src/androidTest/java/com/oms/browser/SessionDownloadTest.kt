package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import android.webkit.CookieManager
import com.oms.browser.ipc.SessionDownloads
import com.oms.browser.ipc.DownloadSessionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class SessionDownloadTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private class Site(private val respond: (String, List<String>) -> String) : AutoCloseable {
        private val listener = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${listener.localPort}"
        private val worker = thread(isDaemon = true) {
            while (!listener.isClosed) {
                val client = try { listener.accept() } catch (_: SocketException) { break }
                thread(isDaemon = true) {
                    client.use {
                        it.soTimeout = 6000
                        try {
                            val reader = it.getInputStream().bufferedReader()
                            val path = reader.readLine()?.substringAfter(' ')?.substringBefore(' ') ?: return@use
                            val headers = generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                            it.getOutputStream().write(respond(path, headers).toByteArray())
                        } catch (_: java.io.IOException) {
                            // WebView may preconnect and abandon the socket.
                        }
                    }
                }
            }
        }
        override fun close() { listener.close(); worker.join(2000) }
    }

    fun testFailedDownloadRetriesOnceWithoutReplacingAnExistingFile() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val name = "retry-${java.util.UUID.randomUUID()}"
        Site { _, _ ->
            if (attempts.incrementAndGet() == 1) "HTTP/1.1 503 Busy\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            else "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nnew"
        }.use { site -> runBlocking(Dispatchers.Main) {
            runtime.awaitPersistedStateLoaded()
            val tab = pool.openHumanTab("")
            val url = "${site.origin}/$name.txt?ticket=temporary"
            val original = runtime.downloadFiles.save("$name.txt") { it.write("old".toByteArray()) }
            val copy = java.io.File(runtime.downloadsDir, "${name}_2.txt")
            try {
                pool.downloadUrlControlled(url, tab)
                val task = pool.downloadTasks.first { it.url == url }
                withTimeout(10_000) { while (!task.failed) delay(50) }
                assertFalse(copy.exists())
                pool.retryDownload(task)
                pool.retryDownload(task)
                withTimeout(10_000) { while (task in pool.downloadTasks && !task.failed) delay(50) }
                assertFalse(task.failed)
                assertEquals(2, attempts.get())
                assertEquals(3, task.received)
                assertEquals(3L, task.expected)
                assertEquals("old", original.readText())
                assertEquals("new", copy.readText())
            } finally {
                pool.closeTab(tab.tabId)
                original.delete()
                copy.delete()
                runtime.downloadFiles.changed()
            }
        } }
    }

    fun testPageApprovalAndSameOriginDownload() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        fun reply(status: String, body: String, headers: String = "") =
            "HTTP/1.1 $status\r\n${headers}Content-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
        Site { _, headers ->
            val hasCookie = headers.any { it.startsWith("Cookie:", true) }
            reply("200 OK", if (hasCookie) "cookie-present" else "anonymous")
        }.use { cdn ->
            Site { path, headers ->
                val signedIn = headers.any { it.startsWith("Cookie:", true) && it.contains("session_fixture=yes") }
                when {
                    path.endsWith("/favicon.ico") -> reply("204 No Content", "")
                    path.endsWith("/page") -> reply("200 OK", "<html><title>Attachment fixture</title></html>",
                        "Content-Type: text/html\r\nSet-Cookie: session_fixture=yes; Path=/\r\n")
                    path.endsWith("expired.pdf") -> reply("200 OK", "<html><input type=password></html>", "Content-Type: text/html\r\n")
                    !signedIn -> reply("401 Unauthorized", "")
                    path.endsWith("via-cdn.pdf") -> reply("302 Found", "", "Location: ${cdn.origin}/file\r\n")
                    else -> reply("200 OK", "approved-by-phone", "Content-Type: application/pdf\r\n")
                }
            }.use { site -> runBlocking(Dispatchers.Main) {
                val pool = runtime.tabPool
                val tab = pool.openHumanTab("")
                val page = "${site.origin}/page"
                val cookies = CookieManager.getInstance()
                try {
                    pool.navigateTab(tab, page)
                    withTimeout(20_000) {
                        while (tab.title != "Attachment fixture" || tab.url != page || tab.isLoading || tab.webView?.url != page ||
                            !cookies.getCookie(page).orEmpty().contains("session_fixture=yes")) delay(50)
                    }
                    // The production desktop path must reject this loopback fixture before asking for cookies.
                    val blocked = runCatching {
                        runtime.sessionDownloads.fetch("${site.origin}/direct.pdf", "direct.pdf", "", 4096, "test-mac")
                    }.exceptionOrNull()
                    assertTrue("Expected private-network denial, got $blocked", blocked is SecurityException)
                    assertNull(runtime.sessionDownloads.pending)

                    // Exercise the approval flow against the two in-process HTTP servers only.
                    val sessions = SessionDownloads(pool) { url, limit, sessionCookies ->
                        require(url.startsWith("${site.origin}/"))
                        runtime.proxyGateway.executeControlledDownload(url, maxBytes = limit, sessionCookies = sessionCookies)
                    }
                    suspend fun fetch(file: String, token: String = "", peer: String = "test-mac") =
                        sessions.fetch("${site.origin}/$file", file, token, 4096, peer)
                    suspend fun approval(file: String): String {
                        val ex = runCatching { fetch(file) }.exceptionOrNull() as DownloadSessionException
                        assertEquals("AWAITING_PHONE_APPROVAL", ex.response.getString("code"))
                        val token = ex.response.getString("sessionApproval")
                        val pending = runCatching { fetch(file, token) }.exceptionOrNull() as DownloadSessionException
                        assertEquals("AWAITING_PHONE_APPROVAL", pending.response.getString("code"))
                        sessions.decide(token, true)
                        return token
                    }
                    val first = runCatching { fetch("declined.pdf") }.exceptionOrNull() as DownloadSessionException
                    assertEquals("response=${first.response}; open=${tab in pool.humanTabs}; page=${tab.url}; web=${tab.webView?.url}; loading=${tab.isLoading}; error=${tab.loadError?.description}; hasCookie=${!cookies.getCookie(site.origin + "/declined.pdf").isNullOrBlank()}",
                        "AWAITING_PHONE_APPROVAL", first.response.optString("code"))
                    val declined = first.response.getString("sessionApproval")
                    sessions.decide(declined, false)
                    val denied = runCatching { fetch("declined.pdf", declined) }.exceptionOrNull() as DownloadSessionException
                    assertEquals("SESSION_APPROVAL_INVALID", denied.response.getString("code"))
                    val direct = approval("direct.pdf")
                    val mismatch = runCatching { fetch("direct.pdf", direct, "other-mac") }.exceptionOrNull() as DownloadSessionException
                    assertEquals("SESSION_APPROVAL_INVALID", mismatch.response.getString("code"))
                    assertEquals("approved-by-phone", fetch("direct.pdf", direct).bytes.decodeToString())
                    val replay = runCatching { fetch("direct.pdf", direct) }.exceptionOrNull() as DownloadSessionException
                    assertEquals("SESSION_APPROVAL_INVALID", replay.response.getString("code"))
                    assertEquals("anonymous", fetch("via-cdn.pdf", approval("via-cdn.pdf")).bytes.decodeToString())
                    val expired = runCatching { fetch("expired.pdf", approval("expired.pdf")) }.exceptionOrNull() as DownloadSessionException
                    assertEquals("LOGIN_REQUIRED", expired.response.getString("code"))
                } finally {
                    cookies.setCookie(page, "session_fixture=; Max-Age=0; Path=/")
                    pool.closeTab(tab.tabId)
                }
            } }
        }
    }
}
