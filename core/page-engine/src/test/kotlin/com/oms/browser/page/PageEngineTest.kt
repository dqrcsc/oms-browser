package com.oms.browser.page

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageEngineTest {

    @Test
    fun `P2-2 ad filter blocks dedicated ad endpoints while protecting main frame, shared CDNs, and site exceptions`() {
        val guard = AdAndSchemeGuard(
            initialRules = AdAndSchemeGuard.defaultConservativeRules() + listOf(
                AdFilterRule(
                    ruleId = "SHARED-CDN-AD-PATH",
                    version = "v1",
                    hostPattern = "img.shared-cdn.com",
                    includeSubdomains = false,
                    requiredPathPrefix = "/promo-banners/",
                    description = "共享 CDN 上已验证的独立推广横幅路径"
                )
            )
        )

        // 1. Dedicated ad script blocked
        val adHit = guard.evaluateRequest(
            tabId = "tab1",
            pageUrl = "https://tech.example.com/review",
            requestUrl = "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            isMainFrame = false
        )
        assertTrue(adHit is RequestFilterVerdict.BlockEmptyResponse)
        assertEquals("AD-002", (adHit as RequestFilterVerdict.BlockEmptyResponse).ruleId)

        // 2. Main frame navigation is NEVER blocked even if URL matches
        assertEquals(
            RequestFilterVerdict.AllowToKernel,
            guard.evaluateRequest("tab1", null, "https://doubleclick.net/landing", isMainFrame = true)
        )

        // 3. Shared CDN: ad path blocked, real article photo on same CDN allowed!
        assertTrue(
            guard.evaluateRequest(
                "tab1",
                "https://tech.example.com/review",
                "https://img.shared-cdn.com/promo-banners/top.png",
                isMainFrame = false
            ) is RequestFilterVerdict.BlockEmptyResponse
        )
        assertEquals(
            RequestFilterVerdict.AllowToKernel,
            guard.evaluateRequest(
                "tab1",
                "https://tech.example.com/review",
                "https://img.shared-cdn.com/articles/2026/phone-camera-sample.jpg",
                isMainFrame = false
            )
        )

        // 4. P2-5 escape hatch: temporary raw load affects ONLY `tab1`, leaving `tab2` protected!
        guard.enableTemporaryRawLoadForTab("tab1")
        assertEquals(
            RequestFilterVerdict.AllowToKernel,
            guard.evaluateRequest("tab1", "https://tech.example.com/review", "https://pos.baidu.com/acom", false)
        )
        assertTrue(
            guard.evaluateRequest("tab2", "https://tech.example.com/review", "https://pos.baidu.com/acom", false)
                is RequestFilterVerdict.BlockEmptyResponse
        )
        guard.clearTemporaryRawLoadForTab("tab1")

        // 5. Persistent site exception can be added and revoked cleanly
        guard.addSiteException("tech.example.com")
        assertEquals(
            RequestFilterVerdict.AllowToKernel,
            guard.evaluateRequest("sub-page", "https://m.tech.example.com/a", "https://pos.baidu.com/acom", false)
        )
        assertTrue(guard.removeSiteException("tech.example.com"))
        assertTrue(
            guard.evaluateRequest("sub-page", "https://m.tech.example.com/a", "https://pos.baidu.com/acom", false)
                is RequestFilterVerdict.BlockEmptyResponse
        )
    }

    @Test
    fun `P2-3 external App scheme guard blocks intent and custom app-hijack schemes until user approves once`() {
        val guard = AdAndSchemeGuard()

        // Normal web URLs stay in browser
        assertEquals(
            NavigationSchemeVerdict.AllowInBrowser,
            guard.evaluateNavigationScheme("https://www.zhihu.com/question/12345")
        )

        // Custom scheme hijack blocked with readable app name
        val zhihuHijack = guard.evaluateNavigationScheme("zhihu://questions/12345?utm_source=wap")
        assertTrue(zhihuHijack is NavigationSchemeVerdict.BlockAppHijack)
        assertEquals("知乎", (zhihuHijack as NavigationSchemeVerdict.BlockAppHijack).appDisplayName)

        // Android intent:// URI hijack parsed & blocked
        val intentUri = "intent://item/999#Intent;scheme=tbopen;package=com.taobao.taobao;end"
        val tbHijack = guard.evaluateNavigationScheme(intentUri)
        assertTrue(tbHijack is NavigationSchemeVerdict.BlockAppHijack)
        assertEquals("淘宝", (tbHijack as NavigationSchemeVerdict.BlockAppHijack).appDisplayName)

        // User taps `[允许打开]` on bottom bar -> allowed ONCE, then blocked again on next attempt!
        guard.approveExternalLaunchOnce(intentUri)
        assertTrue(guard.evaluateNavigationScheme(intentUri) is NavigationSchemeVerdict.AllowExternalAppOnce)
        assertTrue(guard.evaluateNavigationScheme(intentUri) is NavigationSchemeVerdict.BlockAppHijack)
    }

    @Test
    fun `UA sanitizer strips wv marker and URL privacy sanitizer strips temporary credentials`() {
        val rawWebViewUa =
            "Mozilla/5.0 (Linux; Android 15; Xiaomi 15 Pro Build/AP3A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.81 Mobile Safari/537.36"
        val cleanUa = UaAndUrlSanitizer.sanitizeStandardChromeUserAgent(rawWebViewUa)
        assertFalse(cleanUa.contains("; wv"))
        assertFalse(cleanUa.contains("Version/4.0"))
        assertTrue(cleanUa.contains("Chrome/131.0.6778.81"))

        val dirtyUrl = "https://docs.example.com/guide?page=2&access_token=secret123&v=android&ticket=st-999#sec-1"
        assertEquals(
            "https://docs.example.com/guide?page=2&v=android",
            UaAndUrlSanitizer.redactShareableUrl(dirtyUrl)
        )
    }

    @Test
    fun `P3-2 TextQuoteLocator locates quotes across inline code and link tags and falls back honestly on edits or ambiguity`() {
        val htmlParagraph = """<p>安卓端首次启动必须携带 <code>--init-sync</code> 参数并在 <a href="/net">Wi-Fi 环境</a> 下完成初始化下载。</p>"""
        val visibleText = TextQuoteLocator.flattenInlineHtmlToVisibleText(htmlParagraph)
        assertEquals("安卓端首次启动必须携带 --init-sync 参数并在 Wi-Fi 环境 下完成初始化下载。", visibleText)

        val blocks = listOf(
            PageBlock("b001", "h1", "2.4 版本发布说明"),
            PageBlock("b002", "p", "桌面端与移动端新增离线阅读支持。"),
            PageBlock("b003", "p", visibleText)
        )

        val selector = TextQuoteLocator.createSelectorFromBlock(
            quoteId = "E-B1",
            block = blocks[2],
            selectedText = "携带 --init-sync 参数并在 Wi-Fi 环境 下"
        )

        // 1. Exact unique locate even if tab reopened with shifted block anchors
        val shiftedBlocks = listOf(PageBlock("b000", "p", "顶部新增公告")) + blocks.mapIndexed { idx, b ->
            b.copy(anchorId = "b90$idx")
        }
        val outcome = TextQuoteLocator.locateInBlocks(shiftedBlocks, selector, capturedAtMs = 1700000000000L)
        assertTrue(outcome is QuoteLocateOutcome.LocatedUnique)
        assertEquals("b902", (outcome as QuoteLocateOutcome.LocatedUnique).blockAnchor)

        // 2. Page edited so requirement changed -> falls back to historical quote instead of false highlight!
        val editedBlocks = listOf(
            PageBlock("b001", "p", "安卓端首次启动无需任何参数即可直接进入离线模式。")
        )
        val missingOutcome = TextQuoteLocator.locateInBlocks(editedBlocks, selector, capturedAtMs = 1700000000000L)
        assertTrue(missingOutcome is QuoteLocateOutcome.FallbackHistoricalQuote)
        assertEquals(
            QuoteLocateOutcome.FallbackReason.CONTENT_CHANGED_NOT_FOUND,
            (missingOutcome as QuoteLocateOutcome.FallbackHistoricalQuote).reason
        )

        // 3. Ambiguous identical duplicate paragraphs without distinguishing context -> refuses to guess!
        val bareSelector = TextQuoteSelector(quoteId = "E-DUP", blockAnchor = "b999", exact = "完全相同的免责声明条款")
        val dupBlocks = listOf(
            PageBlock("b010", "p", "完全相同的免责声明条款"),
            PageBlock("b020", "p", "完全相同的免责声明条款")
        )
        val dupOutcome = TextQuoteLocator.locateInBlocks(dupBlocks, bareSelector, capturedAtMs = 1700000000000L)
        assertTrue(dupOutcome is QuoteLocateOutcome.FallbackHistoricalQuote)
        assertEquals(
            QuoteLocateOutcome.FallbackReason.AMBIGUOUS_MULTIPLE_MATCHES,
            (dupOutcome as QuoteLocateOutcome.FallbackHistoricalQuote).reason
        )
    }

    @Test
    fun `L-Search extracts matching blocks with neighbors, wide tables, and L3 sensitive button detection`() {
        val table = ExtractedTable(
            anchorId = "b004",
            caption = "表 1：各平台离线缓存上限",
            headers = listOf("平台", "首次联网要求", "单库上限 (GB)"),
            rows = listOf(
                listOf("macOS", "可选", "50 GB"),
                listOf("Android", "首次必联", "8 GB")
            )
        )
        val snap = LReadSnapshot(
            snapshotId = "S1",
            canonicalUrl = "https://docs.example.com/limits?token=leak",
            title = "离线功能规格说明",
            blocks = listOf(
                PageBlock("b001", "h1", "离线功能规格说明"),
                PageBlock("b002", "p", "支持增量同步。"),
                PageBlock("b003", "p", "安卓端受限于移动存储配额。"),
                PageBlock("b004", "table", "Android 首次必联 8 GB", table.toMarkdownTable())
            ),
            tables = listOf(table)
        )

        val md = snap.toAnchoredMarkdown()
        assertFalse("Redacted URL must not contain token", md.contains("token=leak"))
        assertTrue(md.contains("[#b003]"))
        assertTrue(md.contains("单库上限 (GB)"))

        val kwRes = TextQuoteLocator.searchInSnapshot(snap, "移动存储", PageSearchMode.KEYWORD, neighborRadius = 1)
        assertEquals(listOf("b002", "b003", "b004"), kwRes.matchedBlocks.map { it.anchorId })

        val tblRes = TextQuoteLocator.searchInSnapshot(snap, "8 gb", PageSearchMode.TABLE)
        assertEquals(1, tblRes.matchedTables.size)

        // L3 sensitive button detection
        val normalBtn = InteractiveNode("@e1", "button", "button", "展开更多参数")
        val submitBtn = InteractiveNode("@e2", "button", "button", "确认提交申请")
        val payBtn = InteractiveNode("@e3", "button", "button", "立即支付")
        assertFalse(normalBtn.isSensitiveL3Action)
        assertTrue(submitBtn.isSensitiveL3Action)
        assertTrue(payBtn.isSensitiveL3Action)
    }

    @Test
    fun `bootstrap script throttles cosmetic MutationObserver and table cell highlight uses CSS highlights without mutating selection`() {
        val bootstrap = BrowserDocumentScripts.buildDocumentStartBootstrapScript()
        assertTrue("Expected MutationObserver cosmetic clean throttle timer", bootstrap.contains("cleanTimer"))
        assertTrue("Expected 150ms throttle window for cosmetic clean", bootstrap.contains("150"))
        assertFalse(
            "MutationObserver should not invoke applyCosmeticClean() synchronously on every mutation",
            bootstrap.contains("if (window.__omsCosmeticEnabled) applyCosmeticClean();")
        )

        val cellHighlight = BrowserDocumentScripts.buildHighlightTableCellScript("{}")
        assertTrue("Table cell highlight should use CSS.highlights", cellHighlight.contains("CSS.highlights"))
        assertTrue("Table cell highlight should mark cell with data-oms-cell-hl", cellHighlight.contains("data-oms-cell-hl"))
        assertTrue("Table cell highlight should record __omsLastHighlightedCellText", cellHighlight.contains("__omsLastHighlightedCellText"))
        assertFalse("Table cell highlight must not call window.getSelection()", cellHighlight.contains("window.getSelection"))
        assertFalse("Table cell highlight must not call addRange", cellHighlight.contains("addRange"))
    }

    @Test
    fun `M2-2 bilingual translation scripts use data-oms-tr and L-Read snapshot excludes injected translations`() {
        val lReadScript = BrowserDocumentScripts.buildExtractLReadSnapshotScript()
        assertTrue(
            "L-Read snapshot script must skip [data-oms-tr=\"1\"] elements",
            lReadScript.contains("[data-oms-tr=\"1\"]")
        )
        assertTrue(
            "L-Read snapshot script must strip [data-oms-tr=\"1\"] children when reading text",
            lReadScript.contains("cloneNode") && lReadScript.contains("querySelectorAll('[data-oms-tr=\"1\"]')")
        )

        val collectScript = BrowserDocumentScripts.buildCollectTranslatableBlocksScript()
        assertTrue("Collect script must tag/read data-oms-block-id", collectScript.contains("data-oms-block-id"))
        assertTrue("Collect script must exclude [data-oms-tr=\"1\"]", collectScript.contains("data-oms-tr=\"1\""))
        assertTrue("Collect script must prioritize elements near/below viewport", collectScript.contains("-200"))

        val applyScript = BrowserDocumentScripts.buildApplyBlockTranslationsScript("[]")
        assertTrue("Apply script must inject __oms_tr_style", applyScript.contains("__oms_tr_style"))
        assertTrue("Apply script must create oms-tr with data-oms-tr=\"1\"", applyScript.contains("oms-tr") && applyScript.contains("data-oms-tr"))
        assertTrue("Apply script must target data-oms-block-id", applyScript.contains("data-oms-block-id"))

        val clearScript = BrowserDocumentScripts.buildClearBlockTranslationsScript()
        assertTrue("Clear script must remove oms-tr[data-oms-tr=\"1\"]", clearScript.contains("data-oms-tr=\"1\""))
        assertTrue("Clear script must remove __oms_tr_style", clearScript.contains("__oms_tr_style"))
    }

    @Test
    fun `M2-5 video telemetry script handles YouTube yt-navigate-finish SPA refresh and Bilibili metadata hooks`() {
        val bootstrap = BrowserDocumentScripts.buildDocumentStartBootstrapScript()
        assertTrue("Must listen to yt-navigate-finish for YouTube SPA video switches", bootstrap.contains("yt-navigate-finish"))
        assertTrue("Must fallback to fetching current HTML captionTracks when ytInitialPlayerResponse is stale", bootstrap.contains("parseCaptionTracksFromHtml") && bootstrap.contains("fetch(location.href"))
        assertTrue("Must extract Bilibili __INITIAL_STATE__ metadata and BV id", bootstrap.contains("__INITIAL_STATE__") && bootstrap.contains("BV[0-9A-Za-z]+"))
    }

    @Test
    fun `M3-2 L-Interact observation traverses shadowRoot and same-origin iframe while skipping hidden and translation nodes`() {
        val observeScript = BrowserDocumentScripts.buildExtractLInteractObservationScript()
        assertTrue("L-Interact must traverse open shadowRoot", observeScript.contains("shadowRoot"))
        assertTrue("L-Interact must traverse same-origin iframe contentDocument", observeScript.contains("contentDocument"))
        assertTrue("L-Interact must skip [data-oms-hidden=\"1\"]", observeScript.contains("[data-oms-hidden=\"1\"]"))
        assertTrue("L-Interact must skip [data-oms-tr=\"1\"]", observeScript.contains("[data-oms-tr=\"1\"]"))
        assertTrue("L-Interact must tag elements with data-oms-eid", observeScript.contains("data-oms-eid"))
        assertTrue(
            "L-Interact must detect CAPTCHA widgets/iframes in isLoginOrCaptchaWall",
            observeScript.contains("recaptcha") && observeScript.contains("hcaptcha") && observeScript.contains("turnstile")
        )
    }

    @Test
    fun `M3-2 page action execution script supports CLICK, React-Vue safe FILL, SELECT, SCROLL and L3 prefill highlight without clicking`() {
        val actionScript = BrowserDocumentScripts.buildExecutePageActionScript("{}")
        assertTrue("Action script must support CLICK", actionScript.contains("'CLICK'") || actionScript.contains("\"CLICK\""))
        assertTrue("Action script must support FILL", actionScript.contains("'FILL'") || actionScript.contains("\"FILL\""))
        assertTrue("Action script must support SELECT", actionScript.contains("'SELECT'") || actionScript.contains("\"SELECT\""))
        assertTrue("Action script must support SCROLL", actionScript.contains("'SCROLL'") || actionScript.contains("\"SCROLL\""))
        assertTrue(
            "FILL must use native HTMLInputElement.prototype value setter for React/Vue controlled inputs",
            actionScript.contains("HTMLInputElement.prototype") && actionScript.contains("getOwnPropertyDescriptor")
        )
        assertTrue(
            "FILL must dispatch input and change events",
            actionScript.contains("'input'") && actionScript.contains("'change'")
        )
        assertTrue(
            "Action script must traverse shadowRoot and same-origin iframe contentDocument",
            actionScript.contains("shadowRoot") && actionScript.contains("contentDocument")
        )

        val l3HighlightScript = BrowserDocumentScripts.buildHighlightL3PrefillScript("@e1", "提交")
        assertTrue("L3 prefill highlight must mark data-oms-l3-target=\"1\"", l3HighlightScript.contains("data-oms-l3-target"))
        assertTrue("L3 prefill highlight must scroll element into view", l3HighlightScript.contains("scrollIntoView"))
        assertTrue("L3 prefill highlight must include target eid and label", l3HighlightScript.contains("@e1") && l3HighlightScript.contains("提交"))
        assertFalse("L3 prefill highlight must NEVER invoke .click()", l3HighlightScript.contains(".click()"))
    }

    @Test
    fun `L3 highlight never splices page-controlled labels that already look quoted`() {
        // A hostile page names its button so that the label begins and ends with a quote.
        val hostileLabel = "\"x\";window.__pwned=1;\""
        val script = BrowserDocumentScripts.buildHighlightL3PrefillScript("@e1", hostileLabel)
        assertFalse("hostile label must not appear verbatim", script.contains("var targetLabel = $hostileLabel;"))
        assertTrue(script.contains("var targetLabel = \"\\\"x\\\";window.__pwned=1;\\\"\";"))

        assertEquals("\"\\u2028\\u2029\\u0001\"", BrowserDocumentScripts.ensureJsStringLiteral("\u2028\u2029\u0001"))
        assertEquals("\"\\u003c/script\\u003e\"", BrowserDocumentScripts.ensureJsStringLiteral("</script>"))
    }
}
