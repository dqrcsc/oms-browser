package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import android.webkit.WebView
import androidx.webkit.WebViewFeature
import com.oms.browser.settings.SitePermission
import com.oms.browser.tabs.BrowserTabItem
import kotlinx.coroutines.*
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.coroutines.resume

@Suppress("DEPRECATION")
class PrivateWebSessionTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private suspend fun script(view: WebView, js: String): String = suspendCancellableCoroutine { cont ->
        view.evaluateJavascript(js) { if (cont.isActive) cont.resume(it) }
    }

    fun testPrivateSessionLifecycleOrExplicitRefusal() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).use { server ->
            val origin = "http://127.0.0.1:${server.localPort}/"
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching { socket.use {
                        val input = it.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { /* headers */ }
                        val body = "<html><title>Session fixture</title><p>Account</p></html>"
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    } }
                }
            }
            runBlocking(Dispatchers.Main) {
                runtime.awaitPersistedStateLoaded()
                val original = pool.activeTabId
                val tabs = mutableListOf<BrowserTabItem>()
                suspend fun ready(tab: BrowserTabItem): WebView {
                    withTimeout(20000) { while (tab.webView?.title != "Session fixture" || tab.isLoading) delay(50) }
                    return requireNotNull(tab.webView)
                }
                val account = "acct_" + System.nanoTime()
                suspend fun account(view: WebView) = script(view, "document.cookie.split('; ').find(s=>s.startsWith('$account=')) || ''")
                try {
                    val normal = pool.openHumanTab(origin).also(tabs::add)
                    val ordinary = ready(normal)
                    script(ordinary, "document.cookie='$account=A; path=/'")
                    assertEquals("\"$account=A\"", account(ordinary))
                    script(ordinary, "localStorage.setItem('$account', 'A')")
                    val before = pool.tabs.size
                    val first = pool.openPrivateTab(origin)
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        assertNull(first)
                        assertEquals(before, pool.tabs.size)
                        assertEquals(normal.tabId, pool.activeTabId)
                        assertTrue(pool.lastToastMessage.contains("WebView"))
                        return@runBlocking
                    }
                    requireNotNull(first).also(tabs::add)
                    val privateView = ready(first)
                    assertEquals("\"\"", account(privateView))
                    assertEquals("null", script(privateView, "localStorage.getItem('$account')"))
                    script(privateView, "localStorage.setItem('$account','B')")
                    script(privateView, "document.cookie='$account=B; path=/'")
                    assertEquals("\"$account=B\"", account(privateView))
                    assertEquals("\"$account=A\"", account(ordinary))
                    assertFalse(pool.clearSiteDataForHost(normal, "127.0.0.1"))
                    assertFalse(pool.clearSiteDataForHost(first, "other.example"))
                    assertTrue(pool.clearSiteDataForHost(first, "127.0.0.1"))
                    withTimeout(5000) { while (account(privateView) != "\"\"") delay(50) }
                    assertEquals("\"$account=A\"", account(ordinary))
                    assertEquals("\"A\"", script(ordinary, "localStorage.getItem('$account')"))
                    script(privateView, "localStorage.setItem('$account','B'); document.cookie='$account=B; path=/'")
                    pool.activeTabId = normal.tabId
                    assertTrue(pool.clearSiteDataForHost(normal, "127.0.0.1"))
                    withTimeout(5000) { while (account(ordinary) != "\"\"") delay(50) }
                    assertEquals("\"$account=B\"", account(privateView))
                    script(ordinary, "localStorage.setItem('$account','A'); document.cookie='$account=A; path=/'")
                    pool.activeTabId = first.tabId
                    val second = requireNotNull(pool.openLinkFrom(first, origin, true)).also(tabs::add)
                    assertTrue(second.isIncognito)
                    assertEquals("\"$account=B\"", account(ready(second)))
                    assertEquals("\"B\"", script(ready(second), "localStorage.getItem('$account')"))
                    runtime.settings.sitePermissions(true).setAllowed(origin, SitePermission.FILE_PICKER, false)
                    pool.closeTab(first.tabId)
                    assertFalse(runtime.settings.sitePermissions(true).allows(origin, SitePermission.FILE_PICKER))
                    assertTrue(runtime.settings.sitePermissions(false).allows(origin, SitePermission.FILE_PICKER))
                    assertEquals("\"$account=B\"", account(ready(second)))
                    pool.closeTab(second.tabId)
                    assertTrue(runtime.settings.sitePermissions(true).allows(origin, SitePermission.FILE_PICKER))
                    val fresh = requireNotNull(pool.openPrivateTab(origin)).also(tabs::add)
                    assertEquals("\"\"", account(ready(fresh)))
                    assertEquals("null", script(ready(fresh), "localStorage.getItem('$account')"))
                    assertEquals("\"A\"", script(ordinary, "localStorage.getItem('$account')"))
                    assertEquals("\"$account=A\"", account(ordinary))
                } finally {
                    tabs.reversed().forEach { pool.closeTab(it.tabId) }
                    if (pool.tabs.any { it.tabId == original }) pool.activeTabId = original
                }
            }
        }
    }
}
