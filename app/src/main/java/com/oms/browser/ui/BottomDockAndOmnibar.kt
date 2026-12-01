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

/**
 * Safari / Arc-inspired Sleek Floating Capsule Bottom Dock (`54.dp`)
 */
@Composable
internal fun FloatingCapsuleBottomDock(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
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
    val canGoBack = activeTab?.webView?.canGoBack() == true || url.isNotBlank()

    Column(modifier = Modifier.fillMaxWidth().background(palette.barSurface)) {
        HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BrowserCircleIconButton(
                icon = BrowserIcons.ArrowLeft,
                contentDescription = "后退",
                enabled = canGoBack,
                size = 38.dp,
                iconSize = 19.dp,
                onClick = onBack
            )

            // Center Floating Domain / Search Capsule (supports horizontal swipe to switch adjacent tabs!)
            val capsuleShape = RoundedCornerShape(21.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(41.dp)
                    .shadow(elevation = if (palette.isDark) 0.dp else 1.5.dp, shape = capsuleShape, clip = false)
                    .clip(capsuleShape)
                    .background(palette.pillSurface, capsuleShape)
                    .border(
                        0.7.dp,
                        if (isIncognito) palette.accent.copy(alpha = 0.65f) else palette.strongBorder,
                        capsuleShape
                    )
                    .pointerInput(pool.humanTabs.size, activeTab?.tabId) {
                        var accumulatedDx = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { accumulatedDx = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                accumulatedDx += dragAmount
                            },
                            onDragEnd = {
                                val delta = when {
                                    accumulatedDx <= -swipeThresholdPx -> +1
                                    accumulatedDx >= swipeThresholdPx -> -1
                                    else -> 0
                                }
                                if (delta != 0 && pool.humanTabs.size > 1) {
                                    val prevId = pool.activeTabId
                                    val switched = pool.switchAdjacentHumanTab(delta)
                                    if (switched != null && switched.tabId != prevId) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val label = switched.title.ifBlank {
                                            if (switched.isIncognito) "无痕标签页" else "新标签页"
                                        }
                                        BrowserFeedbackController.show("切换至「${label.take(18)}」")
                                    }
                                }
                                accumulatedDx = 0f
                            },
                            onDragCancel = { accumulatedDx = 0f }
                        )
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .browserBounceClick(scaleDown = 0.86f, shape = CircleShape, onClick = onTapShield)
                ) {
                    Icon(shieldIcon, contentDescription = "分流网关与站点保护", tint = shieldTint, modifier = Modifier.size(16.dp))
                }

                // Clean Domain / Title Trigger + Subtle Incognito Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(41.dp)
                        .clickable(onClick = onTapOmnibar)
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

                // Voice Mic + Reload / Stop buttons inside right of capsule
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(29.dp)
                        .browserBounceClick(scaleDown = 0.86f, shape = CircleShape, onClick = onTapVoiceMic)
                ) {
                    Icon(
                        imageVector = BrowserIcons.Mic,
                        contentDescription = "语音搜索",
                        tint = palette.accent,
                        modifier = Modifier.size(15.5.dp)
                    )
                }
                if (url.isNotBlank()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(29.dp)
                            .browserBounceClick(scaleDown = 0.86f, shape = CircleShape, onClick = onReloadOrStop)
                    ) {
                        Icon(
                            imageVector = if (activeTab?.isLoading == true) BrowserIcons.Close else BrowserIcons.Refresh,
                            contentDescription = "刷新或停止",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(15.dp)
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
                size = 38.dp,
                iconSize = 18.5.dp,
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
                size = 36.dp,
                iconSize = 19.dp,
                badgeColor = if (hasReadyUpdate) palette.accent else null,
                onClick = onOpenQuickMenu
            )
        }
    }
}

/**
 * Focused Full-Screen Omnibar Input Overlay (Auto-select, 1-tap Clear, Clipboard Paste-and-Go)
 */
