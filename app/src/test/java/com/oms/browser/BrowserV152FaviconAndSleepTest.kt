package com.oms.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import com.oms.browser.page.BrowserDocumentScripts
import com.oms.browser.system.FaviconStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class BrowserV152FaviconAndSleepTest {

    private lateinit var app: OmsBrowserApplication
    private lateinit var runtime: BrowserRuntimeHub

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        File(app.cacheDir, "favicons").deleteRecursively()
        runtime = BrowserRuntimeHub(app)
        runtime.tabPool.tabs.clear()
        runtime.tabPool.activeTabId = null
    }

    @Test
    fun faviconStoreDownscalesPersistsRegularAndReloadsAcrossSessions() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = FaviconStore(app, scope)

        val large = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(15, 118, 110))
        }
        store.putIcon("https://www.GitHub.com/dqrcsc/oms-browser", large, isIncognito = false)
        // Recycling the WebView-provided source bitmap must not corrupt our cached copy.
        large.recycle()

        val cached = store.iconForUrl("https://github.com/other", isIncognito = false)
        assertNotNull(cached)
        assertFalse(cached!!.isRecycled)
        assertEquals(64, cached.width)
        assertEquals(32, cached.height)

        val diskFile = store.diskFileForHost("github.com")
        waitUntil { diskFile.isFile && diskFile.length() > 0L }
        assertTrue("Regular favicon should persist to disk cache", diskFile.isFile)

        // Fresh store preloads icon from disk without WebView visit
        val fresh = FaviconStore(app, scope)
        val preloadedCount = fresh.preloadTopIconsBlocking()
        assertEquals(1, preloadedCount)
        val reloaded = fresh.iconForUrl("https://www.github.com/", isIncognito = false)
        assertNotNull(reloaded)
        assertEquals(64, reloaded!!.width)
    }

    @Test
    fun faviconStoreIsolatesIncognitoIconsInMemoryOnlyAndClearsOnSessionEnd() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val store = FaviconStore(app, scope)
        val icon = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }

        store.putIcon("https://secret.example/private", icon, isIncognito = true)
        assertNotNull(store.iconForUrl("https://secret.example/other", isIncognito = true))
        assertNull("Incognito icon must never leak into regular cache", store.iconForUrl("https://secret.example/other", isIncognito = false))
        assertFalse("Incognito icon must never write to disk", store.diskFileForHost("secret.example").exists())

        store.clearPrivateIcons()
        assertNull(store.iconForUrl("https://secret.example/other", isIncognito = true))
    }

    @Test
    fun webChromeOnReceivedIconPopulatesFaviconStoreForTabUrl() {
        val pool = runtime.tabPool
        val url = "https://kotlinlang.org/docs"
        val tab = pool.openHumanTab(url, switchToTab = true)
        val view = pool.ensureWebViewCreated(tab)
        view.loadUrl(url)
        tab.url = url

        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }
        requireNotNull(view.webChromeClient).onReceivedIcon(view, bmp)
        shadowOf(Looper.getMainLooper()).idle()

        val resolved = runtime.faviconStore.iconForUrl("https://www.kotlinlang.org/", isIncognito = false)
        assertNotNull(resolved)
        assertEquals(48, resolved!!.width)
    }

    @Test
    fun tabSleepProbeProtectsDirtyStateWithoutBlanketBlockingIframesOrForms() {
        val script = BrowserDocumentScripts.tabSleepSafetyProbeScript
        assertTrue(script.contains("defaultValue"))
        assertTrue(script.contains("defaultChecked"))
        assertTrue(script.contains("defaultSelected"))
        assertTrue(script.contains("__omsEditableDirty"))
        assertFalse("Must not blindly block every page containing an iframe or canvas", script.contains("iframe, object, embed, canvas"))
    }

    private fun waitUntil(timeoutMs: Long = 3000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(25L)
        }
    }
}
