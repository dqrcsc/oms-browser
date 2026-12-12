package com.oms.browser.ai

import android.net.Uri
import org.json.JSONObject

enum class SearchEngineTarget(val shortLabel: String, val description: String) {
    AUTO_AI("自动", "按关键词在本机选择搜索引擎"),
    GOOGLE("Google", "Google 全球搜索（走内置代理）"),
    ARXIV("arXiv", "arXiv 论文检索（默认展开摘要）"),
    SCHOLAR("Scholar", "Google Scholar 学术文献检索"),
    GITHUB("GitHub", "GitHub 开源仓库检索"),
    BING("Bing", "必应国内直连搜索")
}

data class ResolvedSearchPlan(
    val originalInput: String,
    val transcript: String,
    val resolvedEngine: SearchEngineTarget,
    val rewrittenQuery: String,
    val targetUrl: String,
    val summaryBadge: String,
    val usedAiModel: Boolean,
    val suggestResultDigest: Boolean
)

/**
 * Routes natural-language voice or text queries directly to Google, arXiv, Google Scholar, GitHub,
 * or Bing — combining fast LLM query rewriting (translating colloquial Chinese technical queries
 * into high-recall academic/developer search syntax) with zero-latency deterministic fallbacks.
 */
object AiSearchRouter {

    private val DOMAIN_LIKE_REGEX = Regex(
        """^(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,}(?:/[^\s]*)?$"""
    )

    private val RECENCY_HINT_REGEX = Regex(
        """(最近|最新|近期|近半年|今年|本月|202[5-9]|latest|recent|newest)""",
        RegexOption.IGNORE_CASE
    )

    private val ARXIV_INTENT_REGEX = Regex(
        """(\barxiv\b|预印本|论文|paper|papers)""",
        RegexOption.IGNORE_CASE
    )

    private val SCHOLAR_INTENT_REGEX = Regex(
        """(\bscholar\b|谷歌学术|学术搜索|文献综述|高引文献)""",
        RegexOption.IGNORE_CASE
    )

    private val GITHUB_INTENT_REGEX = Regex(
        """(\bgithub\b|开源项目|开源仓库|开源库|代码库|\brepo\b)""",
        RegexOption.IGNORE_CASE
    )

    private val GOOGLE_EXPLICIT_REGEX = Regex(
        """(\bgoogle\b|谷歌搜|谷歌一下|用google|去google)""",
        RegexOption.IGNORE_CASE
    )

