package com.oms.browser

import android.app.SearchManager
import android.content.Intent
import com.oms.browser.system.DefaultBrowserHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class DefaultBrowserAndSearchTest {

    @Test
    fun extractsChineseSharedUrlsAndBalancedParentheses() {
        val url = "https://example.org/产品/指南(入门)?part=1#原文"
        for (text in listOf(url, "阅读《$url》。", "阅读 ($url).", "说明：$url，推荐")) {
            assertEquals(url, DefaultBrowserHelper.extractSharedUrl(text))
        }
        assertEquals("https://[::1]/a_(b)", DefaultBrowserHelper.extractSharedUrl("See (https://[::1]/a_(b))."))
        assertEquals("https://example.org/甲，乙/指南", DefaultBrowserHelper.extractSharedUrl("https://example.org/甲，乙/指南"))
        assertEquals("https://example.org/甲，乙/指南", DefaultBrowserHelper.extractSharedUrl("阅读《https://example.org/甲，乙/指南》。"))
        assertNull(DefaultBrowserHelper.extractSharedUrl("普通分享文字"))
    }

    @Test
    fun `extracts incoming ACTION_WEB_SEARCH query and persists home prompt dismissal`() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, "帮我搜一下最近半年关于 KV cache 压缩的 arXiv 论文")
        }
        assertEquals(
            "帮我搜一下最近半年关于 KV cache 压缩的 arXiv 论文",
            DefaultBrowserHelper.extractWebSearchQuery(searchIntent)
        )
        assertNull(DefaultBrowserHelper.extractWebSearchQuery(Intent(Intent.ACTION_MAIN)))

        DefaultBrowserHelper.setHomePromptDismissed(app, false)
        app.runtime.refreshDefaultBrowserState()
        assertFalse(app.runtime.defaultBrowserPromptDismissed)

        app.runtime.dismissDefaultBrowserPrompt()
        assertTrue(app.runtime.defaultBrowserPromptDismissed)
        assertTrue(DefaultBrowserHelper.isHomePromptDismissed(app))
    }

    @Test
    fun `Xiaomi HyperOS silent RoleManager cancellation triggers fallback settings only on rapid non-default return`() {
        assertTrue(DefaultBrowserHelper.shouldFallbackToSystemDefaultSettings(elapsedMs = 45L, isNowDefault = false))
        assertFalse(DefaultBrowserHelper.shouldFallbackToSystemDefaultSettings(elapsedMs = 1500L, isNowDefault = false))
        assertFalse(DefaultBrowserHelper.shouldFallbackToSystemDefaultSettings(elapsedMs = 40L, isNowDefault = true))
    }
}
