package com.oms.browser

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.protocol.ShowSourceResult
import com.oms.browser.system.DefaultBrowserHelper
import com.oms.browser.ui.OmsBrowserScreen
import com.oms.browser.ui.theme.BrowserAppearanceMode
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserThemeController
import com.oms.browser.ui.theme.BrowserThemeRoot
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.buildBrowserPalette
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var externalNavigation by mutableIntStateOf(0)
    private var roleRequestLaunchedAtMs: Long = 0L
    private var pendingVoiceGrantedCallback: (() -> Unit)? = null
    private var pendingRuntimePermissionsCallback: ((Map<String, Boolean>) -> Unit)? = null

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val cb = pendingRuntimePermissionsCallback
        pendingRuntimePermissionsCallback = null
        cb?.invoke(results)
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        (application as OmsBrowserApplication).runtime.tabPool.finishFileChooser(result.resultCode, result.data)
    }

    private val defaultBrowserRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val runtime = (application as OmsBrowserApplication).runtime
        val elapsed = System.currentTimeMillis() - roleRequestLaunchedAtMs
        runtime.refreshDefaultBrowserState()
        when {
            runtime.isDefaultBrowser -> {
                BrowserFeedbackController.show("已将青简浏览器设为默认浏览器", BrowserToastKind.SUCCESS)
            }
            DefaultBrowserHelper.shouldFallbackToSystemDefaultSettings(elapsed, runtime.isDefaultBrowser) -> {
                DefaultBrowserHelper.openDefaultAppsSettingsFallback(this)
                BrowserFeedbackController.show(
                    "请在系统「默认应用 → 浏览器」中选择青简浏览器",
                    BrowserToastKind.INFO
                )
            }
        }
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val cb = pendingVoiceGrantedCallback
        pendingVoiceGrantedCallback = null
        if (granted) {
            cb?.invoke()
        } else {
            BrowserFeedbackController.show("未授予麦克风权限，你仍可直接输入自然语言让 AI 搜索", BrowserToastKind.WARNING)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15/16 (SDK 35/36) Edge-to-Edge + IME keyboard inset coordination
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Draw the browser palette behind the system icons instead of the device theme's black bars.
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val runtime = (application as OmsBrowserApplication).runtime
        runtime.tabPool.attachActivity(this)
        runtime.tabPool.onRequestOpenFileChooser = { fileChooserLauncher.launch(it) }
        runtime.tabPool.onRequestRuntimePermissions = { perms, callback ->
            pendingRuntimePermissionsCallback?.invoke(emptyMap())
            pendingRuntimePermissionsCallback = callback
            runCatching { runtimePermissionsLauncher.launch(perms) }
                .onFailure {
                    pendingRuntimePermissionsCallback = null
                    callback(emptyMap())
                }
        }

        BrowserThemeController.ensureLoaded(this)
        val initialTheme = BrowserThemeController.settingsFlow.value
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val initialDark = when (initialTheme.mode) {
            BrowserAppearanceMode.SYSTEM -> systemDark
            BrowserAppearanceMode.LIGHT -> false
            BrowserAppearanceMode.DARK -> true
        }
        val initialCanvasArgb = buildBrowserPalette(initialTheme.style, initialDark).canvas.toArgb()
        applyActivityThemeMode(initialDark)
        runtime.tabPool.applyWebAppearance(initialDark, initialCanvasArgb)
        runtime.refreshDefaultBrowserState()
        if (savedInstanceState == null) handleIncomingIntent(intent, runtime)
        runtime.applyPendingStartupNavigation()

        if (savedInstanceState == null && intent.action == Intent.ACTION_MAIN &&
            runtime.tabPool.activeTab?.webView?.skipEmptyRestoreFrame == true
        ) {
            window.decorView.installAfterFirstTraversal {
                if (!isFinishing && !isDestroyed) showBrowser(runtime)
            }
        } else {
            showBrowser(runtime)
        }
    }

    private fun applyActivityThemeMode(isDark: Boolean) {
        theme.applyStyle(if (isDark) R.style.Theme_OmsBrowser_Dark else R.style.Theme_OmsBrowser_Light, true)
    }

    internal fun applyWindowFullscreenState(fullscreen: Boolean, isPortraitVideo: Boolean) {
        val ctrl = WindowCompat.getInsetsController(window, window.decorView)
        val attrs = window.attributes
        if (fullscreen) {
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = if (isPortraitVideo) {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        } else {
            attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            window.attributes = attrs
            ctrl.show(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    internal fun applyWindowIncognitoPrivacy(isIncognito: Boolean) {
        if (isIncognito) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun showBrowser(runtime: BrowserRuntimeHub) {
        setContent {
            val fullscreen = runtime.tabPool.fullscreenCustomView != null
            val fullscreenIsPortrait = runtime.tabPool.fullscreenIsPortrait
            val isIncognitoActive = runtime.tabPool.activeTab?.isIncognito == true
            LaunchedEffect(fullscreen, fullscreenIsPortrait) {
                applyWindowFullscreenState(fullscreen, fullscreenIsPortrait)
            }
            LaunchedEffect(isIncognitoActive) {
                applyWindowIncognitoPrivacy(isIncognitoActive)
            }
            BrowserThemeRoot(
                onDarkResolved = { isDark ->
                    val ctrl = WindowCompat.getInsetsController(window, window.decorView)
                    ctrl.isAppearanceLightStatusBars = !isDark && !fullscreen
                    ctrl.isAppearanceLightNavigationBars = !isDark && !fullscreen
                },
                onThemeResolved = { isDark, canvasArgb ->
                    applyActivityThemeMode(isDark)
                    runtime.tabPool.applyWebAppearance(isDark, canvasArgb)
                }
            ) {
                key(externalNavigation) {
                    OmsBrowserScreen(
                        runtime = runtime,
                        onRequestSetDefaultBrowser = ::requestSetDefaultBrowser,
                        onRequestVoicePermissionAndStart = ::ensureAudioPermissionAndRun,
                        onExitToCallerApp = { finish() },
                        onReturnToCaller = { if (!moveTaskToBack(true)) finish() }
                    )
                }
            }
        }
    }

    override fun onStop() {
        (application as OmsBrowserApplication).runtime.youtubeSubtitles.pauseForBackground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val runtime = (application as OmsBrowserApplication).runtime
        handleIncomingIntent(intent, runtime)
    }

    override fun onResume() {
        super.onResume()
        val runtime = (application as OmsBrowserApplication).runtime
        runtime.isAppInForeground = true
        runtime.tabPool.attachActivity(this)
        runtime.refreshDefaultBrowserState()
        runtime.youtubeSubtitles.resumeFromBackground()
        runtime.otaManager.onActivityResumed()
        runtime.scope.launch {
            val flushed = runtime.macChromeHandoff.flushOfflineQueue()
            if (flushed > 0) {
                BrowserFeedbackController.show(
                    "已同步 $flushed 条离线链接到 Mac 通知队列",
                    BrowserToastKind.SUCCESS
                )
            }
            val flushedVault = runtime.ambientVault.flushPendingVaultDeposits()
            if (flushedVault > 0) {
                BrowserFeedbackController.show(
                    "✓ 已静默落盘 $flushedVault 条知识库待同步内容",
                    BrowserToastKind.SUCCESS
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val runtime = (application as OmsBrowserApplication).runtime
        runtime.isAppInForeground = false
        runtime.otaManager.onActivityPaused()
        runtime.flushTabsStateAsync()
        runtime.flushProtocolStatesAsync()
        runtime.purgeExpiredAgentSnapshotsAsync()
    }

    override fun onDestroy() {
        (application as OmsBrowserApplication).runtime.tabPool.detachActivity(this)
        super.onDestroy()
    }

    private fun requestSetDefaultBrowser() {
        val runtime = (application as OmsBrowserApplication).runtime
        runtime.refreshDefaultBrowserState()
        if (runtime.isDefaultBrowser) {
            BrowserFeedbackController.show("青简浏览器已是当前系统默认浏览器", BrowserToastKind.SUCCESS)
            return
        }
        val roleIntent = DefaultBrowserHelper.createRoleRequestIntent(this)
        if (roleIntent != null) {
            roleRequestLaunchedAtMs = System.currentTimeMillis()
            runCatching { defaultBrowserRoleLauncher.launch(roleIntent) }
                .onFailure {
                    DefaultBrowserHelper.openDefaultAppsSettingsFallback(this)
                    BrowserFeedbackController.show("请在「默认应用 → 浏览器」中选择青简浏览器", BrowserToastKind.INFO)
                }
        } else {
            DefaultBrowserHelper.openDefaultAppsSettingsFallback(this)
            BrowserFeedbackController.show("请在「默认应用 → 浏览器」中选择青简浏览器", BrowserToastKind.INFO)
        }
    }

    private fun ensureAudioPermissionAndRun(onGranted: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            onGranted()
        } else {
            pendingVoiceGrantedCallback = onGranted
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun openExternalLink(url: String, runtime: BrowserRuntimeHub) {
        runtime.tabPool.exitFullscreenIfActive()
        externalNavigation++
        runtime.tabPool.openHumanTab(url, switchToTab = true).externalEntry = true
    }

    private fun handleIncomingIntent(intent: Intent?, runtime: BrowserRuntimeHub) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                if (data.scheme == "oms-browser" && data.host == "handoff") {
                    handleQingJianHandoffUri(data, runtime)
                } else if (data.scheme == "http" || data.scheme == "https") {
                    openExternalLink(data.toString(), runtime)
                }
            }
            Intent.ACTION_WEB_SEARCH -> {
                val query = DefaultBrowserHelper.extractWebSearchQuery(intent) ?: return
                lifecycleScope.launch {
                    runtime.executeSmartSearch(query, SearchEngineTarget.AUTO_AI, targetTab = null)
                }
            }
            Intent.ACTION_SEND -> {
                val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                if (sharedText.isNotEmpty()) {
                    val extractedUrl = DefaultBrowserHelper.extractSharedUrl(sharedText)
                    if (extractedUrl != null) {
                        openExternalLink(extractedUrl, runtime)
                    } else {
                        lifecycleScope.launch {
                            runtime.executeSmartSearch(sharedText, SearchEngineTarget.AUTO_AI, targetTab = null)
                        }
                    }
                }
            }
        }
    }

    private fun handleQingJianHandoffUri(uri: Uri, runtime: BrowserRuntimeHub) {
        val action = uri.getQueryParameter("action").orEmpty()
        val taskId = uri.getQueryParameter("taskId").orEmpty()
        val pageId = uri.getQueryParameter("pageId").orEmpty()
        if (taskId.isEmpty() || pageId.isEmpty()) return

        val (rec, _) = runtime.agentEngine.getRead(taskId, pageId)
        val tab = runtime.tabPool.tabs.firstOrNull { it.boundTaskId == taskId && it.boundPageId == pageId }
            ?: rec?.let { runtime.tabPool.openOrReuseAgentTab(taskId, pageId, it.targetUrl) }
            ?: return

        if (action == "showSource") {
            val snapshotId = uri.getQueryParameter("snapshotId").orEmpty()
            val quoteId = uri.getQueryParameter("quoteId").orEmpty()
            runtime.tabPool.focusTabForHandoff(tab.tabId, bannerText = "✦ 来自青简查证任务 ($taskId · $pageId)")
            lifecycleScope.launch {
                val res = runtime.agentEngine.showSource(taskId, pageId, snapshotId, quoteId)
                when (res) {
                    is ShowSourceResult.HighlightedInPage -> {
                        runtime.tabPool.highlightQuoteInTab(tab, res.locate.matchedExact, res.locate.blockAnchor)
                    }
                    is ShowSourceResult.HistoricalFallbackShown -> {
                        runtime.tabPool.lastToastMessage = "当前网页已变化，历史引文：${res.fallback.savedQuote}"
                    }
                    is ShowSourceResult.SourcePurged -> {
                        runtime.tabPool.lastToastMessage = res.message
                    }
                }
            }
        } else {
            runtime.tabPool.focusTabForHandoff(tab.tabId, bannerText = "✦ 请在下方完成登录或验证后点击「继续读取」")
        }
    }
}

/** Give the restored navigation's queued UI callbacks a turn before first composition.
 * Cancel this empty draw so the system keeps its starting window until there is content. */
internal fun View.installAfterFirstTraversal(install: () -> Unit) {
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            post { install() }
            return false
        }
    })
}
