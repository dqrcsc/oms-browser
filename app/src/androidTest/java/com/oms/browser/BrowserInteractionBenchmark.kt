package com.oms.browser

import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import com.oms.browser.tabs.BrowserTabItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Run on a disposable emulator via scripts/interaction-benchmark.py. No public sites or model calls. */
@Suppress("DEPRECATION")
class BrowserInteractionBenchmark : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    private fun <T> main(block: () -> T): T {
        val task = FutureTask(block)
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15000
        while (!ready()) {
            check(SystemClock.uptimeMillis() < end) { "Timeout waiting for $label" }
            SystemClock.sleep(8)
        }
    }

    private fun node(name: String): AccessibilityNodeInfo? {
        fun search(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isVisibleToUser && (if (name == "editor") n.isEditable && n.isFocused
                    else n.text?.toString() == name || n.contentDescription?.toString() == name)) return n
            for (i in 0 until n.childCount) search(n.getChild(i))?.let { return it }
            return null
        }
        return search(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun activate(label: String): Long {
        var start = 0L
        await(label) {
            var target = node(label)
            while (target != null && !target.isClickable) target = target.parent
            start = SystemClock.elapsedRealtimeNanos()
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        return start
    }

    private fun report(metric: String, data: List<Number>) {
        instrumentation.sendStatus(2, Bundle().apply {
            putString("omsPerf", JSONObject().put("metric", metric).put("values", JSONArray(data)).toString())
        })
    }

    fun testDailyInteractions() {
        val hub = (activity.application as OmsBrowserApplication).runtime
        val pool = hub.tabPool
        await("session") { main { hub.isPersistedStateLoaded } }
        EverydayNavigationTest.Pages().use { pages ->
            val opened = mutableListOf<BrowserTabItem>()
            fun open(path: String): BrowserTabItem {
                val tab = main { pool.openHumanTab(pages.origin + path) }
                opened.add(tab)
                await(path) { main {
                    !tab.isLoading && tab.webView?.url == pages.origin + path && tab.webView?.isAttachedToWindow == true
                } }
                return tab
            }
            val events = java.util.concurrent.ConcurrentHashMap<String, Long>()
            main { hub.interactionObserver = { events.putIfAbsent(it, SystemClock.elapsedRealtimeNanos()) } }
            try {
                val page = open("/start")
                val focus = mutableListOf<Double>()
                val navigate = mutableListOf<Double>()
                val panel = mutableListOf<Double>()
                for (i in 0..20) {
                    events.clear()
                    activate("127.0.0.1")
                    await("focus callback") { events.containsKey("focused") }
                    await("focus") { node("editor") != null }
                    val focused = events.getValue("focused")
                    val url = pages.origin + "/bench-$i"
                    check(node("editor")!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, url)
                    }))
                    await("new input") { node("editor")?.text?.toString() == url }
                    activate("前往")
                    await("request") { pages.arrivals.containsKey("/bench-$i") }
                    val request = pages.arrivals.getValue("/bench-$i")
                    await("new page") { main { page.webView?.url == url && !page.isLoading } }
                    instrumentation.waitForIdleSync()
                    activate(main { pool.humanTabs.size.toString() })
                    await("grid frame") { events.containsKey("gridFrame") }
                    await("visible grid") { node("搜索标签页") != null }
                    val shown = events.getValue("gridFrame")
                    if (i > 0) {
                        focus.add((focused - events.getValue("address")) / 1e6)
                        navigate.add((request - events.getValue("go")) / 1e6)
                        panel.add((shown - events.getValue("tabs")) / 1e6)
                    }
                    SystemClock.sleep(360)
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    await("sheet hidden") { node("搜索标签页") == null && node("更多功能与主题") != null }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    await("history back") { main { page.webView?.url == pages.origin + "/start" && !page.isLoading } }
                }
                report("focus_ms", focus)
                report("go_to_get_ms", navigate)
                report("grid_ms", panel)
                for (i in 1..19) open(if (i == 19) "/reading" else "/tab-$i")
                measureScroll(opened.last())
                val switching = mutableListOf<Double>()
                val memory = mutableListOf<Long>()
                repeat(101) { i ->
                    if (i % 20 == 0) memory.add(Debug.getPss())
                    if (i == 100) return@repeat
                    val target = opened[i % 20]
                    val drawn = CountDownLatch(1)
                    val start = main {
                        val view = requireNotNull(target.webView)
                        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                            override fun onViewDetachedFromWindow(v: View) = Unit
                            override fun onViewAttachedToWindow(v: View) {
                                v.removeOnAttachStateChangeListener(this)
                                v.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
                            }
                        })
                        val now = SystemClock.elapsedRealtimeNanos()
                        pool.activeTabId = target.tabId
                        hub.persistTabsState()
                        now
                    }
                    check(drawn.await(6, TimeUnit.SECONDS)) { "No frame for switch $i" }
                    switching.add((SystemClock.elapsedRealtimeNanos() - start) / 1e6)
                    check(main { pool.activeTab === target && target.webView?.url == target.url })
                }
                report("switch_ms", switching)
                report("app_pss_kib", memory)
            } finally {
                main {
                    hub.interactionObserver = null
                    opened.asReversed().forEach { pool.closeTab(it.tabId) }
                }
            }
        }
    }

    private fun measureScroll(tab: BrowserTabItem) {
        val thread = HandlerThread("FrameSamples").apply { start() }
        val frames = java.util.Collections.synchronizedList(mutableListOf<Double>())
        val dropped = AtomicInteger()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, count ->
            dropped.addAndGet(count)
            frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6)
        }
        val bounds = main {
            activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
            android.graphics.Rect().also { check(tab.webView!!.getGlobalVisibleRect(it)) }
        }
        try {
            repeat(8) { pass ->
                val start = SystemClock.uptimeMillis()
                for (step in 0..32) {
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        32 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val sign = if (pass < 4) 1 else -1
                    val y = bounds.exactCenterY() + sign * bounds.height() * (0.32f - step * 0.02f)
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), y, 0)
                    try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
                    SystemClock.sleep(16)
                }
                if (pass == 2) check(main { tab.lastScrollY > 0 })
            }
        } finally {
            main { activity.window.removeOnFrameMetricsAvailableListener(listener) }
            thread.quitSafely()
            thread.join(2000)
        }
        check(frames.size >= 30)
        report("scroll_frame_ms", frames)
        report("dropped_metric_reports", listOf(dropped.get()))
        report("hz", listOf(main { activity.display!!.refreshRate }))
    }
}
