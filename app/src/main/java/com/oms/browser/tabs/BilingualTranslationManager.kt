package com.oms.browser.tabs

import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.page.BrowserDocumentScripts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages immersive block-level bilingual translation (`<oms-tr data-oms-tr="1">`) per tab,
 * backed by SQLite [OmsBrowserDb] translation caching, progressive batch rendering (<= 12 blocks
 * per LLM request), and clean cancellation on toggle-off, navigation, or tab closure.
 */
class BilingualTranslationManager(
    private val scope: CoroutineScope,
    private val db: OmsBrowserDb,
    private val tabPool: BrowserTabPool? = null,
    private val aiClient: BrowserAiClient? = null
) {
    private data class TabTranslationSession(
        val job: Job,
        val signal: CancellationSignal
    )

    private val sessions = ConcurrentHashMap<String, TabTranslationSession>()

    companion object {
        const val MAX_BATCH_SIZE = 12
        const val DEFAULT_MAX_BLOCKS = 60
        private const val MIN_BLOCK_LENGTH = 12

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val CODE_KEYWORD_PREFIX_REGEX = Regex(
            """^(?:fun|function|const|let|var|val|import|export|class|interface|struct|enum|def|return|public|private|protected|package|#include|SELECT|INSERT|UPDATE|DELETE|curl|git|npm|yarn|pip|adb|kubectl)\b""",
            RegexOption.IGNORE_CASE
        )
        private val STRONG_CODE_OPERATOR_REGEX = Regex("""(?:=>|===|!==|::|\?:|&&|\|\||->|</?[a-zA-Z][^>]*>)""")
        private val URL_ONLY_REGEX = Regex("""^https?://\S+$""", RegexOption.IGNORE_CASE)

        fun normalizeBlockText(text: String): String =
            text.trim().replace(WHITESPACE_REGEX, " ")

        /**
         * Deterministic lowercase SHA-256 hex digest of whitespace-normalized block text.
         */
        fun computeTextHash(text: String): String {
            val normalized = normalizeBlockText(text)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        /**
         * Heuristic filter that skips short navigation labels (< 12 chars), code-like snippets,
         * and paragraphs already predominantly in [targetLang], while accepting prose paragraphs.
         */
        fun shouldTranslateBlock(text: String, targetLang: String = "zh-CN"): Boolean {
            val clean = normalizeBlockText(text)
            if (clean.length < MIN_BLOCK_LENGTH) return false
            if (URL_ONLY_REGEX.matches(clean)) return false

            var letterCount = 0
            var hanCount = 0
            var latinCount = 0
            var codeSymbolCount = 0
            for (ch in clean) {
                when {
                    Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN -> {
                        hanCount++
                        letterCount++
                    }
                    ch in 'a'..'z' || ch in 'A'..'Z' -> {
                        latinCount++
                        letterCount++
                    }
                    Character.isLetter(ch) -> {
                        letterCount++
                    }
                    ch in "{}[];=<>()`\\|&" -> {
                        codeSymbolCount++
                    }
                }
            }

            if (letterCount < 6) return false

            // Code-like detection
            if (STRONG_CODE_OPERATOR_REGEX.containsMatchIn(clean) && codeSymbolCount >= 2) {
                return false
            }
            if (CODE_KEYWORD_PREFIX_REGEX.containsMatchIn(clean) && codeSymbolCount >= 2) {
                return false
            }
            val codeDensity = codeSymbolCount.toFloat() / clean.length.toFloat()
            if (codeSymbolCount >= 4 && codeDensity >= 0.12f) {
                return false
            }

            // Target-language dominance check
            val langLow = targetLang.lowercase()
            if (langLow.startsWith("zh")) {
                val hanRatio = hanCount.toFloat() / letterCount.toFloat()
                if (hanRatio >= 0.35f) return false
            } else if (langLow.startsWith("en")) {
                val latinRatio = latinCount.toFloat() / letterCount.toFloat()
                if (latinRatio >= 0.85f && hanCount == 0) return false
            }

            return true
        }

        internal fun parseCollectedBlocksJson(rawJson: String): List<Pair<String, String>> {
            if (rawJson.isBlank() || rawJson == "null") return emptyList()
            val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
            val out = ArrayList<Pair<String, String>>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val anchor = obj.optString("anchorId").trim()
                val text = normalizeBlockText(obj.optString("text"))
                if (anchor.isNotEmpty() && text.isNotEmpty()) {
                    out.add(anchor to text)
                }
            }
            return out
        }

        internal fun encodeEntriesJson(translations: Map<String, String>): String {
            val arr = JSONArray()
            for ((anchorId, text) in translations) {
                if (anchorId.isBlank() || text.isBlank()) continue
                arr.put(
                    JSONObject()
                        .put("anchorId", anchorId)
                        .put("text", text)
                )
            }
            return arr.toString()
        }
    }

    /**
     * Translates [blocks] (`anchorId -> sourceText`) with SQLite cache-first lookup:
     * - Cached entries are returned immediately (and emitted via [onBatchReady]) with 0 LLM calls.
     * - Uncached entries are chunked into batches of at most [MAX_BATCH_SIZE] (12), translated via
     *   [translator], persisted to SQLite `translation_cache`, and emitted progressively via [onBatchReady].
     */
    suspend fun translateBlocksWithCache(
        blocks: List<Pair<String, String>>,
        targetLang: String = "zh-CN",
        translator: suspend (List<Pair<String, String>>) -> Map<String, String>,
        onBatchReady: (suspend (Map<String, String>) -> Unit)? = null
    ): Map<String, String> {
        if (blocks.isEmpty()) return emptyMap()
        val allResults = LinkedHashMap<String, String>()
        val cachedBatch = LinkedHashMap<String, String>()
        val uncached = ArrayList<Triple<String, String, String>>()

        for ((anchorId, rawText) in blocks) {
            currentCoroutineContext().ensureActive()
            val normalized = normalizeBlockText(rawText)
            if (anchorId.isBlank() || normalized.isEmpty()) continue
            val hash = computeTextHash(normalized)
            val cached = db.getTranslationCache(hash, targetLang)
            if (!cached.isNullOrBlank()) {
                cachedBatch[anchorId] = cached
                allResults[anchorId] = cached
            } else {
                uncached.add(Triple(anchorId, normalized, hash))
            }
        }

        if (cachedBatch.isNotEmpty()) {
            onBatchReady?.invoke(cachedBatch)
        }

        if (uncached.isEmpty()) return allResults

        for (chunk in uncached.chunked(MAX_BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            val requestPairs = chunk.map { it.first to it.second }
            val translated = translator(requestPairs)
            currentCoroutineContext().ensureActive()

            val batchApplied = LinkedHashMap<String, String>()
            for ((anchorId, _, hash) in chunk) {
                val value = translated[anchorId]?.trim().orEmpty()
                if (value.isNotEmpty()) {
                    db.putTranslationCache(hash, targetLang, value)
                    batchApplied[anchorId] = value
                    allResults[anchorId] = value
                }
            }
            if (batchApplied.isNotEmpty()) {
                onBatchReady?.invoke(batchApplied)
            }
        }

        return allResults
    }

    fun toggleTranslationForTab(tab: BrowserTabItem, targetLang: String = "zh-CN") {
        toggleForTab(tab, targetLang)
    }

    fun clearTranslationForTab(tab: BrowserTabItem) {
        clearForTab(tab)
    }

    /**
     * Toggles immersive block-level bilingual translation on [tab].
     * Turning off cancels any in-flight LLM request and cleanly strips all `<oms-tr>` nodes.
     */
    fun toggleForTab(tab: BrowserTabItem, targetLang: String = "zh-CN") {
        if (tab.bilingualActive) {
            clearForTab(tab)
            return
        }
        val pool = tabPool ?: return
        val client = aiClient ?: return
        if (tab.url.isBlank()) {
            pool.lastToastMessage = "请先打开网页再开启双语对照"
            return
        }

        cancelSessionOnly(tab.tabId)
        val docId = tab.documentId
        val signal = CancellationSignal()
        tab.bilingualActive = true
        tab.bilingualStatusText = "正在提取可翻译段落…"

        lateinit var session: TabTranslationSession
        val job = scope.launch {
            var appliedCount = 0
            try {
                val collected: List<Pair<String, String>> = if (tab.readerModeActive && tab.readerSnapshot != null) {
                    tab.readerSnapshot!!.blocks
                        .filter { it.tag != "pre" && it.tag != "table" }
                        .map { it.anchorId to it.plainText }
                        .take(DEFAULT_MAX_BLOCKS)
                } else {
                    val rawJson = pool.evaluateJs(
                        tab,
                        BrowserDocumentScripts.buildCollectTranslatableBlocksScript(DEFAULT_MAX_BLOCKS)
                    )
                    parseCollectedBlocksJson(rawJson)
                }

                if (tab.documentId != docId || !tab.bilingualActive) return@launch

                val eligible = collected.filter { (_, text) -> shouldTranslateBlock(text, targetLang) }
                if (eligible.isEmpty()) {
                    tab.bilingualActive = false
                    tab.bilingualStatusText = ""
                    pool.lastToastMessage = "当前页面已为目标语言或未识别到可翻译正文段落"
                    return@launch
                }

                val total = eligible.size
                tab.bilingualStatusText = "双语译文中 (0/$total)…"

                val liveConfigured = client.loadConfig().isLiveModelConfigured
                val hasUncached = withContext(Dispatchers.IO) {
                    eligible.any { (_, text) ->
                        db.getTranslationCache(computeTextHash(text), targetLang).isNullOrBlank()
                    }
                }

                if (hasUncached && !liveConfigured) {
                    // Apply any cached blocks first, then inform user if model key is missing
                    val cachedOnly = withContext(Dispatchers.IO) {
                        val map = LinkedHashMap<String, String>()
                        for ((anchorId, text) in eligible) {
                            val cached = db.getTranslationCache(computeTextHash(text), targetLang)
                            if (!cached.isNullOrBlank()) map[anchorId] = cached
                        }
                        map
                    }
                    if (cachedOnly.isNotEmpty() && tab.documentId == docId && tab.bilingualActive) {
                        applyBatchToTab(pool, tab, cachedOnly)
                        appliedCount = cachedOnly.size
                        tab.bilingualStatusText = "双语缓存 · 已译 $appliedCount/$total 段"
                        pool.lastToastMessage = "已恢复 $appliedCount 段本地译文；配置 API Key 可翻译其余段落"
                    } else {
                        tab.bilingualActive = false
                        tab.bilingualStatusText = ""
                        pool.lastToastMessage = "请先在设置中心配置 Gemini 或 OpenAI Key 以启用双语对照"
                    }
                    return@launch
                }

                translateBlocksWithCache(
                    blocks = eligible,
                    targetLang = targetLang,
                    translator = { batch ->
                        withContext(Dispatchers.IO) {
                            client.translateBlocksBlocking(batch, targetLang = targetLang, signal = signal)
                        }
                    },
                    onBatchReady = { batchMap ->
                        if (tab.documentId != docId || !tab.bilingualActive) return@translateBlocksWithCache
                        applyBatchToTab(pool, tab, batchMap)
                        appliedCount += batchMap.size
                        tab.bilingualStatusText = if (appliedCount >= total) {
                            "双语对照 · 已译 $appliedCount 段"
                        } else {
                            "双语译文中 ($appliedCount/$total)…"
                        }
                    }
                )

                if (tab.documentId == docId && tab.bilingualActive) {
                    if (appliedCount > 0) {
                        tab.bilingualStatusText = "双语对照 · 已译 $appliedCount 段"
                    } else {
                        tab.bilingualActive = false
                        tab.bilingualStatusText = ""
                        pool.lastToastMessage = "模型未返回有效段落译文，请稍后重试"
                    }
                }
            } catch (_: CancellationException) {
                // Cleanly cancelled by toggle-off or navigation
            } catch (_: OperationCanceledException) {
                // Cleanly cancelled via CancellationSignal
            } catch (err: Throwable) {
                if (tab.documentId == docId) {
                    if (appliedCount == 0) {
                        tab.bilingualActive = false
                        tab.bilingualStatusText = ""
                    } else {
                        tab.bilingualStatusText = "双语对照 · 已译 $appliedCount 段"
                    }
                    pool.lastToastMessage = "双语翻译失败：${err.message ?: "请检查网络或模型配置"}"
                }
            } finally {
                sessions.remove(tab.tabId, session)
            }
        }
        session = TabTranslationSession(job = job, signal = signal)
        sessions[tab.tabId] = session
    }

    /**
     * Cancels any running translation job and removes all `<oms-tr data-oms-tr="1">` nodes from DOM.
     */
    fun clearForTab(tab: BrowserTabItem) {
        cancelSessionOnly(tab.tabId)
        tab.bilingualActive = false
        tab.bilingualStatusText = ""
        tab.bilingualTranslations = emptyMap()
        val pool = tabPool ?: return
        if (tab.webView != null) {
            scope.launch {
                runCatching {
                    pool.evaluateJs(tab, BrowserDocumentScripts.buildClearBlockTranslationsScript())
                }
            }
        }
    }

    /**
     * Cancels any running translation job and resets Compose state without touching the DOM
     * (used during `onPageStarted` or `closeTab`).
     */
    fun cancelForTab(tab: BrowserTabItem) {
        cancelSessionOnly(tab.tabId)
        tab.bilingualActive = false
        tab.bilingualStatusText = ""
        tab.bilingualTranslations = emptyMap()
    }

    private fun cancelSessionOnly(tabId: String) {
        sessions.remove(tabId)?.let { active ->
            runCatching { active.signal.cancel() }
            active.job.cancel()
        }
    }

    private suspend fun applyBatchToTab(
        pool: BrowserTabPool,
        tab: BrowserTabItem,
        batchMap: Map<String, String>
    ) {
        if (batchMap.isEmpty()) return
        tab.bilingualTranslations = tab.bilingualTranslations + batchMap
        if (tab.webView != null) {
            val entriesJson = encodeEntriesJson(batchMap)
            pool.evaluateJs(tab, BrowserDocumentScripts.buildApplyBlockTranslationsScript(entriesJson))
        }
    }
}
