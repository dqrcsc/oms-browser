package com.oms.browser

import android.test.ActivityInstrumentationTestCase2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.abs

@Suppress("DEPRECATION")
class MobileViewportTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {
    fun testPhoneWidthSurvivesMissingOrFixedViewportAndDesktopRoundTrip() {
        val pool = (activity.application as OmsBrowserApplication).runtime.tabPool
        runBlocking(Dispatchers.Main) {
            val tab = pool.openHumanTab("")
            try {
                val view = pool.ensureWebViewCreated(tab)
                suspend fun measure(id: String, viewport: String = ""): Int {
                    val meta = if (viewport.isEmpty()) "" else "<meta name='viewport' content='$viewport'>"
                    val html = "<!doctype html><html><head>$meta<title>$id</title></head><body>$id</body></html>"
                    view.loadDataWithBaseURL("https://layout.invalid/$id", html, "text/html", "UTF-8", null)
                    withTimeout(10_000) {
                        while (view.width == 0 || view.title != id || view.progress < 100) delay(50)
                    }
                    return pool.evaluateJs(tab, "document.documentElement.clientWidth").toInt()
                }
                val initial = measure("plain")
                val cssWidth = view.width / view.resources.displayMetrics.density
                assertTrue("view=$cssWidth layout=$initial", abs(cssWidth - initial) <= 1)
                assertTrue(view.settings.userAgentString.contains("Android"))
                assertEquals(initial, measure("responsive", "width=device-width, initial-scale=1"))
                assertEquals(initial, measure("fixed", "width=1100"))

                tab.desktopMode = true
                pool.applyUserAgentMode(tab)
                assertFalse(view.settings.userAgentString.contains("Android"))
                assertTrue(measure("desktop", "width=1100") >= 1100)
                tab.desktopMode = false
                pool.applyUserAgentMode(tab)
                assertEquals(initial, measure("phone-again"))
                assertTrue(view.settings.userAgentString.contains("Android"))
            } finally {
                pool.closeTab(tab.tabId)
            }
        }
    }
}
