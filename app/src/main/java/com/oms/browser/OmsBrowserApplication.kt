package com.oms.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.BrowserAiClient
import com.oms.browser.ai.ResolvedSearchPlan
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ai.VoiceCaptureController
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.OmsHostBridgeClient
import com.oms.browser.ota.BrowserOtaManager
import com.oms.browser.page.AdAndSchemeGuard
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.protocol.BrowserAgentEngine
import com.oms.browser.protocol.BrowserPersistentDiskState
import com.oms.browser.protocol.DurableProtocolStoreIo
import com.oms.browser.protocol.FaultInjectionController
import com.oms.browser.protocol.QingJianPersistentDiskState
import com.oms.browser.protocol.QingJianTaskCoordinator
import com.oms.browser.proxy.BrowserStrictProxyGateway
import com.oms.browser.proxy.RouteAction
import com.oms.browser.proxy.StrictHostRuleEngine
import com.oms.browser.settings.BrowserSettingsStore
import com.oms.browser.system.DefaultBrowserHelper
import com.oms.browser.tabs.BilingualTranslationManager
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.BrowserTabPool
import com.oms.browser.tabs.SnapshotMonitorManager
import com.oms.browser.tabs.YoutubeSubtitleController
import com.oms.browser.tabs.TabPlane
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.vault.VaultRelatedLookupManager
import com.oms.core.proxy.SmartRegionRouter
import com.oms.core.proxy.SubscriptionParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class BookmarkEntry(
    val url: String,
    val title: String,
    val addedAtMs: Long = System.currentTimeMillis()
)

data class HistoryEntry(
    val url: String,
    val title: String,
    val visitedAtMs: Long = System.currentTimeMillis()
)

data class VaultCuratedNote(
    val id: String,
    val title: String,
    val url: String,
    val summaryMarkdown: String,
    val savedAtMs: Long = System.currentTimeMillis()
)

data class QuickLaunchSiteEntry(
    val label: String,
    val url: String,
    val monogram: String,
    val tintHex: Long,
    val isProxied: Boolean
)

class OmsBrowserApplication : Application() {
    lateinit var runtime: BrowserRuntimeHub
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Load the provider alongside runtime construction. Proxy setup and WebView navigation
        // still run through the normal main-thread gate.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WebView.getWebViewClassLoader()
            } catch (e: RuntimeException) {
                android.util.Log.w("OmsBrowser", "Could not preload the WebView provider", e)
            }
        }
        runtime = BrowserRuntimeHub(this)
        runtime.initializeAsync()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::runtime.isInitialized && (level in TRIM_MEMORY_RUNNING_LOW..TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= TRIM_MEMORY_BACKGROUND)) {
            runtime.tabPool.trimBackgroundTabs(underPressure = true)
        }
    }

    companion object {
        @Volatile
        var instance: OmsBrowserApplication? = null
            private set
    }
}

