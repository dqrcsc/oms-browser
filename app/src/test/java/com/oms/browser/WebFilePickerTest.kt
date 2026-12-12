package com.oms.browser

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient.FileChooserParams
import com.oms.browser.settings.BrowserSettingsStore
import com.oms.browser.settings.SitePermission
import com.oms.browser.system.WebFilePicker
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WebFilePickerTest {
    private val openPdf = object : FileChooserParams() {
        override fun getMode() = MODE_OPEN
        override fun getAcceptTypes() = arrayOf("application/pdf")
        override fun isCaptureEnabled() = false
        override fun getTitle(): CharSequence? = null
        override fun getFilenameHint(): String? = null
        override fun createIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
    }

    @Test
    @Config(application = OmsBrowserApplication::class)
    fun blockedOrOverlappingChooserDoesNotLoseTheNextRequest() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val pool = app.runtime.tabPool
        val tab = pool.openHumanTab("")
        val view = pool.ensureWebViewCreated(tab)
        val client = requireNotNull(view.webChromeClient)
        val finished = mutableListOf<String>()
        fun choose(id: String) {
            assertTrue(client.onShowFileChooser(view, { uris ->
                assertNull(uris)
                finished.add(id)
            }, openPdf))
        }
        pool.onRequestOpenFileChooser = { throw SecurityException("Documents disabled") }
        choose("blocked")
        assertEquals(listOf("blocked"), finished)

        var launches = 0
        pool.onRequestOpenFileChooser = { launches++ }
        choose("first")
        choose("overlap")
        assertEquals(listOf("blocked", "overlap"), finished)
        assertEquals(1, launches)
        pool.finishFileChooser(Activity.RESULT_CANCELED, null)
        choose("second")
        pool.finishFileChooser(Activity.RESULT_CANCELED, null)
        pool.finishFileChooser(Activity.RESULT_CANCELED, null)
        assertEquals(2, launches)
        assertEquals(listOf("blocked", "overlap", "first", "second"), finished)
    }

    @Test fun sitePermissionsPersistOnlyNormalOriginsAndResetIndependently() {
        val app = RuntimeEnvironment.getApplication()
        val settings = BrowserSettingsStore(app)
        val regular = settings.sitePermissions(false)
        val privateSites = settings.sitePermissions(true)
        val url = "https://name:key@ExAmple.com:443/page?token=secret#part"
        regular.setAllowed(url, SitePermission.FILE_PICKER, false)
        privateSites.setAllowed(url, SitePermission.NEW_WINDOW, false)
        assertTrue(privateSites.allows(url, SitePermission.FILE_PICKER))
        assertFalse(privateSites.allows(url, SitePermission.NEW_WINDOW))
        val reloaded = BrowserSettingsStore(app).sitePermissions(false)
        assertEquals(setOf("https://example.com"), reloaded.origins)
        assertFalse(reloaded.allows("https://example.com/other", SitePermission.FILE_PICKER))
        assertTrue(reloaded.allows(url, SitePermission.NEW_WINDOW))
        for (other in listOf("http://example.com", "https://example.com:444", "https://sub.example.com")) {
            assertTrue(reloaded.allows(other, SitePermission.FILE_PICKER))
        }
        settings.endPrivateSession()
        assertTrue(settings.sitePermissions(true).origins.isEmpty())
        assertFalse(regular.allows(url, SitePermission.FILE_PICKER))
        regular.reset(url)
        assertTrue(BrowserSettingsStore(app).sitePermissions(false).origins.isEmpty())
    }

    @Test
    @Config(application = OmsBrowserApplication::class)
    fun blockedSiteCannotStartPickerOrOpenChildUntilReset() {
        val runtime = (RuntimeEnvironment.getApplication() as OmsBrowserApplication).runtime
        val pool = runtime.tabPool
        val tab = pool.openHumanTab("")
        val view = pool.ensureWebViewCreated(tab)
        val client = requireNotNull(view.webChromeClient)
        val origin = "https://blocked.example"
        view.loadUrl("$origin/file")
        tab.url = "$origin/file"
        val sites = runtime.settings.sitePermissions(false)
        sites.setAllowed(origin, SitePermission.FILE_PICKER, false)
        sites.setAllowed(origin, SitePermission.NEW_WINDOW, false)
        var launched = 0
        var cancelled = 0
        pool.onRequestOpenFileChooser = { launched++ }
        assertTrue(client.onShowFileChooser(view, { assertNull(it); cancelled++ }, openPdf))
        assertEquals(0, launched)
        assertEquals(1, cancelled)
        val count = pool.tabs.size
        val message = android.os.Handler(android.os.Looper.getMainLooper()).obtainMessage(1, view.WebViewTransport())
        assertFalse(client.onCreateWindow(view, false, true, message))
        assertEquals(count, pool.tabs.size)
        sites.reset(origin)
        assertTrue(client.onShowFileChooser(view, { cancelled++ }, openPdf))
        assertEquals(1, launched)
        pool.finishFileChooser(Activity.RESULT_CANCELED, null)
        assertFalse(client.onCreateWindow(view, false, false, message))
        assertTrue(client.onCreateWindow(view, false, true, message))
        assertEquals(count + 1, pool.tabs.size)
    }

    @Test fun mapsWebAcceptAndSelectionModeToSystemDocuments() {
        val pdf = requireNotNull(WebFilePicker.from(FileChooserParams.MODE_OPEN, arrayOf(".pdf")))
        assertEquals("application/pdf", pdf.intent().type)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, pdf.intent().action)
        assertFalse(pdf.intent().getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, true))
        val images = requireNotNull(WebFilePicker.from(FileChooserParams.MODE_OPEN_MULTIPLE, arrayOf("image/png, image/jpeg", ".png"))).intent()
        assertEquals("*/*", images.type)
        assertArrayEquals(arrayOf("image/png", "image/jpeg"), images.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(images.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertEquals("*/*", WebFilePicker.from(FileChooserParams.MODE_OPEN, emptyArray())?.intent()?.type)
        assertNull(WebFilePicker.from(FileChooserParams.MODE_SAVE, emptyArray()))
    }

    @Test fun ignoresCancelledUnexpectedOrNonDocumentResults() {
        val ctx = RuntimeEnvironment.getApplication()
        val single = requireNotNull(WebFilePicker.from(FileChooserParams.MODE_OPEN, emptyArray()))
        val uri = Uri.parse("content://documents/first")
        assertNull(single.selected(ctx, Activity.RESULT_CANCELED, Intent().setData(uri)))
        assertNull(single.selected(ctx, Activity.RESULT_OK, Intent().setData(Uri.parse("file:///test.pdf"))))
        val result = Intent().setData(uri).apply { clipData = ClipData.newRawUri("other", Uri.parse("content://documents/second")) }
        assertNull(single.selected(ctx, Activity.RESULT_OK, result))
    }
}
