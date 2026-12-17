package com.oms.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.util.Base64
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RecordingHttpAuthHandler
import android.webkit.RecordingSslErrorHandler
import android.webkit.WebChromeClient.FileChooserParams
import com.oms.browser.settings.BrowserSettingsStore
import com.oms.browser.settings.PermissionPolicy
import com.oms.browser.settings.SensitiveSitePermission
import com.oms.browser.system.DownloadFiles
import com.oms.browser.system.WebFilePicker
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabLoadErrorInfo
import com.oms.browser.tabs.TabPlane
import org.json.JSONObject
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class BrowserV151DownloadsAndPermissionsTest {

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
        runtime.downloadsDir.listFiles()?.forEach { if (it.isFile) it.delete() }
    }

    @Test
    fun contentDispositionAndMimeResolveUtf8FilenamesAndPreservePlus() {
        assertEquals(
            "论文报告.pdf",
            DownloadFiles.resolveDownloadFileName(
                finalUrl = "https://example.org/download?id=99",
                contentDisposition = "attachment; filename=\"fallback.bin\"; filename*=UTF-8''%E8%AE%BA%E6%96%87%E6%8A%A5%E5%91%8A.pdf",
                mimeType = "application/octet-stream"
            )
        )
        assertEquals(
            "report+v1.zip",
            DownloadFiles.resolveDownloadFileName(
                finalUrl = "https://example.org/dl",
                contentDisposition = "attachment; filename=\"../../report+v1.zip\"",
                mimeType = "application/zip"
            )
        )
        assertEquals(
            "download.pdf",
            DownloadFiles.resolveDownloadFileName(
                finalUrl = "https://example.org/download?id=123",
                contentDisposition = "",
                mimeType = "application/pdf; charset=utf-8"
            )
        )
    }

    @Test
    fun streamingSaveDeduplicatesAndCleansPartFileOnFailure() {
        val dir = File(app.cacheDir, "stream_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val files = DownloadFiles(dir)
            val first = files.saveStreaming { part ->
                part.writeText("v1")
                "文档.pdf"
            }
            val second = files.saveStreaming { part ->
                part.writeText("v2")
                "文档.pdf"
            }
            assertEquals("文档.pdf", first.name)
            assertEquals("文档_2.pdf", second.name)
            assertEquals("v1", first.readText())
            assertEquals("v2", second.readText())

            var failed = false
            try {
                files.saveStreaming { part ->
                    part.writeText("partial")
                    throw IOException("cancelled")
                }
            } catch (_: IOException) {
                failed = true
            }
            assertTrue(failed)
            assertTrue("Failed streaming download must clean .incoming", File(dir, ".incoming").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dataUriDownloadSavesCleanlyAndBlobBridgeRejectsForgedTokens() {
        val pool = runtime.tabPool
        val tab = pool.openHumanTab("https://app.example/export", switchToTab = true)
        val payload = Base64.encodeToString("hello export".toByteArray(), Base64.NO_WRAP)

        pool.downloadUrlControlled(
            rawUrl = "data:text/plain;base64,$payload",
            source = tab,
            contentDisposition = "attachment; filename=\"notes.txt\"",
            mimeType = "text/plain"
        )
        waitUntil { runtime.downloadsDir.listFiles().orEmpty().any { it.name == "notes.txt" } }
        val saved = File(runtime.downloadsDir, "notes.txt")
        assertTrue(saved.isFile)
        assertEquals("hello export", saved.readText())

        // Forged blob_download without a matching browser-minted token must be ignored
        val countBefore = runtime.downloadsDir.listFiles().orEmpty().count { it.isFile }
        pool.handleBlobDownloadBridgeMessage(
            tab,
            JSONObject()
                .put("type", "blob_download")
                .put("token", "forged-token-123")
                .put("dataUrl", "data:text/plain;base64,$payload")
        )
        Thread.sleep(100L)
        assertEquals(countBefore, runtime.downloadsDir.listFiles().orEmpty().count { it.isFile })
    }

    @Test
    fun sensitiveSitePermissionsDefaultToAskPersistRegularAndIsolatePrivate() {
        val settings = BrowserSettingsStore(app)
        val regular = settings.sitePermissions(false)
        val privateSites = settings.sitePermissions(true)
        val url = "https://meet.example.com/room/1"

        assertEquals(PermissionPolicy.ASK, regular.policy(url, SensitiveSitePermission.CAMERA))
        assertEquals(PermissionPolicy.ASK, regular.policy(url, SensitiveSitePermission.GEOLOCATION))

        regular.setPolicy(url, SensitiveSitePermission.CAMERA, PermissionPolicy.ALLOW)
        regular.setPolicy(url, SensitiveSitePermission.MICROPHONE, PermissionPolicy.BLOCK)
        privateSites.setPolicy(url, SensitiveSitePermission.GEOLOCATION, PermissionPolicy.ALLOW)

        assertEquals(PermissionPolicy.ASK, privateSites.policy(url, SensitiveSitePermission.CAMERA))
        assertEquals(PermissionPolicy.ASK, regular.policy(url, SensitiveSitePermission.GEOLOCATION))

        val reloaded = BrowserSettingsStore(app).sitePermissions(false)
        assertEquals(PermissionPolicy.ALLOW, reloaded.policy("https://meet.example.com/other", SensitiveSitePermission.CAMERA))
        assertEquals(PermissionPolicy.BLOCK, reloaded.policy("https://meet.example.com/other", SensitiveSitePermission.MICROPHONE))
        assertEquals(setOf("https://meet.example.com"), reloaded.origins)

        settings.endPrivateSession()
        assertEquals(PermissionPolicy.ASK, settings.sitePermissions(true).policy(url, SensitiveSitePermission.GEOLOCATION))
        assertEquals(PermissionPolicy.ALLOW, regular.policy(url, SensitiveSitePermission.CAMERA))

        regular.reset(url)
        assertTrue(BrowserSettingsStore(app).sitePermissions(false).origins.isEmpty())
    }

    @Test
    fun webPermissionsGeolocationHttpAuthAndSslErrorsEnforceSafetyBoundaries() {
        val pool = runtime.tabPool
        val humanTab = pool.openHumanTab("https://app.example/call", switchToTab = true)
        val humanView = pool.ensureWebViewCreated(humanTab)
        val humanChrome = requireNotNull(humanView.webChromeClient)
        val humanClient = requireNotNull(humanView.webViewClient)

        val agentTab = BrowserTabItem("agent_1", TabPlane.AGENT, "https://app.example/call")
        pool.tabs.add(agentTab)
        val agentView = pool.ensureWebViewCreated(agentTab)
        val agentChrome = requireNotNull(agentView.webChromeClient)

        // 1. Background AGENT tab must be denied immediately for camera/mic and geolocation
        var agentDenied = false
        agentChrome.onPermissionRequest(object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse("https://app.example")
            override fun getResources(): Array<String> = arrayOf(RESOURCE_VIDEO_CAPTURE)
            override fun grant(resources: Array<out String>?) = Unit
            override fun deny() { agentDenied = true }
        })
        assertTrue(agentDenied)
        assertNull(pool.pendingWebPermissionPrompt)

        var agentGeoAllowed: Boolean? = null
        agentChrome.onGeolocationPermissionsShowPrompt("https://app.example", GeolocationPermissions.Callback { _, allow, _ ->
            agentGeoAllowed = allow
        })
        assertEquals(false, agentGeoAllowed)
        assertNull(pool.pendingGeolocationPrompt)

        // 2. Active HUMAN tab prompts user on ASK and remembers BLOCK cleanly
        var humanDenied = false
        humanChrome.onPermissionRequest(object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse("https://app.example")
            override fun getResources(): Array<String> = arrayOf(RESOURCE_AUDIO_CAPTURE)
            override fun grant(resources: Array<out String>?) = Unit
            override fun deny() { humanDenied = true }
        })
        assertNotNull(pool.pendingWebPermissionPrompt)
        assertEquals(listOf(SensitiveSitePermission.MICROPHONE), pool.pendingWebPermissionPrompt?.permissions)
        pool.respondToWebPermissionPrompt(allow = false, remember = true)
        assertTrue(humanDenied)
        assertNull(pool.pendingWebPermissionPrompt)
        assertEquals(
            PermissionPolicy.BLOCK,
            runtime.settings.sitePermissions(false).policy("https://app.example", SensitiveSitePermission.MICROPHONE)
        )

        // Subsequent blocked request is denied automatically without prompting
        var secondDenied = false
        humanChrome.onPermissionRequest(object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse("https://app.example")
            override fun getResources(): Array<String> = arrayOf(RESOURCE_AUDIO_CAPTURE)
            override fun grant(resources: Array<out String>?) = Unit
            override fun deny() { secondDenied = true }
        })
        assertTrue(secondDenied)
        assertNull(pool.pendingWebPermissionPrompt)

        // 3. Geolocation prompt denies cleanly and remembers when requested
        var geoResult: Pair<Boolean, Boolean>? = null
        humanChrome.onGeolocationPermissionsShowPrompt("https://maps.example", GeolocationPermissions.Callback { _, allow, retain ->
            geoResult = allow to retain
        })
        assertNotNull(pool.pendingGeolocationPrompt)
        pool.respondToGeolocationPrompt(allow = false, remember = true)
        assertEquals(false to false, geoResult)
        assertEquals(
            PermissionPolicy.BLOCK,
            runtime.settings.sitePermissions(false).policy("https://maps.example", SensitiveSitePermission.GEOLOCATION)
        )

        // 4. Non-local HTTP auth opens prompt and forwards proceed/cancel safely
        val authHandler = RecordingHttpAuthHandler()
        humanClient.onReceivedHttpAuthRequest(humanView, authHandler, "router.local", "Admin")
        assertNotNull(pool.pendingHttpAuthPrompt)
        assertEquals("router.local", pool.pendingHttpAuthPrompt?.host)
        pool.respondToHttpAuthPrompt("admin", "secret")
        assertEquals("admin" to "secret", authHandler.proceeded)
        assertNull(pool.pendingHttpAuthPrompt)

        // 5. SSL error ALWAYS cancels handler and sets descriptive SSL error on main host only
        val sslHandler = RecordingSslErrorHandler()
        @Suppress("DEPRECATION")
        val cert = android.net.http.SslCertificate("CN=app.example", "CN=TestCA", "", "")
        val mainSslError = SslError(SslError.SSL_EXPIRED, cert, "https://app.example/call")
        humanClient.onReceivedSslError(humanView, sslHandler, mainSslError)
        assertTrue(sslHandler.cancelled)
        assertFalse(sslHandler.proceeded)
        assertNotNull(humanTab.loadError)
        assertTrue(humanTab.loadError!!.isSslError)
        assertEquals(TabLoadErrorInfo.SSL_ERROR_CODE, humanTab.loadError!!.errorCode)
        assertTrue(humanTab.loadError!!.description.contains("过期"))

        // Subresource SSL error from third-party domain must not overwrite main page with an error card
        humanTab.loadError = null
        val thirdPartyHandler = RecordingSslErrorHandler()
        val thirdPartySsl = SslError(SslError.SSL_UNTRUSTED, cert, "https://tracker.other/pixel.png")
        humanClient.onReceivedSslError(humanView, thirdPartyHandler, thirdPartySsl)
        assertTrue(thirdPartyHandler.cancelled)
        assertFalse(thirdPartyHandler.proceeded)
        assertNull(humanTab.loadError)
    }

    private fun clearFileProviderCacheForRobolectric() {
        runCatching {
            val cacheField = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            cacheField.isAccessible = true
            (cacheField.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    @Test
    fun webFilePickerSupportsCaptureFlagAndCleansUnusedCameraFile() {
        // Robolectric assigns a fresh cacheDir per test, while FileProvider caches PathStrategy statically.
        clearFileProviderCacheForRobolectric()
        try {
            val imagePicker = requireNotNull(WebFilePicker.from(FileChooserParams.MODE_OPEN, arrayOf("image/*"), captureEnabled = true))
            assertTrue(imagePicker.captureEnabled)
            assertTrue(imagePicker.acceptsImages())
            assertTrue(imagePicker.acceptsOnlyImages())

            val pdfPicker = requireNotNull(WebFilePicker.from(FileChooserParams.MODE_OPEN, arrayOf(".pdf"), captureEnabled = false))
            assertFalse(pdfPicker.acceptsImages())

            val cameraDir = File(app.cacheDir, "camera_uploads").apply { mkdirs() }
            val photo = File.createTempFile("capture_test_", ".jpg", cameraDir).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val returned = imagePicker.selected(app, Activity.RESULT_OK, null, captureFile = photo)
            assertNotNull(returned)
            assertEquals(1, returned!!.size)
            assertEquals("content", returned[0].scheme)
            assertTrue(returned[0].authority.orEmpty().endsWith(".fileprovider"))

            // Cancelled capture deletes temp photo immediately
            val cancelledPhoto = File.createTempFile("capture_cancel_", ".jpg", cameraDir).apply { writeBytes(byteArrayOf(9)) }
            assertNull(imagePicker.selected(app, Activity.RESULT_CANCELED, Intent(), captureFile = cancelledPhoto))
            assertFalse(cancelledPhoto.exists())
            photo.delete()
        } finally {
            clearFileProviderCacheForRobolectric()
        }
    }

    private fun waitUntil(timeoutMs: Long = 3000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25L)
        }
    }
}
