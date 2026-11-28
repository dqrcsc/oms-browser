package com.oms.browser

import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ai.WavAudioCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiSearchRouterTest {

    @Test
    fun `deterministic router classifies arXiv, Google, Scholar, GitHub, and direct URLs accurately`() {
        val arxivPlan = AiSearchRouter.resolveDeterministically(
            rawInput = "帮我找一下最近半年关于 KV cache 压缩的 arXiv 论文",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = true
        )
        assertEquals(SearchEngineTarget.ARXIV, arxivPlan.resolvedEngine)
        assertTrue(arxivPlan.targetUrl.startsWith("https://arxiv.org/search/?query="))
        assertTrue(arxivPlan.targetUrl.contains("abstracts=show"))
        assertTrue(arxivPlan.targetUrl.contains("order=-announced_date_first"))
        assertTrue(arxivPlan.rewrittenQuery.contains("KV cache"))

        val ghPlan = AiSearchRouter.resolveDeterministically(
            rawInput = "在 GitHub 上搜一下轻量端侧 ASR 开源仓库",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = true
        )
        assertEquals(SearchEngineTarget.GITHUB, ghPlan.resolvedEngine)
        assertTrue(ghPlan.targetUrl.startsWith("https://github.com/search?q="))

        val googlePlan = AiSearchRouter.resolveDeterministically(
            rawInput = "Android 16 RoleManager changes",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = true
        )
        assertEquals(SearchEngineTarget.GOOGLE, googlePlan.resolvedEngine)
        assertTrue(googlePlan.targetUrl.startsWith("https://www.google.com/search?q="))

        val bingFallback = AiSearchRouter.resolveDeterministically(
            rawInput = "今天杭州天气",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = false
        )
        assertEquals(SearchEngineTarget.BING, bingFallback.resolvedEngine)
        assertTrue(bingFallback.targetUrl.startsWith("https://cn.bing.com/search?q="))

        val direct = AiSearchRouter.resolveDeterministically(
            rawInput = "arxiv.org/abs/2401.00001",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = true
        )
        assertEquals("https://arxiv.org/abs/2401.00001", direct.targetUrl)
    }

    @Test
    fun `parses structured LLM JSON search plans and respects result digest detection`() {
        val rawModelJson = """
            ```json
            {
              "transcript": "帮我搜一下最近关于注意力汇聚和 KV cache 压缩的论文",
              "engine": "ARXIV",
              "rewrittenQuery": "attention sink KV cache compression LLM",
              "sortByDate": true,
              "directUrl": "",
              "summaryBadge": "arXiv · Attention Sink & KV Cache"
            }
            ```
        """.trimIndent()

        val plan = AiSearchRouter.parseModelSearchPlanJson(
            rawModelJson = rawModelJson,
            originalInput = "[语音指令]",
            fallbackTranscript = "",
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = true
        )
        assertNotNull(plan)
        assertEquals(SearchEngineTarget.ARXIV, plan!!.resolvedEngine)
        assertEquals("attention sink KV cache compression LLM", plan.rewrittenQuery)
        assertTrue(plan.usedAiModel)
        assertTrue(plan.targetUrl.contains("https://arxiv.org/search/?query=attention%20sink%20KV%20cache%20compression%20LLM"))
        assertTrue(plan.targetUrl.contains("order=-announced_date_first"))
        assertEquals("arXiv 论文列表", AiSearchRouter.detectResultPageBadge(plan.targetUrl))
    }

    @Test
    fun `encodes valid 44-byte RIFF WAVE 16kHz mono PCM header for multimodal audio input`() {
        val pcm = ByteArray(3200) { (it % 127).toByte() }
        val wav = WavAudioCodec.encodePcm16MonoToWav(pcm, sampleRate = 16_000)
        assertEquals(3244, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16_000, buf.getInt(24))
        assertEquals(16, buf.getShort(34).toInt())
        assertEquals(3200, buf.getInt(40))
    }
}
