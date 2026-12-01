package com.oms.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.TextQuoteLocator
import com.oms.browser.pdf.PdfDocumentEngine
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.proxy.RouteAction
import com.oms.browser.tabs.BrowserTabItem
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
    onExitToCallerApp: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val activeTab = pool.activeTab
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
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showBookmarksHistorySheet by remember { mutableStateOf(false) }
    var showDownloadsSheet by remember { mutableStateOf(false) }
    var showDiagnosticsLabSheet by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var visionImageUrl by remember { mutableStateOf<String?>(null) }
    var visionPageTitle by remember { mutableStateOf("") }
    var visionPageUrl by remember { mutableStateOf("") }
    var activeTaskIdForPanel by remember {
        mutableStateOf(runtime.localCoordinator.allTasksSnapshot().firstOrNull { it.selectedTabs.isEmpty() }?.taskId)
    }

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
        if (tab.plane != TabPlane.HUMAN || tab.isIncognito || tab.url.isBlank() || tab.isLoading || tab.loadError != null) return@LaunchedEffect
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
        if (tab.plane == TabPlane.HUMAN && !tab.isIncognito && !tab.isLoading && tab.loadError == null && tab.url.startsWith("http")) {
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
            isEditingOmnibar -> isEditingOmnibar = false
            showFindBar -> {
                activeTab?.webView?.clearMatches()
                showFindBar = false
            }
            activeTab?.readerModeActive == true -> activeTab.readerModeActive = false
            activeTab != null && (activeTab.pdfState != null || activeTab.isPdfLoading) -> {
                pool.exitPdfInTab(activeTab)
            }
            activeTab?.webView?.canGoBack() == true -> activeTab.webView?.goBack()
            activeTab != null && activeTab.url.isNotBlank() -> {
                // Return cleanly to Start Home if opened from Start Home
                activeTab.url = ""
                activeTab.title = "新标签页"
                activeTab.loadError = null
            }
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

                // Hairline Luminous Progress Bar
                if (activeTab?.isLoading == true) {
                    LinearProgressIndicator(
                        progress = { (activeTab.progress / 100f).coerceIn(0.06f, 1f) },
                        color = palette.accent,
                        trackColor = Color.Transparent,
                        modifier = Modifier.fillMaxWidth().height(2.dp)
                    )
                }

                // Main Viewport
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                                onOpenSettings = { showSettingsSheet = true },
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
                            ReaderModeViewport(
                                snapshot = activeTab.readerSnapshot!!,
                                bilingualActive = activeTab.bilingualActive,
                                bilingualTranslations = activeTab.bilingualTranslations,
                                onToggleBilingual = { runtime.bilingualTranslator.toggleForTab(activeTab) },
                                onExitReader = { activeTab.readerModeActive = false }
                            )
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
                                        activeTab.webView?.reload()
                                    }
                                },
                                onAddStrictProxyAndRetry = { host ->
                                    runtime.addStrictProxyRuleAndEvict(host, includeSubdomains = true)
                                    activeTab.loadError = null
                                    if (PdfDocumentEngine.isLikelyPdfUrl(activeTab.url)) {
                                        pool.openPdfInTab(activeTab, activeTab.url)
                                    } else {
                                        activeTab.webView?.reload()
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
                        }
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
                    activeTab.selectedText.isBlank() &&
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
                    activeTab.selectedText.isBlank() &&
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
                pool.lastUndoableClosedTab?.let { closed ->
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

                // Selection-Triggered AI Floating Bar vs Sleek Bottom Capsule Dock
                if (activeTab != null && activeTab.selectedText.isNotBlank()) {
                    SelectionFloatingActionBar(
                        selectedLength = activeTab.selectedText.length,
                        onAskQingJian = {
                            companionInitialQuestion = null
                            companionAutoStart = false
                            showCompanionSheet = true
                        },
                        onSaveVault = {
                            runtime.saveNoteToVault(
                                title = activeTab.title,
                                url = activeTab.url,
                                markdown = "> ${activeTab.selectedText}\n\n来源：${activeTab.url}",
                                handoffToQingJianApp = false
                            )
                            BrowserFeedbackController.show("已将选段归档至知识库", BrowserToastKind.SUCCESS)
                            activeTab.selectedText = ""
                        },
                        onCopy = {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("quote", activeTab.selectedText))
                            BrowserFeedbackController.show("已复制选中文本", BrowserToastKind.SUCCESS)
                            activeTab.selectedText = ""
                        },
                        onDismiss = { activeTab.selectedText = "" }
                    )
                } else {
                    FloatingCapsuleBottomDock(
                        runtime = runtime,
                        activeTab = activeTab,
                        visibleExternalGrants = visibleGrants.size + visibleExploreGrants.size,
                        onBack = {
                            if (activeTab != null && (activeTab.pdfState != null || activeTab.isPdfLoading)) {
                                pool.exitPdfInTab(activeTab)
                            } else if (activeTab?.webView?.canGoBack() == true) {
                                activeTab.webView?.goBack()
                            } else if (activeTab != null && activeTab.url.isNotBlank()) {
                                activeTab.url = ""
                                activeTab.title = "新标签页"
                                activeTab.loadError = null
                            }
                        },
                        onTapShield = {
                            proxySheetInitialTab = if (runtime.proxyNodeCount == 0) 1 else 0
                            showProxySheet = true
                        },
                        onTapOmnibar = {
                            omnibarInitialEngine = SearchEngineTarget.AUTO_AI
                            isEditingOmnibar = true
                        },
                        onTapVoiceMic = { openVoiceSearchWithEngine(SearchEngineTarget.AUTO_AI) },
                        onReloadOrStop = {
                            if (activeTab?.isPdfLoading == true) {
                                pool.exitPdfInTab(activeTab)
                            } else if (activeTab != null && (activeTab.pdfState != null || PdfDocumentEngine.isLikelyPdfUrl(activeTab.url))) {
                                pool.openPdfInTab(activeTab, activeTab.pdfState?.sourceUrl ?: activeTab.url)
                            } else if (activeTab?.isLoading == true) {
                                activeTab.webView?.stopLoading()
                            } else {
                                activeTab?.webView?.reload()
                            }
                        },
                        onOpenCompanion = {
                            companionInitialQuestion = null
                            companionAutoStart = false
                            showCompanionSheet = true
                        },
                        onOpenTabs = { showTabsSheet = true },
                        onLongPressTabsNewTab = {
                            pool.openHumanTab("", switchToTab = true)
                            BrowserFeedbackController.show("已新建标签页")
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
                onSwitchToVoice = { chosenEngine ->
                    isEditingOmnibar = false
                    openVoiceSearchWithEngine(chosenEngine)
                },
                onSubmit = { rawInput, chosenEngine ->
                    scope.launch {
                        val plan = runtime.executeSmartSearch(
                            rawInput = rawInput,
                            preferredEngine = chosenEngine,
                            targetTab = activeTab
                        )
                        isEditingOmnibar = false
                        if (plan.usedAiModel && plan.rewrittenQuery != rawInput.trim()) {
                            BrowserFeedbackController.show("✦ ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        }
                    }
                },
                onDismiss = { isEditingOmnibar = false }
            )
        }

        // Non-intrusive Top Dynamic Pill Toast
        BrowserFloatingToastHost(modifier = Modifier.align(Alignment.TopCenter))
    }

    // Native Long-Press Link / Image Context Sheet
    activeTab?.longPressTarget?.let { hit ->
        ModalBottomSheet(
            onDismissRequest = { activeTab.longPressTarget = null },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = hit.linkUrl ?: hit.imageUrl.orEmpty(),
                    fontSize = 12.sp,
                    color = palette.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))

                hit.linkUrl?.let { link ->
                    ContextMenuActionRow(BrowserIcons.Plus, "在后台新标签页打开") {
                        activeTab.longPressTarget = null
                        pool.openHumanTab(link, switchToTab = false)
                        BrowserFeedbackController.show("已在后台新标签打开", BrowserToastKind.SUCCESS)
                    }
                    ContextMenuActionRow(BrowserIcons.ExternalLink, "立即在新标签页查看") {
                        activeTab.longPressTarget = null
                        pool.openHumanTab(link, switchToTab = true)
                    }
                    if (MacChromeHandoffManager.isValidHttpUrl(link)) {
                        ContextMenuActionRow(BrowserIcons.Desktop, "发给 Mac Chrome 同步打开", tint = palette.accent) {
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
                    ContextMenuActionRow(BrowserIcons.Sparkles, "交由「✦ 青简协作」后台静默预读", tint = palette.accent) {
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
                    ContextMenuActionRow(BrowserIcons.Copy, "复制链接地址") {
                        activeTab.longPressTarget = null
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("url", link))
                        BrowserFeedbackController.show("已复制链接地址", BrowserToastKind.SUCCESS)
                    }
                }

                hit.imageUrl?.let { img ->
                    ContextMenuActionRow(BrowserIcons.Sparkles, "✦ 青简解图 / 提图表数据", tint = palette.accent) {
                        activeTab.longPressTarget = null
                        visionPageTitle = activeTab.title
                        visionPageUrl = activeTab.url
                        visionImageUrl = img
                    }
                    ContextMenuActionRow(BrowserIcons.Download, "安全保存图片（严格遵循按站代理）") {
                        activeTab.longPressTarget = null
                        pool.downloadUrlControlled(img)
                    }
                }
                Spacer(Modifier.height(12.dp))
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
                    showSettingsSheet = true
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
                onOpenSettings = { showSettingsSheet = true },
                onRequestSetDefaultBrowser = onRequestSetDefaultBrowser,
                onOpenDiagnosticsLab = { showDiagnosticsLabSheet = true },
                onDismiss = { showQuickMenuSheet = false }
            )
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = palette.sheetSurface,
            contentColor = palette.textPrimary
        ) {
            BrowserSettingsSheet(
                runtime = runtime,
                onRequestSetDefaultBrowser = onRequestSetDefaultBrowser,
                onOpenProxyHub = {
                    proxySheetInitialTab = 1
                    showProxySheet = true
                },
                onOpenDiagnosticsLab = { showDiagnosticsLabSheet = true },
                onDismiss = { showSettingsSheet = false }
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
                    showSettingsSheet = true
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
            TabComparisonSheet(runtime, chooseComparisonSources, externalSelection) { showTabComparison = false; externalSelection = null }
        }
    }

    if (showTabsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTabsSheet = false },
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