@Composable
internal fun FocusedOmnibarOverlay(
    runtime: BrowserRuntimeHub,
    initialUrl: String,
    initialEngine: SearchEngineTarget = SearchEngineTarget.AUTO_AI,
    onSwitchToVoice: (SearchEngineTarget) -> Unit,
    onSubmit: (String, SearchEngineTarget) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val focusRequester = remember { FocusRequester() }
    var selectedEngine by remember(initialEngine) { mutableStateOf(initialEngine) }
    var isRoutingAi by remember { mutableStateOf(false) }
    val seedText = if (initialEngine != SearchEngineTarget.AUTO_AI && initialUrl.startsWith("http")) "" else initialUrl
    var tfv by remember(initialEngine) {
        mutableStateOf(
            TextFieldValue(
                text = seedText,
                selection = TextRange(0, seedText.length)
            )
        )
    }
    val clipboardPreview = remember {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length < 240 }
    }

    LaunchedEffect(Unit) {
        delay(60L)
        runCatching { focusRequester.requestFocus() }
    }

    val placeholderText = when (selectedEngine) {
        SearchEngineTarget.AUTO_AI -> "输入自然语言或网址（AI 自动搜 Google / arXiv）…"
        SearchEngineTarget.ARXIV -> "输入中文或英文课题，AI 转专业词直搜 arXiv…"
        SearchEngineTarget.GOOGLE -> "输入搜索问题，经内置代理直达 Google…"
        SearchEngineTarget.SCHOLAR -> "输入文献主题，直达 Google Scholar…"
        SearchEngineTarget.GITHUB -> "输入开源项目或技术关键词，直搜 GitHub…"
        SearchEngineTarget.BING -> "输入关键词直连必应搜索…"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas.copy(alpha = 0.98f))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)
    ) {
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
                    .padding(horizontal = 13.dp)
            ) {
                Icon(
                    imageVector = if (selectedEngine == SearchEngineTarget.AUTO_AI) BrowserIcons.Sparkles else BrowserIcons.Search,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.5.dp)
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = tfv,
                    onValueChange = { tfv = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = palette.textPrimary,
                        fontSize = 15.sp
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        if (tfv.text.isNotBlank() && !isRoutingAi) {
                            isRoutingAi = true
                            onSubmit(tfv.text, selectedEngine)
                        }
                    }),
                    modifier = Modifier
                        .weight(1f)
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
                            .size(26.dp)
                            .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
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
                        .size(28.dp)
                        .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
                            onSwitchToVoice(selectedEngine)
                        }
                        .background(palette.accentSoft, CircleShape)
                ) {
                    Icon(BrowserIcons.Mic, contentDescription = "切换语音输入", tint = palette.accent, modifier = Modifier.size(15.dp))
                }
            }

            if (tfv.text.isNotBlank()) {
                BrowserPrimaryButton(
                    label = if (isRoutingAi) "直达中" else "前往",
                    enabled = !isRoutingAi,
                    height = 38.dp,
                    onClick = {
                        isRoutingAi = true
                        onSubmit(tfv.text, selectedEngine)
                    }
                )
            } else {
                TextButton(onClick = onDismiss) {
                    Text("取消", fontSize = 14.sp, color = palette.textSecondary)
                }
            }
        }

        // Engine Scope Selector Chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            SearchEngineTarget.entries.forEach { eng ->
                val active = selectedEngine == eng
                val chipShape = RoundedCornerShape(15.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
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

        if (!clipboardPreview.isNullOrBlank() && clipboardPreview != initialUrl) {
            BrowserSurfaceCard(
                cornerRadius = 14.dp,
                containerColor = palette.accentSoft,
                borderColor = palette.accent.copy(alpha = 0.45f),
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                onClick = {
                    isRoutingAi = true
                    onSubmit(clipboardPreview, selectedEngine)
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

        val query = tfv.text.trim().lowercase()
        val matchedHistory = remember(query, runtime.history.size) {
            if (query.isEmpty()) runtime.history.take(6)
            else runtime.history.filter { it.title.lowercase().contains(query) || it.url.lowercase().contains(query) }.take(6)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            items(matchedHistory, key = { it.url }) { h ->
                BrowserSurfaceCard(
                    cornerRadius = 13.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp),
                    onClick = { onSubmit(h.url, SearchEngineTarget.AUTO_AI) }
                ) {
                    Text(h.title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(h.url, fontSize = 11.5.sp, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
