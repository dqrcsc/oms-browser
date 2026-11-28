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
