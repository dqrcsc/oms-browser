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
            if (request.startsWith("GET /held-image ") || request.startsWith("GET /delayed ")) {
                started.countDown()
                release.await(25, TimeUnit.SECONDS)
            }
            if (request.startsWith("GET /held-image ")) {
                client.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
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
                val image = if (request.startsWith("GET /slow ")) "<img src='/held-image'>" else ""
                "<meta name='viewport' content='width=device-width'><title>Fixture</title><body style='height:6000px'>Local article$image</body>"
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

    fun testAddressSuggestionSwitchesWithoutReloadAndRoundTripsReadingPosition() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val url = pages.origin + "/unique-long-guide"
            val article = main { pool.openHumanTab(url) }
            var other: BrowserTabItem? = null
            try {
                until("Long page rendered") { main {
                    val view = article.webView
                    view != null && !article.isLoading && view.height > 0 && view.verticalScrollLimit() > view.height * 2
                } }
                val documentId = main { article.documentId }
                val offset = main { article.webView!!.height + 200 }
                main { article.webView!!.scrollTo(0, offset) }
                until("Scrolled past one screen") { main { article.webView!!.scrollY == offset } }
                click("回到顶部")
                until("At top") { main { article.webView!!.scrollY == 0 } }
                click("回到刚才位置")
                until("Returned to exact reading offset") { main { article.webView!!.scrollY == offset } }
                other = main { pool.openHumanTab(pages.origin + "/another-page") }
                until("Other tab ready") { main { !other.isLoading && other.webView?.title == "Fixture" } }
                val count = main { pool.humanTabs.size }
                click("127.0.0.1")
                enter("unique-long-guide")
                click("切换标签")
                until("Original tab selected") { main { pool.activeTab === article } }
                assertEquals(count, main { pool.humanTabs.size })
                assertEquals(documentId, main { article.documentId })
                assertEquals(offset, main { article.webView!!.scrollY })
            } finally {
                main {
                    other?.let { pool.closeTab(it.tabId) }
                    pool.closeTab(article.tabId)
                }
            }
        }
    }

    fun testFillAddressWithoutNavigatingAndUseUrlWithNonAiDefault() {
        val hub = runtime
        val pool = hub.tabPool
        until("Session ready") { main { hub.isPersistedStateLoaded } }
        Pages().use { pages ->
            val source = pages.origin + "/source"
            val destination = pages.origin + "/target"
            val tab = main { pool.openHumanTab(source) }
            val original = main { hub.settings.defaultSearchEngine }
            val bookmark = BookmarkEntry(destination, "UniqueSavedLink")
            try {
                until("Source page ready") { main { tab.webView?.title == "Fixture" && !tab.isLoading } }
                main {
                    hub.settings.updateDefaultSearchEngine(com.oms.browser.ai.SearchEngineTarget.BING)
                    hub.bookmarks.add(0, bookmark)
                }
                click("127.0.0.1")
                enter("uniquesaved")
                click("填入地址：UniqueSavedLink")
                until("Filled URL in input") {
                    find(instrumentation.uiAutomation.rootInActiveWindow) { it.isEditable && it.text.toString() == destination } != null
                }
                assertEquals(source, main { tab.url })
                click("前往")
                until("URL opened directly") { main { tab.webView?.url == destination && !tab.isLoading } }
            } finally {
                main {
                    hub.settings.updateDefaultSearchEngine(original)
                    hub.bookmarks.remove(bookmark)
                    pool.closeTab(tab.tabId)
                }
            }
        }
    }

    fun testPrivateStartPageAndLongPressStayPrivate() {
        val hub = runtime
        val pool = hub.tabPool
        until("Session ready") { main { hub.isPersistedStateLoaded } }
        val original = main { pool.activeTabId }
        val visit = HistoryEntry("https://ordinary.example/", "Ordinary visit")
        // Use a blank tab to check the home UI even on providers without multi-profile support.
        val privateTab = BrowserTabItem("private-home", TabPlane.HUMAN, "", isIncognito = true)
        val before = main { pool.tabs.toList() }
        try {
            main {
                hub.history.add(0, visit)
                pool.tabs.add(privateTab)
                pool.activeTabId = privateTab.tabId
            }
            until("Private start page") { label("无痕浏览") != null }
            assertNull(label("最近访问"))
            assertNull(label("Ordinary visit"))
            val count = main { pool.humanTabs.size.toString() }
            until("Long press tab count") {
                var node = label(count)
                while (node != null && !node.isLongClickable) node = node.parent
                node?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
            }
            instrumentation.waitForIdleSync()
            assertTrue(main { pool.activeTab?.isIncognito == true })
            assertTrue(main { pool.tabs.filter { it !in before }.all { it.isIncognito } })
            if (com.oms.browser.tabs.IncognitoWebProfile.isolationAvailable) {
                until("New private tab") { main { pool.activeTab !== privateTab && pool.activeTab?.isIncognito == true } }
            }
        } finally {
            main {
                pool.tabs.filter { it !in before }.forEach { pool.closeTab(it.tabId) }
                hub.history.remove(visit)
                pool.activeTabId = original
            }
        }
    }

    fun testGridSearchAndCancelCloseGroup() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        val original = main { pool.activeTabId }
        val tabs = (1..3).map { BrowserTabItem("search-$it", TabPlane.HUMAN, "").apply { title = "Find tab $it" } }
        try {
            main {
                pool.tabs.addAll(tabs)
                pool.activeTabId = tabs.last().tabId
            }
            click(main { pool.humanTabs.size.toString() })
            click("关闭本组全部标签页")
            click("取消")
            assertTrue(main { pool.tabs.containsAll(tabs) })
            click("搜索标签页")
            enter("TAB 1")
            until("Only matching tab is shown") { label("Find tab 1") != null && label("Find tab 2") == null }
            assertNull(label("关闭本组全部标签页"))
            click("Find tab 1")
            until("Matching tab selected") { main { pool.activeTab === tabs.first() } }
        } finally {
            main {
                pool.tabs.removeAll(tabs.toSet())
                pool.activeTabId = original
            }
        }
    }

    fun testStopBeforeFirstResponseAndRetry() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val url = pages.origin + "/delayed"
            val tab = main { pool.openHumanTab(url) }
            try {
                assertTrue("Waiting for response", pages.started.await(8, TimeUnit.SECONDS))
                click("停止加载")
                until("Stop shows recovery instead of an empty view") { label("已停止加载") != null }
                assertFalse(main { runtime.history.any { it.url == url } })
                pages.release.countDown()
                click("重新加载")
                until("Original request retried") { main {
                    !tab.isLoading && tab.loadError == null && tab.webView?.url == url && tab.webView?.title == "Fixture"
                } }
            } finally { main { pool.closeTab(tab.tabId) } }
        }
    }

    fun testSlowLoadStopAndRefreshPreservesViewport() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val url = pages.origin + "/slow"
            val tab = main { pool.openHumanTab(url) }
            try {
                assertTrue("Image request reached the server", pages.started.await(8, TimeUnit.SECONDS))
                until("Slow load hint") { label("页面仍在加载") != null && label("停止加载") != null }
                val document = main { tab.documentId }
                val height = main { tab.webView!!.height }
                assertTrue(height > 0)
                click("停止")
                until("Stop ends progress") { main { !tab.isLoading } }
                until("Stop hides the hint") { label("页面仍在加载") == null }
                until("Stop restores Refresh") { label("刷新页面") != null }
                assertNull(main { tab.loadError })
                assertEquals(url, main { tab.webView?.url })
                pages.release.countDown()
                instrumentation.waitForIdleSync()
                assertEquals(height, main { tab.webView!!.height })
                click("刷新页面")
                until("Refresh completes in the same tab") { main {
                    tab.documentId != document && !tab.isLoading && tab.loadError == null &&
                        tab.webView?.url == url && tab.webView?.title == "Fixture"
                } }
                assertEquals(height, main { tab.webView!!.height })
            } finally { main { pool.closeTab(tab.tabId) } }
        }
    }

    fun testRecentVisitSwitchesToOpenArticleWithoutReload() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val url = pages.origin + "/existing"
            val tab = main { pool.openHumanTab(url) }
            var home: BrowserTabItem? = null
            try {
                until("Visit recorded") { main { runtime.history.firstOrNull()?.url == url && !tab.isLoading } }
                val document = main { tab.documentId }
                main { tab.webView!!.scrollTo(0, 600) }
                until("Article scrolled") { main { tab.webView!!.scrollY == 600 } }
                home = main { pool.openHumanTab("") }
                until("Search visible on start page") { label("输入网址或搜索内容") != null }
                click(url)
                until("Existing article selected") { main { pool.activeTab === tab } }
                assertEquals(document, main { tab.documentId })
                assertEquals(600, main { tab.webView!!.scrollY })
                assertTrue(main { home.url.isBlank() })
            } finally {
                main {
                    home?.let { pool.closeTab(it.tabId) }
                    pool.closeTab(tab.tabId)
                }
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
