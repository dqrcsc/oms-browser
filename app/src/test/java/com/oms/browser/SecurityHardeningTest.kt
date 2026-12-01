package com.oms.browser

import android.content.pm.PackageManager
import org.robolectric.RuntimeEnvironment
import com.oms.browser.ipc.OmsHostBridgeClient
import com.oms.browser.tabs.OmsBridgeMessagePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests for the 1.0.2 security hardening of page and host IPC boundaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SecurityHardeningTest {

    @Test
    fun bridgeAcceptsOnlyTopFrameOfTheTabsOwnOrigin() {
        val tab = "https://www.youtube.com/watch?v=abc"
        assertTrue(OmsBridgeMessagePolicy.acceptsSource(tab, "https://www.youtube.com", true))
        assertTrue(OmsBridgeMessagePolicy.acceptsSource(tab, "https://www.youtube.com/", true))
        // Same origin but inside an iframe (e.g. an embedded ad on the same host) is still rejected.
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "https://www.youtube.com", false))
        // Third-party frames or a different scheme/port/host.
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "https://ads.example.net", true))
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "http://www.youtube.com", true))
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "https://www.youtube.com:8443", true))
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "https://evil-youtube.com", true))
        // Opaque or missing origins and non-web tabs.
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, "null", true))
        assertFalse(OmsBridgeMessagePolicy.acceptsSource(tab, null, true))
        assertFalse(OmsBridgeMessagePolicy.acceptsSource("about:blank", "https://www.youtube.com", true))
    }

    @Test
    fun bridgeKeepsOnlySameOriginReportedUrlsAndClipsPayloads() {
        val tab = "https://www.bilibili.com/video/BV1"
        assertEquals(
            "https://www.bilibili.com/video/BV2?p=3",
            OmsBridgeMessagePolicy.trustedPageUrl(tab, "https://www.bilibili.com/video/BV2?p=3")
        )
        assertEquals(tab, OmsBridgeMessagePolicy.trustedPageUrl(tab, "https://bank.example.com/statement"))
        assertEquals(tab, OmsBridgeMessagePolicy.trustedPageUrl(tab, "javascript:alert(1)"))
        assertEquals(tab, OmsBridgeMessagePolicy.trustedPageUrl(tab, ""))

        val huge = "x".repeat(OmsBridgeMessagePolicy.MAX_TRANSCRIPT_CHARS + 500)
        assertEquals(
            OmsBridgeMessagePolicy.MAX_TRANSCRIPT_CHARS,
            OmsBridgeMessagePolicy.clip(huge, OmsBridgeMessagePolicy.MAX_TRANSCRIPT_CHARS).length
        )
        assertEquals("short", OmsBridgeMessagePolicy.clip("short", 10))
    }

    @Test
    fun hostBridgeRefusesHostSignedWithAnotherCertificate() = runBlocking {
        val client = OmsHostBridgeClient(RuntimeEnvironment.getApplication())
        client.hostSignatureCheck = { PackageManager.SIGNATURE_NO_MATCH }
        val mismatch = client.call("mac.vault.search_related")
        assertFalse(mismatch.getBoolean("ok"))
        assertEquals("HOST_SIGNATURE_MISMATCH", mismatch.getString("code"))
        assertFalse(mismatch.getBoolean("retryable"))

        client.hostSignatureCheck = { PackageManager.SIGNATURE_UNKNOWN_PACKAGE }
        val missing = client.call("mac.vault.search_related")
        assertEquals("HOST_UNAVAILABLE", missing.getString("code"))
        assertTrue(missing.getBoolean("retryable"))
    }
}
