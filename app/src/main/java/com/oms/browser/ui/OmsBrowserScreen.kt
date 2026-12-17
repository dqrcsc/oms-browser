package com.oms.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.view.ViewGroup
import android.webkit.WebBackForwardList
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.SelectionAction
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.BrowserDocumentScripts
import com.oms.browser.page.TextQuoteLocator
import com.oms.browser.pdf.PdfDocumentEngine
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.proxy.RouteAction
import com.oms.browser.settings.BrowserSettingsStore
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.StoppedLoad
import com.oms.browser.tabs.TabPlane
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserFloatingToastHost
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTabCounterButton
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserThemeController
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.browserBounceClick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmsBrowserScreen(
    runtime: BrowserRuntimeHub,
    onRequestSetDefaultBrowser: () -> Unit = {},
    onRequestVoicePermissionAndStart: (() -> Unit) -> Unit = { it() },
    onExitToCallerApp: () -> Unit,
    onReturnToCaller: () -> Unit = onExitToCallerApp
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val activeTab = pool.activeTab
    var dragX by remember(activeTab) { mutableFloatStateOf(0f) }
    val slide = key(activeTab) {
        animateFloatAsState(dragX, if (dragX == 0f) tween(155) else snap(), label = "Tab slide")
    }
    LaunchedEffect(activeTab) { activeTab?.let(pool::resumeRestoredTab) }
    pool.pendingWebPermissionPrompt?.let { prompt ->
        val capNames = prompt.permissions.joinToString("、") { it.label }
        AlertDialog(
            onDismissRequest = { pool.respondToWebPermissionPrompt(allow = false, remember = false) },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("网站请求使用$capNames", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.origin, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                    Text(
                        if (prompt.isIncognito) "无痕会话中的权限决定仅在本次会话有效，关闭所有无痕页后自动清除。"
                        else "可选择仅本次授权，或记住此网站的权限设置（随时可在「网站权限」中重置）。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(2.dp))
                    BrowserPrimaryButton(
                        label = "仅本次允许",
                        height = 36.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { pool.respondToWebPermissionPrompt(allow = true, remember = false) }
                    )
                    BrowserSecondaryButton(
                        label = "始终允许此网站",
                        height = 36.dp,
                        contentColor = palette.accent,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { pool.respondToWebPermissionPrompt(allow = true, remember = true) }
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrowserSecondaryButton(
                            label = "拒绝",
                            height = 34.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { pool.respondToWebPermissionPrompt(allow = false, remember = false) }
                        )
                        BrowserSecondaryButton(
                            label = "始终禁止",
                            height = 34.dp,
                            contentColor = palette.danger,
                            modifier = Modifier.weight(1f),
                            onClick = { pool.respondToWebPermissionPrompt(allow = false, remember = true) }
                        )
                    }
                }
            },
            confirmButton = {}
        )
    }

    pool.pendingGeolocationPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { pool.respondToGeolocationPrompt(allow = false, remember = false) },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("网站请求获取位置信息", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.origin, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                    Text(
                        if (prompt.isIncognito) "无痕会话中的定位授权仅在本次会话有效，关闭所有无痕页后自动清除。"
                        else "允许后，此网页可读取您的设备位置信息。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(2.dp))
                    BrowserPrimaryButton(
                        label = "仅本次允许",
                        height = 36.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { pool.respondToGeolocationPrompt(allow = true, remember = false) }
                    )
                    BrowserSecondaryButton(
                        label = "始终允许此网站",
                        height = 36.dp,
                        contentColor = palette.accent,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { pool.respondToGeolocationPrompt(allow = true, remember = true) }
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrowserSecondaryButton(
                            label = "拒绝",
                            height = 34.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { pool.respondToGeolocationPrompt(allow = false, remember = false) }
                        )
                        BrowserSecondaryButton(
                            label = "始终禁止",
                            height = 34.dp,
                            contentColor = palette.danger,
                            modifier = Modifier.weight(1f),
                            onClick = { pool.respondToGeolocationPrompt(allow = false, remember = true) }
                        )
                    }
                }
            },
            confirmButton = {}
        )
    }

    pool.pendingHttpAuthPrompt?.let { prompt ->
        var authUser by remember(prompt) { mutableStateOf("") }
        var authPass by remember(prompt) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pool.respondToHttpAuthPrompt(null, null) },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("需要身份验证", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        buildString {
                            append("站点：${prompt.host}")
                            if (prompt.realm.isNotBlank()) append("\n提示：${prompt.realm}")
                        },
                        fontSize = 12.5.sp,
                        color = palette.textSecondary
                    )
                    OutlinedTextField(
                        value = authUser,
                        onValueChange = { authUser = it },
                        label = { Text("用户名") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = authPass,
                        onValueChange = { authPass = it },
                        label = { Text("密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { pool.respondToHttpAuthPrompt(authUser, authPass) }) {
                    Text("登录", color = palette.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pool.respondToHttpAuthPrompt(null, null) }) {
                    Text("取消", color = palette.textSecondary)
                }
            }
        )
    }

    runtime.sessionDownloads.pending?.let { request ->
        LaunchedEffect(request.token) {
            kotlinx.coroutines.delay((request.expiresAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            runtime.sessionDownloads.decide(request.token, false)
        }
        if (!request.approved) {
            AlertDialog(
                onDismissRequest = { runtime.sessionDownloads.decide(request.token, false) },
                title = { Text("使用网页登录态下载到 Mac？") },
                text = { Text("配对的 Mac 请求从此页面下载一个文件。\n\n页面：${request.page}\n文件：${request.url}") },
                confirmButton = { TextButton(onClick = { runtime.sessionDownloads.decide(request.token, true) }) { Text("允许这一次") } },
                dismissButton = { TextButton(onClick = { runtime.sessionDownloads.decide(request.token, false) }) { Text("拒绝") } }
            )
        }
    }


    var isEditingOmnibar by remember { mutableStateOf(false) }
    var pendingSearch by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(activeTab) { onDispose { pendingSearch?.cancel(); pendingSearch = null } }
    fun cancelSearch() {
        pendingSearch?.cancel()
        pendingSearch = null
    }
    fun dismissOmnibar() {
        cancelSearch()
        isEditingOmnibar = false
    }
    var omnibarInitialEngine by remember { mutableStateOf(SearchEngineTarget.AUTO_AI) }
    var showVoiceSearchSheet by remember { mutableStateOf(false) }
    var voicePreferredEngine by remember { mutableStateOf(SearchEngineTarget.AUTO_AI) }
    var showProxySheet by remember { mutableStateOf(false) }
    var proxySheetInitialTab by remember { mutableIntStateOf(0) }
    var showCompanionSheet by remember { mutableStateOf(false) }
    var companionInitialQuestion by remember { mutableStateOf<String?>(null) }
    var companionAutoStart by remember { mutableStateOf(false) }
    var chooseComparisonSources by remember { mutableStateOf(false) }
    var externalSelection by remember { mutableStateOf<String?>(null) }
    var externalExcerpt by remember { mutableStateOf<String?>(null) }
    var showGrants by remember { mutableStateOf(false) }
    var showExploreGrants by remember { mutableStateOf(false) }
    var showTabComparison by remember { mutableStateOf(false) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showQuickMenuSheet by remember { mutableStateOf(false) }
    var settingsSection by remember { mutableStateOf<SettingsSection?>(null) }
    var showBookmarksHistorySheet by remember { mutableStateOf(false) }
    var showDownloadsSheet by remember { mutableStateOf(false) }
    var showDiagnosticsLabSheet by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var visionImageUrl by remember { mutableStateOf<String?>(null) }
    var visionPageTitle by remember { mutableStateOf("") }
    var visionPageUrl by remember { mutableStateOf("") }
    var activeTaskIdForPanel by remember { mutableStateOf<String?>(null) }

    val openVoiceSearchWithEngine: (SearchEngineTarget) -> Unit = { engine ->
        voicePreferredEngine = engine
        onRequestVoicePermissionAndStart {
            showVoiceSearchSheet = true
        }
    }

    // Bridge legacy TabPool messages into our Dynamic Pill Toast
    LaunchedEffect(pool.lastToastMessage) {
        if (pool.lastToastMessage.isNotBlank()) {
            BrowserFeedbackController.show(pool.lastToastMessage, BrowserToastKind.INFO)
            pool.lastToastMessage = ""
        }
    }

    // Zero-disruption Ambient Dwell Watcher: requires foreground + active scroll or video engagement!
    // Read through derivedStateOf: maxScrollDeltaPx changes on every scroll event, and reading it
    // directly here would recompose this whole screen per frame instead of once when the flag flips.
    val activeTabEngaged by remember(activeTab) {
        derivedStateOf {
            activeTab != null && AmbientVaultManager.shouldTriggerAmbientDwell(
                scrollDeltaPx = activeTab.maxScrollDeltaPx,
                isAppInForeground = runtime.isAppInForeground,
                hasVideoProgress = activeTab.maxVideoWatchedSec >= 10
            )
        }
    }
    LaunchedEffect(
        activeTab?.tabId,
        activeTab?.url,
        activeTab?.isLoading,
        activeTabEngaged,
        runtime.isAppInForeground,
        runtime.settings.ambientCaptureEnabled,
        runtime.settings.ambientDwellSeconds
    ) {
        val tab = activeTab ?: return@LaunchedEffect
        if (!runtime.settings.ambientCaptureEnabled || !activeTabEngaged) return@LaunchedEffect
        if (tab.plane != TabPlane.HUMAN || tab.isIncognito || tab.url.isBlank() || tab.isLoading || tab.stoppedLoad != null || tab.loadError != null) return@LaunchedEffect
        delay(runtime.settings.ambientDwellSeconds * 1000L)
        val stillEngaged = AmbientVaultManager.shouldTriggerAmbientDwell(
            scrollDeltaPx = tab.maxScrollDeltaPx,
            isAppInForeground = runtime.isAppInForeground,
            hasVideoProgress = tab.maxVideoWatchedSec >= 10
        )
        if (!tab.isLoading && !tab.isIncognito && tab.url.isNotBlank() && stillEngaged) {
            runCatching { pool.captureTabForAmbientOrManualReview(tab, forceManual = false) }
        }
    }

    // Passive Mac Vault related-notes background prefetch (zero popups; surfaced quietly in `✦ 记忆`)
    LaunchedEffect(activeTab?.tabId, activeTab?.url, activeTab?.isLoading) {
        val tab = activeTab ?: return@LaunchedEffect
        if (tab.plane == TabPlane.HUMAN && !tab.isIncognito && !tab.isLoading && tab.stoppedLoad == null && tab.loadError == null && tab.url.startsWith("http")) {
            runtime.vaultRelatedLookup.prefetchForTab(tab.title, tab.url)
        }
    }

    // Auto-dismiss Undo Close Tab banner after 5 seconds
    LaunchedEffect(pool.lastUndoableClosedTab) {
        val memento = pool.lastUndoableClosedTab ?: return@LaunchedEffect
        delay(5_000L)
        if (pool.lastUndoableClosedTab == memento) {
            pool.lastUndoableClosedTab = null
        }
    }

    BackHandler {
        when {
            pool.exitFullscreenIfActive() -> Unit
            isEditingOmnibar -> dismissOmnibar()
            showFindBar -> {
                activeTab?.webView?.clearMatches()
                showFindBar = false
            }
            activeTab?.readerModeActive == true -> {
                activeTab.showDock()
                activeTab.readerModeActive = false
            }
            activeTab != null && (activeTab.pdfState != null || activeTab.isPdfLoading) -> {
                pool.exitPdfInTab(activeTab)
            }
            activeTab != null && activeTab.selectedText.isNotBlank() -> activeTab.dismissSelection()
            activeTab != null && pool.shouldReturnToCaller(activeTab) -> {
                activeTab.externalEntry = false
                onReturnToCaller()
            }
            activeTab != null && pool.goBackOrHome(activeTab) -> Unit
            else -> onExitToCallerApp()
        }
    }

    if (pool.fullscreenCustomView != null) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    FrameLayout(c).apply {
                        pool.fullscreenCustomView?.let { v ->
                            (v.parent as? ViewGroup)?.removeView(v)
                            addView(v, FrameLayout.LayoutParams(-1, -1))
                        }
                    }
                }
            )
            val subtitles = runtime.youtubeSubtitles
            if (subtitles.isEnabled(activeTab)) {
                FullscreenYoutubeSubtitles(subtitles.original, subtitles.translation, Modifier.align(Alignment.BottomCenter))
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize().background(palette.canvas)) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            color = palette.canvas
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                val registry = runtime.externalVerification
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(registry.grants.values.toList()) {
                    now = System.currentTimeMillis()
                    for (expiry in registry.grants.values.map { it.getLong("until") }.distinct().sorted()) {
                        if (expiry <= now) continue
                        kotlinx.coroutines.delay((expiry - System.currentTimeMillis()).coerceAtLeast(0) + 1)
                        now = System.currentTimeMillis()
                    }
                }
                val visibleGrants = registry.grants.values.filter {
                    it.getLong("until") > now && registry.phase(it) in setOf("AWAITING_SELECTION", "TASK_AVAILABLE")
                }
                if (visibleGrants.isNotEmpty()) {
                    val hasPendingSelection = visibleGrants.any { registry.phase(it) == "AWAITING_SELECTION" }
                    BrowserSurfaceCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        cornerRadius = 14.dp,
                        containerColor = if (hasPendingSelection) palette.accentSoft else palette.subtleSurface,
                        borderColor = if (hasPendingSelection) palette.accent.copy(alpha = 0.55f) else palette.hairline,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp),
                        onClick = { showGrants = true }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = BrowserIcons.Desktop,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "桌面查证 · 管理授权",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .background(palette.accent.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "${visibleGrants.size} 项",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.accent
                                    )
                                }
                                Text("›", fontSize = 15.sp, color = palette.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                if (showGrants) {
                    AlertDialog(
                        onDismissRequest = { showGrants = false },
                        containerColor = palette.sheetSurface,
                        titleContentColor = palette.textPrimary,
                        textContentColor = palette.textSecondary,
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(BrowserIcons.Desktop, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                                Text("桌面查证请求", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                            }
                        },
                        text = {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                visibleGrants.forEach { g ->
                                    val id = g.getString("taskId")
                                    val pending = registry.phase(g) == "AWAITING_SELECTION"
                                    BrowserSurfaceCard(
                                        cornerRadius = 14.dp,
                                        containerColor = palette.cardSurface,
                                        borderColor = if (pending) palette.accent.copy(alpha = 0.45f) else palette.hairline,
                                        contentPadding = PaddingValues(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = if (pending) "等待选择授权页面" else "正在共享查证范围",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (pending) palette.accent else palette.success
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = g.getString("question"),
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.textPrimary
                                        )
                                        if (!pending) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = "停止共享会取消正在进行的查证。已经发出的材料无法收回，已完成的结果保留在本机。",
                                                fontSize = 11.5.sp,
                                                color = palette.textTertiary,
                                                lineHeight = 16.sp
                                            )
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (pending) {
                                                BrowserPrimaryButton(
                                                    label = "选择授权页面",
                                                    icon = BrowserIcons.Layers,
                                                    height = 34.dp,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        externalSelection = id
                                                        chooseComparisonSources = true
                                                        showGrants = false
                                                        showTabComparison = true
                                                    }
                                                )
                                            }
                                            if (g.has("sourceRequest")) {
                                                BrowserSecondaryButton(
                                                    label = "查看请求的原文",
                                                    icon = BrowserIcons.ExternalLink,
                                                    height = 34.dp,
                                                    contentColor = palette.accent,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        scope.launch { externalExcerpt = registry.openSource(id) }
                                                        showGrants = false
                                                    }
                                                )
                                            }
                                            BrowserSecondaryButton(
                                                label = if (pending) "拒绝请求" else "停止对外共享",
                                                height = 34.dp,
                                                contentColor = palette.danger,
                                                modifier = Modifier.fillMaxWidth(),
                                                onClick = {
                                                    registry.stopSharing(id)
                                                    showGrants = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showGrants = false }) {
                                Text("关闭", color = palette.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    )
                }
                externalExcerpt?.let { excerpt ->
                    AlertDialog(
                        onDismissRequest = { externalExcerpt = null },
                        containerColor = palette.sheetSurface,
                        titleContentColor = palette.textPrimary,
                        textContentColor = palette.textSecondary,
                        title = { Text("原文历史摘录", fontWeight = FontWeight.SemiBold) },
                        text = { Text(excerpt, fontSize = 13.sp, lineHeight = 20.sp) },
                        confirmButton = {
                            TextButton(onClick = { externalExcerpt = null }) {
                                Text("关闭", color = palette.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    )
                }

                // SuJian Top Banner Card for Pending / Active L2 Explore Grants
                val exploreCtrl = runtime.exploreController
                var exploreNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(exploreCtrl.grants.values.toList()) {
                    exploreNow = System.currentTimeMillis()
                    for (expiry in exploreCtrl.grants.values.map { it.optLong("until", 0L) }.distinct().sorted()) {
                        if (expiry <= exploreNow) continue
                        kotlinx.coroutines.delay((expiry - System.currentTimeMillis()).coerceAtLeast(0) + 1)
                        exploreNow = System.currentTimeMillis()
                    }
                }
                val visibleExploreGrants = exploreCtrl.grants.values.filter {
                    it.optLong("until", 0L) > exploreNow && exploreCtrl.phase(it) in setOf("AWAITING_APPROVAL", "ACTIVE")
                }
                if (visibleExploreGrants.isNotEmpty()) {
                    val primaryExplore = visibleExploreGrants.firstOrNull { exploreCtrl.phase(it) == "AWAITING_APPROVAL" }
                        ?: visibleExploreGrants.first()
                    val primaryId = primaryExplore.getString("taskId")
                    val primaryPending = exploreCtrl.phase(primaryExplore) == "AWAITING_APPROVAL"
                    val primaryHosts = exploreCtrl.allowedHostsOf(primaryExplore).joinToString(" · ")
                    BrowserSurfaceCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        cornerRadius = 14.dp,
                        containerColor = if (primaryPending) palette.accentSoft else palette.subtleSurface,
                        borderColor = if (primaryPending) palette.accent.copy(alpha = 0.55f) else palette.hairline,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp),
                        onClick = { showExploreGrants = true }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = BrowserIcons.Compass,
                                        contentDescription = null,
                                        tint = palette.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "桌面 L2 探索 · 管理授权",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .background(palette.accent.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = if (primaryPending) {
                                            "待确认 (${visibleExploreGrants.size})"
                                        } else {
                                            "${primaryExplore.optInt("stepCount", 0)}/${primaryExplore.optInt("maxSteps", 15)} 步"
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.accent
                                    )
                                }
                            }
                            Text(
                                text = "单次授权域名：$primaryHosts",
                                fontSize = 11.5.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (primaryPending) {
                                    BrowserPrimaryButton(
                                        label = "批准本次域名范围",
                                        icon = BrowserIcons.Check,
                                        height = 32.dp,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            val ok = exploreCtrl.approveExplore(primaryId)
                                            BrowserFeedbackController.show(
                                                if (ok) "已批准本次域名范围，后台探索已启动" else "授权已过期或无法启动",
                                                if (ok) BrowserToastKind.SUCCESS else BrowserToastKind.WARNING
                                            )
                                        }
                                    )
                                    BrowserSecondaryButton(
                                        label = "拒绝",
                                        height = 32.dp,
                                        contentColor = palette.danger,
                                        onClick = {
                                            exploreCtrl.rejectExplore(primaryId)
                                            BrowserFeedbackController.show("已拒绝本次探索请求", BrowserToastKind.INFO)
                                        }
                                    )
                                } else {
                                    BrowserSecondaryButton(
                                        label = "管理 (${visibleExploreGrants.size})",
                                        height = 30.dp,
                                        modifier = Modifier.weight(1f),
                                        onClick = { showExploreGrants = true }
                                    )
                                    BrowserSecondaryButton(
                                        label = "停止探索",
                                        height = 30.dp,
                                        contentColor = palette.danger,
                                        onClick = {
                                            exploreCtrl.stopExplore(primaryId)
                                            BrowserFeedbackController.show("已立即停止并撤回探索授权", BrowserToastKind.INFO)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (showExploreGrants) {
                    AlertDialog(
                        onDismissRequest = { showExploreGrants = false },
                        containerColor = palette.sheetSurface,
                        titleContentColor = palette.textPrimary,
                        textContentColor = palette.textSecondary,
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(BrowserIcons.Compass, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                                Text("桌面 L2 探索 · 管理授权", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                            }
                        },
                        text = {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                visibleExploreGrants.forEach { g ->
                                    val id = g.getString("taskId")
                                    val pending = exploreCtrl.phase(g) == "AWAITING_APPROVAL"
                                    val hostsLabel = exploreCtrl.allowedHostsOf(g).joinToString(" · ")
                                    val stepText = "${g.optInt("stepCount", 0)}/${g.optInt("maxSteps", 15)} 步 · 上限 ${(g.optLong("ttlMs", 900_000L) / 60_000L)} 分钟"
                                    BrowserSurfaceCard(
                                        cornerRadius = 14.dp,
                                        containerColor = palette.cardSurface,
                                        borderColor = if (pending) palette.accent.copy(alpha = 0.45f) else palette.hairline,
                                        contentPadding = PaddingValues(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = if (pending) "等待单次域名范围批准" else "L2 后台探索运行中 ($stepText)",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (pending) palette.accent else palette.success
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = g.optString("question"),
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.textPrimary
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "授权域名：$hostsLabel",
                                            fontSize = 11.5.sp,
                                            color = palette.textSecondary
                                        )
                                        if (g.optString("pauseReason").isNotBlank()) {
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                text = g.optString("pauseReason"),
                                                fontSize = 11.5.sp,
                                                color = palette.warning
                                            )
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (pending) {
                                                BrowserPrimaryButton(
                                                    label = "批准本次域名范围",
                                                    icon = BrowserIcons.Check,
                                                    height = 34.dp,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        exploreCtrl.approveExplore(id)
                                                        showExploreGrants = false
                                                    }
                                                )
                                                BrowserSecondaryButton(
                                                    label = "拒绝",
                                                    height = 34.dp,
                                                    contentColor = palette.danger,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        exploreCtrl.rejectExplore(id)
                                                        showExploreGrants = false
                                                    }
                                                )
                                            } else {
                                                BrowserSecondaryButton(
                                                    label = "停止探索",
                                                    height = 34.dp,
                                                    contentColor = palette.danger,
                                                    modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        exploreCtrl.stopExplore(id)
                                                        showExploreGrants = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showExploreGrants = false }) {
                                Text("关闭", color = palette.accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    )
                }
                // Handoff Banner when jumping from QingJian citation verification
                activeTab?.returnToTaskBanner?.let { banner ->
                    val resumePair = runtime.tabComparison.pendingResumeTarget
                        ?.takeIf { it.first == activeTab.comparisonReturnTaskId }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.accentSoft)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(BrowserIcons.Sparkles, contentDescription = null, tint = palette.accent, modifier = Modifier.size(14.dp))
                            Text(banner, fontSize = 12.sp, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (resumePair != null) {
                                BrowserPrimaryButton(
                                    label = "续读此页",
                                    height = 28.dp,
                                    onClick = {
                                        activeTab.returnToTaskBanner = null
                                        val (tid, pid) = resumePair
                                        val rec = runtime.localCoordinator.getTask(tid)
                                        val useCloud = rec?.requestedTarget == com.oms.browser.protocol.ProcessingTarget.CLOUD_PROVIDER
                                        val cfg = if (useCloud) runtime.aiClient.loadConfig() else null
                                        runtime.tabComparison.resumeSinglePage(tid, pid, cfg)
                                        chooseComparisonSources = false
                                        showTabComparison = true
                                        activeTab.comparisonReturnTaskId = null
                                    }
                                )
                            }
                            if (activeTab.plane == TabPlane.AGENT) {
                                TextButton(onClick = {
                                    pool.promoteAgentTabToHuman(activeTab.tabId)
                                    activeTab.returnToTaskBanner = null
                                }) {
                                    Text("转入日常标签", fontSize = 12.sp, color = palette.accent)
                                }
                            }
                            TextButton(onClick = {
                                activeTab.returnToTaskBanner = null
                                val comparisonId = activeTab.comparisonReturnTaskId
                                if (comparisonId != null) {
                                    runtime.tabComparison.openResult(comparisonId)
                                    chooseComparisonSources = false
                                    showTabComparison = true
                                    activeTab.comparisonReturnTaskId = null
                                } else showCompanionSheet = true
                            }) {
                                Text("返回结论", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                            }
                        }
                    }
                }

                // Main Viewport
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (slide.value != 0f) {
                        val next = pool.adjacentTab(if (slide.value < 0) 1 else -1)
                        if (next != null && next !== activeTab) {
                            Column(Modifier.fillMaxSize().graphicsLayer {
                                translationX = slide.value + (if (slide.value < 0) size.width else -size.width)
                            }.background(palette.canvas).padding(14.dp)) {
                                Text(next.title.ifBlank { "新标签页" }, color = palette.textPrimary, maxLines = 1)
                                pool.preview(next)?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth()) }
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize().offset { IntOffset(slide.value.toInt(), 0) }) {
                    when {
                        activeTab == null || activeTab.url.isBlank() -> {
                            StartHomeScreen(
                                runtime = runtime,
                                onOpenSearchOverlay = { engine ->
                                    omnibarInitialEngine = engine
                                    isEditingOmnibar = true
                                },
                                onStartVoiceSearch = openVoiceSearchWithEngine,
                                onRequestSetDefaultBrowser = onRequestSetDefaultBrowser,
                                onOpenSettings = { settingsSection = SettingsSection.BROWSING },
                                onOpenProxyHub = {
                                    proxySheetInitialTab = 1
                                    showProxySheet = true
                                },
                                onOpenCompanion = {
                                    companionInitialQuestion = null
                                    companionAutoStart = false
                                    showCompanionSheet = true
                                },
                                onNavigateUrl = { url ->
                                    if (activeTab == null) pool.openHumanTab(url, true)
                                    else pool.navigateTab(activeTab, url)
                                }
                            )
                        }
                        activeTab.isPdfLoading -> {
                            PdfLoadingViewport(
                                url = activeTab.url,
                                onCancel = { pool.exitPdfInTab(activeTab) }
                            )
                        }
                        activeTab.pdfState != null -> {
                            val pdf = activeTab.pdfState!!
                            PdfReaderViewport(
                                pdfState = pdf,
                                onAskCompanion = {
                                    companionInitialQuestion = null
                                    companionAutoStart = false
                                    showCompanionSheet = true
                                },
                                onSavePrivateCopy = {
                                    scope.launch {
                                        try {
                                            pool.savePrivatePdf(pdf)
                                            BrowserFeedbackController.show("已保存到下载", BrowserToastKind.SUCCESS)
                                        } catch (err: java.io.IOException) {
                                            BrowserFeedbackController.show("保存失败：${err.message}", BrowserToastKind.WARNING)
                                        }
                                    }
                                },
                                onSaveToAmbient = {
                                    runtime.ambientVault.captureArticleOrPaperSnapshot(
                                        snapshot = pdf.snapshot,
                                        rawTabUrl = pdf.sourceUrl,
                                        forceManual = true
                                    )
                                    BrowserFeedbackController.show(
                                        "已将 PDF 加入待审沉淀箱",
                                        BrowserToastKind.SUCCESS
                                    )
                                },
                                onSendToMac = {
                                    scope.launch {
                                        val outcome = runtime.macChromeHandoff.sendUrlToMacChrome(
                                            url = pdf.sourceUrl,
                                            title = pdf.title
                                        )
                                        val kind = when (outcome.status) {
                                            MacHandoffStatus.OPENED_ON_MAC,
                                            MacHandoffStatus.OPENED_ON_MAC_BACKGROUND -> BrowserToastKind.SUCCESS
                                            MacHandoffStatus.QUEUED_OFFLINE -> BrowserToastKind.INFO
                                            else -> BrowserToastKind.WARNING
                                        }
                                        BrowserFeedbackController.show(outcome.message, kind)
                                    }
                                },
                                onExitPdf = { pool.exitPdfInTab(activeTab) }
                            )
                        }
                        activeTab.readerModeActive && activeTab.readerSnapshot != null -> {
                            key(activeTab.documentId) {
                                ReaderModeViewport(activeTab, runtime.settings, activeTab.readerSnapshot!!)
                            }
                        }
                        activeTab.stoppedLoad == StoppedLoad.BEFORE_CONTENT -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(if (activeTab.rendererLost) "网页进程已退出，重新加载可继续浏览" else "已停止加载", color = palette.textSecondary)
                                BrowserPrimaryButton(label = "重新加载", onClick = { pool.reloadPage(activeTab) })
                            }
                        }
                        activeTab.loadError != null -> {
                            RouteErrorStateView(
                                runtime = runtime,
                                tab = activeTab,
                                onRetry = {
                                    activeTab.loadError = null
                                    if (PdfDocumentEngine.isLikelyPdfUrl(activeTab.url)) {
                                        pool.openPdfInTab(activeTab, activeTab.url)
                                    } else {
                                        pool.reloadPage(activeTab)
                                    }
                                },
                                onAddStrictProxyAndRetry = { host ->
                                    runtime.addStrictProxyRuleAndEvict(host, includeSubdomains = true)
                                    activeTab.loadError = null
                                    if (PdfDocumentEngine.isLikelyPdfUrl(activeTab.url)) {
                                        pool.openPdfInTab(activeTab, activeTab.url)
                                    } else {
                                        pool.reloadPage(activeTab)
                                    }
                                },
                                onOpenProxyNodes = {
                                    proxySheetInitialTab = 1
                                    showProxySheet = true
                                }
                            )
                        }
                        else -> {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { c -> FrameLayout(c) },
                                update = { container ->
                                    val wv = pool.ensureWebViewCreated(activeTab)
                                    if (wv.parent !== container) {
                                        (wv.parent as? ViewGroup)?.removeView(wv)
                                        container.removeAllViews()
                                        container.addView(wv, FrameLayout.LayoutParams(-1, -1))
                                    }
                                }
                            )
                            if (activeTab.plane == TabPlane.HUMAN && activeTab.isLoading) {
                                SlowPageHint(activeTab, Modifier.align(Alignment.BottomCenter)) {
                                    pool.stopPageLoad(activeTab)
                                }
                            }
                            if (activeTab.plane == TabPlane.HUMAN && !activeTab.isLoading && activeTab.selectedText.isBlank()) {
                                ReadingPositionControls(activeTab, Modifier.align(Alignment.BottomEnd))
                            }
                        }
                    }
                    }
                    if (activeTab != null && activeTab.pullProgress > 0f) {
                        CircularProgressIndicator(progress = activeTab.pullProgress, color = palette.accent,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                                .background(palette.barSurface, CircleShape).padding(8.dp).size(24.dp))
                    }
                    // Overlay the indicator so finishing a load does not move or resize the WebView.
                    if (activeTab?.isLoading == true && activeTab.loadError == null) {
                        LinearProgressIndicator(
                            progress = { (activeTab.progress / 100f).coerceIn(0.06f, 1f) },
                            color = palette.accent,
                            trackColor = Color.Transparent,
                            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp)
                        )
                    }
                }

                // Bottom L3 Sensitive Action Human Confirmation Bar
                val pendingL3 = runtime.exploreController.pendingL3ForTab(activeTab)
                if (pendingL3 != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.warningSoft)
                            .border(1.dp, palette.warning.copy(alpha = 0.65f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = BrowserIcons.ShieldAlert,
                                contentDescription = null,
                                tint = palette.warning,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "敏感操作待本人拍板：${pendingL3.label}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "目标控件 ${pendingL3.elementId} 已在页面高亮标出，Agent 已暂停自动点击",
                                    fontSize = 11.5.sp,
                                    color = palette.textSecondary
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BrowserPrimaryButton(
                                label = "确认执行",
                                icon = BrowserIcons.Check,
                                height = 34.dp,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    scope.launch {
                                        val res = runtime.exploreController.confirmL3ActionAsync(pendingL3.taskId, pendingL3.confirmationId)
                                        val ok = res.optBoolean("ok", false)
                                        BrowserFeedbackController.show(
                                            when {
                                                ok -> "已按本人确认执行：${pendingL3.label}"
                                                res.optString("code") == "STALE_CONFIRMATION" -> "页面或控件已变化，请重新观察并确认"
                                                else -> "执行失败：${res.optString("code")}"
                                            },
                                            if (ok) BrowserToastKind.SUCCESS else BrowserToastKind.WARNING
                                        )
                                    }
                                }
                            )
                            BrowserSecondaryButton(
                                label = "拦截取消",
                                height = 34.dp,
                                contentColor = palette.danger,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    runtime.exploreController.dismissL3Action(pendingL3.taskId)
                                    BrowserFeedbackController.show("已拦截并取消该敏感操作", BrowserToastKind.INFO)
                                }
                            )
                        }
                    }
                }

                // Agent Login / Resume Handoff Bar (`P4-1`)
                if (pendingL3 == null && activeTab?.plane == TabPlane.AGENT && activeTab.boundTaskId != null && activeTab.boundPageId != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.accentSoft)
                            .border(0.5.dp, palette.accent.copy(alpha = 0.4f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "✦ 协作页 [${activeTab.boundPageId}] · 完成登录或展开正文后点右侧继续",
                            fontSize = 12.sp,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        BrowserPrimaryButton(
                            label = "继续读取",
                            height = 34.dp,
                            onClick = {
                                scope.launch {
                                    val snap = pool.captureLReadSnapshotFromTab(
                                        activeTab,
                                        "snap_${activeTab.boundTaskId}_${activeTab.boundPageId}_${System.currentTimeMillis()}"
                                    )
                                    if (snap != null) {
                                        runtime.persistSnapshotFile(snap)
                                        val quotes = snap.blocks.firstOrNull()?.let {
                                            listOf(TextQuoteLocator.createSelectorFromBlock("Q_${activeTab.boundPageId}_1", it, it.plainText.take(48)))
                                        }.orEmpty()
                                        runtime.agentEngine.sealPageSnapshot(
                                            activeTab.boundTaskId,
                                            activeTab.boundPageId,
                                            activeTab.url,
                                            snap,
                                            quotes,
                                            runtime.localCoordinator::onPageEvidenceDelivered
                                        )
                                        activeTab.awaitingHumanLogin = false
                                        runtime.persistTabsState()
                                        activeTaskIdForPanel = activeTab.boundTaskId
                                        showCompanionSheet = true
                                    }
                                }
                            }
                        )
                    }
                }

                // Non-blocking External App Hijack Guard Pill Bar (`P2-3`)
                activeTab?.blockedAppHijack?.let { hijack ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.subtleSurface)
                            .border(0.5.dp, palette.hairline)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(BrowserIcons.ShieldCheck, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
                            Text(
                                "已拦截自动唤起「${hijack.appName}」",
                                fontSize = 12.sp,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                runtime.adAndSchemeGuard.approveExternalLaunchOnce(hijack.rawUrl)
                                activeTab.blockedAppHijack = null
                                activeTab.webView?.loadUrl(hijack.rawUrl)
                            }) { Text("打开一次", fontSize = 12.sp, color = palette.accent) }
                            TextButton(onClick = { activeTab.blockedAppHijack = null }) {
                                Text("忽略", fontSize = 12.sp, color = palette.textTertiary)
                            }
                        }
                    }
                }

                // Find-in-page bar
                if (showFindBar && activeTab != null) {
                    FindInPageBar(
                        query = findQuery,
                        onQueryChange = {
                            findQuery = it
                            activeTab.webView?.findAllAsync(it)
                        },
                        onPrev = { activeTab.webView?.findNext(false) },
                        onNext = { activeTab.webView?.findNext(true) },
                        onClose = {
                            activeTab.webView?.clearMatches()
                            showFindBar = false
                        }
                    )
                }

                // Optional 1-Tap AI Digest Pill on Search / arXiv Paper Result Pages
                if (activeTab != null &&
                    activeTab.url.isNotBlank() &&
                    !activeTab.isLoading &&
                    activeTab.aiSearchSummaryBadge != null &&
                    !activeTab.resultDigestDismissed &&
                    activeTab.selectedText.isBlank() && !activeTab.readerModeActive &&
                    !showFindBar
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.accentSoft)
                            .border(0.5.dp, palette.accent.copy(alpha = 0.38f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(BrowserIcons.Sparkles, contentDescription = null, tint = palette.accent, modifier = Modifier.size(14.dp))
                            Text(
                                text = activeTab.aiSearchSummaryBadge.orEmpty(),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            BrowserPrimaryButton(
                                label = "提炼前排要点",
                                icon = BrowserIcons.Sparkles,
                                height = 30.dp,
                                onClick = {
                                    companionInitialQuestion = AiSearchRouter.buildResultDigestPrompt(activeTab.url)
                                    companionAutoStart = true
                                    showCompanionSheet = true
                                }
                            )
                            BrowserCircleIconButton(
                                icon = BrowserIcons.Close,
                                contentDescription = "收起速览提示",
                                size = 28.dp,
                                iconSize = 14.dp,
                                contentColor = palette.textTertiary,
                                onClick = { activeTab.resultDigestDismissed = true }
                            )
                        }
                    }
                }

                // Subtle Immersive Bilingual Translation Status Pill / Toggle
                if (activeTab != null &&
                    activeTab.url.isNotBlank() &&
                    (activeTab.bilingualActive || activeTab.bilingualStatusText.isNotBlank()) &&
                    activeTab.selectedText.isBlank() && !activeTab.readerModeActive &&
                    !showFindBar
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.accentSoft)
                            .border(0.5.dp, palette.accent.copy(alpha = 0.35f))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                BrowserIcons.Translate,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = activeTab.bilingualStatusText.ifBlank { "双语对照已开启" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                onClick = { runtime.bilingualTranslator.clearForTab(activeTab) }
                            ) {
                                Text(
                                    text = "切回原文",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.accent
                                )
                            }
                        }
                    }
                }

                // Compact floating Undo Close Tab bar (auto-dismisses in 5s)
                pool.lastUndoableClosedTab?.takeUnless { activeTab?.isIncognito == true }?.let { closed ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.cardSurface)
                            .border(0.7.dp, palette.strongBorder, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "已关闭「${closed.title.ifBlank { closed.url }}」",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                onClick = {
                                    pool.undoCloseLastTab()
                                    BrowserFeedbackController.show("已恢复关闭的标签页", BrowserToastKind.SUCCESS)
                                }
                            ) {
                                Text(
                                    text = "撤销",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.accent
                                )
                            }
                            BrowserCircleIconButton(
                                icon = BrowserIcons.Close,
                                contentDescription = "关闭撤销提示",
                                size = 24.dp,
                                iconSize = 12.dp,
                                contentColor = palette.textTertiary,
                                onClick = { pool.lastUndoableClosedTab = null }
                            )
                        }
                    }
                }

                val collapse = activeTab != null && activeTab.dockCollapsed && !showFindBar &&
                    activeTab.url.isNotBlank() && activeTab.loadError == null && !activeTab.isLoading &&
                    activeTab.pdfState == null && activeTab.stoppedLoad == null
                val visibility = animateFloatAsState(if (collapse) 0f else 1f, tween(155), label = "Browser toolbar")
                val toolbar = Modifier.graphicsLayer {
                    translationY = (1f - visibility.value) * size.height
                    alpha = visibility.value
                }
                if (activeTab != null && activeTab.plane == TabPlane.HUMAN && activeTab.selectedText.isNotBlank() &&
                    !activeTab.readerModeActive && activeTab.pdfState == null && !activeTab.isPdfLoading
                ) {
                    key(activeTab, activeTab.documentId, activeTab.url, activeTab.selectedText) {
                        SelectionFloatingActionBar(runtime, activeTab, settingsSection != null,
                            onConfigure = { settingsSection = SettingsSection.AI },
                            onAskQingJian = {
                                companionInitialQuestion = null
                                companionAutoStart = false
                                showCompanionSheet = true
                            })
                    }
                } else if (activeTab != null && collapse && visibility.value == 0f) {
                    Box(Modifier.fillMaxWidth().height(26.dp).background(palette.barSurface)
                        .clickable { activeTab.showDock() }.semantics { contentDescription = "显示工具栏" },
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.width(40.dp).height(4.dp).background(palette.textTertiary, CircleShape))
                    }
                } else if (activeTab?.readerModeActive == true) {
                    ReaderBar(runtime.settings, activeTab, toolbar,
                        onToggleBilingual = { runtime.bilingualTranslator.toggleForTab(activeTab) },
                        onTabs = { showTabsSheet = true })
                } else {
                    FloatingCapsuleBottomDock(
                        runtime = runtime,
                        activeTab = activeTab,
                        modifier = toolbar,
                        onSlide = { dragX = it },
                        visibleExternalGrants = visibleGrants.size + visibleExploreGrants.size,
                        onBack = {
                            if (activeTab != null && (activeTab.pdfState != null || activeTab.isPdfLoading)) {
                                pool.exitPdfInTab(activeTab)
                            } else if (activeTab != null) pool.goBackOrHome(activeTab)
                        },
                        onTapShield = {
                            proxySheetInitialTab = 0
                            showProxySheet = true
                        },
                        onTapOmnibar = {
                            runtime.interactionObserver?.invoke("address")
                            omnibarInitialEngine = SearchEngineTarget.AUTO_AI
                            isEditingOmnibar = true
                        },
                        onTapVoiceMic = { openVoiceSearchWithEngine(SearchEngineTarget.AUTO_AI) },
                        onReloadOrStop = { activeTab?.let(pool::reloadOrStop) },
                        onOpenCompanion = {
                            companionInitialQuestion = null
                            companionAutoStart = false
                            showCompanionSheet = true
                        },
                        onOpenTabs = {
                            runtime.interactionObserver?.invoke("tabs")
                            activeTab?.let { pool.schedulePreview(it, 320) }
                            showTabsSheet = true
                        },
                        onLongPressTabsNewTab = {
                            if (activeTab?.isIncognito == true) {
                                if (pool.openPrivateTab("") != null) BrowserFeedbackController.show("已新建无痕标签页")
                            } else {
                                pool.openHumanTab("")
                                BrowserFeedbackController.show("已新建标签页")
                            }
                        },
                        onOpenQuickMenu = { showQuickMenuSheet = true }
                    )
                }
            }
        }

        // Focused Omnibar Input Overlay (AI Smart Direct Search + Engine Selector + Voice Mic)
        AnimatedVisibility(
            visible = isEditingOmnibar,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            FocusedOmnibarOverlay(
                runtime = runtime,
                initialUrl = activeTab?.url.orEmpty(),
                initialEngine = omnibarInitialEngine,
                isRoutingAi = pendingSearch != null,
                onEdit = ::cancelSearch,
                onSwitchTab = { suggestion ->
                    val target = pool.humanTabs.firstOrNull {
                        it.tabId == suggestion.tabId && it.url == suggestion.url &&
                            it.isIncognito == (activeTab?.isIncognito == true)
                    }
                    if (target != null) {
                        dismissOmnibar()
                        pool.activeTabId = target.tabId
                        runtime.persistTabsState()
                    }
                },
                onSwitchToVoice = { chosenEngine ->
                    dismissOmnibar()
                    openVoiceSearchWithEngine(chosenEngine)
                },
                onSubmit = { rawInput, chosenEngine, useAi ->
                    cancelSearch()
                    val request = if (useAi) CancellationSignal() else null
                    pendingSearch = request
                    scope.launch {
                        val plan = runtime.executeSmartSearch(
                            rawInput = rawInput,
                            preferredEngine = chosenEngine,
                            targetTab = activeTab,
                            aiRequest = request
                        )
                        if (request?.isCanceled == true) return@launch
                        pendingSearch = null
                        isEditingOmnibar = false
                        if (plan.usedAiModel && plan.rewrittenQuery != rawInput.trim()) {
                            BrowserFeedbackController.show("✦ ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        }
                    }
                },
                onDismiss = ::dismissOmnibar
            )
        }

        // Non-intrusive Top Dynamic Pill Toast
        BrowserFloatingToastHost(modifier = Modifier.align(Alignment.TopCenter))
    }

    activeTab?.longPressTarget?.let { hit ->
        fun copyAddress(address: String, message: String) {
            activeTab.longPressTarget = null
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("url", address))
            BrowserFeedbackController.show(message, BrowserToastKind.SUCCESS)
        }
        ModalBottomSheet(
            onDismissRequest = { activeTab.longPressTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                hit.linkUrl?.let { link ->
                    ContextTargetHeader("链接", link)
                    BrowserSurfaceCard(contentPadding = PaddingValues(0.dp)) {
                        ContextMenuActionRow(BrowserIcons.Plus, "在后台新标签页打开") {
                            activeTab.longPressTarget = null
                            if (pool.openLinkFrom(activeTab, link, switchToTab = false) != null)
                                BrowserFeedbackController.show("已在后台新标签打开", BrowserToastKind.SUCCESS)
                        }
                        ContextMenuActionRow(BrowserIcons.ExternalLink, "在新标签页打开") {
                            activeTab.longPressTarget = null
                            pool.openLinkFrom(activeTab, link, switchToTab = true)
                        }
                        if (!activeTab.isIncognito) {
                            ContextMenuActionRow(BrowserIcons.Lock, "在无痕标签页打开") {
                                activeTab.longPressTarget = null
                                if (pool.openPrivateTab(link, switchToTab = true) != null) {
                                    BrowserFeedbackController.show("已在无痕标签页打开", BrowserToastKind.INFO)
                                }
                            }
                        }
                        ContextMenuActionRow(BrowserIcons.Copy, "复制链接地址") {
                            copyAddress(link, "已复制链接地址")
                        }
                        ContextMenuActionRow(BrowserIcons.Share, "分享链接") {
                            activeTab.longPressTarget = null
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, link)
                            }
                            ctx.startActivity(Intent.createChooser(share, "分享链接"))
                        }
                    }
                }
                hit.imageUrl?.let { imageUrl ->
                    val inline = imageUrl.startsWith("data:", ignoreCase = true)
                    ContextTargetHeader("图片", if (inline) "网页内嵌图片" else imageUrl)
                    BrowserSurfaceCard(contentPadding = PaddingValues(0.dp)) {
                        if (!inline) {
                            ContextMenuActionRow(BrowserIcons.ExternalLink, "在新标签页查看图片") {
                                activeTab.longPressTarget = null
                                pool.openLinkFrom(activeTab, imageUrl, switchToTab = true)
                            }
                            ContextMenuActionRow(BrowserIcons.Copy, "复制图片地址") {
                                copyAddress(imageUrl, "已复制图片地址")
                            }
                        }
                        ContextMenuActionRow(BrowserIcons.Download, "保存图片到相册") {
                            activeTab.longPressTarget = null
                            pool.saveImageToGallery(imageUrl, activeTab)
                        }
                        if (!activeTab.isIncognito) {
                            ContextMenuActionRow(BrowserIcons.Sparkles, "青简识图与提表", tint = palette.accent) {
                                activeTab.longPressTarget = null
                                visionPageTitle = activeTab.title
                                visionPageUrl = activeTab.url
                                visionImageUrl = imageUrl
                            }
                        }
                    }
                }
                if (!activeTab.isIncognito && hit.linkUrl != null) {
                    val link = hit.linkUrl
                    BrowserSurfaceCard(contentPadding = PaddingValues(0.dp)) {
                        if (MacChromeHandoffManager.isValidHttpUrl(link)) {
                            ContextMenuActionRow(BrowserIcons.Desktop, "在 Mac Chrome 打开", tint = palette.accent) {
                                activeTab.longPressTarget = null
                                scope.launch {
                                    val outcome = runtime.macChromeHandoff.sendUrlToMacChrome(link, link)
                                    val kind = when (outcome.status) {
                                        MacHandoffStatus.OPENED_ON_MAC,
                                        MacHandoffStatus.OPENED_ON_MAC_BACKGROUND -> BrowserToastKind.SUCCESS
                                        MacHandoffStatus.QUEUED_OFFLINE -> BrowserToastKind.INFO
                                        else -> BrowserToastKind.WARNING
                                    }
                                    BrowserFeedbackController.show(outcome.message, kind)
                                }
                            }
                        }
                        ContextMenuActionRow(BrowserIcons.Sparkles, "用青简预读链接", tint = palette.accent) {
                            activeTab.longPressTarget = null
                            val tid = "PRE_${System.currentTimeMillis()}"
                            val host = runCatching { Uri.parse(link).host.orEmpty() }.getOrDefault("")
                            if (host.isNotEmpty()) {
                                runtime.localCoordinator.createMultiPageVerificationTask(
                                    taskId = tid,
                                    question = "预读提取此链接核心要点",
                                    pageTargets = linkedMapOf("A" to link),
                                    scopePolicy = ScopePolicy(
                                        capabilityLevel = CapabilityLevel.L1_SCOPED_READ,
                                        allowedHosts = setOf(host)
                                    )
                                )
                                runtime.localCoordinator.dispatchReadsToBrowser(tid)
                                pool.openOrReuseAgentTab(tid, "A", link)
                                activeTaskIdForPanel = tid
                                BrowserFeedbackController.show("已交由青简后台静默预读", BrowserToastKind.INFO)
                            }
                        }
                    }
                }
            }
        }
    }

    visionImageUrl?.let { targetImg ->
        ModalBottomSheet(
            onDismissRequest = { visionImageUrl = null },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            ImageVisionAnalysisSheetContent(
                runtime = runtime,
                imageUrl = targetImg,
                pageTitle = visionPageTitle,
                pageUrl = visionPageUrl,
                onOpenSettings = {
                    visionImageUrl = null
                    settingsSection = SettingsSection.AI
                },
                onDismiss = { visionImageUrl = null }
            )
        }
    }

    if (showProxySheet) {
        ModalBottomSheet(
            onDismissRequest = { showProxySheet = false },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            ProxyAndSiteShieldSheet(
                runtime = runtime,
                tab = activeTab,
                initialTab = proxySheetInitialTab,
                onDismiss = { showProxySheet = false }
            )
        }
    }

    if (showQuickMenuSheet) {
        ModalBottomSheet(
            onDismissRequest = { showQuickMenuSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            QuickMenuAndThemeSheet(
                runtime = runtime,
                activeTab = activeTab,
                onOpenFindInPage = { showFindBar = true },
                onOpenBookmarksHistory = { showBookmarksHistorySheet = true },
                onOpenDownloads = { showDownloadsSheet = true },
                onOpenProxyHub = {
                    proxySheetInitialTab = if (runtime.proxyNodeCount == 0) 1 else 0
                    showProxySheet = true
                },
                onOpenSettings = { settingsSection = SettingsSection.BROWSING },
                onRequestSetDefaultBrowser = onRequestSetDefaultBrowser,
                onOpenDiagnosticsLab = { showDiagnosticsLabSheet = true },
                onDismiss = { showQuickMenuSheet = false }
            )
        }
    }

    settingsSection?.let { initialSection ->
        ModalBottomSheet(
            onDismissRequest = { settingsSection = null },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            BrowserSettingsSheet(
                initialSection = initialSection,
                runtime = runtime,
                onRequestSetDefaultBrowser = onRequestSetDefaultBrowser,
                onOpenProxyHub = {
                    proxySheetInitialTab = 1
                    showProxySheet = true
                },
                onOpenDiagnosticsLab = { showDiagnosticsLabSheet = true },
                onDismiss = { settingsSection = null }
            )
        }
    }

    if (showVoiceSearchSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                runtime.voiceController.cancel()
                showVoiceSearchSheet = false
            },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            VoiceSearchBottomSheet(
                runtime = runtime,
                initialEngine = voicePreferredEngine,
                activeTab = activeTab,
                onCompleted = { showVoiceSearchSheet = false },
                onSwitchToKeyboard = { chosenEngine ->
                    runtime.voiceController.cancel()
                    showVoiceSearchSheet = false
                    omnibarInitialEngine = chosenEngine
                    isEditingOmnibar = true
                }
            )
        }
    }

    if (showCompanionSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showCompanionSheet = false
                companionAutoStart = false
            },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            if (!runtime.isPersistedStateLoaded) {
                androidx.compose.material3.CircularProgressIndicator()
                return@ModalBottomSheet
            }
            QingJianCompanionSheet(
                onCompare = { chooseComparisonSources = false; showCompanionSheet = false; showTabComparison = true },
                runtime = runtime,
                activeTab = activeTab,
                focusedTaskId = activeTaskIdForPanel,
                initialQuestion = companionInitialQuestion,
                autoStartOnOpen = companionAutoStart,
                onSelectTask = { activeTaskIdForPanel = it },
                onOpenSettings = {
                    showCompanionSheet = false
                    companionAutoStart = false
                    settingsSection = SettingsSection.AI
                },
                onDismiss = {
                    showCompanionSheet = false
                    companionAutoStart = false
                }
            )
        }
    }

    if (showTabComparison) {
        ModalBottomSheet(onDismissRequest = { showTabComparison = false; externalSelection = null },
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = externalSelection != null), containerColor = palette.sheetSurface) {
            if (!runtime.isPersistedStateLoaded) {
                androidx.compose.material3.CircularProgressIndicator()
                return@ModalBottomSheet
            }
            TabComparisonSheet(runtime, chooseComparisonSources, externalSelection) { showTabComparison = false; externalSelection = null }
        }
    }

    if (showTabsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTabsSheet = false },
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            DualPlaneTabGridSheet(
                onCompare = { chooseComparisonSources = true; showTabsSheet = false; showTabComparison = true },
                runtime = runtime,
                onDismiss = { showTabsSheet = false }
            )
        }
    }

    if (showBookmarksHistorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showBookmarksHistorySheet = false },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            BookmarksAndHistorySheet(
                runtime = runtime,
                onNavigate = { url ->
                    showBookmarksHistorySheet = false
                    if (activeTab == null) pool.openHumanTab(url, true)
                    else pool.navigateTab(activeTab, url)
                }
            )
        }
    }

    if (showDownloadsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDownloadsSheet = false },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            DownloadManagerSheet(
                runtime = runtime,
                onDismiss = { showDownloadsSheet = false }
            )
        }
    }

    if (showDiagnosticsLabSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnosticsLabSheet = false },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            DiagnosticsAndFaultLabSheet(runtime = runtime)
        }
    }
}

