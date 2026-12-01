package com.oms.browser.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.BuildConfig
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ai.VoiceCaptureState
import com.oms.browser.diagnostics.DeviceForensicsAndReporter
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.ShowSourceResult
import com.oms.browser.protocol.TaskState
import com.oms.browser.proxy.RouteAction
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.MobileTabComparison
import com.oms.browser.tabs.TabPlane
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import com.oms.browser.ui.theme.BrowserAppearanceMode
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSegmentItem
import com.oms.browser.ui.theme.BrowserSlidingSegmentedBar
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserThemeController
import com.oms.browser.ui.theme.BrowserThemeStyle
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.browserBounceClick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2. Modern Quick Menu & Editorial Theme Switcher Sheet (`⋯`)
 */
@Composable
fun QuickMenuAndThemeSheet(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
    onOpenFindInPage: () -> Unit,
    onOpenBookmarksHistory: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    onOpenProxyHub: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onRequestSetDefaultBrowser: () -> Unit = {},
    onOpenDiagnosticsLab: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = BrowserTheme.colors
    val themeSettings by BrowserThemeController.settingsFlow.collectAsState()
    val isBookmarked = remember(activeTab?.url, runtime.bookmarks.size) {
        activeTab != null && activeTab.url.isNotBlank() && runtime.bookmarks.any { it.url == activeTab.url }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (activeTab != null && activeTab.url.isNotBlank()) {
            BrowserSurfaceCard(contentPadding = PaddingValues(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            activeTab.title.ifBlank { activeTab.url },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            activeTab.url,
                            fontSize = 11.5.sp,
                            color = palette.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        BrowserCircleIconButton(
                            icon = BrowserIcons.Copy,
                            contentDescription = "复制网址",
                            size = 34.dp,
                            iconSize = 16.dp,
                            containerColor = palette.subtleSurface,
                            onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("url", activeTab.url))
                                BrowserFeedbackController.show("已复制当前网页链接", BrowserToastKind.SUCCESS)
                                onDismiss()
                            }
                        )
                        BrowserCircleIconButton(
                            icon = BrowserIcons.Share,
                            contentDescription = "分享网页",
                            size = 34.dp,
                            iconSize = 16.dp,
                            containerColor = palette.subtleSurface,
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                                    putExtra(Intent.EXTRA_TEXT, "${activeTab.title}\n${activeTab.url}")
                                }
                                ctx.startActivity(Intent.createChooser(send, "分享网页"))
                                onDismiss()
                            }
                        )
                    }
                }
            }
        }

        // Prominent Phone -> Mac Chrome Handoff Card (when active tab is http/https)
        if (activeTab != null && MacChromeHandoffManager.isValidHttpUrl(activeTab.url)) {
            val handoff = runtime.macChromeHandoff
            val openInBg = handoff.defaultOpenInBackground
            val pendingCount = handoff.pendingOfflineCount
            var sendingToMac by remember { mutableStateOf(false) }

            BrowserSurfaceCard(
                cornerRadius = 15.dp,
                containerColor = palette.cardSurface,
                borderColor = palette.accent.copy(alpha = 0.42f),
                contentPadding = PaddingValues(13.dp)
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
                            BrowserIcons.Desktop,
                            contentDescription = null,
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "Mac Chrome 接力打开",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary
                                )
                                if (pendingCount > 0) {
                                    Text(
                                        "待同步 $pendingCount",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.warning,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.warningSoft)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                if (openInBg) "将在电脑端后台静默新建标签" else "将在电脑端置前同步打开当前页",
                                fontSize = 11.5.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Toggle chip: 置前打开 / 后台标签
                    val chipShape = RoundedCornerShape(12.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
                                handoff.defaultOpenInBackground = !openInBg
                            }
                            .background(if (openInBg) palette.accentSoft else palette.subtleSurface, chipShape)
                            .border(
                                0.6.dp,
                                if (openInBg) palette.accent.copy(alpha = 0.5f) else palette.hairline,
                                chipShape
                            )
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text(
                            if (openInBg) "后台标签" else "置前打开",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (openInBg) palette.accent else palette.textSecondary
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                BrowserPrimaryButton(
                    label = if (sendingToMac) "正在发送到 Mac Chrome…" else "发送到 Mac Chrome",
                    icon = BrowserIcons.Desktop,
                    enabled = !sendingToMac,
                    modifier = Modifier.fillMaxWidth(),
                    height = 38.dp,
                    onClick = {
                        sendingToMac = true
                        scope.launch {
                            val outcome = handoff.sendUrlToMacChrome(
                                url = activeTab.url,
                                title = activeTab.title.ifBlank { activeTab.url },
                                openInBackground = handoff.defaultOpenInBackground
                            )
                            sendingToMac = false
                            val kind = when (outcome.status) {
                                MacHandoffStatus.OPENED_ON_MAC,
                                MacHandoffStatus.OPENED_ON_MAC_BACKGROUND -> BrowserToastKind.SUCCESS
                                MacHandoffStatus.QUEUED_OFFLINE -> BrowserToastKind.INFO
                                else -> BrowserToastKind.WARNING
                            }
                            BrowserFeedbackController.show(outcome.message, kind)
                            if (outcome.isSuccess) {
                                onDismiss()
                            }
                        }
                    }
                )
            }
        }

        // First-Class Settings & Gemini Key Entry Banner
        val aiCfgSummary = remember { runtime.aiClient.loadConfig() }
        BrowserSurfaceCard(
            cornerRadius = 15.dp,
            containerColor = if (aiCfgSummary.isLiveModelConfigured) palette.cardSurface else palette.accentSoft,
            borderColor = if (aiCfgSummary.isLiveModelConfigured) palette.hairline else palette.accent.copy(alpha = 0.5f),
            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 11.dp),
            onClick = {
                onDismiss()
                onOpenSettings()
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
                    Icon(BrowserIcons.Settings, contentDescription = null, tint = palette.accent, modifier = Modifier.size(19.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("设置中心 · Google Gemini 与无感沉淀", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                        Text(
                            if (aiCfgSummary.isLiveModelConfigured) "已配置 ${aiCfgSummary.effectiveModel} (${aiCfgSummary.maskedKeySummary})"
                            else "点此配置 Gemini API Key、模型切换与无感伴读开关",
                            fontSize = 11.5.sp,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text("设置 ›", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
            }
        }

        // 1-Tap Immersive Block-Level Bilingual Translation Bar
        if (activeTab != null && activeTab.url.isNotBlank()) {
            val isBilingualOn = activeTab.bilingualActive
            BrowserSurfaceCard(
                cornerRadius = 15.dp,
                containerColor = if (isBilingualOn) palette.accentSoft else palette.cardSurface,
                borderColor = if (isBilingualOn) palette.accent.copy(alpha = 0.6f) else palette.hairline,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 11.dp),
                onClick = {
                    runtime.bilingualTranslator.toggleForTab(activeTab)
                    onDismiss()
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
                        Icon(
                            BrowserIcons.Translate,
                            contentDescription = "双语对照",
                            tint = if (isBilingualOn) palette.accent else palette.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "双语对照",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isBilingualOn) palette.accent else palette.textPrimary
                            )
                            Text(
                                text = when {
                                    activeTab.bilingualStatusText.isNotBlank() -> activeTab.bilingualStatusText
                                    isBilingualOn -> "沉浸式段落双语已开启 · 点击切回原文"
                                    else -> "保留原文逐段对照 · 本地 SQLite 缓存秒开"
                                },
                                fontSize = 11.5.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isBilingualOn) palette.accent else palette.subtleSurface)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (isBilingualOn) "已开启" else "一键翻译",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isBilingualOn) Color.White else palette.accent
                        )
                    }
                }
            }
        }

        // 2x4 Tactile Action Grid
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickActionTile(
                    icon = BrowserIcons.ArrowRight,
                    label = "前进",
                    enabled = activeTab?.webView?.canGoForward() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.webView?.goForward()
                        onDismiss()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.Refresh,
                    label = "刷新",
                    enabled = activeTab?.url?.isNotBlank() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.webView?.reload()
                        onDismiss()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.BookOpen,
                    label = if (activeTab?.readerModeActive == true) "退出阅读" else "清爽阅读",
                    highlighted = activeTab?.readerModeActive == true,
                    enabled = activeTab?.url?.isNotBlank() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        // Runs on the app scope: this sheet closes right away, which would cancel its own scope.
                        activeTab?.let { runtime.scope.launch { runtime.tabPool.toggleReaderMode(it) } }
                        onDismiss()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.Desktop,
                    label = "桌面视图",
                    highlighted = activeTab?.desktopMode == true,
                    enabled = activeTab != null,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.let { tab ->
                            tab.desktopMode = !tab.desktopMode
                            runtime.tabPool.applyUserAgentMode(tab)
                            runtime.persistTabsState()
                            tab.webView?.reload()
                            BrowserFeedbackController.show(if (tab.desktopMode) "已切换为桌面版网页" else "已切回移动版网页")
                        }
                        onDismiss()
                    }
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickActionTile(
                    icon = if (isBookmarked) BrowserIcons.BookmarkFilled else BrowserIcons.Bookmark,
                    label = if (isBookmarked) "已收藏" else "加书签",
                    highlighted = isBookmarked,
                    enabled = activeTab?.url?.isNotBlank() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.let {
                            runtime.addBookmark(it.url, it.title)
                            BrowserFeedbackController.show("已保存至书签", BrowserToastKind.SUCCESS)
                        }
                        onDismiss()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.History,
                    label = "书签·历史",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onOpenBookmarksHistory()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.Search,
                    label = "页内查找",
                    enabled = activeTab?.url?.isNotBlank() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onOpenFindInPage()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.ShieldCheck,
                    label = "分流网关",
                    highlighted = runtime.proxyNodeCount > 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onOpenProxyHub()
                    }
                )
            }

            // Download Manager quick entry bar
            val downloadCount = remember {
                runtime.downloadsDir.listFiles()?.count { it.isFile } ?: 0
            }
            BrowserSurfaceCard(
                cornerRadius = 15.dp,
                containerColor = palette.cardSurface,
                borderColor = palette.hairline,
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                onClick = {
                    onDismiss()
                    onOpenDownloads()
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
                        Icon(BrowserIcons.Download, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("下载管理", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                            Text(
                                if (downloadCount > 0) "已保存 $downloadCount 个文件 · 支持 PDF 直读与推送 Mac Inbox"
                                else "查看已下载的 PDF 与附件 · 支持推送至 Mac Inbox",
                                fontSize = 11.5.sp,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text(
                        text = if (downloadCount > 0) "$downloadCount 项 ›" else "查看 ›",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.accent
                    )
                }
            }
        }

        HorizontalDivider(color = palette.hairline)

        // Default Browser & In-App OTA Self-Update Bar
        val otaState = runtime.otaManager.uiState
        val (otaButtonLabel, otaHighlighted) = when (otaState) {
            is BrowserOtaUiState.Checking -> "正在检查更新…" to false
            is BrowserOtaUiState.Downloading -> "更新下载中 ${otaState.percent}%" to true
            is BrowserOtaUiState.ReadyToInstall, is BrowserOtaUiState.InstallerLaunched -> {
                val ver = (otaState as? BrowserOtaUiState.ReadyToInstall)?.meta?.versionName
                    ?: (otaState as BrowserOtaUiState.InstallerLaunched).meta.versionName
                "升级至 v$ver" to true
            }
            is BrowserOtaUiState.NeedsInstallPermission -> "授权并安装更新" to true
            is BrowserOtaUiState.UpdateAvailable -> "下载 v${otaState.meta.versionName}" to true
            is BrowserOtaUiState.UpToDate -> "已是最新 v${BuildConfig.VERSION_NAME}" to false
            else -> "v${BuildConfig.VERSION_NAME} · 检查更新" to false
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("系统默认与版本自更新", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserSecondaryButton(
                    label = if (runtime.isDefaultBrowser) "✓ 默认浏览器" else "设为默认浏览器",
                    icon = if (runtime.isDefaultBrowser) BrowserIcons.Check else BrowserIcons.Globe,
                    contentColor = if (runtime.isDefaultBrowser) palette.success else palette.textPrimary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onRequestSetDefaultBrowser()
                    }
                )
                if (otaHighlighted) {
                    BrowserPrimaryButton(
                        label = otaButtonLabel,
                        icon = BrowserIcons.ArrowUpCircle,
                        enabled = otaState !is BrowserOtaUiState.Downloading,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runtime.otaManager.triggerDownloadOrInstall()
                            if (otaState is BrowserOtaUiState.ReadyToInstall || otaState is BrowserOtaUiState.NeedsInstallPermission) {
                                onDismiss()
                            }
                        }
                    )
                } else {
                    BrowserSecondaryButton(
                        label = otaButtonLabel,
                        icon = BrowserIcons.ArrowUpCircle,
                        enabled = otaState !is BrowserOtaUiState.Checking,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runtime.otaManager.checkForUpdates(manual = true)
                            BrowserFeedbackController.show("正在检查 GitHub / 局域网最新安装包…", BrowserToastKind.INFO)
                        }
                    )
                }
            }
            if (otaState is BrowserOtaUiState.Error) {
                Text("更新提示：${otaState.message}", fontSize = 11.5.sp, color = palette.warning)
            }
        }

        HorizontalDivider(color = palette.hairline)

        // Editorial Appearance & Theme Swatch Picker (Synced design language with OneMoreStep)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("外观与纸墨主题", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            BrowserSlidingSegmentedBar(
                items = BrowserAppearanceMode.entries.map { BrowserSegmentItem(it, it.label) },
                selected = themeSettings.mode,
                onSelect = { BrowserThemeController.setAppearanceMode(ctx, it) },
                modifier = Modifier.fillMaxWidth(),
                height = 34.dp
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BrowserThemeStyle.entries.forEach { style ->
                    val selected = themeSettings.style == style
                    val shape = RoundedCornerShape(12.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .browserBounceClick(scaleDown = 0.94f, shape = shape) {
                                BrowserThemeController.setThemeStyle(ctx, style)
                            }
                            .background(if (selected) palette.accentSoft else palette.subtleSurface, shape)
                            .border(
                                width = if (selected) 1.dp else 0.5.dp,
                                color = if (selected) palette.accent else palette.hairline,
                                shape = shape
                            )
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .background(style.swatchAccent, CircleShape)
                        )
                        Text(
                            style.title,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) palette.textPrimary else palette.textSecondary
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = {
                onDismiss()
                onOpenDiagnosticsLab()
            }) {
                Icon(BrowserIcons.Terminal, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text("P1–P4 开发者真机验收与诊断台", fontSize = 12.sp, color = palette.textTertiary)
            }
        }
    }
}

@Composable
internal fun QuickActionTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val palette = BrowserTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(68.dp)
            .browserBounceClick(enabled = enabled, scaleDown = 0.92f, shape = shape, onClick = onClick)
            .background(if (highlighted) palette.accentSoft else palette.subtleSurface, shape)
            .border(
                width = 0.6.dp,
                color = if (highlighted) palette.accent.copy(alpha = 0.55f) else palette.hairline,
                shape = shape
            )
            .padding(horizontal = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) palette.accent else palette.textPrimary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            color = if (highlighted) palette.accent else palette.textSecondary,
            maxLines = 1
        )
    }
}
