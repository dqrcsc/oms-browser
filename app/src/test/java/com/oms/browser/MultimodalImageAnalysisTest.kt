package com.oms.browser

import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.proxy.BrowserStrictProxyGateway
import com.oms.browser.proxy.StrictHostRuleEngine
import com.oms.core.proxy.SmartRegionRouter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class MultimodalImageAnalysisTest {

    @Test
    fun buildGeminiImagePayloadContainsInlineDataPromptAndThinkingConfigForGemini4() {
        val b64 = "aGVsbG8td2VicA=="
        val payload = BrowserAiClient.buildGeminiImagePayload(
            base64Image = b64,
            mimeType = "image/webp",
            prompt = "提取折线图中的核心趋势与数据表",
            modelId = "gemini-4-hydrogen"
        )

        val sysText = payload.optJSONObject("systemInstruction")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            .orEmpty()
        assertTrue("systemInstruction should be populated", sysText.isNotBlank())

        val contents = payload.getJSONArray("contents")
        assertEquals(1, contents.length())
        val userTurn = contents.getJSONObject(0)
        assertEquals("user", userTurn.getString("role"))

        val parts = userTurn.getJSONArray("parts")
        assertEquals(2, parts.length())

        var foundInlineMime = ""
        var foundInlineData = ""
        var foundPromptText = ""
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            part.optJSONObject("inlineData")?.let { inline ->
                foundInlineMime = inline.optString("mimeType")
                foundInlineData = inline.optString("data")
            }
            if (part.has("text")) {
                foundPromptText = part.optString("text")
            }
        }

        assertEquals("image/webp", foundInlineMime)
        assertEquals(b64, foundInlineData)
        assertEquals("提取折线图中的核心趋势与数据表", foundPromptText)

        val genCfg = payload.getJSONObject("generationConfig")
        val thinkingCfg = genCfg.optJSONObject("thinkingConfig")
        assertNotNull("Gemini 4 model must include thinkingConfig", thinkingCfg)
        assertEquals("low", thinkingCfg!!.getString("thinkingLevel"))
    }

    @Test
    fun buildOpenAiImagePayloadForChatCompletionsUsesImageUrlDataUri() {
        val b64 = "cG5nLWJ5dGVz"
        val payload = BrowserAiClient.buildOpenAiImagePayload(
            base64Image = b64,
            mimeType = "image/png",
            prompt = "解读这张系统架构图",
            modelId = "gpt-4o-mini",
            useResponsesApi = false
        )

        assertEquals("gpt-4o-mini", payload.getString("model"))
        val messages = payload.getJSONArray("messages")
        assertTrue(messages.length() >= 2)
        assertEquals("system", messages.getJSONObject(0).getString("role"))

        val userMsg = messages.getJSONObject(messages.length() - 1)
        assertEquals("user", userMsg.getString("role"))
        val content = userMsg.getJSONArray("content")
        assertEquals(2, content.length())

        var textPart: String? = null
        var imageUrl: String? = null
        for (i in 0 until content.length()) {
            val item = content.getJSONObject(i)
            when (item.optString("type")) {
                "text" -> textPart = item.optString("text")
                "image_url" -> imageUrl = item.optJSONObject("image_url")?.optString("url")
            }
        }

        assertEquals("解读这张系统架构图", textPart)
        assertEquals("data:image/png;base64,$b64", imageUrl)
    }

    @Test
    fun buildOpenAiImagePayloadForResponsesApiUsesInputImageAndInputText() {
        val b64 = "d2VicC1ieXRlcw=="
        val payload = BrowserAiClient.buildOpenAiImagePayload(
            base64Image = b64,
            mimeType = "image/webp",
            prompt = "提取图表数据为 Markdown 表格",
            modelId = "gpt-6.2-sol",
            useResponsesApi = true
        )

        assertEquals("gpt-6.2-sol", payload.getString("model"))
        assertEquals("low", payload.getJSONObject("reasoning").getString("effort"))

        val input = payload.getJSONArray("input")
        assertTrue(input.length() >= 2)
        assertEquals("developer", input.getJSONObject(0).getString("role"))

        val userMsg = input.getJSONObject(input.length() - 1)
        assertEquals("user", userMsg.getString("role"))
        val content = userMsg.getJSONArray("content")
        assertEquals(2, content.length())

        var inputText: String? = null
        var inputImageUrl: String? = null
        for (i in 0 until content.length()) {
            val item = content.getJSONObject(i)
            when (item.optString("type")) {
                "input_text" -> inputText = item.optString("text")
                "input_image" -> inputImageUrl = item.optString("image_url")
            }
        }

        assertEquals("提取图表数据为 Markdown 表格", inputText)
        assertEquals("data:image/webp;base64,$b64", inputImageUrl)
    }

    @Test
    fun analyzeImageBlockingThrowsClearChineseGuidanceWhenOfflineFixture() {
        val app = RuntimeEnvironment.getApplication()
        val gateway = BrowserStrictProxyGateway(
            router = SmartRegionRouter(emptyList()),
            ruleEngine = StrictHostRuleEngine()
        )
        val client = BrowserAiClient(app, gateway)
        client.saveConfig(AiEndpointConfig(provider = AiProviderKind.OFFLINE_FIXTURE))

        try {
            client.analyzeImageBlocking(
                imageBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46),
                mimeType = "image/webp",
                prompt = "核心解图",
                pageTitle = "Paper Figure 1",
                pageUrl = "https://arxiv.org/abs/2611.00001"
            )
            fail("Expected IllegalStateException when no live model is configured")
        } catch (ex: IllegalStateException) {
            assertEquals(
                "尚未配置支持视觉的大模型密钥，请先在设置中心配置 Gemini 或 OpenAI Key",
                ex.message
            )
        }
    }

    @Test
    fun fetchAndCompressImageForVisionHandlesInlineDataUriWithoutNetwork() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val dataUri = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="

        val (bytes, mime) = app.runtime.tabPool.fetchAndCompressImageForVision(dataUri)

        assertTrue("Decoded image bytes should be non-empty", bytes.isNotEmpty())
        assertTrue("Mime type should be an image type, got $mime", mime.startsWith("image/"))
    }
}
