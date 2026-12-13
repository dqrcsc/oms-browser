package com.oms.browser

import com.oms.browser.tabs.LongPressHitTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LongPressHitTargetTest {
    private val link = "https://example.test/post?a=1#part"
    private val image = "https://cdn.example.test/cover.png"

    @Test fun separateLinkAndImageIncludingMissingFields() {
        assertEquals(LongPressHitTarget(link, image), LongPressHitTarget.fromWebView(link, image))
        assertEquals(LongPressHitTarget(null, image), LongPressHitTarget.fromWebView(null, image))
        assertEquals(LongPressHitTarget(link, null), LongPressHitTarget.fromWebView(link, ""))
        assertNull(LongPressHitTarget.fromWebView(null, null))
    }

    @Test fun filterUnsupportedOrCredentialBearingTargetsIndependently() {
        for (bad in listOf("javascript:void(0)", "file:///tmp/p", "https://user:pass@example.test/", "data:text/plain,x")) {
            assertNull(LongPressHitTarget.fromWebView(bad, bad))
            assertEquals(LongPressHitTarget(null, image), LongPressHitTarget.fromWebView(bad, image))
            assertEquals(LongPressHitTarget(link, null), LongPressHitTarget.fromWebView(link, bad))
        }
    }

    @Test fun inlineImageCanOnlyBeAnImage() {
        val data = "data:image/png;base64,AAAA"
        assertEquals(LongPressHitTarget(null, data), LongPressHitTarget.fromWebView(data, data))
        assertNull(LongPressHitTarget.fromWebView(null, data, allowInline = false))
        assertEquals(LongPressHitTarget(link, null), LongPressHitTarget.fromWebView(link, data, allowInline = false))
    }
}
