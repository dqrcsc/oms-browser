package com.oms.browser

import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import com.oms.browser.ui.CompanionSource
import com.oms.browser.ui.CompanionTurn
import com.oms.browser.ui.TabCompanionSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CompanionCitationTest {
    @Test
    fun oldReplyKeepsOriginalExcerptAndOnlyCurrentDocumentIsSentAsHistory() {
        val tab = BrowserTabItem("tab", TabPlane.HUMAN, "https://example.com/a")
        fun capture(text: String) = CompanionSource(
            tab.documentId, tab.url, LReadSnapshot(
                "snap_$text", tab.url, text, blocks = listOf(PageBlock("b001", "p", text))
            )
        )

        val session = TabCompanionSession()
        val first = capture("Article A")
        session.messages.add(CompanionTurn("assistant", "First [#b001]", tab.documentId, first))
        tab.url = "https://example.com/b"
        tab.documentId = "document-b"
        val second = capture("Article B")
        session.messages.add(CompanionTurn("assistant", "Second [#b001]", tab.documentId, second))

        assertFalse(first.matches(tab))
        assertTrue(second.matches(tab))
        assertEquals("Article A", session.messages.first().source?.excerpt("b001"))
        assertEquals(listOf("Second [#b001]"), session.historyFor(tab.documentId).map { it.content })
        tab.documentId = "b-reloaded-with-same-url"
        assertFalse(second.matches(tab))
        assertNull(second.excerpt("b999"))
    }
}