    private val BING_EXPLICIT_REGEX = Regex(
        """(\bbing\b|必应搜|必应一下)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Checks whether a given URL is a search or scholarly result page where 1-tap AI digest is helpful.
     */
    fun detectResultPageBadge(url: String): String? {
        if (url.isBlank()) return null
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase().orEmpty()
        val path = parsed.path?.lowercase().orEmpty()
        return when {
            host.endsWith("arxiv.org") && (path.startsWith("/search") || path.startsWith("/list")) ->
                "arXiv 论文列表"
            host == "scholar.google.com" && path.startsWith("/scholar") ->
                "Scholar 学术结果"
            (host == "www.google.com" || host == "google.com") && path.startsWith("/search") ->
                "Google 搜索结果"
            host == "github.com" && path.startsWith("/search") ->
                "GitHub 搜索结果"
            else -> null
        }
    }

    /**
     * Builds a tailored companion question for summarizing top search results or arXiv abstracts.
     */
    fun buildResultDigestPrompt(url: String): String {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return when {
            host.endsWith("arxiv.org") || host == "scholar.google.com" ->
                "请逐篇提炼本页前排论文的：1) 中文核心创新点与方法（一句话）；2) 英文原题与作者/时间；3) 最值得精读的 1-2 篇推荐理由，并附原句引文。"
            host == "github.com" ->
                "请对比提炼本页前排开源仓库的核心定位、技术栈差异、活跃度线索与选型建议。"
            else ->
                "请综合提炼本页前排搜索结果的核心结论、关键事实数据与不同来源的重点信息。"
        }
    }

    /**
     * Checks if raw input is already an explicit URL or bare domain (skipping AI rewrite for 0ms navigation).
     */
    fun tryResolveDirectUrl(rawInput: String, preferredEngine: SearchEngineTarget): ResolvedSearchPlan? {
        if (preferredEngine != SearchEngineTarget.AUTO_AI) return null
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.contains(' ') || trimmed.contains('\n')) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return ResolvedSearchPlan(
                originalInput = rawInput,
                transcript = trimmed,
                resolvedEngine = SearchEngineTarget.AUTO_AI,
                rewrittenQuery = trimmed,
                targetUrl = trimmed,
                summaryBadge = "直达网址",
                usedAiModel = false,
                suggestResultDigest = detectResultPageBadge(trimmed) != null
            )
        }
        if (DOMAIN_LIKE_REGEX.matches(trimmed)) {
            val fullUrl = "https://$trimmed"
            return ResolvedSearchPlan(
                originalInput = rawInput,
                transcript = trimmed,
                resolvedEngine = SearchEngineTarget.AUTO_AI,
                rewrittenQuery = trimmed,
                targetUrl = fullUrl,
                summaryBadge = "直达网址",
                usedAiModel = false,
                suggestResultDigest = detectResultPageBadge(fullUrl) != null
            )
        }
        return null
    }

    /**
     * Resolves a natural-language text input using LLM rewrite when configured & beneficial,
     * falling back immediately to [resolveDeterministically] on offline/timeout/short ASCII queries.
     */
    fun resolveSmartTextBlocking(
        rawInput: String,
        preferredEngine: SearchEngineTarget,
        hasProxyNodes: Boolean,
        aiClient: BrowserAiClient?,
        request: android.os.CancellationSignal? = null
    ): ResolvedSearchPlan {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return ResolvedSearchPlan("", "", SearchEngineTarget.GOOGLE, "", "", "", false, false)
        }

        tryResolveDirectUrl(trimmed, preferredEngine)?.let { return it }

        val shouldInvokeLlm = aiClient?.loadConfig()?.isLiveModelConfigured == true &&
            (request != null || shouldUseAiRewrite(trimmed, preferredEngine))

        if (shouldInvokeLlm && aiClient != null) {
            val llmPlan = runCatching {
                val rawJson = aiClient.routeTextSearchIntentBlocking(trimmed, preferredEngine, request)
                parseModelSearchPlanJson(
                    rawModelJson = rawJson,
                    originalInput = trimmed,
                    fallbackTranscript = trimmed,
                    preferredEngine = preferredEngine,
                    hasProxyNodes = hasProxyNodes
                )
            }.getOrNull()
            if (llmPlan != null && llmPlan.targetUrl.isNotBlank()) {
                return llmPlan
            }
        }

        return resolveDeterministically(
            rawInput = trimmed,
            preferredEngine = preferredEngine,
            hasProxyNodes = hasProxyNodes
        )
    }

    /**
     * Resolves spoken `16kHz` WAV audio directly via Gemini multimodal audio understanding (single round-trip),
     * or via OpenAI Whisper transcription + search routing.
     */
    fun resolveVoiceWavBlocking(
        wavBytes: ByteArray,
        preferredEngine: SearchEngineTarget,
        hasProxyNodes: Boolean,
        aiClient: BrowserAiClient
    ): ResolvedSearchPlan {
        val cfg = aiClient.loadConfig()
        check(cfg.isLiveModelConfigured) { "尚未配置语音大模型密钥，请在分流或诊断台一键导入 Gemini / OpenAI Key" }

        return when (cfg.provider) {
            AiProviderKind.GEMINI -> {
                val rawJson = aiClient.routeGeminiVoiceSearchBlocking(wavBytes, preferredEngine)
                parseModelSearchPlanJson(
                    rawModelJson = rawJson,
                    originalInput = "[语音指令]",
                    fallbackTranscript = "",
                    preferredEngine = preferredEngine,
                    hasProxyNodes = hasProxyNodes
                ) ?: throw IllegalStateException("未能从语音中识别出有效搜索词，请重试")
            }
            AiProviderKind.OPENAI_COMPAT -> {
                val transcript = aiClient.transcribeOpenAiAudioBlocking(wavBytes).trim()
                check(transcript.isNotEmpty()) { "语音转写结果为空，请重试" }
                resolveSmartTextBlocking(
                    rawInput = transcript,
                    preferredEngine = preferredEngine,
                    hasProxyNodes = hasProxyNodes,
                    aiClient = aiClient
                )
            }
            AiProviderKind.OFFLINE_FIXTURE -> error("Unreachable")
        }
    }

    /**
     * Deterministic zero-network search intent parser & URL builder.
     */
    fun resolveDeterministically(
        rawInput: String,
        preferredEngine: SearchEngineTarget = SearchEngineTarget.AUTO_AI,
        hasProxyNodes: Boolean = true
    ): ResolvedSearchPlan {
        val trimmed = rawInput.trim()
        tryResolveDirectUrl(trimmed, preferredEngine)?.let { return it }

        val sortByDate = RECENCY_HINT_REGEX.containsMatchIn(trimmed)
        val engine = if (preferredEngine != SearchEngineTarget.AUTO_AI) {
            preferredEngine
        } else {
            when {
                ARXIV_INTENT_REGEX.containsMatchIn(trimmed) -> SearchEngineTarget.ARXIV
                SCHOLAR_INTENT_REGEX.containsMatchIn(trimmed) -> SearchEngineTarget.SCHOLAR
                GITHUB_INTENT_REGEX.containsMatchIn(trimmed) -> SearchEngineTarget.GITHUB
                BING_EXPLICIT_REGEX.containsMatchIn(trimmed) -> SearchEngineTarget.BING
                GOOGLE_EXPLICIT_REGEX.containsMatchIn(trimmed) -> SearchEngineTarget.GOOGLE
                hasProxyNodes -> SearchEngineTarget.GOOGLE
                else -> SearchEngineTarget.BING
            }
        }

        val cleanedQuery = stripColloquialIntentNoise(trimmed, engine).ifBlank { trimmed }
        val url = buildEngineSearchUrl(engine, cleanedQuery, sortByDate = sortByDate)
        val badge = "${engine.shortLabel} · ${cleanedQuery.take(28)}"
        return ResolvedSearchPlan(
            originalInput = rawInput,
            transcript = trimmed,
            resolvedEngine = engine,
            rewrittenQuery = cleanedQuery,
            targetUrl = url,
            summaryBadge = badge,
            usedAiModel = false,
            suggestResultDigest = engine in setOf(
                SearchEngineTarget.ARXIV,
                SearchEngineTarget.SCHOLAR,
                SearchEngineTarget.GOOGLE,
                SearchEngineTarget.GITHUB
            )
        )
    }

    fun buildEngineSearchUrl(
        engine: SearchEngineTarget,
        query: String,
        sortByDate: Boolean = false
    ): String {
        val encoded = encodeQueryComponent(query.trim())
        return when (engine) {
            SearchEngineTarget.ARXIV -> buildString {
                append("https://arxiv.org/search/?query=")
                append(encoded)
                append("&searchtype=all&abstracts=show&size=25")
                if (sortByDate) {
                    append("&order=-announced_date_first")
                }
            }
            SearchEngineTarget.SCHOLAR -> buildString {
                append("https://scholar.google.com/scholar?q=")
                append(encoded)
                if (sortByDate) {
                    append("&scisbd=1")
                }
            }
            SearchEngineTarget.GITHUB -> buildString {
                append("https://github.com/search?q=")
                append(encoded)
                append("&type=repositories")
                if (sortByDate) {
                    append("&s=updated&o=desc")
                }
            }
            SearchEngineTarget.BING -> "https://cn.bing.com/search?q=$encoded"
            SearchEngineTarget.GOOGLE, SearchEngineTarget.AUTO_AI -> "https://www.google.com/search?q=$encoded"
        }
    }

    fun parseModelSearchPlanJson(
        rawModelJson: String,
        originalInput: String,
        fallbackTranscript: String,
        preferredEngine: SearchEngineTarget,
        hasProxyNodes: Boolean
    ): ResolvedSearchPlan? {
        val cleaned = rawModelJson.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null

        val transcript = obj.optString("transcript").trim().ifBlank { fallbackTranscript }
        val directUrl = obj.optString("directUrl").trim()
        if ( preferredEngine == SearchEngineTarget.AUTO_AI &&
            (directUrl.startsWith("https://") || directUrl.startsWith("http://"))
        ) {
            return ResolvedSearchPlan(
                originalInput = originalInput,
                transcript = transcript.ifBlank { directUrl },
                resolvedEngine = SearchEngineTarget.AUTO_AI,
                rewrittenQuery = directUrl,
                targetUrl = directUrl,
                summaryBadge = obj.optString("summaryBadge").trim().ifBlank { "AI 直达网址" },
                usedAiModel = true,
                suggestResultDigest = detectResultPageBadge(directUrl) != null
            )
        }

        val engineRaw = obj.optString("engine").trim().uppercase()
        val parsedEngine = if (preferredEngine != SearchEngineTarget.AUTO_AI) {
            preferredEngine
        } else {
            when (engineRaw) {
                "ARXIV" -> SearchEngineTarget.ARXIV
                "SCHOLAR", "GOOGLE_SCHOLAR" -> SearchEngineTarget.SCHOLAR
                "GITHUB" -> SearchEngineTarget.GITHUB
                "BING" -> SearchEngineTarget.BING
                "GOOGLE" -> if (hasProxyNodes || GOOGLE_EXPLICIT_REGEX.containsMatchIn(transcript)) {
                    SearchEngineTarget.GOOGLE
                } else {
                    SearchEngineTarget.BING
                }
                else -> if (hasProxyNodes) SearchEngineTarget.GOOGLE else SearchEngineTarget.BING
            }
        }

        val rewritten = obj.optString("rewrittenQuery").trim()
            .ifBlank { stripColloquialIntentNoise(transcript, parsedEngine) }
            .ifBlank { transcript }
        if (rewritten.isBlank()) return null

        val sortByDate = obj.optBoolean("sortByDate", RECENCY_HINT_REGEX.containsMatchIn(transcript))
        val targetUrl = buildEngineSearchUrl(parsedEngine, rewritten, sortByDate)
        val badge = obj.optString("summaryBadge").trim()
            .ifBlank { "✦ ${parsedEngine.shortLabel} · ${rewritten.take(28)}" }

        return ResolvedSearchPlan(
            originalInput = originalInput,
            transcript = transcript,
            resolvedEngine = parsedEngine,
            rewrittenQuery = rewritten,
            targetUrl = targetUrl,
            summaryBadge = badge,
            usedAiModel = true,
            suggestResultDigest = true
        )
    }

    private fun shouldUseAiRewrite(input: String, preferredEngine: SearchEngineTarget): Boolean {
        val hasChinese = input.any { it.code in 0x4E00..0x9FFF }
        if (preferredEngine in setOf(SearchEngineTarget.ARXIV, SearchEngineTarget.SCHOLAR, SearchEngineTarget.GITHUB) && hasChinese) {
            // Academic / repo search in Chinese strongly benefits from English technical term expansion!
            return true
        }
        if (input.length >= 8 && (hasChinese || input.count { it == ' ' } >= 3)) {
            return true
        }
        if (ARXIV_INTENT_REGEX.containsMatchIn(input) ||
            SCHOLAR_INTENT_REGEX.containsMatchIn(input) ||
            GITHUB_INTENT_REGEX.containsMatchIn(input) ||
            GOOGLE_EXPLICIT_REGEX.containsMatchIn(input)
        ) {
            return true
        }
        return false
    }

    internal fun stripColloquialIntentNoise(raw: String, engine: SearchEngineTarget): String {
        var s = raw.trim()
        // Strip leading prefix colons like "arxiv: xxx" or "google: xxx"
        s = s.replace(Regex("""^(arxiv|scholar|github|google|bing|论文|学术)\s*[:：]\s*""", RegexOption.IGNORE_CASE), "")
        // Strip conversational Chinese prefixes
        s = s.replace(
            Regex("""^(请帮我|帮我|麻烦帮我|请|去|在|用)?\s*(在\s*(google|谷歌|arxiv|github|scholar|必应)\s*(上|里|中)?)?\s*(搜索一下|搜一下|查找一下|找一下|查一下|看看|检索一下|搜索|检索|查找|搜|找|查)\s*(关于|有关)?"""),
            ""
        )
        if (engine == SearchEngineTarget.ARXIV || engine == SearchEngineTarget.SCHOLAR) {
            s = s.replace(Regex("""(最近半年|近半年|最近|最新|近期)(关于|有关)?"""), " ")
            s = s.replace(Regex("""的?\s*(arxiv)?\s*(高引)?\s*(预印本|论文|文献|papers?|articles?)\s*$""", RegexOption.IGNORE_CASE), "")
            s = s.replace(Regex("""\barxiv\b""", RegexOption.IGNORE_CASE), " ")
        } else if (engine == SearchEngineTarget.GITHUB) {
            s = s.replace(Regex("""的?\s*(github)?\s*(开源项目|开源仓库|开源库|代码仓库)\s*$""", RegexOption.IGNORE_CASE), "")
            s = s.replace(Regex("""\bgithub\b""", RegexOption.IGNORE_CASE), " ")
        } else if (engine == SearchEngineTarget.GOOGLE) {
            s = s.replace(Regex("""^(google|谷歌)\s*""", RegexOption.IGNORE_CASE), "")
        }
        s = s.replace(Regex("""[。？！?!，,]+$"""), "")
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun encodeQueryComponent(raw: String): String {
        return runCatching {
            Uri.encode(raw) ?: java.net.URLEncoder.encode(raw, "UTF-8")
        }.getOrElse {
            java.net.URLEncoder.encode(raw, "UTF-8")
        }
    }
}
