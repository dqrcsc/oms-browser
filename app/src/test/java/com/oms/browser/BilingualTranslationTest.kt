package com.oms.browser

import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.tabs.BilingualTranslationManager
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class BilingualTranslationTest {

    @Test
    fun computeTextHashIsDeterministicAndNormalized() {
        val h1 = BilingualTranslationManager.computeTextHash("Hello   world\nfrom  OmsBrowser!")
        val h2 = BilingualTranslationManager.computeTextHash("Hello world from OmsBrowser!")
        val h3 = BilingualTranslationManager.computeTextHash("Different paragraph altogether.")

        assertEquals(64, h1.length)
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
    }

    @Test
    fun shouldTranslateBlockFiltersShortNavChineseAndCodeWhileAcceptingEnglishProse() {
        // Short nav labels (< 12 chars) -> skipped
        assertFalse(BilingualTranslationManager.shouldTranslateBlock("Home", "zh-CN"))
        assertFalse(BilingualTranslationManager.shouldTranslateBlock("Sign in", "zh-CN"))
        assertFalse(BilingualTranslationManager.shouldTranslateBlock("Settings", "zh-CN"))

        // Already predominantly Chinese when target is zh-CN -> skipped
        assertFalse(
            BilingualTranslationManager.shouldTranslateBlock(
                "青简浏览器支持按站强制代理和沉浸式双语阅读，无需再次翻译。",
                "zh-CN"
            )
        )

        // Code-like lines -> skipped
        assertFalse(
            BilingualTranslationManager.shouldTranslateBlock(
                "fun main(args: Array<String>) { val res = fetchData(url); return res?.body ?: null; }",
                "zh-CN"
            )
        )
        assertFalse(
            BilingualTranslationManager.shouldTranslateBlock(
                "const handler = async (req, res) => { return res.status(200).json({ ok: true }); };",
                "zh-CN"
            )
        )

        // English prose paragraphs -> accepted
        assertTrue(
            BilingualTranslationManager.shouldTranslateBlock(
                "Attention mechanisms allow neural networks to focus on relevant tokens across long sequences.",
                "zh-CN"
            )
        )
        assertTrue(
            BilingualTranslationManager.shouldTranslateBlock(
                "A Survey of KV Cache Compression Techniques",
                "zh-CN"
            )
        )
    }

    @Test
    fun translateBlocksWithCacheBatchesUpTo12PersistsToSqliteAndHitsCacheOnSecondCall() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "test_tr_${System.nanoTime()}.db")
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val manager = BilingualTranslationManager(
                scope = scope,
                db = db,
                tabPool = null,
                aiClient = null
            )

            // 25 uncached English paragraphs -> must batch into chunks of <= 12 (12, 12, 1)
            val blocks = (1..25).map { idx ->
                val anchor = "b" + idx.toString().padStart(3, '0')
                anchor to "Paragraph number $idx explains distributed consensus and fault tolerance in detail."
            }

            val batchSizesFirstRun = mutableListOf<Int>()
            val firstResult = manager.translateBlocksWithCache(
                blocks = blocks,
                targetLang = "zh-CN",
                translator = { batch ->
                    batchSizesFirstRun.add(batch.size)
                    batch.associate { (anchor, text) -> anchor to "译文::$text" }
                }
            )

            assertEquals(listOf(12, 12, 1), batchSizesFirstRun)
            assertTrue(batchSizesFirstRun.all { it <= 12 })
            assertEquals(25, firstResult.size)
            assertEquals(
                "译文::Paragraph number 1 explains distributed consensus and fault tolerance in detail.",
                firstResult["b001"]
            )

            // Verify persisted in SQLite translation_cache
            val hash1 = BilingualTranslationManager.computeTextHash(blocks[0].second)
            assertEquals(
                "译文::Paragraph number 1 explains distributed consensus and fault tolerance in detail.",
                db.getTranslationCache(hash1, "zh-CN")
            )

            // Second run with same blocks -> 0 LLM invocations, 100% SQLite cache hits!
            var secondRunCalls = 0
            val secondResult = manager.translateBlocksWithCache(
                blocks = blocks,
                targetLang = "zh-CN",
                translator = { _ ->
                    secondRunCalls++
                    emptyMap()
                }
            )

            assertEquals(0, secondRunCalls)
            assertEquals(firstResult, secondResult)
        } finally {
            db.close()
        }
    }

    @Test
    fun parseBlockTranslationsJsonValidatesAnchorsAndClearForTabResetsState() {
        val raw = """
            ```json
            {
              "translations": {
                "b001": "注意力机制使神经网络能够关注长序列中的关键词元。",
                "#b002": "第二段译文。",
                "b999": "Hallucinated anchor must be dropped"
              }
            }
            ```
        """.trimIndent()
        val parsed = BrowserAiClient.parseBlockTranslationsJson(raw, setOf("b001", "b002"))
        assertEquals(2, parsed.size)
        assertEquals("注意力机制使神经网络能够关注长序列中的关键词元。", parsed["b001"])
        assertEquals("第二段译文。", parsed["b002"])
        assertFalse(parsed.containsKey("b999"))

        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "test_tr_clear_${System.nanoTime()}.db")
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val manager = BilingualTranslationManager(scope = scope, db = db, tabPool = null, aiClient = null)
            val tab = BrowserTabItem(tabId = "t1", plane = TabPlane.HUMAN, initialUrl = "https://example.org/article")
            tab.bilingualActive = true
            tab.bilingualStatusText = "双语对照 · 已译 5 段"
            tab.bilingualTranslations = mapOf("b001" to "译文")

            manager.clearForTab(tab)
            assertFalse(tab.bilingualActive)
            assertEquals("", tab.bilingualStatusText)
            assertTrue(tab.bilingualTranslations.isEmpty())
        } finally {
            db.close()
        }
    }
}