class BrowserRuntimeHub(private val appContext: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = appContext.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE)
    private val stateDir: File = File(appContext.filesDir, "state").apply { mkdirs() }
    val db = OmsBrowserDb(appContext)
    val hostBridge = OmsHostBridgeClient(appContext)
    val macChromeHandoff = MacChromeHandoffManager(appContext, db, hostBridge::call)

    val ruleEngine = StrictHostRuleEngine()
    val router = SmartRegionRouter(initialNodes = emptyList())
    val proxyGateway = BrowserStrictProxyGateway(router = router, ruleEngine = ruleEngine)
    val adAndSchemeGuard = AdAndSchemeGuard()
    val settings = BrowserSettingsStore(appContext)
    val aiClient = BrowserAiClient(appContext, proxyGateway)
    val otaManager = BrowserOtaManager(appContext, scope, proxyGateway)
    val voiceController by lazy { VoiceCaptureController(appContext, scope) }
    val ambientVault = AmbientVaultManager(
        appContext = appContext,
        scope = scope,
        settings = settings,
        aiClient = aiClient,
        onRecordLocalCuratedNote = { title, url, summaryMd ->
            saveNoteToVault(title, url, summaryMd, handoffToQingJianApp = false)
        },
        db = db,
        bridgeCall = hostBridge::call,
        loadOnInit = false
    )
    val vaultRelatedLookup = VaultRelatedLookupManager(
        scope = scope,
        bridgeCall = hostBridge::call
    )

    // Optional instrumentation callback. No page content, URLs or input values.
    internal var interactionObserver: ((String) -> Unit)? = null
    var isAppInForeground by mutableStateOf(false)

    var isDefaultBrowser by mutableStateOf(false)
        private set
    var defaultBrowserPromptDismissed by mutableStateOf(false)
        private set

    val faultController = FaultInjectionController()
    val browserDisk = BrowserPersistentDiskState()
    val localCoordinatorDisk = QingJianPersistentDiskState()
    private val pendingStartupNavigation = AtomicReference<StartupNavigation?>()
    private var loadingTabSession = false
    private var deferredTabWrite = false
    private val tabsFileLock = Any()
    private val protocolFlushLock = Any()

    @Volatile
    private var tabsPersistJob: Job? = null

    @Volatile
    private var browserStateFlushJob: Job? = null

    @Volatile
    private var coordinatorStateFlushJob: Job? = null

    internal var tabsPersistDebounceMs: Long = 450L
    internal var protocolFlushDebounceMs: Long = 250L

    val agentEngine = BrowserAgentEngine(
        disk = browserDisk,
        faultController = faultController,
        persistenceFile = File(stateDir, "browser_agent_state.json"),
        loadOnInit = false,
        persistScheduler = { flush -> scheduleProtocolFlush(isCoordinator = false, flush = flush) }
    )
    val localCoordinator = QingJianTaskCoordinator(
        disk = localCoordinatorDisk,
        browserEngine = agentEngine,
        faultController = faultController,
        persistenceFile = File(stateDir, "coordinator_state.json"),
        loadOnInit = false,
        persistScheduler = { flush -> scheduleProtocolFlush(isCoordinator = true, flush = flush) }
    )

    val tabPool = BrowserTabPool(appContext, this)
    val youtubeSubtitles = YoutubeSubtitleController(appContext, scope, tabPool, aiClient)
    val bilingualTranslator = BilingualTranslationManager(scope, db, tabPool, aiClient)
    val sessionDownloads by lazy { com.oms.browser.ipc.SessionDownloads(tabPool, proxyGateway) }
    val snapshotMonitor = SnapshotMonitorManager(scope, db, tabPool)
    val externalVerification by lazy { com.oms.browser.ipc.ExternalVerification(appContext, this) }
    val exploreController by lazy { com.oms.browser.ipc.BrowserExploreController(appContext, this) }
    val tabComparison by lazy { com.oms.browser.tabs.MobileTabComparison(this) }
    val snapshotsDir: File = File(appContext.filesDir, "snapshots").apply { mkdirs() }
    val downloadsDir: File = File(appContext.filesDir, "downloads").apply { mkdirs() }
    val downloadFiles = com.oms.browser.system.DownloadFiles(downloadsDir)
    val faviconStore = com.oms.browser.system.FaviconStore(appContext, scope)

    private val proxyGateDeferred = CompletableDeferred<Boolean>()
    private val persistedStateDeferred = CompletableDeferred<Boolean>()

    var isPersistedStateLoaded by mutableStateOf(false)
        private set

    var proxyOverrideSupported by mutableStateOf(false)
        private set
    var proxyReadyStatus by mutableStateOf("正在初始化按站代理门禁…")
        private set
    var webViewProviderSummary by mutableStateOf("检测中…")
        private set
    var proxyStateVersion by mutableStateOf(0)
        private set

    val proxyNodeCount: Int
        get() = router.allNodesSnapshot().size

    fun notifyProxyStateChanged() {
        proxyStateVersion++
    }

    fun selectProxyRouting(pinnedKey: String?) {
        if (pinnedKey.isNullOrBlank()) {
            router.setRoutingPolicy("rule", null)
            prefs.edit().remove("pinned_node_key").apply()
        } else {
            router.setRoutingPolicy("manual", pinnedKey)
            prefs.edit().putString("pinned_node_key", pinnedKey).apply()
        }
        proxyGateway.evictAllConnections()
        proxyStateVersion++
    }

    suspend fun probeAllProxyNodes() {
        withContext(Dispatchers.IO) {
            runCatching { router.healthCheckAll(concurrency = 8, timeoutMs = 4000) }
        }
        proxyStateVersion++
    }

    val bookmarks = mutableStateListOf<BookmarkEntry>()
    val history = mutableStateListOf<HistoryEntry>()
    val curatedVaultNotes = mutableStateListOf<VaultCuratedNote>()
    val quickSites = mutableStateListOf<QuickLaunchSiteEntry>()

    companion object {
        private const val PREF_QUICK_SITES_V1 = "custom_quick_sites_v1"

        val DEFAULT_QUICK_SITES: List<QuickLaunchSiteEntry> = listOf(
            QuickLaunchSiteEntry("Google", "https://www.google.com", "G", 0xFF3B82F6L, true),
            QuickLaunchSiteEntry("GitHub", "https://github.com", "GH", 0xFF6366F1L, true),
            QuickLaunchSiteEntry("YouTube", "https://m.youtube.com", "YT", 0xFFEF4444L, true),
            QuickLaunchSiteEntry("AI Studio", "https://aistudio.google.com", "AI", 0xFF14B8A6L, true),
            QuickLaunchSiteEntry("X 动态", "https://x.com", "X", 0xFF0EA5E9L, true),
            QuickLaunchSiteEntry("ArXiv", "https://arxiv.org", "Ar", 0xFFD97706L, true),
            QuickLaunchSiteEntry("飞书文档", "https://www.feishu.cn/drive/home/", "飞", 0xFF10B981L, false),
            QuickLaunchSiteEntry("知乎", "https://www.zhihu.com", "知", 0xFF2563EBL, false)
        )

        private val QUICK_SITE_TINT_PALETTE = longArrayOf(
            0xFF3B82F6L,
            0xFF6366F1L,
            0xFF14B8A6L,
            0xFF0EA5E9L,
            0xFFD97706L,
            0xFF10B981L,
            0xFFEC4899L,
            0xFF8B5CF6L
        )
    }

    init {
        loadQuickSitesFromPrefs()
    }

    private val directSubscriptionClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun initializeAsync() {
        // Keep only tiny SharedPreferences rule reads on the main thread so the proxy gate knows
        // immediately whether strict proxy rules exist; heavy DB, subscription, and JSON I/O run on IO.
        loadFastSyncRulesFromPrefs()
        refreshDefaultBrowserState()
        detectWebViewPackage()
        loadingTabSession = true
        registerNetworkSwitchCallback()

        startAsyncPersistedStateLoad()

        val supported = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        proxyOverrideSupported = supported
        if (!supported) {
            if (ruleEngine.hasAnyStrictProxyRules()) {
                proxyReadyStatus = "系统 WebView 不支持 PROXY_OVERRIDE，受保护浏览已暂停"
                proxyGateDeferred.complete(false)
            } else {
                proxyReadyStatus = "系统 WebView 不支持按站代理覆盖（当前仅无强制规则直连）"
                proxyGateDeferred.complete(true)
            }
            return
        }

        val port = proxyGateway.start(0)
        val proxyConfig = ProxyConfig.Builder()
            .removeImplicitRules()
            .addProxyRule("http://127.0.0.1:$port")
            .build()

        runCatching {
            ProxyController.getInstance().setProxyOverride(
                proxyConfig,
                { r -> r.run() },
                {
                    proxyReadyStatus = "按站代理门禁已就绪 (127.0.0.1:$port · 407 鉴权隔离)"
                    if (!proxyGateDeferred.isCompleted) {
                        proxyGateDeferred.complete(true)
                    }
                    scope.launch {
                        delay(2200L)
                        otaManager.checkForUpdates(manual = false)
                    }
                }
            )
        }.onFailure { err ->
            proxyReadyStatus = "代理门禁挂载失败：${err.message}"
            if (!proxyGateDeferred.isCompleted) {
                proxyGateDeferred.complete(!ruleEngine.hasAnyStrictProxyRules())
            }
        }
    }

    suspend fun awaitProxyGateReady(): Boolean = proxyGateDeferred.await()

    suspend fun awaitPersistedStateLoaded(): Boolean = persistedStateDeferred.await()

    fun refreshDefaultBrowserState() {
        isDefaultBrowser = DefaultBrowserHelper.isDefaultBrowser(appContext)
        defaultBrowserPromptDismissed = DefaultBrowserHelper.isHomePromptDismissed(appContext)
    }

    fun dismissDefaultBrowserPrompt() {
        DefaultBrowserHelper.setHomePromptDismissed(appContext, true)
        defaultBrowserPromptDismissed = true
    }

    suspend fun executeSmartSearch(
        rawInput: String,
        preferredEngine: SearchEngineTarget = SearchEngineTarget.AUTO_AI,
        targetTab: BrowserTabItem? = null,
        aiRequest: android.os.CancellationSignal? = null
    ): ResolvedSearchPlan {
        val engine = if (preferredEngine == SearchEngineTarget.AUTO_AI) settings.defaultSearchEngine else preferredEngine
        val document = targetTab?.documentId
        val direct = AiSearchRouter.tryResolveDirectUrl(rawInput, SearchEngineTarget.AUTO_AI)
        val plan = when {
            direct != null -> direct
            aiRequest == null || targetTab?.isIncognito == true ->
                AiSearchRouter.resolveDeterministically(rawInput, engine, proxyNodeCount > 0)
            else -> withContext(Dispatchers.IO) {
                AiSearchRouter.resolveSmartTextBlocking(rawInput, engine, proxyNodeCount > 0, aiClient, aiRequest)
            }
        }
        if (aiRequest?.isCanceled != true && plan.targetUrl.isNotBlank() &&
            (targetTab == null || (tabPool.activeTab === targetTab && targetTab.documentId == document))
        ) {
            tabPool.openOrNavigateSearchPlan(plan, targetTab)
        }
        return plan
    }

    suspend fun executeVoiceWavSearch(
        wavBytes: ByteArray,
        preferredEngine: SearchEngineTarget = SearchEngineTarget.AUTO_AI,
        targetTab: BrowserTabItem? = null
    ): ResolvedSearchPlan {
        check(targetTab?.isIncognito != true) { "无痕模式不发送录音到 AI 模型" }
        val plan = withContext(Dispatchers.IO) {
            AiSearchRouter.resolveVoiceWavBlocking(
                wavBytes = wavBytes,
                preferredEngine = preferredEngine,
                hasProxyNodes = proxyNodeCount > 0,
                aiClient = aiClient
            )
        }
        if (plan.targetUrl.isNotBlank()) {
            tabPool.openOrNavigateSearchPlan(plan, targetTab)
        }
        return plan
    }

    private fun detectWebViewPackage() {
        runCatching {
            val pkg = WebView.getCurrentWebViewPackage()
            webViewProviderSummary = if (pkg != null) {
                "${pkg.packageName} (${pkg.versionName})"
            } else {
                "未知 WebView 提供方"
            }
        }.onFailure {
            webViewProviderSummary = "读取 WebView 版本失败"
        }
    }

    private fun registerNetworkSwitchCallback() {
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    proxyGateway.evictAllConnections()
                }

                override fun onLost(network: Network) {
                    proxyGateway.evictAllConnections()
                }
            })
        }
    }

    fun importSubscriptionTextOrNodes(rawText: String, enableSubRules: Boolean = false): Int {
        val bundle = SubscriptionParser.parseSubscriptionText(rawText, source = "MANUAL")
        if (bundle.nodes.isNotEmpty()) {
            val cleanNodes = bundle.nodes.map { BrowserStrictProxyGateway.sanitizeNodeForBrowser(it) }
            router.updateNodes(cleanNodes, bundle.rules, bundle.clockOffsetSec)
            ruleEngine.updateSubscriptionRules(bundle.rules)
            ruleEngine.subscriptionRulesEnabled = enableSubRules
            prefs.edit()
                .putString("cached_sub_raw", rawText)
                .putBoolean("sub_rules_enabled", enableSubRules)
                .apply()
            scope.launch {
                proxyStateVersion++
                probeAllProxyNodes()
            }
        }
        return bundle.nodes.size
    }

    suspend fun importSubscriptionFromUrl(subUrl: String, enableSubRules: Boolean = false): Int {
        return withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(subUrl.trim())
                .header("User-Agent", "clash.meta/1.18.0")
                .build()
            directSubscriptionClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                importSubscriptionTextOrNodes(body, enableSubRules)
            }
        }
    }

    /**
     * One-tap smart clipboard config importer: recognizes JSON config bundles, subscription URLs,
     * `ss://` / `trojan://` node lists, or bare Gemini (`AIza...`) / OpenAI (`sk-...`) API keys!
     */
    suspend fun importSmartConfigPayload(rawClipboardText: String): String {
        val text = rawClipboardText.trim()
        if (text.isEmpty()) return "剪贴板为空"

        // 1. JSON bundle: {"subscriptionUrl": "...", "nodes": "...", "provider": "gemini|openai", "apiKey": "...", "baseUrl": "...", "model": "..."}
        if (text.startsWith("{") && text.endsWith("}")) {
            val obj = JSONObject(text)
            val messages = ArrayList<String>()
            val subUrl = obj.optString("subscriptionUrl").trim()
            val rawNodes = obj.optString("nodes").trim()
            if (subUrl.startsWith("http")) {
                val n = importSubscriptionFromUrl(subUrl, obj.optBoolean("enableSubRules", false))
                messages.add("订阅导入 $n 个节点")
            } else if (rawNodes.isNotEmpty()) {
                val n = importSubscriptionTextOrNodes(rawNodes, obj.optBoolean("enableSubRules", false))
                messages.add("导入 $n 个节点")
            }
            val key = obj.optString("apiKey").trim()
            if (key.isNotEmpty()) {
                val provStr = obj.optString("provider", if (key.startsWith("AIza")) "GEMINI" else "OPENAI_COMPAT").uppercase()
                val prov = if (provStr.contains("GEMINI")) AiProviderKind.GEMINI else AiProviderKind.OPENAI_COMPAT
                aiClient.saveConfig(
                    AiEndpointConfig(
                        provider = prov,
                        apiKey = key,
                        baseUrl = obj.optString("baseUrl"),
                        modelName = obj.optString("model")
                    )
                )
                messages.add("已配置 ${prov.name} 模型密钥")
            }
            val otaLan = obj.optString("otaLanUrl").trim()
            if (otaLan.isNotEmpty()) {
                otaManager.macLanManifestUrl = otaLan
                messages.add("已配置局域网更新源")
            }
            val otaRepo = obj.optString("otaGithubRepo").trim()
            if (otaRepo.isNotEmpty()) {
                otaManager.githubRepo = otaRepo
                messages.add("已绑定更新仓库 $otaRepo")
            }
            return messages.joinToString("；").ifEmpty { "未在 JSON 中识别到有效字段" }
        }

        // 1b. Direct Mac LAN OTA manifest URL
        if ((text.startsWith("http://") || text.startsWith("https://")) && text.endsWith("ota-manifest.json", ignoreCase = true)) {
            otaManager.macLanManifestUrl = text
            otaManager.checkForUpdates(manual = true)
            return "已绑定局域网自动更新源并立即检查更新"
        }

        // 2. Bare Gemini API Key
        if (text.startsWith("AIza") && !text.contains(" ") && text.length in 30..60) {
            aiClient.saveConfig(
                AiEndpointConfig(
                    provider = AiProviderKind.GEMINI,
                    apiKey = text,
                    modelName = BrowserAiClient.DEFAULT_GEMINI_MODEL
                )
            )
            return "已自动识别并加密保存 Gemini API Key (${BrowserAiClient.DEFAULT_GEMINI_MODEL})"
        }

        // 3. Bare OpenAI / DeepSeek API Key
        if (text.startsWith("sk-") && !text.contains(" ") && text.length >= 20) {
            val isDeepSeek = text.length < 42
            aiClient.saveConfig(
                AiEndpointConfig(
                    provider = AiProviderKind.OPENAI_COMPAT,
                    apiKey = text,
                    baseUrl = if (isDeepSeek) "https://api.deepseek.com/v1" else "https://api.openai.com/v1",
                    modelName = if (isDeepSeek) "deepseek-chat" else BrowserAiClient.DEFAULT_OPENAI_MODEL
                )
            )
            return "已自动识别并加密保存 API Key"
        }

        // 4. Subscription URL or node URI list
        return if (text.startsWith("http://") || text.startsWith("https://")) {
            val cnt = importSubscriptionFromUrl(text, enableSubRules = false)
            "已从订阅链接导入 $cnt 个节点"
        } else {
            val cnt = importSubscriptionTextOrNodes(text, enableSubRules = false)
            if (cnt > 0) "已从文本导入 $cnt 个节点" else "未能识别剪贴板配置格式"
        }
    }

    fun addStrictProxyRuleAndEvict(hostOrDomain: String, includeSubdomains: Boolean = true) {
        proxyGateway.tightenHostToStrictProxy(hostOrDomain, includeSubdomains)
        persistRules()
    }

    fun removeProxyRule(hostOrDomain: String) {
        ruleEngine.removeUserRule(hostOrDomain)
        proxyGateway.evictConnectionsForHost(hostOrDomain, includeSubdomains = true)
        persistRules()
    }

    fun persistRules() {
        prefs.edit().putString("host_rules_v2", ruleEngine.serializeRules()).apply()
    }

    fun persistSnapshotFile(snapshot: LReadSnapshot): File {
        val safeName = snapshot.snapshotId.replace(Regex("""[^a-zA-Z0-9._-]"""), "_") + ".md"
        val outFile = File(snapshotsDir, safeName)
        outFile.writeText(snapshot.toAnchoredMarkdown(), Charsets.UTF_8)
        return outFile
    }

    // Preserve the order of UI edits when writing bookmarks to SQLite.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val bookmarkWrites = Dispatchers.IO.limitedParallelism(1)

    fun addBookmark(url: String, title: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        val entry = BookmarkEntry(clean, title.ifBlank { clean })
        bookmarks.removeAll { it.url == clean }
        bookmarks.add(0, entry)
        scope.launch(bookmarkWrites) {
            runCatching { db.upsertBookmark(entry.url, entry.title, addedAtMs = entry.addedAtMs) }
        }
    }

    fun updateBookmarkTitle(url: String, newTitle: String) {
        val cleanUrl = url.trim()
        val cleanTitle = newTitle.trim()
        if (cleanUrl.isEmpty() || cleanTitle.isEmpty()) return
        val idx = bookmarks.indexOfFirst { it.url == cleanUrl }
        val updated = if (idx >= 0) {
            bookmarks[idx].copy(title = cleanTitle).also { bookmarks[idx] = it }
        } else {
            BookmarkEntry(cleanUrl, cleanTitle).also { bookmarks.add(0, it) }
        }
        scope.launch(bookmarkWrites) {
            runCatching { db.upsertBookmark(updated.url, updated.title, addedAtMs = updated.addedAtMs) }
        }
    }

    fun removeBookmark(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        bookmarks.removeAll { it.url == clean }
        scope.launch(bookmarkWrites) {
            runCatching { db.deleteBookmark(clean) }
        }
    }

    fun addQuickSite(label: String, url: String): QuickLaunchSiteEntry? {
        val rawUrl = url.trim()
        if (rawUrl.isEmpty()) return null
        val normalizedUrl = if (rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true)) {
            rawUrl
        } else {
            "https://$rawUrl"
        }
        val host = runCatching { Uri.parse(normalizedUrl).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
        val cleanLabel = label.trim().ifBlank { host.ifBlank { normalizedUrl } }
        val monogram = deriveQuickSiteMonogram(cleanLabel, host)
        val tintIdx = kotlin.math.abs((host.ifBlank { cleanLabel }).hashCode()) % QUICK_SITE_TINT_PALETTE.size
        val isProxied = host.isNotBlank() && ruleEngine.decide(host).action == RouteAction.STRICT_PROXY
        val entry = QuickLaunchSiteEntry(
            label = cleanLabel,
            url = normalizedUrl,
            monogram = monogram,
            tintHex = QUICK_SITE_TINT_PALETTE[tintIdx],
            isProxied = isProxied
        )
        val existingIdx = quickSites.indexOfFirst { it.url.equals(normalizedUrl, ignoreCase = true) }
        if (existingIdx >= 0) {
            quickSites[existingIdx] = entry
        } else {
            quickSites.add(entry)
        }
        persistQuickSites()
        return entry
    }

    fun removeQuickSite(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        val removed = quickSites.removeAll { it.url.equals(clean, ignoreCase = true) }
        if (removed) {
            persistQuickSites()
        }
    }

    fun resetDefaultQuickSites() {
        quickSites.clear()
        quickSites.addAll(DEFAULT_QUICK_SITES)
        prefs.edit().remove(PREF_QUICK_SITES_V1).apply()
    }

    private fun deriveQuickSiteMonogram(label: String, host: String): String {
        val src = label.trim().ifBlank { host.trim() }
        if (src.isEmpty()) return "★"
        val first = src.first()
        return if (first.code > 127) {
            first.toString()
        } else {
            val letters = src.filter { it.isLetterOrDigit() }
            when {
                letters.length >= 2 -> letters.substring(0, 2).uppercase()
                letters.isNotEmpty() -> letters.uppercase()
                else -> first.uppercaseChar().toString()
            }
        }
    }

    private fun loadQuickSitesFromPrefs() {
        val raw = prefs.getString(PREF_QUICK_SITES_V1, null)
        quickSites.clear()
        if (raw == null) {
            quickSites.addAll(DEFAULT_QUICK_SITES)
            return
        }
        val parsed = runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<QuickLaunchSiteEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val u = o.optString("url").trim()
                val l = o.optString("label").trim()
                if (u.isNotEmpty() && l.isNotEmpty()) {
                    list.add(
                        QuickLaunchSiteEntry(
                            label = l,
                            url = u,
                            monogram = o.optString("monogram").ifBlank { deriveQuickSiteMonogram(l, u) },
                            tintHex = o.optLong("tintHex", 0xFF3B82F6L),
                            isProxied = o.optBoolean("isProxied", false)
                        )
                    )
                }
            }
            list
        }.getOrNull()
        if (parsed != null) {
            quickSites.addAll(parsed)
        } else {
            quickSites.addAll(DEFAULT_QUICK_SITES)
        }
    }

    private fun persistQuickSites() {
        val arr = JSONArray()
        quickSites.forEach { s ->
            arr.put(
                JSONObject()
                    .put("label", s.label)
                    .put("url", s.url)
                    .put("monogram", s.monogram)
                    .put("tintHex", s.tintHex)
                    .put("isProxied", s.isProxied)
            )
        }
        prefs.edit().putString(PREF_QUICK_SITES_V1, arr.toString()).apply()
    }

    suspend fun pushDownloadedFileToMacInbox(file: File): Pair<Boolean, String> {
        if (!file.exists() || !file.isFile) {
            return false to "文件不存在或已移除"
        }
        val resp = hostBridge.pushInboxFile(file, file.name, "application/octet-stream", "")
        return if (resp.optBoolean("ok", false)) {
            val savedPath = resp.optString("savedPath").trim()
            val detail = if (savedPath.isNotEmpty()) savedPath else file.name
            true to "已推送至 Mac Inbox：$detail"
        } else {
            val reason = resp.optString("message").ifBlank { resp.optString("code", "Mac 未连接或推送失败") }
            false to "推送失败：$reason"
        }
    }

    fun recordHistory(url: String, title: String) {
        val clean = url.trim()
        if (!clean.startsWith("http")) return
        val entry = HistoryEntry(clean, title.ifBlank { clean })
        history.removeAll { it.url == clean }
        history.add(0, entry)
        while (history.size > 120) history.removeLast()
        scope.launch(Dispatchers.IO) {
            runCatching { db.recordHistory(entry.url, entry.title, visitedAtMs = entry.visitedAtMs) }
        }
    }

    fun clearHistory() {
        history.clear()
        tabPool.clearClosedPages()
        scope.launch(Dispatchers.IO) {
            runCatching { db.clearHistory() }
        }
    }

    fun saveNoteToVault(title: String, url: String, markdown: String, handoffToQingJianApp: Boolean = false): VaultCuratedNote {
        val item = VaultCuratedNote(
            id = "vault_${System.currentTimeMillis()}",
            title = title,
            url = url,
            summaryMarkdown = markdown
        )
        curatedVaultNotes.add(0, item)
        scope.launch(Dispatchers.IO) {
            runCatching { db.upsertVaultNote(item) }
        }
        if (handoffToQingJianApp) {
            runCatching {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    setPackage("com.oms.client")
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, "# $title\n来源：$url\n\n$markdown")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
            }
        }
        return item
    }

    private fun scheduleProtocolFlush(isCoordinator: Boolean, flush: () -> Unit) {
        synchronized(protocolFlushLock) {
            if (isCoordinator) {
                coordinatorStateFlushJob?.cancel()
                coordinatorStateFlushJob = scope.launch(Dispatchers.IO) {
                    delay(protocolFlushDebounceMs)
                    runCatching { flush() }
                }
            } else {
                browserStateFlushJob?.cancel()
                browserStateFlushJob = scope.launch(Dispatchers.IO) {
                    delay(protocolFlushDebounceMs)
                    runCatching { flush() }
                }
            }
        }
    }

    /** Immediately writes pending protocol states off the main thread (e.g. on Activity.onPause). */
    fun flushProtocolStatesAsync() {
        synchronized(protocolFlushLock) {
            browserStateFlushJob?.cancel()
            coordinatorStateFlushJob?.cancel()
            browserStateFlushJob = scope.launch(Dispatchers.IO) {
                runCatching {
                    agentEngine.ensureLoaded()
                    agentEngine.flushToDisk()
                }
            }
            coordinatorStateFlushJob = scope.launch(Dispatchers.IO) {
                runCatching {
                    localCoordinator.ensureLoaded()
                    localCoordinator.flushToDisk()
                }
            }
        }
    }

    /** Purges expired agent snapshots and deletes their orphaned `.md` files off the main thread. */
    fun purgeExpiredAgentSnapshotsAsync() {
        scope.launch(Dispatchers.IO) {
            runCatching { purgeExpiredAgentSnapshotsBlocking() }
        }
    }

    internal fun purgeExpiredAgentSnapshotsBlocking(): Int {
        val purged = agentEngine.purgeExpiredSnapshots()
        val purgedIds = agentEngine.purgedSnapshotIdsSnapshot()
        if (purgedIds.isNotEmpty()) {
            purgedIds.forEach { sid ->
                val safe = sid.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
                runCatching { File(snapshotsDir, "$safe.md").takeIf { it.exists() }?.delete() }
            }
        }
        return purged
    }

    private fun captureTabsStateJson(captureNavigation: Boolean = false): String? {
        if (loadingTabSession) {
            deferredTabWrite = true
            return null
        }
        val arr = JSONArray()
        val persistedIds = HashSet<String>()
        val keep = tabPool.tabs.filter { !it.isIncognito && (it.url.isNotBlank() || it.plane == TabPlane.AGENT) }
            .sortedWith(compareByDescending<BrowserTabItem> { it.tabId == tabPool.activeTabId }
                .thenByDescending { it.pinned }.thenByDescending { it.lastSelectedAt })
            .take(24).toSet()
        tabPool.tabs.filter { it in keep }.forEach { t ->
            if (captureNavigation) t.captureReadingNavigation()
            persistedIds.add(t.tabId)
            arr.put(
                JSONObject()
                    .put("tabId", t.tabId)
                    .put("plane", t.plane.name)
                    .put("url", t.url)
                    .put("title", t.title)
                    .put("scrollY", t.pendingRestoreScrollY.takeIf { it > 0 } ?: t.lastScrollY)
                    .put("lastSelectedAt", t.lastSelectedAt)
                    .put("pinned", t.pinned)
                    .put("opener", t.openerId?.takeIf { id -> keep.any { it.tabId == id } })
                    .put("group", t.groupName.takeIf { t.plane == TabPlane.HUMAN && it.isNotBlank() })
                    .put("navigation", t.savedNavigation.takeIf { t.savedNavigationUrl == t.url })
                    .put("desktopMode", t.desktopMode)
                    .put("boundTaskId", t.boundTaskId ?: "")
                    .put("boundPageId", t.boundPageId ?: "")
                    .put("awaitingLogin", t.awaitingHumanLogin)
            )
        }
        val activeToSave = tabPool.activeTabId?.takeIf { it in persistedIds } ?: ""
        return JSONObject()
            .put("activeTabId", activeToSave)
            .put("tabs", arr)
            .toString()
    }

    private fun writeTabsStateAtomically(json: String) {
        synchronized(tabsFileLock) {
            runCatching {
                DurableProtocolStoreIo.writeAtomicText(File(stateDir, "tabs_state.json"), json)
            }
        }
    }

    /**
     * Captures a lightweight snapshot on the calling thread and coalesces disk writes onto
     * [Dispatchers.IO] so rapid tab/navigation callbacks never block the UI thread.
     */
    fun persistTabsState() {
        val snapshot = captureTabsStateJson() ?: return
        tabsPersistJob?.cancel()
        tabsPersistJob = scope.launch(Dispatchers.IO) {
            delay(tabsPersistDebounceMs)
            writeTabsStateAtomically(snapshot)
        }
    }

    /** Writes the latest tab snapshot off the main thread without debounce (for onPause). */
    fun flushTabsStateAsync() {
        val snapshot = captureTabsStateJson(captureNavigation = true) ?: return
        tabsPersistJob?.cancel()
        tabsPersistJob = scope.launch(Dispatchers.IO) {
            writeTabsStateAtomically(snapshot)
        }
    }

    /** Writes the latest tab snapshot synchronously (for simulated process death and tests). */
    fun persistTabsStateNow() {
        // The process-death drill can run before async startup has finished.
        if (loadingTabSession) {
            restoreTabsStateFromCandidates(DurableProtocolStoreIo.readPrimaryThenBackup(File(stateDir, "tabs_state.json")))
            loadingTabSession = false
            deferredTabWrite = false
        }
        val snapshot = captureTabsStateJson(captureNavigation = true) ?: return
        tabsPersistJob?.cancel()
        tabsPersistJob = null
        writeTabsStateAtomically(snapshot)
    }

    internal fun restoreTabsStateFromCandidates(candidates: List<String>) {
        if (candidates.isNotEmpty()) {
            val root = candidates.firstNotNullOfOrNull { raw ->
                runCatching { JSONObject(raw) }.getOrNull()
            }
            val arr = root?.optJSONArray("tabs")
            if (root != null && arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url")
                    if (url.isBlank()) continue
                    val plane = runCatching { TabPlane.valueOf(o.optString("plane", "HUMAN")) }.getOrDefault(TabPlane.HUMAN)
                    val tabId = o.optString("tabId", "restored_$i")
                    if (tabPool.tabs.any { it.tabId == tabId }) continue
                    val item = BrowserTabItem(
                        tabId = tabId,
                        plane = plane,
                        initialUrl = url,
                        boundTaskId = o.optString("boundTaskId").takeIf { it.isNotEmpty() },
                        boundPageId = o.optString("boundPageId").takeIf { it.isNotEmpty() }
                    ).apply {
                        title = o.optString("title", url)
                        lastScrollY = o.optInt("scrollY", 0)
                        pendingRestoreScrollY = lastScrollY
                        lastSelectedAt = o.optLong("lastSelectedAt")
                        pinned = plane == TabPlane.HUMAN && o.optBoolean("pinned")
                        if (plane == TabPlane.HUMAN) openerId = o.optString("opener").takeIf { it.isNotEmpty() }
                        if (plane == TabPlane.HUMAN) groupName = o.optString("group").trim().take(24)
                        savedNavigation = o.optJSONObject("navigation")
                        savedNavigationUrl = url
                        awaitingRestore = true
                        desktopMode = o.optBoolean("desktopMode", false)
                        awaitingHumanLogin = o.optBoolean("awaitingLogin", false)
                    }
                    tabPool.tabs.add(item)
                }
                val savedActive = root.optString("activeTabId")
                val active = tabPool.tabs.firstOrNull { it.tabId == savedActive }
                    ?: tabPool.humanTabs.lastOrNull()
                    ?: tabPool.tabs.lastOrNull()
                if (tabPool.activeTabId == null && active != null) {
                    tabPool.activeTabId = active.tabId
                    tabPool.resumeRestoredTab(active)
                }
            }
        }
    }

    private fun loadFastSyncRulesFromPrefs() {
        prefs.getString("host_rules_v2", null)?.let { ruleEngine.loadSerializedRules(it) }
        if (ruleEngine.listUserRules().isEmpty()) {
            listOf(
                "google.com",
                "googleapis.com",
                "openai.com",
                "github.com",
                "githubusercontent.com",
                "youtube.com",
                "x.com",
                "reddit.com",
                "arxiv.org"
            ).forEach {
                ruleEngine.upsertUserRule(it, includeSubdomains = true, action = RouteAction.STRICT_PROXY, note = "预设技术与模型站点")
            }
            persistRules()
        } else if (!prefs.getBoolean("migrated_v040_github_assets", false)) {
            ruleEngine.upsertUserRule("githubusercontent.com", includeSubdomains = true, action = RouteAction.STRICT_PROXY, note = "GitHub Releases 资产下载加速")
            prefs.edit().putBoolean("migrated_v040_github_assets", true).apply()
            persistRules()
        }
        prefs.getString("site_ad_exceptions", null)?.split(',')?.filter { it.isNotBlank() }?.forEach {
            adAndSchemeGuard.addSiteException(it)
        }
    }

    private data class StartupNavigation(
        val subCleanNodes: List<com.oms.core.proxy.ProxyNode>,
        val subRules: List<String>,
        val subClockOffsetSec: Int,
        val subRulesEnabled: Boolean,
        val pinnedNodeKey: String?,
        val tabStateCandidates: List<String>
    )

    private data class ColdStartLoadedData(
        val bookmarks: List<BookmarkEntry>,
        val history: List<HistoryEntry>,
        val vaultNotes: List<VaultCuratedNote>,
        val ambientItems: List<com.oms.browser.vault.PendingVaultReviewItem>,
        val ambientDismissed: Collection<String>
    )

    /** Called on Main. The activity can consume a completed disk read before composing its first screen. */
    internal fun applyPendingStartupNavigation() {
        val loaded = pendingStartupNavigation.getAndSet(null) ?: return
        if (loaded.subCleanNodes.isNotEmpty() || loaded.subRules.isNotEmpty()) {
            if (router.allNodesSnapshot().isEmpty()) {
                router.updateNodes(loaded.subCleanNodes, loaded.subRules, loaded.subClockOffsetSec)
                ruleEngine.updateSubscriptionRules(loaded.subRules)
                ruleEngine.subscriptionRulesEnabled = loaded.subRulesEnabled
                loaded.pinnedNodeKey?.let { pin -> router.setRoutingPolicy("manual", pin) }
                proxyStateVersion++
                if (loaded.subCleanNodes.isNotEmpty()) {
                    scope.launch { probeAllProxyNodes() }
                }
            }
        }
        // A cold VIEW intent may already have opened a tab during the disk read.
        if (loadingTabSession) {
            restoreTabsStateFromCandidates(loaded.tabStateCandidates)
            loadingTabSession = false
        }
        if (deferredTabWrite) {
            deferredTabWrite = false
            flushTabsStateAsync()
        }
    }

    private fun startAsyncPersistedStateLoad() {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val subRulesEnabled = prefs.getBoolean("sub_rules_enabled", false)
                val pinnedNodeKey = prefs.getString("pinned_node_key", null)?.takeIf { it.isNotBlank() }
                var subCleanNodes = emptyList<com.oms.core.proxy.ProxyNode>()
                var subRules = emptyList<String>()
                var subClockOffsetSec = 0
                runCatching {
                    prefs.getString("cached_sub_raw", null)?.takeIf { it.isNotBlank() }?.let { raw ->
                        val bundle = SubscriptionParser.parseSubscriptionText(raw, source = "CACHED")
                        subCleanNodes = bundle.nodes.map { BrowserStrictProxyGateway.sanitizeNodeForBrowser(it) }
                        subRules = bundle.rules
                        subClockOffsetSec = bundle.clockOffsetSec
                    }
                }

                runCatching {
                    db.migrateLegacyStorageIfNeeded(prefs, File(stateDir, "ambient_vault_queue.json"))
                }
                val tabCandidates = runCatching {
                    DurableProtocolStoreIo.readPrimaryThenBackup(File(stateDir, "tabs_state.json"))
                }.getOrDefault(emptyList())

                pendingStartupNavigation.set(StartupNavigation(
                    subCleanNodes = subCleanNodes,
                    subRules = subRules,
                    subClockOffsetSec = subClockOffsetSec,
                    subRulesEnabled = subRulesEnabled,
                    pinnedNodeKey = pinnedNodeKey,
                    tabStateCandidates = tabCandidates
                ))
                scope.launch { applyPendingStartupNavigation() }

                runCatching { agentEngine.ensureLoaded() }
                runCatching { localCoordinator.ensureLoaded() }
                runCatching { purgeExpiredAgentSnapshotsBlocking() }

                val loadedBookmarks = runCatching { db.listBookmarks() }.getOrDefault(emptyList())
                val loadedHistory = runCatching { db.listHistory() }.getOrDefault(emptyList())
                val loadedNotes = runCatching { db.listVaultNotes() }.getOrDefault(emptyList())
                val loadedAmbient = runCatching { db.listAmbientItems() }.getOrDefault(emptyList())
                val loadedDismissed = runCatching { db.listDismissedAmbientUrls() }.getOrDefault(emptySet())
                runCatching { faviconStore.preloadTopIconsBlocking() }
                ColdStartLoadedData(
                    bookmarks = loadedBookmarks,
                    history = loadedHistory,
                    vaultNotes = loadedNotes,
                    ambientItems = loadedAmbient,
                    ambientDismissed = loadedDismissed
                )
            }

            // Apply loaded state back on Main without clobbering entries created during startup.
            applyPendingStartupNavigation()
            mergeUniquePreservingNew(bookmarks, loaded.bookmarks) { it.url }
            mergeUniquePreservingNew(history, loaded.history) { it.url }
            mergeUniquePreservingNew(curatedVaultNotes, loaded.vaultNotes) { it.id }
            ambientVault.applyLoadedFromDb(loaded.ambientItems, loaded.ambientDismissed)

            localCoordinator.allTasksSnapshot().forEach { task ->
                localCoordinator.recoverTaskAfterRestart(task.taskId)
            }
            isPersistedStateLoaded = true
            if (!persistedStateDeferred.isCompleted) {
                persistedStateDeferred.complete(true)
            }
            snapshotMonitor.reloadFromDbAsync()
        }
    }

    private fun <T, K> mergeUniquePreservingNew(
        target: androidx.compose.runtime.snapshots.SnapshotStateList<T>,
        loaded: List<T>,
        keySelector: (T) -> K
    ) {
        val existingKeys = target.mapTo(HashSet(target.size)) { keySelector(it) }
        loaded.forEach { item ->
            if (keySelector(item) !in existingKeys) {
                target.add(item)
            }
        }
    }

    fun persistSiteAdExceptions() {
        prefs.edit().putString("site_ad_exceptions", adAndSchemeGuard.listSiteExceptions().joinToString(",")).apply()
    }
}
