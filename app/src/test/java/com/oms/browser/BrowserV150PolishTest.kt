package com.oms.browser

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.WindowManager
import com.oms.browser.settings.BrowserSettingsStore
import com.oms.browser.settings.SitePermission
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class BrowserV150PolishTest {

    private lateinit var app: OmsBrowserApplication
    private lateinit var runtime: BrowserRuntimeHub

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("oms_browser_user_settings_v1", Context.MODE_PRIVATE).edit().clear().commit()
        File(app.filesDir, "state/tabs_state.json").delete()
        runtime = BrowserRuntimeHub(app)
        runtime.tabPool.tabs.clear()
        runtime.tabPool.activeTabId = null
    }

    @Test
    fun webViewEnablesPinchZoomAndAppliesPersistedTextZoomAcrossTabs() {
        val pool = runtime.tabPool
        val tab = pool.openHumanTab("https://example.org/article", switchToTab = true)
        val view = pool.ensureWebViewCreated(tab)

        assertTrue(view.settings.supportZoom())
        assertTrue(view.settings.builtInZoomControls)
        assertFalse(view.settings.displayZoomControls)
        assertEquals(100, view.settings.textZoom)

        runtime.settings.updateWebTextZoom(125)
        pool.applyWebTextZoomToAllTabs()
        assertEquals(125, view.settings.textZoom)

        val reloaded = BrowserSettingsStore(app)
        assertEquals(125, reloaded.webTextZoom)

        // Bounds are enforced cleanly
        reloaded.updateWebTextZoom(300)
        assertEquals(150, reloaded.webTextZoom)
        reloaded.updateWebTextZoom(10)
        assertEquals(85, reloaded.webTextZoom)
    }

    @Test
    fun webDarkModePreventsWhiteFlashAndRespectsGlobalAndPerSiteExemptions() {
        val pool = runtime.tabPool
        val darkCanvas = 0xFF0A0C0F.toInt()
        val lightCanvas = 0xFFFAF9F5.toInt()

        val normalTab = pool.openHumanTab("https://charts.example/report", switchToTab = true)
        val otherTab = pool.openHumanTab("https://docs.example/guide", switchToTab = false)
        val privateTab = BrowserTabItem("private_dark", TabPlane.HUMAN, "https://charts.example/report", isIncognito = true)
        pool.tabs.add(privateTab)

        val normalView = pool.ensureWebViewCreated(normalTab)
        val otherView = pool.ensureWebViewCreated(otherTab)

        // Dark UI + global auto-dark ON -> dark canvas background to prevent white flash
        pool.applyWebAppearance(isDark = true, canvasArgb = darkCanvas)
        assertTrue(pool.shouldDarkenWebPage(normalTab))
        assertTrue(pool.shouldDarkenWebPage(otherTab))
        assertTrue(pool.shouldDarkenWebPage(privateTab))
        assertEquals(darkCanvas, Shadows.shadowOf(normalView).backgroundColor)
        assertEquals(darkCanvas, Shadows.shadowOf(otherView).backgroundColor)

        // Per-site exemption on normal origin only affects that origin on normal tabs
        runtime.settings.sitePermissions(false).setAllowed("https://charts.example/report", SitePermission.AUTO_DARK, false)
        pool.refreshWebAppearanceForAllTabs()
        assertFalse(pool.shouldDarkenWebPage(normalTab))
        assertTrue(pool.shouldDarkenWebPage(otherTab))
        assertTrue("Incognito site permissions must stay isolated", pool.shouldDarkenWebPage(privateTab))
        assertEquals(Color.WHITE, Shadows.shadowOf(normalView).backgroundColor)
        assertEquals(darkCanvas, Shadows.shadowOf(otherView).backgroundColor)

        // Incognito exemption stays scoped to private session and resets when private session ends
        runtime.settings.sitePermissions(true).setAllowed("https://charts.example/report", SitePermission.AUTO_DARK, false)
        assertFalse(pool.shouldDarkenWebPage(privateTab))
        runtime.settings.endPrivateSession()
        assertTrue(pool.shouldDarkenWebPage(privateTab))
        assertFalse("Ending private session must not reset normal site exemptions", pool.shouldDarkenWebPage(normalTab))

        // Global toggle persists and disables auto-dark everywhere
        runtime.settings.updateWebAutoDarkEnabled(false)
        pool.refreshWebAppearanceForAllTabs()
        assertFalse(pool.shouldDarkenWebPage(otherTab))
        assertEquals(Color.WHITE, Shadows.shadowOf(otherView).backgroundColor)
        assertFalse(BrowserSettingsStore(app).webAutoDarkEnabled)

        // Light mode restores light canvas background
        runtime.settings.updateWebAutoDarkEnabled(true)
        pool.applyWebAppearance(isDark = false, canvasArgb = lightCanvas)
        assertFalse(pool.shouldDarkenWebPage(otherTab))
        assertEquals(lightCanvas, Shadows.shadowOf(otherView).backgroundColor)
    }

    @Test
    fun mainActivityTogglesFlagSecureForIncognitoAndOrientationForFullscreen() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        activity.applyWindowIncognitoPrivacy(true)
        assertTrue(
            "Incognito foreground tab must set FLAG_SECURE",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        activity.applyWindowIncognitoPrivacy(false)
        assertFalse(
            "Leaving incognito tab must clear FLAG_SECURE",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        activity.applyWindowFullscreenState(fullscreen = true, isPortraitVideo = false)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            activity.window.attributes.layoutInDisplayCutoutMode
        )

        activity.applyWindowFullscreenState(fullscreen = true, isPortraitVideo = true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)

        activity.applyWindowFullscreenState(fullscreen = false, isPortraitVideo = false)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT,
            activity.window.attributes.layoutInDisplayCutoutMode
        )
    }

    @Test
    fun youtubeSubtitlesPauseOnBackgroundAndResumeOnlyForSameVideoDocument() {
        val pool = runtime.tabPool
        val watchUrl = "https://m.youtube.com/watch?v=dQw4w9WgXcQ"
        val tab = pool.openHumanTab(watchUrl, switchToTab = true)
        val view = pool.ensureWebViewCreated(tab)
        view.loadUrl(watchUrl)
        tab.url = watchUrl

        val controller = runtime.youtubeSubtitles
        controller.start(tab, config = null)
        assertTrue(controller.isEnabled(tab))

        // Backgrounding stops active polling/overlay while remembering the same-video grant
        controller.pauseForBackground()
        assertFalse(controller.isEnabled(tab))

        // Returning to the exact same tab + document + video resumes automatically
        assertTrue(controller.resumeFromBackground())
        assertTrue(controller.isEnabled(tab))

        // Navigating or stopping explicitly clears any pending background resume
        controller.pauseForBackground()
        assertFalse(controller.isEnabled(tab))
        controller.stopFor(tab.tabId)
        assertFalse(controller.resumeFromBackground())
        assertFalse(controller.isEnabled(tab))

        // Changing video URL also blocks stale resume
        controller.start(tab, config = null)
        assertTrue(controller.isEnabled(tab))
        controller.pauseForBackground()
        val nextUrl = "https://m.youtube.com/watch?v=9bZkp7q19f0"
        tab.url = nextUrl
        view.loadUrl(nextUrl)
        assertFalse(controller.resumeFromBackground())
        assertFalse(controller.isEnabled(tab))
    }
}