/**
 * Editorial Start Home Screen (`素笺起始页`)
 */
@Composable
private fun StartHomeScreen(
    runtime: BrowserRuntimeHub,
    onOpenSearchOverlay: (SearchEngineTarget) -> Unit,
    onStartVoiceSearch: (SearchEngineTarget) -> Unit,
    onRequestSetDefaultBrowser: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProxyHub: () -> Unit,
    onOpenCompanion: () -> Unit,
    onNavigateUrl: (String) -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val proxyVer = runtime.proxyStateVersion
    val nodeCount = remember(proxyVer) { runtime.proxyNodeCount }
    val privateMode = runtime.tabPool.activeTab?.isIncognito == true
    val otaState = runtime.otaManager.uiState

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Top Brand & Theme Quick Cycle Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF0A2233), Color(0xFF0F766E))
                            )
                        )
                        .border(0.6.dp, Color(0x405EEAD4), RoundedCornerShape(11.dp))
                ) {
                    Icon(
                        imageVector = BrowserIcons.Compass,
                        contentDescription = null,
                        tint = Color(0xFFA7F3D0),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        if (privateMode) "无痕浏览" else "青简浏览器",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        letterSpacing = (-0.3).sp
                    )
                    if (privateMode) {
                        Text("关闭所有无痕页后结束会话", fontSize = 11.5.sp, color = palette.textTertiary)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserCircleIconButton(
                    icon = BrowserIcons.Settings,
                    contentDescription = "浏览器设置",
                    size = 36.dp,
                    iconSize = 18.dp,
                    containerColor = palette.subtleSurface,
                    borderColor = palette.hairline,
                    onClick = onOpenSettings
                )
                BrowserCircleIconButton(
                    icon = BrowserIcons.Palette,
                    contentDescription = "切换昼夜主题",
                    size = 36.dp,
                    iconSize = 18.dp,
                    containerColor = palette.subtleSurface,
                    borderColor = palette.hairline,
                    onClick = {
                        BrowserThemeController.cycleAppearanceMode(ctx)
                        val modeLabel = BrowserThemeController.settingsFlow.value.mode.label
                        BrowserFeedbackController.show("外观已切换：$modeLabel")
                    }
                )
            }
        }

        // In-App Verified OTA Update Banner (Appears automatically when a new release is detected/downloaded)
        when (otaState) {
            is BrowserOtaUiState.UpdateAvailable,
            is BrowserOtaUiState.Downloading,
            is BrowserOtaUiState.ReadyToInstall,
            is BrowserOtaUiState.NeedsInstallPermission,
            is BrowserOtaUiState.InstallerLaunched -> {
                val (headline, subtext, actionText) = when (otaState) {
                    is BrowserOtaUiState.Downloading -> Triple(
                        "正在后台下载新版本 v${otaState.meta.versionName} (${otaState.percent}%)",
                        "来源：${otaState.meta.source.label} · 自动进行 SHA-256 与同签名校验",
                        "${otaState.percent}%"
                    )
                    is BrowserOtaUiState.ReadyToInstall, is BrowserOtaUiState.InstallerLaunched -> {
                        val m = (otaState as? BrowserOtaUiState.ReadyToInstall)?.meta
                            ?: (otaState as BrowserOtaUiState.InstallerLaunched).meta
                        Triple(
                            "新版本 v${m.versionName} 已验签就绪",
                            m.releaseNotes.ifBlank { "免手动找包 · 点击一键覆盖升级并保留全部数据" },
                            "一键升级"
                        )
                    }
                    is BrowserOtaUiState.NeedsInstallPermission -> Triple(
                        "请允许「安装未知应用」完成升级",
                        "已通过同签名校验 (v${otaState.meta.versionName})，开启后将自动拉起安装",
                        "去开启"
                    )
                    is BrowserOtaUiState.UpdateAvailable -> Triple(
                        "发现新版本 v${otaState.meta.versionName}",
                        "来源：${otaState.meta.source.label} · 点击走内置高速通道下载安装",
                        "立即更新"
                    )
                    else -> Triple("", "", "")
                }
                BrowserSurfaceCard(
                    cornerRadius = 16.dp,
                    containerColor = palette.accentSoft,
                    borderColor = palette.accent.copy(alpha = 0.55f),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                    onClick = {
                        if (otaState !is BrowserOtaUiState.Downloading) {
                            runtime.otaManager.triggerDownloadOrInstall()
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(BrowserIcons.ArrowUpCircle, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(headline, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                                Text(subtext, fontSize = 11.5.sp, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        BrowserPrimaryButton(
                            label = actionText,
                            enabled = otaState !is BrowserOtaUiState.Downloading,
                            height = 32.dp,
                            onClick = { runtime.otaManager.triggerDownloadOrInstall() }
                        )
                    }
                }
            }
            else -> Unit
        }

        // Hero Search / URL + Voice Direct Search Capsule
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            val heroShape = RoundedCornerShape(26.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .shadow(elevation = if (palette.isDark) 0.dp else 3.dp, shape = heroShape, clip = false)
                    .background(palette.pillSurface, heroShape)
                    .border(0.8.dp, palette.strongBorder, heroShape)
                    .padding(start = 16.dp, end = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clickable { onOpenSearchOverlay(SearchEngineTarget.AUTO_AI) }
                ) {
                    Icon(BrowserIcons.Search, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                    Text(
                        "输入网址或搜索内容",
                        fontSize = 14.2.sp,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .browserBounceClick(scaleDown = 0.88f, shape = CircleShape) {
                                onStartVoiceSearch(SearchEngineTarget.AUTO_AI)
                            }
                            .background(palette.accentSoft, CircleShape)
                    ) {
                        Icon(BrowserIcons.Mic, contentDescription = "AI 语音直搜", tint = palette.accent, modifier = Modifier.size(17.dp))
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .browserBounceClick(scaleDown = 0.88f, shape = CircleShape, onClick = onOpenCompanion)
                            .background(palette.subtleSurface, CircleShape)
                    ) {
                        Icon(BrowserIcons.Sparkles, contentDescription = "青简伴读", tint = palette.textPrimary, modifier = Modifier.size(15.5.dp))
                    }
                }
            }
        }

        // Refined 4-Column Customizable Quick-Launch Squircle Grid
        var isEditingQuickSites by remember { mutableStateOf(false) }
        var showAddQuickSiteDialog by remember { mutableStateOf(false) }
        var newSiteLabel by remember { mutableStateOf("") }
        var newSiteUrl by remember { mutableStateOf("") }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("常用站点", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (isEditingQuickSites) {
                        TextButton(
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            onClick = {
                                runtime.resetDefaultQuickSites()
                                isEditingQuickSites = false
                                BrowserFeedbackController.show("已恢复默认常用站点", BrowserToastKind.INFO)
                            }
                        ) {
                            Text("恢复默认", fontSize = 11.5.sp, color = palette.textTertiary)
                        }
                    }
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        onClick = {
                            newSiteLabel = ""
                            newSiteUrl = ""
                            showAddQuickSiteDialog = true
                        }
                    ) {
                        Text("+ 添加", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
                    }
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        onClick = { isEditingQuickSites = !isEditingQuickSites }
                    ) {
                        Text(
                            if (isEditingQuickSites) "完成" else "编辑",
                            fontSize = 12.sp,
                            color = if (isEditingQuickSites) palette.accent else palette.textSecondary
                        )
                    }
                }
            }
            if (runtime.quickSites.isEmpty()) {
                BrowserSurfaceCard(
                    cornerRadius = 14.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("暂无常用站点，点右上角「+ 添加」自定义常用入口。", fontSize = 12.5.sp, color = palette.textSecondary)
                }
            } else {
                runtime.quickSites.toList().chunked(4).forEach { rowSites ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        rowSites.forEach { site ->
                            val siteTint = Color(site.tintHex)
                            val tileShape = RoundedCornerShape(16.dp)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .weight(1f)
                                    .browserBounceClick(scaleDown = 0.92f, shape = tileShape) {
                                        if (isEditingQuickSites) {
                                            runtime.removeQuickSite(site.url)
                                            BrowserFeedbackController.show("已移除「${site.label}」", BrowserToastKind.INFO)
                                        } else {
                                            onNavigateUrl(site.url)
                                        }
                                    }
                                    .padding(vertical = 4.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(50.dp)
                                        .background(siteTint.copy(alpha = if (palette.isDark) 0.16f else 0.11f), tileShape)
                                        .border(
                                            0.6.dp,
                                            if (isEditingQuickSites) palette.warning.copy(alpha = 0.6f) else siteTint.copy(alpha = 0.32f),
                                            tileShape
                                        )
                                ) {
                                    val quickFavicon = if (!privateMode) runtime.faviconStore.iconForUrl(site.url, isIncognito = false) else null
                                    if (quickFavicon != null && !quickFavicon.isRecycled) {
                                        Image(
                                            bitmap = quickFavicon.asImageBitmap(),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                        )
                                    } else {
                                        Text(
                                            text = site.monogram,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = siteTint
                                        )
                                    }
                                    if (isEditingQuickSites) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(3.dp)
                                                .size(16.dp)
                                                .background(palette.danger, CircleShape)
                                        ) {
                                            Icon(
                                                imageVector = BrowserIcons.Close,
                                                contentDescription = "移除站点",
                                                tint = Color.White,
                                                modifier = Modifier.size(10.dp)
                                            )
                                        }
                                    } else if (site.isProxied) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(5.5.dp)
                                                .background(palette.accent, CircleShape)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = site.label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        repeat(4 - rowSites.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (showAddQuickSiteDialog) {
            AlertDialog(
                onDismissRequest = { showAddQuickSiteDialog = false },
                containerColor = palette.sheetSurface,
                titleContentColor = palette.textPrimary,
                textContentColor = palette.textSecondary,
                title = { Text("添加常用站点", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = newSiteLabel,
                            onValueChange = { newSiteLabel = it },
                            label = { Text("名称") },
                            placeholder = { Text("例如：Claude", fontSize = 13.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newSiteUrl,
                            onValueChange = { newSiteUrl = it },
                            label = { Text("网址") },
                            placeholder = { Text("https://claude.ai", fontSize = 13.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = newSiteUrl.trim().isNotEmpty(),
                        onClick = {
                            val added = runtime.addQuickSite(newSiteLabel, newSiteUrl)
                            showAddQuickSiteDialog = false
                            if (added != null) {
                                BrowserFeedbackController.show("已添加常用站点「${added.label}」", BrowserToastKind.SUCCESS)
                            }
                        }
                    ) {
                        Text("添加", color = palette.accent, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddQuickSiteDialog = false }) {
                        Text("取消", color = palette.textSecondary)
                    }
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenProxyHub).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(if (nodeCount > 0) BrowserIcons.ShieldCheck else BrowserIcons.ShieldAlert,
                null, tint = if (nodeCount > 0) palette.accent else palette.warning, modifier = Modifier.size(17.dp))
            Text(
                if (nodeCount > 0) "按站分流 · 已配置 $nodeCount 个节点" else "未配置代理，需代理的网站暂不可用",
                modifier = Modifier.weight(1f), fontSize = 12.sp, color = palette.textSecondary
            )
            Text("管理 ›", color = palette.accent, fontSize = 12.sp)
        }

        // Recent History Chips (Clean editorial list when history exists)
        if (!privateMode && runtime.history.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("最近访问", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                runtime.history.take(4).forEach { item ->
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                        onClick = {
                            val pool = runtime.tabPool
                            val open = pool.humanTabs.filter { !it.isIncognito && it.url == item.url }
                                .maxByOrNull { it.lastSelectedAt }
                            if (open == null) onNavigateUrl(item.url)
                            else {
                                pool.activeTabId = open.tabId
                                runtime.persistTabsState()
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SiteFaviconAvatar(
                                faviconStore = runtime.faviconStore,
                                url = item.url,
                                fallbackIcon = BrowserIcons.Globe,
                                isIncognito = false,
                                size = 26.dp,
                                iconSize = 14.dp,
                                contentColor = palette.textTertiary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.url, fontSize = 11.sp, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        if (!privateMode && !runtime.isDefaultBrowser && !runtime.defaultBrowserPromptDismissed) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onRequestSetDefaultBrowser) { Text("设为手机默认浏览器", color = palette.accent) }
                Spacer(Modifier.weight(1f))
                BrowserCircleIconButton(
                    icon = BrowserIcons.Close,
                    contentDescription = "暂不提示",
                    onClick = { runtime.dismissDefaultBrowserPrompt() }
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * Safari / Arc-inspired Sleek Floating Capsule Bottom Dock (`54.dp`)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun FloatingCapsuleBottomDock(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
    modifier: Modifier,
    onSlide: (Float) -> Unit,
    visibleExternalGrants: Int = 0,
    onBack: () -> Unit,
    onTapShield: () -> Unit,
    onTapOmnibar: () -> Unit,
    onTapVoiceMic: () -> Unit,
    onReloadOrStop: () -> Unit,
    onOpenCompanion: () -> Unit,
    onOpenTabs: () -> Unit,
    onLongPressTabsNewTab: () -> Unit,
    onOpenQuickMenu: () -> Unit
) {
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val swipeThresholdPx = remember(density) { with(density) { 56.dp.toPx() } }
    val url = activeTab?.url.orEmpty()
    val isIncognito = activeTab?.isIncognito == true
    val host = remember(url) {
        runCatching { Uri.parse(url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
    }
    val proxyVer = runtime.proxyStateVersion
    val isStrictProxied = remember(host, proxyVer) {
        host.isNotEmpty() && runtime.ruleEngine.decide(host).action == RouteAction.STRICT_PROXY
    }
    val hasNodes = remember(proxyVer) { runtime.proxyNodeCount > 0 }
    val canGoBack = activeTab?.webView?.canGoBack() == true || url.isNotBlank() || activeTab?.openerId != null

    val ctx = LocalContext.current
    var addressMenu by remember(activeTab, url) { mutableStateOf(false) }
    if (addressMenu) {
        ModalBottomSheet(onDismissRequest = { addressMenu = false }, containerColor = palette.sheetSurface) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
                ContextMenuActionRow(BrowserIcons.Copy, "复制网址") {
                    addressMenu = false
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("url", url))
                    BrowserFeedbackController.show("已复制网址", BrowserToastKind.SUCCESS)
                }
                ContextMenuActionRow(BrowserIcons.ArrowRight, "粘贴并前往") {
                    addressMenu = false
                    val value = ctx.getSystemService(ClipboardManager::class.java)?.primaryClip
                        ?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                    if (AiSearchRouter.tryResolveDirectUrl(value, SearchEngineTarget.AUTO_AI) != null && activeTab != null) {
                        pool.navigateTab(activeTab, value)
                    } else BrowserFeedbackController.show("剪贴板中没有网址")
                }
                if (!isIncognito) ContextMenuActionRow(BrowserIcons.Share, "分享网址") {
                    addressMenu = false
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                    }, "分享网址"))
                }
            }
        }
    }
    val compact = LocalConfiguration.current.screenWidthDp < 390
    var history by remember(activeTab, activeTab?.documentId, url) { mutableStateOf<WebBackForwardList?>(null) }
    val canShowHistory = activeTab?.webView != null && activeTab.pdfState == null &&
        !activeTab.isPdfLoading && !activeTab.readerModeActive && url.isNotBlank()
    history?.let { snapshot ->
        ModalBottomSheet(
            onDismissRequest = { history = null },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Text("当前标签页的浏览记录", fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            LazyColumn(
                modifier = Modifier.navigationBarsPadding(),
                state = rememberLazyListState((snapshot.currentIndex - 1).coerceAtLeast(0))
            ) {
                items(snapshot.size) { index ->
                    val entry = snapshot.getItemAtIndex(index)
                    val offset = index - snapshot.currentIndex
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                            .background(if (offset == 0) palette.accentSoft else Color.Transparent)
                            .clickable(enabled = offset != 0) {
                                history = null
                                val view = activeTab?.webView ?: return@clickable
                                val live = view.copyBackForwardList()
                                if (activeTab === pool.activeTab && live.currentIndex == snapshot.currentIndex &&
                                    index < live.size && live.getItemAtIndex(index).url == entry.url
                                ) view.goBackOrForward(offset)
                            }.padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        Icon(when {
                            offset < 0 -> BrowserIcons.ArrowLeft
                            offset > 0 -> BrowserIcons.ArrowRight
                            else -> BrowserIcons.Globe
                        }, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.title.orEmpty().ifBlank { entry.url }, fontSize = 14.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(entry.url, color = palette.textSecondary, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (offset == 0) Text("当前页", color = palette.accent, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth().background(palette.barSurface)) {
        HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(CircleShape)
                    .combinedClickable(
                        enabled = canGoBack,
                        onClick = onBack,
                        onLongClickLabel = "查看当前标签页的浏览记录",
                        onLongClick = if (!canShowHistory) null else ({
                            val snapshot = activeTab?.webView?.copyBackForwardList()
                            if (snapshot != null && snapshot.size > 1) history = snapshot
                            else BrowserFeedbackController.show("当前标签页没有其他浏览记录")
                        })
                    ).semantics { contentDescription = "后退" }
            ) {
                Icon(BrowserIcons.ArrowLeft, null, tint = if (canGoBack) palette.textPrimary else palette.textTertiary,
                    modifier = Modifier.size(20.dp))
            }

            // Center Floating Domain / Search Capsule (supports horizontal swipe to switch adjacent tabs!)
            val capsuleShape = RoundedCornerShape(22.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .shadow(elevation = if (palette.isDark) 0.dp else 1.5.dp, shape = capsuleShape, clip = false)
                    .clip(capsuleShape)
                    .background(palette.pillSurface, capsuleShape)
                    .border(
                        0.7.dp,
                        if (isIncognito) palette.accent.copy(alpha = 0.65f) else palette.strongBorder,
                        capsuleShape
                    )
                    .pointerInput(pool.humanTabs.size, activeTab?.tabId) {
                        var movement = Offset.Zero
                        var horizontal = false
                        detectDragGestures(
                            onDragStart = { movement = Offset.Zero },
                            onDragCancel = { onSlide(0f) },
                            onDragEnd = {
                                onSlide(0f)
                                if (!horizontal && movement.y <= -swipeThresholdPx) {
                                    onOpenTabs()
                                } else if (horizontal && kotlin.math.abs(movement.x) >= swipeThresholdPx) {
                                    val delta = if (movement.x < 0) 1 else -1
                                    if (pool.adjacentTab(delta)?.let { it !== activeTab } == true) {
                                        pool.switchAdjacentHumanTab(delta)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                        ) { change, amount ->
                            change.consume()
                            if (movement == Offset.Zero) horizontal = kotlin.math.abs(amount.x) > kotlin.math.abs(amount.y)
                            movement += amount
                            if (horizontal && pool.adjacentTab(1)?.let { it !== activeTab } == true) {
                                onSlide(movement.x)
                            }
                        }
                    }
                    .padding(horizontal = 6.dp)
            ) {
                // Shield / Lock button inside left of capsule -> opens Proxy Hub directly!
                val (shieldIcon, shieldTint) = when {
                    host.isEmpty() -> (if (hasNodes) BrowserIcons.ShieldCheck else BrowserIcons.ShieldAlert) to
                        (if (hasNodes) palette.accent else palette.warning)
                    isStrictProxied && hasNodes -> BrowserIcons.ShieldCheck to palette.accent
                    isStrictProxied && !hasNodes -> BrowserIcons.ShieldAlert to palette.warning
                    url.startsWith("https://") -> BrowserIcons.Lock to palette.textSecondary
                    else -> BrowserIcons.Globe to palette.textTertiary
                }
                BrowserCircleIconButton(
                    icon = shieldIcon,
                    contentDescription = "分流网关与站点保护",
                    contentColor = shieldTint,
                    size = 36.dp,
                    iconSize = 17.dp,
                    onClick = onTapShield
                )

                // Clean Domain / Title Trigger + Subtle Incognito Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .combinedClickable(
                            onClick = onTapOmnibar,
                            onLongClickLabel = "网址操作",
                            onLongClick = if (url.isBlank()) null else ({ addressMenu = true })
                        )
                        .padding(horizontal = 4.dp)
                ) {
                    if (isIncognito) {
                        Text(
                            text = "无痕",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.accentSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                    Text(
                        text = host.ifBlank { if (isIncognito) "无痕搜索或输入网址" else "搜索或输入网址" },
                        fontSize = 14.sp,
                        fontWeight = if (host.isNotEmpty()) FontWeight.Medium else FontWeight.Normal,
                        color = if (host.isNotEmpty()) palette.textPrimary else palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start
                    )
                }

                // On narrow screens the editor still provides voice input.
                if (!compact || url.isBlank()) {
                    BrowserCircleIconButton(
                        icon = BrowserIcons.Mic,
                        contentDescription = "语音搜索",
                        contentColor = palette.accent,
                        size = 36.dp,
                        iconSize = 17.dp,
                        onClick = onTapVoiceMic
                    )
                }
                if (url.isNotBlank()) {
                    val loading = activeTab?.isLoading == true
                    key(loading) {
                        BrowserCircleIconButton(
                            icon = if (loading) BrowserIcons.Close else BrowserIcons.Refresh,
                            contentDescription = if (loading) "停止加载" else "刷新页面",
                            contentColor = palette.textSecondary,
                            size = 36.dp,
                            iconSize = 17.dp,
                            onClick = onReloadOrStop
                        )
                    }
                }
            }

            // QingJian AI Companion Button (`✦`) with subtle badge when ambient review items, active comparisons, or desktop grants need attention!
            val companionBadgeColor = when {
                visibleExternalGrants > 0 -> palette.warning
                runtime.tabComparison.busy -> palette.accent
                runtime.ambientVault.pendingCount > 0 -> palette.accent
                else -> null
            }
            BrowserCircleIconButton(
                icon = BrowserIcons.Sparkles,
                contentDescription = "青简伴读与待审沉淀箱",
                size = 40.dp,
                iconSize = 19.dp,
                containerColor = palette.accentSoft,
                contentColor = palette.accent,
                badgeColor = companionBadgeColor,
                onClick = onOpenCompanion
            )

            // Rounded-Square Tab Counter (Long-press = instant new tab!)
            BrowserTabCounterButton(
                count = pool.humanTabs.size,
                hasAgentAttention = pool.agentAttentionCount > 0,
                onClick = onOpenTabs,
                onLongClick = onLongPressTabsNewTab
            )

            // Modern Quick Menu Grid Trigger (`⋯`) with subtle OTA badge when update is ready!
            val hasReadyUpdate = runtime.otaManager.uiState is BrowserOtaUiState.ReadyToInstall ||
                runtime.otaManager.uiState is BrowserOtaUiState.UpdateAvailable
            BrowserCircleIconButton(
                icon = BrowserIcons.MoreHorizontal,
                contentDescription = "更多功能与主题",
                size = 40.dp,
                iconSize = 19.dp,
                badgeColor = if (hasReadyUpdate) palette.accent else null,
                onClick = onOpenQuickMenu
            )
        }
    }
}

@Composable
private fun SlowPageHint(tab: BrowserTabItem, modifier: Modifier, onStop: () -> Unit) {
    var visible by remember(tab, tab.documentId) { mutableStateOf(false) }
    LaunchedEffect(tab, tab.documentId) {
        delay(6_000)
        visible = true
    }
    if (!visible) return
    val palette = BrowserTheme.colors
    Row(
        modifier = modifier.padding(12.dp).shadow(3.dp, CircleShape)
            .background(palette.pillSurface, CircleShape).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("页面仍在加载", fontSize = 13.sp, color = palette.textSecondary)
        TextButton(onClick = onStop) { Text("停止", color = palette.accent) }
        BrowserCircleIconButton(
            icon = BrowserIcons.Close,
            contentDescription = "隐藏提示并继续加载",
            onClick = { visible = false }
        )
    }
}

@Composable
private fun ReadingPositionControls(tab: BrowserTabItem, modifier: Modifier) {
    val palette = BrowserTheme.colors
    val progress = tab.readingPercent
    var returnY by remember(tab, tab.documentId, tab.url) { mutableIntStateOf(0) }
    var visible by remember(tab, tab.documentId) { mutableStateOf(false) }
    LaunchedEffect(tab, tab.documentId, progress, tab.canJumpToTop, returnY) {
        if (returnY > 0) {
            if (progress == 0) delay(8_000)
            returnY = 0
        } else {
            visible = tab.canJumpToTop
            if (visible) {
                delay(4_000)
                visible = false
            }
        }
    }
    if (progress > 0) {
        Box(modifier.fillMaxWidth().height(2.dp)) {
            Box(Modifier.fillMaxWidth(progress / 100f).height(2.dp).background(palette.accent))
        }
    }
    if (visible || returnY > 0) {
        val returning = returnY > 0
        Row(
            modifier = modifier.padding(12.dp).shadow(3.dp, CircleShape)
                .background(palette.pillSurface, CircleShape)
                .clickable {
                    val view = tab.webView ?: return@clickable
                    tab.pendingRestoreScrollY = 0
                    val target = if (returning) returnY.coerceAtMost(view.verticalScrollLimit()) else 0
                    returnY = if (returning) 0 else view.scrollY
                    view.scrollTo(view.scrollX, target)
                }.height(44.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                if (returning) BrowserIcons.ArrowDown else BrowserIcons.ArrowUp,
                if (returning) null else "回到顶部", tint = palette.accent, modifier = Modifier.size(16.dp)
            )
            Text(if (returning) "回到刚才位置" else "$progress%", color = palette.textPrimary, fontSize = 12.sp)
        }
    }
}

/**
 * Focused Full-Screen Omnibar Input Overlay (Auto-select, 1-tap Clear, Clipboard Paste-and-Go)
 */
@Composable
private fun FocusedOmnibarOverlay(
    runtime: BrowserRuntimeHub,
    initialUrl: String,
    initialEngine: SearchEngineTarget = SearchEngineTarget.AUTO_AI,
    isRoutingAi: Boolean,
    onEdit: () -> Unit,
    onSwitchTab: (AddressSuggestion) -> Unit,
    onSwitchToVoice: (SearchEngineTarget) -> Unit,
    onSubmit: (String, SearchEngineTarget, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val focusRequester = remember { FocusRequester() }
    var selectedEngine by remember(initialEngine) { mutableStateOf(initialEngine) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    fun submit(text: String, engine: SearchEngineTarget, useAi: Boolean = false) {
        runtime.interactionObserver?.invoke("go")
        if (useAi) focusManager.clearFocus()
        keyboard?.hide()
        onSubmit(text, engine, useAi)
    }
    val seedText = if (initialEngine != SearchEngineTarget.AUTO_AI && initialUrl.startsWith("http")) "" else initialUrl
    var tfv by remember(initialEngine) {
        mutableStateOf(
            TextFieldValue(
                text = seedText,
                selection = TextRange(0, seedText.length)
            )
        )
    }
    val currentTab = runtime.tabPool.activeTab
    var canRewrite by remember(currentTab) { mutableStateOf(false) }
    LaunchedEffect(currentTab) {
        if (currentTab?.isIncognito != true && currentTab?.plane != TabPlane.AGENT) {
            canRewrite = withContext(Dispatchers.IO) { runtime.aiClient.loadConfig().isLiveModelConfigured }
        }
    }
    val clipboardPreview = remember(currentTab) {
        if (currentTab?.isIncognito == true || currentTab?.plane == TabPlane.AGENT) return@remember null
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 240 }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val placeholderText = when (selectedEngine) {
        SearchEngineTarget.AUTO_AI -> "输入网址或搜索内容"
        else -> "搜索 ${selectedEngine.shortLabel}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        val suggestions by remember(currentTab, initialEngine) {
            derivedStateOf {
                addressSuggestions(tfv.text, currentTab, runtime.tabPool.tabs, runtime.bookmarks, runtime.quickSites, runtime.history)
            }
        }
        if (!isRoutingAi) {
            LazyColumn(modifier = Modifier.weight(1f), reverseLayout = true) {
                items(suggestions, key = { it.url }) { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            if (item.tabId != null) {
                                keyboard?.hide()
                                onSwitchTab(item)
                            } else submit(item.url, SearchEngineTarget.AUTO_AI)
                        }.padding(vertical = 6.dp)
                    ) {
                        val icon = when (item.source) {
                            AddressSource.OPEN -> BrowserIcons.Layers
                            AddressSource.BOOKMARK -> BrowserIcons.Bookmark
                            AddressSource.QUICK_SITE -> BrowserIcons.Globe
                            AddressSource.HISTORY -> BrowserIcons.History
                        }
                        SiteFaviconAvatar(
                            faviconStore = runtime.faviconStore,
                            url = item.url,
                            fallbackIcon = icon,
                            isIncognito = currentTab?.isIncognito == true,
                            size = 28.dp,
                            iconSize = 16.dp,
                            contentColor = palette.textSecondary
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(item.title, fontSize = 14.sp, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(item.url, fontSize = 12.sp, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(item.source.label, fontSize = 12.sp, color = palette.accent)
                        BrowserCircleIconButton(
                            icon = BrowserIcons.ArrowUp,
                            contentDescription = "填入地址：${item.title}",
                            size = 44.dp,
                            onClick = {
                                onEdit()
                                tfv = TextFieldValue(item.url, selection = TextRange(item.url.length))
                                focusRequester.requestFocus()
                                keyboard?.show()
                            }
                        )
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        if (isRoutingAi) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 4.dp)
            ) {
                Icon(BrowserIcons.Sparkles, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
                Text("AI 正在优化检索词并直达目标站点…", fontSize = 12.5.sp, color = palette.accent)
            }
        }

        if (!isRoutingAi && (tfv.text.isBlank() || tfv.text == seedText) && !clipboardPreview.isNullOrBlank() && clipboardPreview != initialUrl) {
            BrowserSurfaceCard(
                cornerRadius = 14.dp,
                containerColor = palette.accentSoft,
                borderColor = palette.accent.copy(alpha = 0.45f),
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                onClick = {
                    submit(clipboardPreview, selectedEngine)
                }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("粘贴并直搜 / 前往", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
                        Text(clipboardPreview, fontSize = 12.sp, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(BrowserIcons.ArrowRight, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                }
            }
        }

        // Engine Scope Selector Chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (canRewrite && tfv.text.isNotBlank() && !isRoutingAi &&
                AiSearchRouter.tryResolveDirectUrl(tfv.text, SearchEngineTarget.AUTO_AI) == null
            ) {
                TextButton(modifier = Modifier.height(36.dp),
                    onClick = { submit(tfv.text, selectedEngine, useAi = true) }) { Text("AI 优化") }
            }
            SearchEngineTarget.entries.forEach { eng ->
                val active = selectedEngine == eng
                val chipShape = RoundedCornerShape(15.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(36.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
                            onEdit()
                            selectedEngine = eng
                        }
                        .background(if (active) palette.accentSoft else palette.subtleSurface, chipShape)
                        .border(
                            width = if (active) 0.9.dp else 0.5.dp,
                            color = if (active) palette.accent else palette.hairline,
                            shape = chipShape
                        )
                        .padding(horizontal = 11.dp)
                ) {
                    Text(
                        text = eng.shortLabel,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) palette.accent else palette.textSecondary
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val barShape = RoundedCornerShape(22.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .background(palette.pillSurface, barShape)
                    .border(1.2.dp, palette.accent, barShape)
                    .padding(start = 12.dp, end = 5.dp)
            ) {
                Icon(
                    imageVector = BrowserIcons.Search,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.5.dp)
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = tfv,
                    onValueChange = {
                        if (it.text != tfv.text) onEdit()
                        val typed = it.text
                        val prefix = tfv.text.take(tfv.selection.min)
                        val completion = if (currentTab?.isIncognito != true && it.composition == null &&
                            it.selection == TextRange(typed.length) && typed.length == prefix.length + 1 &&
                            typed.startsWith(prefix) && selectedEngine == SearchEngineTarget.AUTO_AI
                        ) completeHost(typed, suggestions) else null
                        tfv = if (completion == null) it else TextFieldValue(completion, TextRange(typed.length, completion.length))
                    },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.textPrimary,
                        fontSize = 15.sp
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        if (tfv.text.isNotBlank() && !isRoutingAi) {
                            submit(tfv.text, selectedEngine)
                        }
                    }),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { if (it.isFocused) runtime.interactionObserver?.invoke("focused") }
                        .focusRequester(focusRequester),
                    decorationBox = { inner ->
                        if (tfv.text.isEmpty()) {
                            Text(placeholderText, color = palette.textTertiary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        inner()
                    }
                )
                if (tfv.text.isNotEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
                                onEdit()
                                tfv = TextFieldValue("")
                            }
                            .background(palette.subtleSurface, CircleShape)
                    ) {
                        Icon(BrowserIcons.Close, contentDescription = "清空", tint = palette.textSecondary, modifier = Modifier.size(13.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
                            onSwitchToVoice(selectedEngine)
                        }
                        .background(palette.accentSoft, CircleShape)
                ) {
                    Icon(BrowserIcons.Mic, contentDescription = "切换语音输入", tint = palette.accent, modifier = Modifier.size(15.dp))
                }
            }

            if (tfv.text.isNotBlank() && !isRoutingAi) {
                BrowserPrimaryButton(
                    label = "前往",
                    height = 44.dp,
                    onClick = {
                        submit(tfv.text, selectedEngine)
                    }
                )
            } else {
                TextButton(onClick = onDismiss) {
                    Text("取消", fontSize = 14.sp, color = palette.textSecondary)
                }
            }
        }
    }
}

private fun BrowserTabItem.dismissSelection() {
    selectedText = ""
    webView?.evaluateJavascript("window.getSelection()?.removeAllRanges()", null)
    showDock()
}

@Composable
private fun SelectionFloatingActionBar(
    runtime: BrowserRuntimeHub,
    tab: BrowserTabItem,
    settingsOpen: Boolean,
    onConfigure: () -> Unit,
    onAskQingJian: () -> Unit
) {
    val palette = BrowserTheme.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = tab.selectedText
    val document = tab.documentId
    val url = tab.url
    val pool = runtime.tabPool
    var config by remember { mutableStateOf<AiEndpointConfig?>(null) }
    var request by remember { mutableStateOf<CancellationSignal?>(null) }
    var action by remember { mutableStateOf<SelectionAction?>(null) }
    var result by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(settingsOpen) {
        if (!tab.isIncognito && !settingsOpen) {
            config = withContext(Dispatchers.IO) { runtime.aiClient.loadConfig() }
        }
    }
    DisposableEffect(Unit) { onDispose { request?.cancel() } }
    fun stillSelected() = pool.activeTab === tab && !tab.isIncognito && tab.documentId == document &&
        tab.url == url && tab.selectedText == text && !tab.readerModeActive
    fun runAction(next: SelectionAction) {
        val cfg = config ?: return
        if (!cfg.isLiveModelConfigured) return onConfigure()
        if (request != null || !stillSelected()) return
        val signal = CancellationSignal()
        request = signal
        action = next
        result = ""
        failed = false
        more = false
        scope.launch {
            try {
                val current = pool.evaluateJs(tab, BrowserDocumentScripts.selectionTextScript)
                if (!stillSelected() || signal.isCanceled) return@launch
                if (current != text) {
                    tab.selectedText = ""
                    BrowserFeedbackController.show("选段已变化，请重新选择", BrowserToastKind.INFO)
                    return@launch
                }
                val answer = withContext(Dispatchers.IO) {
                    runtime.aiClient.processSelectionBlocking(next, text, cfg, signal)
                }
                if (!signal.isCanceled && stillSelected()) result = answer
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!signal.isCanceled && stillSelected()) failed = true
            } finally {
                if (request === signal) request = null
            }
        }
    }
    fun copy(value: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("quote", value))
        BrowserFeedbackController.show("已复制", BrowserToastKind.SUCCESS)
    }
    Column(Modifier.fillMaxWidth().background(palette.barSurface).padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val destination = config?.takeIf { it.isLiveModelConfigured }?.let { Uri.parse(it.effectiveBaseUrl).host }
            val hint = when {
                tab.isIncognito -> "无痕选段"
                config == null -> "已选中"
                destination == null -> "点下方操作配置模型"
                else -> "仅发送${if (text.length >= 2000) "前 2000 字" else "选段"}至 $destination"
            }
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.textPrimary)
                Text(hint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.textSecondary)
            }
            BrowserCircleIconButton(icon = BrowserIcons.Copy, contentDescription = "复制选段",
                size = 40.dp, iconSize = 16.dp, onClick = { copy(text); tab.dismissSelection() })
            BrowserCircleIconButton(icon = BrowserIcons.Close, contentDescription = "关闭选段",
                size = 40.dp, iconSize = 16.dp, onClick = { tab.dismissSelection() })
        }
        if (tab.isIncognito) return@Column
        if (result.isNotBlank()) {
            key(result) {
                Text(result, Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp / 4).dp)
                    .verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    color = palette.textPrimary, fontSize = 15.sp, lineHeight = 23.sp)
            }
        }
        if (request != null || failed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (failed) "${action?.label}失败，请检查网络或模型配置" else "正在${action?.label}…",
                    Modifier.weight(1f), color = palette.textPrimary, fontSize = 14.sp)
                if (failed) {
                    TextButton(onClick = { action?.let(::runAction) }) { Text("重试") }
                    TextButton(onClick = onConfigure) { Text("设置") }
                } else {
                    TextButton(onClick = { request?.cancel(); request = null }) { Text("取消") }
                }
            }
        }
        if (request == null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically) {
                SelectionAction.entries.forEach { item ->
                    TextButton(enabled = config != null, onClick = { runAction(item) }) {
                        Text(item.label, color = if (action == item && result.isNotBlank()) palette.accent else palette.textPrimary)
                    }
                }
                if (result.isNotBlank()) {
                    TextButton(onClick = { copy(result) }) { Text("复制结果") }
                }
                TextButton(onClick = { more = !more }) { Text(if (more) "收起" else "更多") }
            }
            if (more) {
                Row {
                    TextButton(onClick = onAskQingJian) { Text("问青简") }
                    TextButton(onClick = {
                        runtime.saveNoteToVault(title = tab.title, url = url, markdown = "> $text\n\n来源：$url",
                            handoffToQingJianApp = false)
                        BrowserFeedbackController.show("已将选段归档至知识库", BrowserToastKind.SUCCESS)
                        tab.dismissSelection()
                    }) { Text("存知识库") }
                    TextButton(onClick = onConfigure) { Text("配置模型") }
                }
            }
        }
    }
}

@Composable
private fun FindInPageBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit
) {
    val palette = BrowserTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.subtleSurface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(BrowserIcons.Search, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(color = palette.textPrimary, fontSize = 14.sp),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) Text("在网页中查找…", color = palette.textTertiary, fontSize = 14.sp)
                inner()
            }
        )
        BrowserCircleIconButton(icon = BrowserIcons.ArrowUp, contentDescription = "上一个", size = 30.dp, iconSize = 15.dp, onClick = onPrev)
        BrowserCircleIconButton(icon = BrowserIcons.ArrowDown, contentDescription = "下一个", size = 30.dp, iconSize = 15.dp, onClick = onNext)
        BrowserCircleIconButton(icon = BrowserIcons.Close, contentDescription = "关闭查找", size = 30.dp, iconSize = 15.dp, onClick = onClose)
    }
}

@Composable
private fun ReaderBar(
    settings: BrowserSettingsStore,
    tab: BrowserTabItem,
    modifier: Modifier,
    onToggleBilingual: () -> Unit,
    onTabs: () -> Unit
) {
    val palette = BrowserTheme.colors
    var editing by remember(tab) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().background(palette.barSurface)) {
        HorizontalDivider(color = palette.hairline)
        if (editing) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("字号 ${settings.readerSize}", Modifier.weight(1f), color = palette.textPrimary)
                TextButton(enabled = settings.readerSize > 14,
                    onClick = { settings.updateReaderStyle(settings.readerSize - 1, settings.readerSpacing) }) { Text("减小") }
                TextButton(enabled = settings.readerSize < 26,
                    onClick = { settings.updateReaderStyle(settings.readerSize + 1, settings.readerSpacing) }) { Text("增大") }
                TextButton(onClick = { settings.updateReaderStyle(17, 170) }) { Text("重置") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("行距", Modifier.weight(1f), color = palette.textPrimary)
                for ((label, spacing) in listOf("紧凑" to 140, "标准" to 170, "宽松" to 200)) {
                    TextButton(onClick = { settings.updateReaderStyle(settings.readerSize, spacing) },
                        modifier = Modifier.background(if (spacing == settings.readerSpacing) palette.accentSoft else Color.Transparent, CircleShape)) {
                        Text(label, color = if (spacing == settings.readerSpacing) palette.accent else palette.textSecondary)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { editing = !editing }) { Text(if (editing) "完成" else "排版") }
            TextButton(onClick = onToggleBilingual) { Text(if (tab.bilingualActive) "原文" else "双语") }
            TextButton(onClick = { tab.readerModeActive = false }) { Text("退出阅读") }
            BrowserCircleIconButton(icon = BrowserIcons.Layers, contentDescription = "切换标签页", onClick = onTabs)
        }
    }
}

@Composable
private fun ReaderModeViewport(tab: BrowserTabItem, settings: BrowserSettingsStore, snapshot: LReadSnapshot) {
    val palette = BrowserTheme.colors
    val fontScale = settings.readerSize / 15.5f
    val spacing = settings.readerSpacing / 100f
    val threshold = with(LocalDensity.current) { 36.dp.toPx() }
    val scroll = remember(tab, threshold) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                tab.trackReadingDrag(-consumed.y, threshold)
                return Offset.Zero
            }
        }
    }
    val state = rememberLazyListState(tab.readerIndex, tab.readerOffset)
    DisposableEffect(state) {
        onDispose {
            tab.readerIndex = state.firstVisibleItemIndex
            tab.readerOffset = state.firstVisibleItemScrollOffset
        }
    }
    val tablesByAnchor = remember(snapshot) { snapshot.tables.associateBy { it.anchorId } }
    val content = remember(snapshot) {
        val heading = snapshot.blocks.firstOrNull()
        if (heading?.tag == "h1" && heading.plainText.trim() == snapshot.title.trim()) snapshot.blocks.drop(1)
        else snapshot.blocks
    }

    LazyColumn(
        state = state,
        modifier = Modifier
            .fillMaxSize().nestedScroll(scroll)
            .background(palette.canvas)
            .padding(horizontal = 20.dp),
        contentPadding = PaddingValues(vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                snapshot.title,
                fontSize = (21 * fontScale).sp,
                lineHeight = (29 * fontScale).sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            if (snapshot.author.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(snapshot.author, fontSize = 12.5.sp, color = palette.textTertiary)
            }
            HorizontalDivider(modifier = Modifier.padding(top = 12.dp), color = palette.hairline)
        }
        items(content, key = { it.anchorId }) { blk ->
            val tbl = tablesByAnchor[blk.anchorId]
            if (tbl != null) {
                BrowserSurfaceCard(containerColor = palette.subtleSurface) {
                    Column(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        if (tbl.caption.isNotBlank()) {
                            Text(tbl.caption, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = palette.textPrimary)
                            Spacer(Modifier.height(4.dp))
                        }
                        Text(tbl.toMarkdownTable(), fontFamily = FontFamily.Monospace, fontSize = (12 * fontScale).sp, lineHeight = (12 * fontScale * spacing).sp, color = palette.textPrimary)
                    }
                }
            } else {
                val baseSp = when (blk.tag) {
                    "h1" -> 19.5f
                    "h2" -> 17.5f
                    "h3" -> 16f
                    else -> 15.5f
                } * fontScale
                val translated = if (tab.bilingualActive) tab.bilingualTranslations[blk.anchorId] else null
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = blk.plainText,
                        fontSize = baseSp.sp,
                        lineHeight = (baseSp * spacing).sp,
                        fontWeight = if (blk.tag.startsWith("h")) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = if (blk.tag == "pre") FontFamily.Monospace else FontFamily.Default,
                        color = palette.textPrimary
                    )
                    if (!translated.isNullOrBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .height(18.dp)
                                    .padding(top = 3.dp)
                                    .background(palette.accent, RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = translated,
                                fontSize = (baseSp * 0.94f).sp,
                                lineHeight = (baseSp * spacing * 0.94f).sp,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteErrorStateView(
    runtime: BrowserRuntimeHub,
    tab: BrowserTabItem,
    onRetry: () -> Unit,
    onAddStrictProxyAndRetry: (String) -> Unit,
    onOpenProxyNodes: () -> Unit
) {
    val err = tab.loadError ?: return
    val palette = BrowserTheme.colors
    val hasNodes = runtime.proxyNodeCount > 0

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BrowserSurfaceCard(cornerRadius = 20.dp, contentPadding = PaddingValues(20.dp)) {
            if (err.isSslError) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(BrowserIcons.ShieldAlert, contentDescription = null, tint = palette.danger, modifier = Modifier.size(22.dp))
                    Text(
                        "连接不是私密连接",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${err.failedHost}：${err.description}",
                    fontSize = 13.sp,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "为防止信息泄露或中间人劫持，浏览器已拦截本次不安全连接。请确认网址正确、系统日期时间无误后再重试。",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(14.dp))
                BrowserPrimaryButton(
                    label = "重新加载",
                    icon = BrowserIcons.Refresh,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onRetry
                )
            } else if (err.routeAction == RouteAction.STRICT_PROXY) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(BrowserIcons.ShieldAlert, contentDescription = null, tint = palette.warning, modifier = Modifier.size(22.dp))
                    Text(
                        if (!hasNodes) "尚未配置代理节点" else "代理节点未能建立连接",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "目标域名 ${err.failedHost} 已启用严格防泄漏保护，不会静默回退本地直连。",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "连接阶段：${err.gatewayStage ?: "阻断"} · ${err.gatewayDetail.ifBlank { err.description }}",
                    fontSize = 12.sp,
                    color = palette.textTertiary
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrowserPrimaryButton(
                        label = if (!hasNodes) "前往导入代理节点" else "切换或测速节点",
                        icon = BrowserIcons.Zap,
                        onClick = onOpenProxyNodes
                    )
                    BrowserSecondaryButton(label = "重试本页", icon = BrowserIcons.Refresh, onClick = onRetry)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(BrowserIcons.Globe, contentDescription = null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Text("直连响应超时或连接重置", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                }
                Spacer(Modifier.height(8.dp))
                Text("${err.failedHost} (${err.description})", fontSize = 12.5.sp, color = palette.textSecondary)
                Spacer(Modifier.height(14.dp))
                BrowserPrimaryButton(
                    label = "重新加载",
                    icon = BrowserIcons.Refresh,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onRetry
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrowserSecondaryButton(label = "本站始终使用代理", modifier = Modifier.weight(1f), onClick = { onAddStrictProxyAndRetry(err.failedHost) })
                    BrowserSecondaryButton(label = "管理节点池", modifier = Modifier.weight(1f), onClick = onOpenProxyNodes)
                }
            }
        }
    }
}

@Composable
private fun ContextTargetHeader(kind: String, target: String) {
    val palette = BrowserTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(kind, fontSize = 13.sp, color = palette.accent, fontWeight = FontWeight.SemiBold)
        Text(target, fontSize = 12.sp, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ContextMenuActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = BrowserTheme.colors.textPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}

private data class VisionModePreset(
    val label: String,
    val prompt: String
)

private val VISION_MODE_PRESETS = listOf(
    VisionModePreset(
        label = "核心解图",
        prompt = "请用简洁清晰的中文 Markdown 解读这张图片的核心内容、关键结构或主要结论；若图中存在数值、坐标轴或对比表，请同时提炼要点。"
    ),
    VisionModePreset(
        label = "提取表格数据",
        prompt = "请精确提取图中所有图表、坐标轴、对比指标或表格里的数值与图例，还原为标准 Markdown 表格（注明单位），并补充 2~3 条关键数据趋势结论。"
    ),
    VisionModePreset(
        label = "翻译图中文字",
        prompt = "请按版面或模块顺序列出图中文字，并准确翻译为自然流畅的简体中文，保留专业术语与专有名词原文对照。"
    )
)

@Composable
private fun ImageVisionAnalysisSheetContent(
    runtime: BrowserRuntimeHub,
    imageUrl: String,
    pageTitle: String,
    pageUrl: String,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()

    var selectedModeIndex by remember(imageUrl) { mutableIntStateOf(0) }
    var customPrompt by remember(imageUrl) { mutableStateOf("") }
    var cachedImage by remember(imageUrl) { mutableStateOf<Pair<ByteArray, String>?>(null) }
    var isLoading by remember(imageUrl) { mutableStateOf(false) }
    var loadingStatus by remember(imageUrl) { mutableStateOf("") }
    var resultMarkdown by remember(imageUrl) { mutableStateOf("") }
    var errorMessage by remember(imageUrl) { mutableStateOf<String?>(null) }
    var activeSignal by remember(imageUrl) { mutableStateOf<CancellationSignal?>(null) }

    DisposableEffect(imageUrl) {
        onDispose {
            activeSignal?.cancel()
            activeSignal = null
        }
    }

    fun startAnalysis(promptText: String, modeIndex: Int) {
        activeSignal?.cancel()
        val signal = CancellationSignal()
        activeSignal = signal
        selectedModeIndex = modeIndex
        isLoading = true
        errorMessage = null

        scope.launch {
            try {
                val (imgBytes, mimeType) = cachedImage ?: run {
                    loadingStatus = "正在按站代理抓取并压缩图片…"
                    val fetched = runtime.tabPool.fetchAndCompressImageForVision(imageUrl)
                    signal.throwIfCanceled()
                    cachedImage = fetched
                    fetched
                }
                loadingStatus = "✦ 青简正在解读图像与图表数据…"
                val analysis = withContext(Dispatchers.IO) {
                    runtime.aiClient.analyzeImageBlocking(
                        imageBytes = imgBytes,
                        mimeType = mimeType,
                        prompt = promptText,
                        pageTitle = pageTitle,
                        pageUrl = pageUrl,
                        signal = signal
                    )
                }
                signal.throwIfCanceled()
                resultMarkdown = analysis.ifBlank { "模型未返回可显示的解读内容，请尝试调整提示词后重试。" }
            } catch (_: OperationCanceledException) {
                BrowserFeedbackController.show("已停止图像分析", BrowserToastKind.INFO)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                errorMessage = err.message ?: "图像分析失败，请检查代理节点或模型密钥"
            } finally {
                if (activeSignal === signal) {
                    activeSignal = null
                    isLoading = false
                    loadingStatus = ""
                }
            }
        }
    }

    LaunchedEffect(imageUrl) {
        startAnalysis(VISION_MODE_PRESETS[0].prompt, 0)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = BrowserIcons.Sparkles,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "青简解图 · 多模态视觉分析",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    val metaLabel = cachedImage?.let { (bytes, mime) ->
                        "已安全压缩 · ${mime.removePrefix("image/").uppercase()} · ${(bytes.size / 1024).coerceAtLeast(1)} KB"
                    } ?: imageUrl.take(72)
                    Text(
                        text = metaLabel,
                        fontSize = 11.5.sp,
                        color = palette.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            BrowserCircleIconButton(
                icon = BrowserIcons.Close,
                contentDescription = "关闭",
                size = 32.dp,
                iconSize = 16.dp,
                onClick = {
                    activeSignal?.cancel()
                    onDismiss()
                }
            )
        }

        // Quick Mode Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VISION_MODE_PRESETS.forEachIndexed { idx, preset ->
                val selected = selectedModeIndex == idx && customPrompt.isBlank()
                val chipShape = RoundedCornerShape(16.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(34.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
                            customPrompt = ""
                            startAnalysis(preset.prompt, idx)
                        }
                        .background(
                            if (selected) palette.accentSoft else palette.subtleSurface,
                            chipShape
                        )
                        .border(
                            width = 0.8.dp,
                            color = if (selected) palette.accent else palette.hairline,
                            shape = chipShape
                        )
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = preset.label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) palette.accent else palette.textPrimary
                    )
                }
            }
        }

        // Custom Follow-Up Prompt Input + Re-analyze Button
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customPrompt,
                onValueChange = { customPrompt = it },
                placeholder = {
                    Text(
                        text = "自定义追问（如：提取横纵轴数值并对比最高与最低项）…",
                        fontSize = 13.sp,
                        color = palette.textTertiary
                    )
                },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                BrowserPrimaryButton(
                    label = "重新分析",
                    icon = BrowserIcons.Refresh,
                    enabled = !isLoading,
                    height = 36.dp,
                    onClick = {
                        val effectivePrompt = customPrompt.trim()
                            .ifBlank { VISION_MODE_PRESETS[selectedModeIndex].prompt }
                        startAnalysis(effectivePrompt, selectedModeIndex)
                    }
                )
            }
        }

        // Loading Indicator with Stop Action
        if (isLoading) {
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.accentSoft,
                borderColor = palette.accent.copy(alpha = 0.4f),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent
                        )
                        Text(
                            text = loadingStatus.ifBlank { "正在分析图片…" },
                            fontSize = 13.sp,
                            color = palette.textPrimary
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    BrowserSecondaryButton(
                        label = "停止",
                        contentColor = palette.danger,
                        height = 32.dp,
                        onClick = { activeSignal?.cancel() }
                    )
                }
            }
        }

        // Error Card
        errorMessage?.let { errText ->
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.warningSoft,
                borderColor = palette.warning.copy(alpha = 0.5f),
                contentPadding = PaddingValues(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = errText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = palette.textPrimary
                    )
                    if (!runtime.aiClient.loadConfig().isLiveModelConfigured) {
                        BrowserPrimaryButton(
                            label = "前往设置配置 Key",
                            icon = BrowserIcons.Settings,
                            height = 34.dp,
                            onClick = onOpenSettings
                        )
                    }
                }
            }
        }

        // Rendered Markdown Result + Copy / Save to Vault Actions
        if (resultMarkdown.isNotBlank()) {
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.cardSurface,
                borderColor = palette.hairline,
                contentPadding = PaddingValues(14.dp)
            ) {
                MarkdownAndCitationsView(
                    markdown = resultMarkdown,
                    onClickBlockAnchor = {}
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BrowserSecondaryButton(
                    label = "复制结论",
                    icon = BrowserIcons.Copy,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("vision_analysis", resultMarkdown))
                        BrowserFeedbackController.show("已复制解图结论", BrowserToastKind.SUCCESS)
                    }
                )
                BrowserPrimaryButton(
                    label = "存入知识库",
                    icon = BrowserIcons.Bookmark,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val modeLabel = VISION_MODE_PRESETS.getOrNull(selectedModeIndex)?.label ?: "解图"
                        val noteMd = buildString {
                            appendLine("## 图像解读（$modeLabel）")
                            appendLine()
                            if (imageUrl.startsWith("http", ignoreCase = true)) {
                                appendLine("图片链接：$imageUrl")
                                appendLine()
                            }
                            appendLine(resultMarkdown)
                        }.trim()
                        runtime.saveNoteToVault(
                            title = "解图 · ${pageTitle.ifBlank { "网页图片" }}",
                            url = pageUrl.ifBlank { imageUrl },
                            markdown = noteMd,
                            handoffToQingJianApp = false
                        )
                        BrowserFeedbackController.show("已将解图结论存入知识库", BrowserToastKind.SUCCESS)
                    }
                )
            }
        }

        Spacer(Modifier.height(10.dp))
    }
}
