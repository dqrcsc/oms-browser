package com.oms.browser

import android.content.ClipboardManager
import android.os.Bundle
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.LongPressHitTarget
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

    private fun longClick(text: String) = until("Expected long-clickable label: $text") {
        var node = label(text)
        while (node != null && !node.isLongClickable) node = node.parent
        node?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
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
    internal class Pages : java.io.Closeable {
        val arrivals = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        val selectionRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var selectionResult = "fixture"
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
            if (request.startsWith("GET /bench-")) {
                arrivals[request.split(' ')[1]] = SystemClock.elapsedRealtimeNanos()
            }
            var length = 0
            while (true) {
                val header = input.readLine()
                if (header.isNullOrEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            val payload = ByteArray(length) { input.read().also { check(it >= 0) }.toByte() }
            if (request.startsWith("POST /selection/chat/completions ")) {
                val reply = selectionResult
                selectionRequests.add(String(payload, Charsets.UTF_8))
                if (reply == "late") release.await(12, TimeUnit.SECONDS)
                val content = org.json.JSONObject.quote(if (reply.isEmpty()) "{}" else """{"result":"$reply"}""")
                val response = """{"choices":[{"message":{"content":$content}}]}"""
                client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${response.toByteArray().size}\r\nConnection: close\r\n\r\n$response".toByteArray())
                return
            }
            if (request.startsWith("GET /cover.svg ")) {
                val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="300" height="300"><rect width="300" height="300" fill="teal"/></svg>"""
                client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: image/svg+xml\r\nContent-Length: ${svg.length}\r\nConnection: close\r\n\r\n$svg".toByteArray())
                return
            }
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
                signal.countDown() // The client may have cancelled and closed its socket.
            }
            val body = if (delayed) {
                val content = org.json.JSONObject.quote("""{"directUrl":"$origin/late-result"}""")
                """{"choices":[{"message":{"content":$content}}]}"""
            } else if (request.startsWith("GET /draft ")) {
                """<meta name="viewport" content="width=device-width"><title>Draft</title><textarea>Unsent</textarea>"""
            } else if (request.startsWith("GET /popup-source ")) {
                """<meta name="viewport" content="width=device-width"><title>Popup source</title>
                    <a style="display:block;height:100vh" target="_blank" href="/login">Sign in</a>"""
            } else if (request.startsWith("GET /reading ")) {
                val paragraphs = (1..60).joinToString("") { "<p>Section $it. A quiet morning by the river with tall trees lining the edge of the path.</p>" }
                """<meta name="viewport" content="width=device-width"><title>Long article</title>
                    <article><h1>Long article</h1>$paragraphs</article>"""
            } else if (request.startsWith("GET /linked-image ")) {
                """<meta name="viewport" content="width=device-width"><title>Cover</title>
                    <body style="margin:0"><a href="/story"><img src="/cover.svg" style="width:100vw;height:100vh"></a></body>"""
            } else {
                val image = if (request.startsWith("GET /slow ")) "<img src='/held-image'>" else ""
                "<meta name='viewport' content='width=device-width'><title>Fixture</title><body style='height:6000px'>Local article$image</body>"
            }
            val mime = if (delayed) "application/json" else "text/html"
            client.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                flush()
            }
        }
        override fun close() { release.countDown(); server.close() }
    }

    private fun selectParagraph(tab: BrowserTabItem, index: Int) {
        main {
            tab.webView!!.evaluateJavascript("""
                (function(){
                    var r=document.createRange();
                    r.selectNodeContents(document.querySelectorAll('p')[$index]);
                    var s=window.getSelection();
                    s.removeAllRanges();
                    s.addRange(r);
                })()
            """.trimIndent(), null)
        }
        until("WebView paragraph $index selected") {
            main { tab.selectedText.startsWith("Section ${index + 1}.") } && label("翻译") != null
        }
    }

    fun testSelectionActionsSendOnlyExplicitSelectionAndDiscardLateResults() {
        val hub = runtime
        val pool = hub.tabPool
        until("Session ready") { main { hub.isPersistedStateLoaded } }
        val config = hub.aiClient.loadConfig()
        Pages().use { pages ->
            val tab = main { pool.openHumanTab(pages.origin + "/reading") }
            try {
                hub.aiClient.saveConfig(AiEndpointConfig(AiProviderKind.OPENAI_COMPAT, "fixture", pages.origin + "/selection", "fixture"))
                until("Article ready") { main { tab.webView?.title == "Long article" && !tab.isLoading } }
                // A stale bridge event must not be enough to send text to the model.
                main { tab.selectedText = "No longer selected" }
                click("翻译")
                until("Stale selection discarded") { main { tab.selectedText.isEmpty() } }
                assertTrue(pages.selectionRequests.isEmpty())
                selectParagraph(tab, 0)
                val quote = main { tab.selectedText }
                assertTrue(pages.selectionRequests.isEmpty())
                val instructions = mutableSetOf<String>()
                for (action in listOf("翻译", "解释", "总结")) {
                    pages.selectionResult = "$action 成功"
                    click(action)
                    until("Inline $action result") { label("$action 成功") != null }
                    val payload = org.json.JSONObject(pages.selectionRequests.last())
                    val messages = payload.getJSONArray("messages")
                    assertEquals(2, messages.length())
                    instructions.add(messages.getJSONObject(0).getString("content"))
                    assertEquals(quote, messages.getJSONObject(1).getString("content"))
                    assertFalse(payload.toString().contains("Section 2"))
                    assertFalse(payload.toString().contains("Long article"))
                    assertFalse(payload.toString().contains("127.0.0.1"))
                }
                assertEquals(3, instructions.size)
                assertEquals(3, pages.selectionRequests.size)
                click("复制结果")
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                until("Result copied") { clipboard.primaryClip?.getItemAt(0)?.text.toString() == "总结 成功" }
                pages.selectionResult = ""
                click("解释")
                until("Malformed response can be retried") { label("重试") != null }
                assertEquals(4, pages.selectionRequests.size)
                pages.selectionResult = "late"
                click("重试")
                until("Retry sent") { pages.selectionRequests.size == 5 }
                selectParagraph(tab, 1)
                pages.release.countDown()
                SystemClock.sleep(500)
                assertNull(label("late"))
                assertNull(label("复制结果"))
                assertEquals(5, pages.selectionRequests.size)
                click("关闭选段")
                until("Browser controls restored") { main { tab.selectedText.isEmpty() } && label("更多功能与主题") != null }
            } finally {
                hub.aiClient.saveConfig(config)
                main { pool.closeTab(tab.tabId) }
            }
        }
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
                val privateTab = BrowserTabItem("private-query", TabPlane.HUMAN, "", isIncognito = true)
                val ordinary = BrowserTabItem("query", TabPlane.HUMAN, "")
                kotlinx.coroutines.runBlocking {
                    val query = "find a deliberately delayed article"
                    hub.executeSmartSearch(query, targetTab = ordinary)
                    hub.executeSmartSearch(query, targetTab = privateTab, aiRequest = android.os.CancellationSignal())
                }
                assertEquals(1L, pages.started.count)
                assertTrue(kotlinx.coroutines.runBlocking {
                    runCatching { hub.executeVoiceWavSearch(byteArrayOf(1), targetTab = privateTab) }
                        .exceptionOrNull()?.message?.contains("无痕") == true
                })
                main { tab.webView!!.scrollTo(0, 700) }
                until("Article scrolled") { main { tab.webView!!.scrollY == 700 } }
                for (replace in listOf(false, true)) {
                    pages.started = CountDownLatch(1)
                    pages.release = CountDownLatch(1)
                    pages.answered = CountDownLatch(1)
                    click("127.0.0.1")
                    enter("find a deliberately delayed article")
                    click("AI 优化")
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
                    assertTrue("Mock server released after cancellation", pages.answered.await(5, TimeUnit.SECONDS))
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
            longClick(count)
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

    fun testPrivateLongPressOmitsExternalActionsAndDismissesOnSwitch() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        val original = main { pool.activeTabId }
        val privateTab = BrowserTabItem("private-actions", TabPlane.HUMAN, "", isIncognito = true)
        try {
            main {
                pool.tabs.add(privateTab)
                pool.activeTabId = privateTab.tabId
                privateTab.selectedText = "Private text"
            }
            until("Private copy available") { label("复制选段") != null }
            listOf("翻译", "解释", "总结", "问青简", "存知识库").forEach { assertNull(label(it)) }
            click("关闭选段")
            main {
                privateTab.longPressTarget = LongPressHitTarget("https://example.test/post", "https://example.test/img")
            }
            until("Local actions remain available") { label("复制图片地址") != null && label("复制链接地址") != null }
            assertNull(label("在 Mac Chrome 打开"))
            assertNull(label("用青简预读链接"))
            assertNull(label("青简识图与提表"))
            main { pool.activeTabId = original }
            assertNull(main { privateTab.longPressTarget })
        } finally {
            main {
                pool.tabs.remove(privateTab)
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

    fun testGroupFilterRenameAndDissolveKeepPagesOpen() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        val original = main { pool.activeTabId }
        val group = "Test-${SystemClock.uptimeMillis()}"
        val first = BrowserTabItem("group-first", TabPlane.HUMAN, "").apply { title = "Group first" }
        val second = BrowserTabItem("group-other", TabPlane.HUMAN, "").apply { title = "Other topic" }
        try {
            main {
                pool.tabs.addAll(listOf(first, second))
                pool.activeTabId = first.tabId
                pool.assignGroup(listOf(first), group)
            }
            click(main { pool.humanTabs.size.toString() })
            click(group)
            until("Only selected group") { label("管理分组") != null && label("Other topic") == null }
            click("管理分组")
            enter("R$group")
            click("重命名")
            until("Renamed") { main { first.groupName == "R$group" } }
            click("管理分组")
            click("解散分组，保留标签页")
            until("Dissolved") { main { first.groupName.isEmpty() } }
            assertTrue(main { first in pool.tabs && second in pool.tabs })
        } finally {
            main {
                pool.tabs.remove(first)
                pool.tabs.remove(second)
                pool.activeTabId = original
            }
        }
    }

    private fun drag(x: Float, y: Float, dx: Float, dy: Float) {
        val start = SystemClock.uptimeMillis()
        for (step in 0..16) {
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                16 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                x + dx * step / 16, y + dy * step / 16, 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            SystemClock.sleep(18)
        }
        instrumentation.waitForIdleSync()
    }

    fun testMemoryPressureProtectsDraftAndPinnedRestoresHistoryAndScroll() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            fun open(path: String): BrowserTabItem {
                val tab = main { pool.openHumanTab(pages.origin + path) }
                until("Loaded $path") { main { tab.webView?.url == pages.origin + path && !tab.isLoading && tab.webView?.isAttachedToWindow == true } }
                return tab
            }
            try {
                val article = open("/one")
                main { pool.navigateTab(article, pages.origin + "/reading") }
                until("Long article") { main { article.webView?.title == "Long article" && !article.isLoading } }
                main { article.webView!!.scrollTo(0, 670) }
                until("Reading position") { main { article.lastScrollY == 670 } }
                val draft = open("/draft")
                val pinned = open("/pinned")
                main { pinned.pinned = true }
                val current = open("/current")
                main { pool.trimBackgroundTabs(underPressure = true) }
                until("Inactive article released") { main { article.awaitingRestore && article.webView == null && !draft.probeRunning } }
                assertTrue(main { current.webView != null && draft.webView != null && pinned.webView != null })
                main { pool.activeTabId = article.tabId }
                until("Restored history and position") { main {
                    !article.isLoading && article.webView?.scrollY == 670 && article.webView?.canGoBack() == true
                } }
                click("后退")
                until("Original document") { main { article.webView?.url == pages.origin + "/one" } }
            } finally { main { pool.tabs.filter { it.url.startsWith(pages.origin) }.forEach { pool.closeTab(it.tabId) } } }
        }
    }

    fun testRendererLossOffersExplicitRecovery() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val page = main { pool.openHumanTab(pages.origin + "/reading") }
            try {
                until("Loaded article") { main { page.webView?.title == "Long article" && !page.isLoading } }
                val old = main { page.webView!! }
                main { pool.rendererGone(page, old) }
                until("Recovery offered") { label("重新加载") != null && main { page.webView == null } }
                click("重新加载")
                until("New renderer") { main {
                    page.webView !== old && page.webView?.title == "Long article" && !page.isLoading && !page.rendererLost
                } }
            } finally { main { pool.closeTab(page.tabId) } }
        }
    }

    fun testToolbarGesturesAndPullRefresh() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val first = main { pool.openHumanTab(pages.origin + "/first") }
            try {
                until("First ready") { main { first.webView?.title == "Fixture" && !first.isLoading } }
                val second = main { pool.openHumanTab(pages.origin + "/second") }
                until("Second ready") { main { second.webView?.title == "Fixture" && !second.isLoading } }
                val rect = main { android.graphics.Rect().also { check(second.webView!!.getGlobalVisibleRect(it)) } }
                val dp = activity.resources.displayMetrics.density
                val x = rect.width() * 0.34f
                val y = main {
                    val root = activity.window.decorView
                    root.height - root.rootWindowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom - 29 * dp
                }
                drag(x, y, 32 * dp, 0f)
                assertSame(second, main { pool.activeTab })
                drag(x, y, 110 * dp, 0f)
                until("Switched one tab") { main { pool.activeTab === first && first.webView!!.isAttachedToWindow } }
                val before = main { first.documentId }
                drag(x, rect.exactCenterY(), 0f, 48 * dp)
                assertEquals(before, main { first.documentId })
                drag(x, rect.exactCenterY(), 0f, 165 * dp)
                until("Pull refreshed page") { main { first.documentId != before && !first.isLoading } }
                drag(x, y, 0f, -120 * dp)
                until("Swipe up opens tabs") { label("搜索标签页") != null }
            } finally { main { pool.tabs.filter { it.url.startsWith(pages.origin) }.forEach { pool.closeTab(it.tabId) } } }
        }
    }

    fun testPreviewSwipeCloseAndUndo() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val url = pages.origin + "/reading"
            val tab = main { pool.openHumanTab(url) }
            try {
                until("Page ready") { main { tab.webView?.title == "Long article" && !tab.isLoading } }
                click(main { pool.humanTabs.size.toString() })
                // The WebView has the same title while the sheet slides in. Wait for the
                // card's own close control and stable bounds before injecting a swipe.
                val rect = android.graphics.Rect()
                val screenWidth = main { activity.window.decorView.width }
                var lastMovement = SystemClock.uptimeMillis()
                until("Active tab card settled with a preview") {
                    if (main { pool.preview(tab)?.width } != 280) return@until false
                    var card = label("关闭标签：Long article")?.parent ?: return@until false
                    val next = android.graphics.Rect()
                    while (true) {
                        card.getBoundsInScreen(next)
                        if (card.isClickable && next.width() > screenWidth / 4 && next.height() > next.width() / 2) break
                        card = card.parent ?: return@until false
                    }
                    if (rect != next) lastMovement = SystemClock.uptimeMillis()
                    rect.set(next)
                    !rect.isEmpty && rect.width() < screenWidth / 2 && SystemClock.uptimeMillis() - lastMovement >= 350
                }
                val dx = screenWidth * 0.30f
                val sign = if (rect.centerX() > screenWidth / 2) -1 else 1
                drag(rect.exactCenterX(), rect.exactCenterY(), sign * dx, 0f)
                until("Swiped tab closed") { main { tab !in pool.tabs && pool.preview(tab) == null } }
                click("撤销关闭标签")
                until("Original article reopened") { main { pool.activeTab?.url == url && pool.activeTab !== tab } }
            } finally {
                main { pool.tabs.filter { it.url == url }.forEach { pool.closeTab(it.tabId) } }
            }
        }
    }

    fun testReaderStyleAndExitKeepOriginalPage() {
        val hub = runtime
        val pool = hub.tabPool
        until("Session ready") { main { hub.isPersistedStateLoaded } }
        val original = main { hub.settings.readerSize to hub.settings.readerSpacing }
        Pages().use { pages ->
            val tab = main { pool.openHumanTab(pages.origin + "/reading") }
            try {
                until("Article ready") { main { !tab.isLoading && tab.webView?.title == "Long article" } }
                main {
                    tab.webView!!.scrollTo(0, 500)
                    hub.settings.updateReaderStyle(17, 170)
                }
                until("Scroll offset") { main { tab.webView!!.scrollY == 500 } }
                val document = main { tab.documentId }
                click("更多功能与主题")
                click("清爽阅读")
                click("排版")
                click("增大")
                click("宽松")
                until("Reading style applied") { main { hub.settings.readerSize == 18 && hub.settings.readerSpacing == 200 } }
                click("完成")
                click("退出阅读")
                until("Webpage restored") { main {
                    !tab.readerModeActive && tab.webView?.isAttachedToWindow == true && tab.webView?.scrollY == 500
                } }
                assertEquals(document, main { tab.documentId })
            } finally { main {
                hub.settings.updateReaderStyle(original.first, original.second)
                pool.closeTab(tab.tabId)
            } }
        }
    }

    fun testWindowCloseReturnsOnlyToItsOpener() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val source = main { pool.openHumanTab(pages.origin + "/popup-source") }
            try {
                until("Source ready") { main { source.webView?.title == "Popup source" && !source.isLoading } }
                click("Sign in")
                until("New window") { main { pool.activeTab?.popup == true && pool.activeTab?.webView?.title == "Fixture" } }
                main { pool.activeTab!!.webView!!.evaluateJavascript("window.close()", null) }
                until("Back on sign-in page") { main {
                    pool.activeTab === source && pool.tabs.none { it.openerId == source.tabId }
                } }
                assertFalse(main { pool.recentlyClosedTabs.any { it.url == pages.origin + "/login" } })
            } finally { main { pool.tabs.filter { it.url.startsWith(pages.origin) }.forEach { pool.closeTab(it.tabId) } } }
        }
    }

    fun testNestedTabsReturnToSourceAfterHistoryAndPreserveScroll() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val source = main { pool.openHumanTab(pages.origin + "/source") }
            fun ready(tab: BrowserTabItem, path: String) = until("Loaded $path") {
                main { tab.webView?.url == pages.origin + path && !tab.isLoading && tab.webView?.title == "Fixture" }
            }
            try {
                ready(source, "/source")
                main { source.webView!!.scrollTo(0, 560); source.externalEntry = true }
                until("Original position") { main { source.lastScrollY == 560 } }
                val child = main { pool.openLinkFrom(source, pages.origin + "/child", true)!! }
                ready(child, "/child")
                val detail = main { pool.openLinkFrom(child, pages.origin + "/detail", true)!! }
                ready(detail, "/detail")
                main { pool.navigateTab(detail, pages.origin + "/more") }
                ready(detail, "/more")
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                ready(detail, "/detail")
                click("后退")
                until("Returned to child") { main { pool.activeTab === child && detail !in pool.tabs } }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                until("Returned to original scroll position") { main {
                    pool.activeTab === source && source.webView?.scrollY == 560 && pool.shouldReturnToCaller(source)
                } }
            } finally { main { pool.tabs.filter { it.url.startsWith(pages.origin) }.forEach { pool.closeTab(it.tabId) } } }
        }
    }

    fun testHoldBackJumpsWithinTabAndMenuGoesForward() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val tab = main { pool.openHumanTab(pages.origin + "/one") }
            fun ready(path: String) = until("Loaded $path") { main {
                tab.webView?.url == pages.origin + path && !tab.isLoading && tab.webView?.title == "Fixture"
            } }
            try {
                ready("/one")
                for (path in listOf("/two", "/three")) {
                    main { pool.navigateTab(tab, pages.origin + path) }
                    ready(path)
                }
                longClick("127.0.0.1")
                click("复制网址")
                until("Address copied without leaving the page") { main {
                    val clipboard = activity.getSystemService(ClipboardManager::class.java)
                    clipboard?.primaryClip?.getItemAt(0)?.text?.toString() == pages.origin + "/three"
                } }
                longClick("后退")
                click(pages.origin + "/one")
                ready("/one")
                click("更多功能与主题")
                click("前进")
                ready("/two")
                assertSame(tab, main { pool.activeTab })
                assertTrue(main { tab.webView!!.canGoForward() })
            } finally { main { pool.closeTab(tab.tabId) } }
        }
    }

    fun testLongPressLinkedImageOpensAnchorInBackground() {
        val pool = runtime.tabPool
        until("Session ready") { main { runtime.isPersistedStateLoaded } }
        Pages().use { pages ->
            val before = main { pool.tabs.toList() }
            val tab = main { pool.openHumanTab(pages.origin + "/linked-image") }
            try {
                until("Image page ready") { main { tab.webView?.title == "Cover" && !tab.isLoading } }
                val bounds = main {
                    val view = tab.webView!!
                    android.graphics.Rect().also { check(view.getGlobalVisibleRect(it)) }
                }
                val start = SystemClock.uptimeMillis()
                fun send(action: Int) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                        bounds.exactCenterX(), bounds.exactCenterY(), 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN)
                SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 350L)
                send(MotionEvent.ACTION_UP)
                until("Both image and link actions visible") {
                    label("复制链接地址") != null && label("复制图片地址") != null
                }
                assertEquals(LongPressHitTarget(pages.origin + "/story", pages.origin + "/cover.svg"),
                    main { tab.longPressTarget })
                click("在后台新标签页打开")
                until("Article opened in background") { main {
                    pool.humanTabs.any { it !== tab && it.url == pages.origin + "/story" }
                } }
                assertSame(tab, main { pool.activeTab })
                assertNull(main { tab.longPressTarget })
            } finally {
                main { pool.tabs.filter { it !in before }.forEach { pool.closeTab(it.tabId) } }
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
