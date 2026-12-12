package com.oms.browser

import android.os.Bundle
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class EverydayNavigationTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private val runtime get() = (activity.application as OmsBrowserApplication).runtime

    private fun <T> main(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun until(description: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(80)
        }
        fail(description)
    }

    private fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && predicate(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i), predicate)?.let { return it }
        return null
    }

    private fun label(text: String) = find(instrumentation.uiAutomation.rootInActiveWindow) {
        it.text?.toString()?.lines()?.contains(text) == true || it.contentDescription?.toString() == text
    }

    private fun click(text: String) = until("Expected clickable label: $text") {
        var node = label(text)
        while (node != null && !node.isClickable) node = node.parent
        node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun enter(text: String) = until("Expected editable address field") {
        val editor = find(instrumentation.uiAutomation.rootInActiveWindow) { it.isEditable }
        editor?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }) == true
    }

    fun testCurrentGroupAndActiveCardWithPendingAgent() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        val original = main { pool.activeTabId }
        val pages = (1..20).map { BrowserTabItem("grid-fixture-$it", TabPlane.HUMAN, "").apply { title = "Grid page $it" } }
        val agent = BrowserTabItem("grid-agent", TabPlane.AGENT, "").apply { awaitingHumanLogin = true }
        try {
            main {
                pool.tabs.addAll(pages + agent)
                pool.activeTabId = pages[17].tabId
            }
            click(main { pool.humanTabs.size.toString() })
            until("Active card visible without scrolling") { label("Grid page 18") != null }
            click("Grid page 17")
            until("Adjacent card selected") { main { pool.activeTabId == pages[16].tabId } }
        } finally {
            main {
                pool.tabs.removeAll((pages + agent).toSet())
                pool.activeTabId = original
            }
        }
    }

    // The mock model holds its response until the UI has dismissed or replaced the search.
    private class Pages : java.io.Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        @Volatile var started = CountDownLatch(1)
        @Volatile var release = CountDownLatch(1)
        @Volatile var answered = CountDownLatch(1)
        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { client.use(::respond) } }
                }
            }
        }
        private fun respond(client: Socket) {
            val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val request = input.readLine() ?: return
            var length = 0
            while (true) {
                val header = input.readLine()
                if (header.isNullOrEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            repeat(length) { check(input.read() >= 0) }
            val delayed = request.startsWith("POST ")
            val signal = answered
            if (delayed) {
                started.countDown()
                release.await(14, TimeUnit.SECONDS)
            }
            val body = if (delayed) {
                val content = org.json.JSONObject.quote("""{"directUrl":"$origin/late-result"}""")
                """{"choices":[{"message":{"content":$content}}]}"""
            } else {
                "<meta name='viewport' content='width=device-width'><title>Fixture</title><body style='height:6000px'>Local article</body>"
            }
            val mime = if (delayed) "application/json" else "text/html"
            client.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                flush()
            }
            if (delayed) signal.countDown()
        }
        override fun close() { release.countDown(); server.close() }
    }

    fun testBackAndNewAddressWinOverLateModelResult() {
        val hub = runtime
        val pool = hub.tabPool
        until("Session ready") { main { hub.isPersistedStateLoaded } }
        val config = hub.aiClient.loadConfig()
        Pages().use { pages ->
            val a = pages.origin + "/A"
            val b = pages.origin + "/B"
            val tab = main { pool.openHumanTab(a) }
            try {
                hub.aiClient.saveConfig(AiEndpointConfig(AiProviderKind.OPENAI_COMPAT, "fixture", pages.origin, "fixture"))
                until("Article ready") { main { tab.webView?.title == "Fixture" && !tab.isLoading } }
                main { tab.webView!!.scrollTo(0, 700) }
                until("Article scrolled") { main { tab.webView!!.scrollY == 700 } }
                for (replace in listOf(false, true)) {
                    pages.started = CountDownLatch(1)
                    pages.release = CountDownLatch(1)
                    pages.answered = CountDownLatch(1)
                    click("127.0.0.1")
                    enter("find a deliberately delayed article")
                    click("前往")
                    assertTrue("Mock model received request", pages.started.await(8, TimeUnit.SECONDS))
                    if (replace) {
                        enter(b)
                        click("前往")
                        until("New address opened") { main { tab.webView?.url == b } }
                    } else {
                        // The server can receive the request before the IME finishes hiding.
                        // Send one Back to the pending search once it owns the input again.
                        until("Pending search visible with keyboard dismissed") {
                            label("AI 正在优化检索词并直达目标站点…") != null && main {
                                activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
                            }
                        }
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                        until("Pending search dismissed") { label("取消") == null }
                    }
                    pages.release.countDown()
                    assertTrue("Late model response delivered", pages.answered.await(5, TimeUnit.SECONDS))
                    SystemClock.sleep(600)
                    instrumentation.waitForIdleSync()
                    assertEquals(if (replace) b else a, main { tab.url })
                    if (!replace) assertEquals(700, main { tab.webView!!.scrollY })
                }
            } finally {
                hub.aiClient.saveConfig(config)
                main { pool.closeTab(tab.tabId) }
            }
        }
    }

    fun testReloadAfterNetworkFailureKeepsRoute() {
        val hub = runtime
        Pages().use { pages ->
            val url = pages.origin + "/retry"
            val tab = main { hub.tabPool.openHumanTab(url) }
            try {
                until("Original article loaded") { main { tab.webView?.title == "Fixture" && !tab.isLoading } }
                val route = main { hub.ruleEngine.decide("127.0.0.1").action }
                main {
                    tab.webView!!.settings.blockNetworkLoads = true
                    tab.webView!!.loadUrl(url + "?offline")
                }
                until("Direct-route error displayed") { label("重新加载") != null }
                main { tab.webView!!.settings.blockNetworkLoads = false }
                click("重新加载")
                until("Same article recovered") { main {
                    tab.loadError == null && !tab.isLoading && tab.webView?.title == "Fixture" && tab.webView?.url == url + "?offline"
                } }
                assertEquals(route, main { hub.ruleEngine.decide("127.0.0.1").action })
            } finally { main { hub.tabPool.closeTab(tab.tabId) } }
        }
    }
}
