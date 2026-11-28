package com.oms.browser

import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class SettingsAndAmbientVaultTest {

    @Test
    fun `settings store persists default engine, dwell threshold, and ambient capture switches`() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val store = app.runtime.settings

        store.updateDefaultSearchEngine(SearchEngineTarget.ARXIV)
        store.updateAmbientDwellSeconds(45)
        store.updateAmbientVideoCaptureEnabled(false)
        store.updateAdBlockEnabled(false)

        val reloaded = com.oms.browser.settings.BrowserSettingsStore(app)
        assertEquals(SearchEngineTarget.ARXIV, reloaded.defaultSearchEngine)
        assertEquals(45, reloaded.ambientDwellSeconds)
        assertFalse(reloaded.ambientVideoCaptureEnabled)
        assertFalse(reloaded.adBlockEnabled)
    }

    @Test
    fun `ambient URL classifier filters search or login noise and identifies PAPER, VIDEO, and ARTICLE`() {
        assertNull(AmbientVaultManager.classifyCandidateUrl("https://www.google.com/search?q=llm"))
        assertNull(AmbientVaultManager.classifyCandidateUrl("https://arxiv.org/search/?query=kv+cache"))
        assertNull(AmbientVaultManager.classifyCandidateUrl("https://accounts.google.com/signin"))
        assertNull(AmbientVaultManager.classifyCandidateUrl("http://192.168.31.10:18680/ota-manifest.json"))

        assertEquals(
            VaultSourceKind.PAPER,
            AmbientVaultManager.classifyCandidateUrl("https://arxiv.org/abs/2502.09999")
        )
        assertEquals(
            VaultSourceKind.VIDEO,
            AmbientVaultManager.classifyCandidateUrl("https://m.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            VaultSourceKind.VIDEO,
            AmbientVaultManager.classifyCandidateUrl("https://www.bilibili.com/video/BV1xx411c7mD")
        )
        assertEquals(
            VaultSourceKind.ARTICLE,
            AmbientVaultManager.classifyCandidateUrl("https://simonwillison.net/2026/Nov/agents-design/")
        )
    }

    @Test
    fun `vault package builder enforces AGENTS md rules separating raw evidence, source_note, and personal seed`() {
        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        val tmpDir = File(app.cacheDir, "test_vault_pkg_${System.currentTimeMillis()}")
        val reviewItem = PendingVaultReviewItem(
            captureId = "cap_test_001",
            sourceKind = VaultSourceKind.PAPER,
            canonicalUrl = "https://arxiv.org/abs/2501.08888",
            title = "KV Cache Compression via Block Anchors",
            authorOrChannel = "Alice et al.",
            englishSlug = "kv_cache_block_anchors",
            rawBodyMarkdown = "Abstract: We propose block-anchored KV eviction.",
            takeaways = listOf(
                "提出基于块锚点的 KV Cache 压缩机制",
                "长文本推理显存下降 62% 且精度无损"
            ),
            triage = VaultTriageChoice.PROCESS_LATER,
            personalThought = "这个块锚点思路可以迁移到我们浏览器的 L-Read 增量快照缓存里！"
        )

        val pkg = AmbientVaultManager.buildVaultPackageInDir(reviewItem, tmpDir)
        assertTrue(pkg.manifestFile.exists())
        assertTrue(pkg.rawSourceFile.exists())
        assertNotNull(pkg.companionNoteFile)
        assertNotNull(pkg.personalSeedFile)

        val manifest = JSONObject(pkg.manifestFile.readText(Charsets.UTF_8))
        assertEquals("oms_browser_vault_v1", manifest.getString("schema"))
        assertTrue(manifest.getBoolean("approvedByUser"))
        assertEquals("PAPER", manifest.getString("sourceKind"))
        assertEquals("process_later", manifest.getString("triage"))

        // Personal thought MUST NOT pollute raw source evidence!
        val rawText = pkg.rawSourceFile.readText(Charsets.UTF_8)
        assertTrue(rawText.contains("https://arxiv.org/pdf/2501.08888"))
        assertFalse(rawText.contains("迁移到我们浏览器的 L-Read"))

        // Companion note has proper YAML frontmatter & direct HTTPS pdf_url (never broken relative paper.pdf)
        val noteText = pkg.companionNoteFile!!.readText(Charsets.UTF_8)
        assertTrue(noteText.contains("type: source_note"))
        assertTrue(noteText.contains("process_level: light"))
        assertTrue(noteText.contains("triage: process_later"))
        assertTrue(noteText.contains("pdf_url: \"https://arxiv.org/pdf/2501.08888\""))

        // Personal thought is cleanly isolated in seed file (`status: seed`)
        val seedText = pkg.personalSeedFile!!.readText(Charsets.UTF_8)
        assertTrue(seedText.contains("type: idea"))
        assertTrue(seedText.contains("status: seed"))
        assertTrue(seedText.contains("迁移到我们浏览器的 L-Read"))
    }

    @Test
    fun `deprecated gemini 2_5 and gpt_4 models auto-migrate to Gemini 4 and GPT-6_2`() {
        assertEquals(
            "gemini-4-hydrogen",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.GEMINI, "gemini-2.5-flash")
        )
        assertEquals(
            "gemini-4-argon",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.GEMINI, "models/gemini-2.5-pro")
        )
        assertEquals(
            "gemini-3.5-flash-lite",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.GEMINI, "gemini-2.5-flash-lite")
        )
        assertEquals(
            "gemini-4-neon",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.GEMINI, "gemini-4-neon")
        )
        assertEquals(
            "gpt-6.2-sol",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.OPENAI_COMPAT, "gpt-4o-mini", "https://api.openai.com/v1")
        )
        assertEquals(
            "deepseek-chat",
            BrowserAiClient.migrateDeprecatedModelId(AiProviderKind.OPENAI_COMPAT, "deepseek-chat", "https://api.deepseek.com/v1")
        )

        val app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.runtime.aiClient.saveConfig(
            AiEndpointConfig(
                provider = AiProviderKind.GEMINI,
                apiKey = "AIzaSyDummyKeyForUnitTest1234567890",
                modelName = "gemini-2.5-flash"
            )
        )
        val loaded = app.runtime.aiClient.loadConfig()
        assertEquals("gemini-4-hydrogen", loaded.effectiveModel)
    }

    @Test
    fun `gemini 4 response parser skips thought parts and live catalog hides deprecated 2_5 models`() {
        val gemini4Payload = JSONObject(
            """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"thought": true, "text": "Internal reasoning step before outputting JSON..."},
                      {"text": "{\"ok\":true,\"model\":\"gemini-4-hydrogen\"}"}
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        )
        assertEquals(
            "{\"ok\":true,\"model\":\"gemini-4-hydrogen\"}",
            BrowserAiClient.extractGeminiResponseText(gemini4Payload)
        )

        val filtered = BrowserAiClient.filterLiveModelCatalog(
            AiProviderKind.GEMINI,
            listOf(
                "models/gemini-2.5-flash" to "Gemini 2.5 Flash",
                "models/gemini-2.5-pro" to "Gemini 2.5 Pro",
                "models/gemini-2.5-flash-preview-tts" to "Gemini 2.5 TTS",
                "models/gemini-embedding-001" to "Embedding",
                "models/gemini-3.5-flash" to "Gemini 3.5 Flash",
                "models/gemini-3.5-flash-lite" to "Gemini 3.5 Flash Lite",
                "models/gemini-3.8-flash" to "Gemini 3.8 Flash",
                "models/gemini-4-argon" to "Gemini 4 Argon",
                "models/gemini-4-carbon" to "Gemini 4 Carbon",
                "models/gemini-4-hydrogen" to "Gemini 4 Hydrogen",
                "models/gemini-4-neon" to "Gemini 4 Neon"
            )
        )
        val ids = filtered.map { it.modelId }
        assertEquals(
            listOf(
                "gemini-4-hydrogen",
                "gemini-4-neon",
                "gemini-4-argon",
                "gemini-4-carbon",
                "gemini-3.8-flash",
                "gemini-3.5-flash-lite"
            ),
            ids
        )
    }
}
