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
 * Editorial Start Home Screen (`素笺起始页`)
 */
@Composable
internal fun StartHomeScreen(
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
    val proxyDesc = remember(proxyVer) { runtime.router.describeSelection() }
    val otaState = runtime.otaManager.uiState
    val isAiConfigured = remember(runtime.ambientVault.pendingCount) { runtime.aiClient.loadConfig().isLiveModelConfigured }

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
                        "青简浏览器",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        letterSpacing = (-0.3).sp
                    )
                    Text(
                        "素笺静读 · 按站分流 · 语音直搜",
                        fontSize = 11.5.sp,
                        color = palette.textTertiary
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserCircleIconButton(
                    icon = BrowserIcons.Settings,
                    contentDescription = "浏览器设置与 Gemini 配置",
                    size = 36.dp,
                    iconSize = 18.dp,
                    containerColor = palette.subtleSurface,
                    borderColor = palette.hairline,
                    badgeColor = if (!isAiConfigured) palette.warning else null,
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

        // One-Tap Default Browser Setup Card (Shown until browser is set as default or dismissed)
        if (!runtime.isDefaultBrowser && !runtime.defaultBrowserPromptDismissed) {
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.subtleSurface,
                borderColor = palette.hairline,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(BrowserIcons.Globe, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("设为手机默认浏览器", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                            Text("微信/外部链接与系统网页搜索一键直达", fontSize = 11.sp, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        BrowserPrimaryButton(
                            label = "设为默认",
                            height = 31.dp,
                            onClick = onRequestSetDefaultBrowser
                        )
                        BrowserCircleIconButton(
                            icon = BrowserIcons.Close,
                            contentDescription = "暂不提示",
                            size = 28.dp,
                            iconSize = 14.dp,
                            contentColor = palette.textTertiary,
                            onClick = { runtime.dismissDefaultBrowserPrompt() }
                        )
                    }
                }
            }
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
                        "语音或输入需求 · AI 直搜 Google / arXiv…",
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

            // AI Direct Search Quick Pills (1-tap voice paper search or pre-scoped vertical search!)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiQuickSearchChip(
                    icon = BrowserIcons.Mic,
                    label = "语音搜论文",
                    highlighted = true,
                    onClick = { onStartVoiceSearch(SearchEngineTarget.ARXIV) }
                )
                AiQuickSearchChip(
                    icon = BrowserIcons.Sparkles,
                    label = "arXiv 直搜",
                    onClick = { onOpenSearchOverlay(SearchEngineTarget.ARXIV) }
                )
                AiQuickSearchChip(
                    icon = BrowserIcons.Search,
                    label = "Google 直搜",
                    onClick = { onOpenSearchOverlay(SearchEngineTarget.GOOGLE) }
                )
                AiQuickSearchChip(
                    icon = BrowserIcons.BookOpen,
                    label = "Scholar 学术",
                    onClick = { onOpenSearchOverlay(SearchEngineTarget.SCHOLAR) }
                )
                AiQuickSearchChip(
                    icon = BrowserIcons.Terminal,
                    label = "GitHub 仓库",
                    onClick = { onOpenSearchOverlay(SearchEngineTarget.GITHUB) }
                )
            }
        }

        // First-Class Interactive Proxy Shield Status Pill Card (Never hidden!)
        BrowserSurfaceCard(
            cornerRadius = 16.dp,
            containerColor = if (nodeCount > 0) palette.cardSurface else palette.warningSoft,
            borderColor = if (nodeCount > 0) palette.hairline else palette.warning.copy(alpha = 0.5f),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            onClick = onOpenProxyHub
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
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .background(
                                if (nodeCount > 0) palette.accentSoft else palette.warning.copy(alpha = 0.18f),
                                CircleShape
                            )
                    ) {
                        Icon(
                            imageVector = if (nodeCount > 0) BrowserIcons.ShieldCheck else BrowserIcons.ShieldAlert,
                            contentDescription = null,
                            tint = if (nodeCount > 0) palette.accent else palette.warning,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (nodeCount > 0) "免 VPN 按站分流网关 · $nodeCount 节点在线"
                            else "尚未导入代理节点 · 点此一键配置",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (nodeCount > 0) palette.textPrimary else palette.warning
                        )
                        Text(
                            text = if (nodeCount > 0) proxyDesc else "导入订阅或节点后，Google / GitHub / YouTube 自动免 VPN 直达",
                            fontSize = 11.5.sp,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = if (nodeCount > 0) "节点池 ›" else "去导入 ›",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (nodeCount > 0) palette.accent else palette.warning
                )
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
                                    Text(
                                        text = site.monogram,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = siteTint
                                    )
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

        // Recent History Chips (Clean editorial list when history exists)
        if (runtime.history.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("最近访问", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                runtime.history.take(4).forEach { item ->
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                        onClick = { onNavigateUrl(item.url) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(BrowserIcons.Globe, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(15.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.url, fontSize = 11.sp, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun AiQuickSearchChip(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val palette = BrowserTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .height(31.dp)
            .browserBounceClick(scaleDown = 0.94f, shape = shape, onClick = onClick)
            .background(if (highlighted) palette.accentSoft else palette.subtleSurface, shape)
            .border(
                width = 0.6.dp,
                color = if (highlighted) palette.accent.copy(alpha = 0.48f) else palette.hairline,
                shape = shape
            )
            .padding(horizontal = 11.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) palette.accent else palette.textSecondary,
            modifier = Modifier.size(13.5.dp)
        )
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            color = if (highlighted) palette.accent else palette.textSecondary
        )
    }
}
