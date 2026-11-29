package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.TaskState
import com.oms.browser.tabs.BrowserTabItem
import kotlinx.coroutines.*
import android.view.accessibility.AccessibilityNodeInfo

/** Exercises Android's installed WebView on synthetic, network-independent documents. */
@Suppress("DEPRECATION")
class TabComparisonWebViewTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private suspend fun clickLabel(label: String) = withContext(Dispatchers.IO) {
        val automation = instrumentation.uiAutomation
        fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { child -> find(child, predicate)?.let { return it } }
            }
            return null
        }
        checkNotNull(withTimeoutOrNull(12_000) {
            var attempts = 0
            while (true) {
                val root = automation.rootInActiveWindow
                var node = root?.let { find(it) { n ->
                    n.text?.toString()?.lines()?.contains(label) == true || n.contentDescription?.toString() == label
                } }
                while (node != null && !node.isClickable) node = node.parent
                if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@withTimeoutOrNull true
                if (root != null && ++attempts % 5 == 0) {
                    val expand = AccessibilityNodeInfo.ACTION_EXPAND
                    val handle = find(root) { n -> n.actionList.any { it.id == expand } }
                    if (handle?.performAction(expand) != true) {
                        // A partially expanded Compose sheet can clip the bottom of the column
                        // even while it fits its own scroll viewport. Swipe inside that sheet.
                        val bounds = android.graphics.Rect()
                        root.getBoundsInScreen(bounds)
                        val x = bounds.centerX()
                        val from = bounds.bottom - bounds.height() / 5
                        val to = bounds.top + bounds.height() / 3
                        automation.executeShellCommand("input swipe $x $from $x $to 320").close()
                    }
                }
                delay(100)
            }
        }) {
            val labels = mutableListOf<String>()
            automation.rootInActiveWindow?.let { find(it) { n ->
                n.text?.let { labels.add(it.toString()) }
                false
            } }
            "未找到可操作的界面项：$label。当前项：$labels"
        }
    }

    fun testCompareRenderedTabsAndReturnToOriginalCell() {
        val runtime = (activity.application as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        runBlocking(Dispatchers.Main) {
            val opened = mutableListOf<BrowserTabItem>()
            suspend fun page(name: String, value: String): BrowserTabItem {
                val tab = pool.openHumanTab("")
                opened.add(tab)
                val web = pool.ensureWebViewCreated(tab)
                val html = """<html><head><title>$name</title></head><body><main><h1>产品 v2</h1>
                    <table><thead><tr><th>项目</th><th>要求</th></tr></thead>
                    <tbody><tr><th scope="row">最低 Android</th><td id="value">$value</td></tr></tbody></table>
                    <p>本页要求适用于产品 v2。</p></main></body></html>"""
                val url = "https://fixtures.invalid/same"
                web.loadDataWithBaseURL(url, html, "text/html", "UTF-8", null)
                withTimeout(15_000) {
                    while (tab.url != url || tab.title != name || tab.isLoading || pool.evaluateJs(tab, "document.title") != name) delay(50)
                }
                return tab
            }
            try {
                val a = page("A", "desktop")
                val b = page("B", "13")
                val c = page("C", "NEVER_SHARE_C_719")
                pool.evaluateJs(a, "document.getElementById('value').textContent='12'")
                pool.activeTabId = c.tabId
                val compare = runtime.tabComparison
                clickLabel(pool.humanTabs.size.toString())
                clickLabel("多标签查证")
                clickLabel(a.title)
                clickLabel(b.title)
                clickLabel("开始查证（2 页）")
                withTimeout(15_000) { while (compare.busy || compare.task?.selectedTabs?.values?.none { it.tabId == a.tabId } != false) delay(50) }
                val task = requireNotNull(compare.task)
                assertEquals(compare.message, TaskState.COMPLETED, task.state)
                assertEquals(c.tabId, pool.activeTabId)
                assertEquals(setOf(a.tabId, b.tabId), task.selectedTabs.values.map { it.tabId }.toSet())
                val row = task.finalAnswer!!.claims.single()
                assertEquals(ClaimJudgment.RESTRICTED, row.judgment)
                assertEquals(listOf("12", "13"), row.citations.map { it.selector.exact })
                val cit = row.citations.last()
                clickLabel("B · 13　查看原文")
                withTimeout(5000) { while (pool.activeTabId != b.tabId) delay(50) }
                assertEquals(b.tabId, pool.activeTabId)
                assertEquals("13", pool.evaluateJs(b, "window.__omsLastHighlightedCellText || ''"))
                assertEquals("", pool.evaluateJs(b, "window.getSelection().toString()"))
                clickLabel("返回结论")
                assertEquals(task.finalAnswer!!.answerId, compare.task?.finalAnswer?.answerId)
                pool.evaluateJs(b, "document.getElementById('value').textContent='14'")
                assertTrue(compare.reveal(task, cit).orEmpty().contains("历史摘录"))
                pool.evaluateJs(b, """
                    (function() {
                       var body = document.querySelector('tbody');
                       for (var i = 2; i <= 125; i++) {
                           var r = body.insertRow();
                           r.insertCell().textContent = 'ROW' + i;
                           r.insertCell().textContent = String(i);
                       }
                    })()
                """.trimIndent())
                val bounded = requireNotNull(pool.captureLReadSnapshotFromTab(b))
                assertTrue(bounded.completenessNote.contains("ROW_LIMIT"))
                assertEquals(120, bounded.tables.single().rows.size)
                assertEquals("ROW120", bounded.tables.single().rows.last().first())
                pool.closeTab(b.tabId)
                assertTrue(compare.reveal(task, cit).orEmpty().contains("13"))
            } finally {
                opened.forEach { tab -> if (tab in pool.tabs) pool.closeTab(tab.tabId) }
            }
        }
    }
}
