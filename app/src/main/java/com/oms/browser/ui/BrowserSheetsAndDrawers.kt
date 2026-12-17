package com.oms.browser.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
 * 1. First-Class Proxy & Site Shield Hub (`青简分流网关`)
 *    - Tab 0: 当前站点分流策略与三级页面恢复
 *    - Tab 1: 代理节点池（区域徽章、实时延迟测速、手动锁定 vs 智能优选、一键导入订阅）
 *    - Tab 2: 按站分流规则管理
 */
@Composable
fun ProxyAndSiteShieldSheet(
    runtime: BrowserRuntimeHub,
    tab: BrowserTabItem?,
    initialTab: Int = 0,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = BrowserTheme.colors
    val version = runtime.proxyStateVersion
    val nodeViews = remember(version) { runtime.router.getNodesStatusViews() }
    val host = remember(tab?.url) { runCatching { Uri.parse(tab?.url.orEmpty()).host.orEmpty() }.getOrDefault("") }

    var selectedTab by remember {
        mutableIntStateOf(if (host.isEmpty() && nodeViews.isEmpty() && initialTab == 0) 1 else initialTab)
    }
    var isProbing by remember { mutableStateOf(false) }
    var subOrKeyInput by remember { mutableStateOf("") }
    var newRuleDomain by remember { mutableStateOf("") }
    var rulesRefreshTick by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (nodeViews.isNotEmpty()) BrowserIcons.ShieldCheck else BrowserIcons.ShieldAlert,
                    contentDescription = null,
                    tint = if (nodeViews.isNotEmpty()) palette.accent else palette.warning,
                    modifier = Modifier.size(21.dp)
                )
                Column {
                    Text("青简分流网关", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                    Text(
                        if (nodeViews.isEmpty()) "尚未导入节点 · 严格阻断代理站点防泄漏"
                        else runtime.router.describeSelection(),
                        fontSize = 11.5.sp,
                        color = if (nodeViews.isEmpty()) palette.warning else palette.textSecondary,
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
                containerColor = palette.subtleSurface,
                onClick = onDismiss
            )
        }

        BrowserSlidingSegmentedBar(
            items = listOf(
                BrowserSegmentItem(0, "当前站点"),
                BrowserSegmentItem(1, "节点池 (${nodeViews.size})", dotColor = if (nodeViews.isEmpty()) palette.warning else palette.success),
                BrowserSegmentItem(2, "分流规则")
            ),
            selected = selectedTab,
            onSelect = { selectedTab = it },
            modifier = Modifier.fillMaxWidth()
        )

        when (selectedTab) {
            0 -> {
                if (host.isNotEmpty()) {
                    com.oms.browser.settings.siteOrigin(tab?.url.orEmpty())?.let { origin ->
                        val incognito = tab?.isIncognito == true
                        SitePermissionCard(runtime.settings.sitePermissions(incognito), origin, incognito) {
                            runtime.tabPool.refreshWebAppearanceForAllTabs()
                        }
                    }
                    val report = remember(host, tab?.observedPageHosts?.size, rulesRefreshTick, version) {
                        runtime.proxyGateway.diagnostics.buildSiteReport(
                            mainHostRaw = host,
                            ruleEngine = runtime.ruleEngine,
                            observedHostsOnPage = tab?.observedPageHosts ?: emptySet()
                        )
                    }
                    val isStrictProxy = report.configuredMainDecision.action == RouteAction.STRICT_PROXY
                    var siteFilterBypassed by remember(host) {
                        mutableStateOf(runtime.adAndSchemeGuard.hasSiteException(host))
                    }

                    BrowserSurfaceCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(host, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = palette.textPrimary)
                                Text(
                                    if (isStrictProxy) "强制走内置代理 · 绝不静默回退直连"
                                    else "直连访问 · 不经过代理节点",
                                    fontSize = 12.sp,
                                    color = if (isStrictProxy) palette.accent else palette.textSecondary
                                )
                            }
                            Switch(
                                checked = isStrictProxy,
                                onCheckedChange = { checked ->
                                    if (checked) runtime.addStrictProxyRuleAndEvict(host, includeSubdomains = true)
                                    else runtime.removeProxyRule(host)
                                    rulesRefreshTick++
                                    tab?.webView?.reload()
                                    BrowserFeedbackController.show(
                                        if (checked) "已将 $host 设为强制代理" else "已切回直连模式",
                                        BrowserToastKind.SUCCESS
                                    )
                                }
                            )
                        }
                        report.observedMainHost?.let { obs ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "最近连接阶段：${obs.lastStage} · 出口：${obs.lastNodeAlias ?: "本地直连"}",
                                fontSize = 11.5.sp,
                                color = palette.success
                            )
                        }
                    }

                    if (report.failedDirectSubresourceHosts.isNotEmpty()) {
                        BrowserSurfaceCard(
                            containerColor = palette.warningSoft,
                            borderColor = palette.warning.copy(alpha = 0.45f)
                        ) {
                            Text("检测到关联图床/静态域直连受阻：", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.warning)
                            Spacer(Modifier.height(4.dp))
                            Text(report.failedDirectSubresourceHosts.joinToString(", "), fontSize = 12.sp, color = palette.textPrimary)
                            Spacer(Modifier.height(10.dp))
                            BrowserPrimaryButton(
                                label = "一键将关联域加入代理并刷新",
                                icon = BrowserIcons.ShieldCheck,
                                onClick = {
                                    report.failedDirectSubresourceHosts.forEach { h ->
                                        runtime.addStrictProxyRuleAndEvict(h, includeSubdomains = true)
                                    }
                                    tab?.webView?.reload()
                                    onDismiss()
                                }
                            )
                        }
                    }

                    Text("页面净化与异常恢复", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                    BrowserSurfaceCard(contentPadding = PaddingValues(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            BrowserSecondaryButton(
                                label = if (tab?.readerModeActive == true) "退出阅读" else "阅读模式",
                                icon = BrowserIcons.BookOpen,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    tab?.let { scope.launch { runtime.tabPool.toggleReaderMode(it) } }
                                    onDismiss()
                                }
                            )
                            BrowserSecondaryButton(
                                label = "展开折叠元素",
                                icon = BrowserIcons.Layers,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    tab?.let { scope.launch { runtime.tabPool.restoreHiddenElementsOnTab(it) } }
                                    BrowserFeedbackController.show("已恢复页面隐藏与折叠区块")
                                    onDismiss()
                                }
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            BrowserSecondaryButton(
                                label = "本次按原样加载",
                                icon = BrowserIcons.Refresh,
                                onClick = {
                                    tab?.let { runtime.tabPool.reloadTabUnfilteredOnce(it) }
                                    onDismiss()
                                }
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = siteFilterBypassed,
                                    onCheckedChange = { checked ->
                                        siteFilterBypassed = checked
                                        if (checked) runtime.adAndSchemeGuard.addSiteException(host)
                                        else runtime.adAndSchemeGuard.removeSiteException(host)
                                        runtime.persistSiteAdExceptions()
                                    }
                                )
                                Text("记住本站白名单", fontSize = 12.sp, color = palette.textSecondary)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        BrowserSecondaryButton(
                            label = "清除本站 Cookie 与缓存",
                            icon = BrowserIcons.Trash,
                            contentColor = palette.warning,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (tab != null && runtime.tabPool.clearSiteDataForHost(tab, host)) {
                                    BrowserFeedbackController.show("已清除 $host 的 Cookie 与站点缓存", BrowserToastKind.SUCCESS)
                                } else {
                                    BrowserFeedbackController.show("未能清除本站数据，请重新打开当前站点后重试", BrowserToastKind.WARNING)
                                }
                                onDismiss()
                            }
                        )
                    }
                } else {
                    BrowserSurfaceCard {
                        Text("当前位于新标签起始页", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "打开任意网页后，可在此一键切换该域名走「强制代理」或「国内直连」，并查看实时出口节点。",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary
                        )
                        Spacer(Modifier.height(10.dp))
                        BrowserSecondaryButton(
                            label = "前往管理代理节点池 (${nodeViews.size})",
                            icon = BrowserIcons.Zap,
                            onClick = { selectedTab = 1 }
                        )
                    }
                }
            }

            1 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isAutoMode = runtime.router.pinnedNodeKey.isNullOrBlank()
                    BrowserSecondaryButton(
                        label = if (isAutoMode) "✓ 智能区域优选" else "切回智能优选",
                        icon = BrowserIcons.Sparkles,
                        contentColor = if (isAutoMode) palette.accent else palette.textPrimary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            runtime.selectProxyRouting(null)
                            BrowserFeedbackController.show("已开启智能区域低延迟优选", BrowserToastKind.SUCCESS)
                        }
                    )
                    BrowserPrimaryButton(
                        label = if (isProbing) "测速中…" else "全量测速",
                        icon = BrowserIcons.Zap,
                        enabled = !isProbing && nodeViews.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                isProbing = true
                                runtime.probeAllProxyNodes()
                                isProbing = false
                                BrowserFeedbackController.show("已完成 ${nodeViews.size} 个节点延迟探测", BrowserToastKind.SUCCESS)
                            }
                        }
                    )
                }

                if (nodeViews.isEmpty()) {
                    BrowserSurfaceCard(
                        containerColor = palette.warningSoft,
                        borderColor = palette.warning.copy(alpha = 0.45f)
                    ) {
                        Text("尚未导入代理节点", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, color = palette.warning)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "复制 Clash 订阅链接、ss:// / trojan:// 节点或 JSON 配置包后，点击下方按钮即可一键导入并自动测速。",
                            fontSize = 12.5.sp,
                            color = palette.textPrimary
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        nodeViews.forEach { n ->
                            val selected = n.isActive || n.isPinned
                            val lat = n.latencyMs
                            val latColor = when {
                                lat == null -> palette.textTertiary
                                lat < 180L -> palette.success
                                lat < 450L -> palette.warning
                                else -> palette.danger
                            }
                            BrowserSurfaceCard(
                                cornerRadius = 14.dp,
                                containerColor = if (selected) palette.accentSoft else palette.cardSurface,
                                borderColor = if (selected) palette.accent.copy(alpha = 0.65f) else palette.hairline,
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                                onClick = {
                                    runtime.selectProxyRouting(n.key)
                                    BrowserFeedbackController.show("已锁定节点：${n.name}", BrowserToastKind.SUCCESS)
                                }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                n.name,
                                                fontSize = 13.5.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = palette.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            "${n.regionBadge} · ${n.protocol}${if (n.isPinned) " · 手动锁定" else if (n.isActive) " · 当前优选" else ""}",
                                            fontSize = 11.sp,
                                            color = if (selected) palette.accent else palette.textTertiary
                                        )
                                    }
                                    Text(
                                        text = n.latencyMs?.let { "${it}ms" } ?: if (n.healthy) "待测" else "超时",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        color = latColor
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = palette.hairline)
                Text("导入或更新订阅 / 节点", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                BrowserSecondaryButton(
                    label = "从手机剪贴板智能导入订阅 / 节点 / Key",
                    icon = BrowserIcons.Copy,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                            runCatching {
                                val res = runtime.importSmartConfigPayload(clipText)
                                BrowserFeedbackController.show(res, BrowserToastKind.SUCCESS)
                            }.onFailure {
                                BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                            }
                        }
                    }
                )
                OutlinedTextField(
                    value = subOrKeyInput,
                    onValueChange = { subOrKeyInput = it },
                    placeholder = { Text("粘贴订阅链接 http(s)://... 或 ss:// 节点", fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (subOrKeyInput.isNotBlank()) {
                    BrowserPrimaryButton(
                        label = "确认导入",
                        icon = BrowserIcons.Check,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            scope.launch {
                                runCatching {
                                    val msg = runtime.importSmartConfigPayload(subOrKeyInput)
                                    subOrKeyInput = ""
                                    BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                                }.onFailure {
                                    BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                                }
                            }
                        }
                    )
                }
            }

            2 -> {
                val rules = remember(rulesRefreshTick, version) { runtime.ruleEngine.listUserRules() }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newRuleDomain,
                        onValueChange = { newRuleDomain = it },
                        placeholder = { Text("输入域名，如 claude.ai", fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    )
                    BrowserPrimaryButton(
                        label = "加代理",
                        icon = BrowserIcons.Plus,
                        enabled = newRuleDomain.isNotBlank(),
                        onClick = {
                            val clean = newRuleDomain.trim().removePrefix("https://").removePrefix("http://").substringBefore("/")
                            if (clean.isNotEmpty()) {
                                runtime.addStrictProxyRuleAndEvict(clean, includeSubdomains = true)
                                newRuleDomain = ""
                                rulesRefreshTick++
                                BrowserFeedbackController.show("已添加 *.$clean 强制代理规则", BrowserToastKind.SUCCESS)
                            }
                        }
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rules.forEach { r ->
                        BrowserSurfaceCard(
                            cornerRadius = 13.dp,
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 9.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        if (r.includeSubdomains) "*.${r.pattern}" else r.pattern,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary
                                    )
                                    Text(
                                        if (r.action == RouteAction.STRICT_PROXY) "强制走代理" else "强制直连",
                                        fontSize = 11.sp,
                                        color = if (r.action == RouteAction.STRICT_PROXY) palette.accent else palette.textTertiary
                                    )
                                }
                                BrowserCircleIconButton(
                                    icon = BrowserIcons.Trash,
                                    contentDescription = "移除规则",
                                    size = 32.dp,
                                    iconSize = 15.dp,
                                    contentColor = palette.textTertiary,
                                    onClick = {
                                        runtime.removeProxyRule(r.pattern)
                                        rulesRefreshTick++
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/**
 * 7. Multimodal AI Voice Direct Search Sheet (`🎙️ 语音直搜 Google / arXiv`)
 */
@Composable
fun VoiceSearchBottomSheet(
    runtime: BrowserRuntimeHub,
    initialEngine: SearchEngineTarget,
    activeTab: BrowserTabItem?,
    onCompleted: () -> Unit,
    onSwitchToKeyboard: (SearchEngineTarget) -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    var selectedEngine by remember(initialEngine) { mutableStateOf(initialEngine) }
    val voiceContext = androidx.compose.ui.platform.LocalContext.current
    val voiceState by runtime.voiceController.state.collectAsState()
    val aiCfg = remember { runtime.aiClient.loadConfig() }

    fun startVoiceListening() {
        if (activeTab?.isIncognito == true && !android.speech.SpeechRecognizer.isRecognitionAvailable(voiceContext)) {
            runtime.voiceController.markError("无痕模式仅支持系统语音识别，请改用键盘输入")
            return
        }
        val preferRawWav = activeTab?.isIncognito != true && aiCfg.provider == AiProviderKind.GEMINI && aiCfg.apiKey.isNotBlank()
        runtime.voiceController.startCapture(
            preferRawWavCapture = preferRawWav,
            onWavCaptured = { wavBytes ->
                scope.launch {
                    runCatching {
                        val plan = runtime.executeVoiceWavSearch(
                            wavBytes = wavBytes,
                            preferredEngine = selectedEngine,
                            targetTab = activeTab
                        )
                        BrowserFeedbackController.show("🎙️ ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        runtime.voiceController.markIdle()
                        onCompleted()
                    }.onFailure { err ->
                        runtime.voiceController.markError(err.message ?: "语音检索失败，请检查代理或模型配置")
                    }
                }
            },
            onSystemTranscriptCaptured = { spokenText ->
                scope.launch {
                    runCatching {
                        val plan = runtime.executeSmartSearch(
                            rawInput = spokenText,
                            preferredEngine = selectedEngine,
                            targetTab = activeTab
                        )
                        BrowserFeedbackController.show("🎙️ 「${spokenText.take(18)}」 → ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        runtime.voiceController.markIdle()
                        onCompleted()
                    }.onFailure { err ->
                        runtime.voiceController.markError(err.message ?: "检索路由失败")
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        startVoiceListening()
    }

    DisposableEffect(Unit) {
        onDispose {
            runtime.voiceController.cancel()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("AI 语音直达检索", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                Text(
                    if (aiCfg.provider == AiProviderKind.GEMINI && aiCfg.apiKey.isNotBlank())
                        "Gemini 原生多模态听音 · 自动识别 arXiv / Google 与中英术语"
                    else
                        "语音输入 · 自动改写检索式并直达结果页",
                    fontSize = 11.5.sp,
                    color = palette.textSecondary
                )
            }
            TextButton(onClick = { onSwitchToKeyboard(selectedEngine) }) {
                Text("改用打字", fontSize = 12.5.sp, color = palette.accent)
            }
        }

        // Engine Scope Selector
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                SearchEngineTarget.AUTO_AI,
                SearchEngineTarget.ARXIV,
                SearchEngineTarget.GOOGLE,
                SearchEngineTarget.SCHOLAR,
                SearchEngineTarget.GITHUB
            ).forEach { eng ->
                val active = selectedEngine == eng
                val shape = RoundedCornerShape(15.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = shape) { selectedEngine = eng }
                        .background(if (active) palette.accentSoft else palette.subtleSurface, shape)
                        .border(if (active) 0.9.dp else 0.5.dp, if (active) palette.accent else palette.hairline, shape)
                        .padding(horizontal = 11.dp)
                ) {
                    Text(
                        eng.shortLabel,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) palette.accent else palette.textSecondary
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Animated Pulse Microphone Orb
        val level = (voiceState as? VoiceCaptureState.Listening)?.level ?: 0.1f
        val outerRingDp = (76f + level * 36f).dp
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(116.dp)) {
            if (voiceState is VoiceCaptureState.Listening) {
                Box(
                    modifier = Modifier
                        .size(outerRingDp)
                        .background(palette.accent.copy(alpha = 0.16f), CircleShape)
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(68.dp)
                    .browserBounceClick(scaleDown = 0.92f, shape = CircleShape) {
                        when (voiceState) {
                            is VoiceCaptureState.Listening -> runtime.voiceController.finishAndSubmit()
                            is VoiceCaptureState.Error, VoiceCaptureState.Idle -> startVoiceListening()
                            is VoiceCaptureState.Processing -> Unit
                        }
                    }
                    .background(palette.accent, CircleShape)
            ) {
                if (voiceState is VoiceCaptureState.Processing) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.4.dp, color = Color.White)
                } else {
                    Icon(BrowserIcons.Mic, contentDescription = "录音控制", tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
        }

        when (val st = voiceState) {
            is VoiceCaptureState.Listening -> {
                val secs = st.elapsedDeciseconds / 10
                val tenths = st.elapsedDeciseconds % 10
                Text(
                    text = if (st.partialTranscript.isNotBlank()) "「${st.partialTranscript}」"
                    else "正在聆听… (${secs}.${tenths}s · 说完自动跳转或点击图标立即检索)",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary
                )
            }
            is VoiceCaptureState.Processing -> {
                Text(st.hint, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = palette.accent)
            }
            is VoiceCaptureState.Error -> {
                Text(st.message, fontSize = 13.sp, color = palette.warning)
            }
            VoiceCaptureState.Idle -> {
                Text("准备就绪", fontSize = 13.sp, color = palette.textSecondary)
            }
        }

        BrowserSurfaceCard(
            cornerRadius = 14.dp,
            containerColor = palette.subtleSurface,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("试试直接这样说：", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            Spacer(Modifier.height(4.dp))
            Text("• “帮我找最近半年关于 KV cache 压缩的 arXiv 论文”", fontSize = 12.sp, color = palette.textPrimary)
            Text("• “Google 搜一下 Android 16 RoleManager 默认应用变更”", fontSize = 12.sp, color = palette.textPrimary)
            Text("• “GitHub 上搜一下轻量级本地端侧语音识别开源库”", fontSize = 12.sp, color = palette.textPrimary)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BrowserSecondaryButton(
                label = "取消",
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.voiceController.cancel()
                    onCompleted()
                }
            )
            when (voiceState) {
                is VoiceCaptureState.Listening -> {
                    BrowserPrimaryButton(
                        label = "说完了 · 立即直搜",
                        icon = BrowserIcons.Sparkles,
                        modifier = Modifier.weight(1.4f),
                        onClick = { runtime.voiceController.finishAndSubmit() }
                    )
                }
                is VoiceCaptureState.Error -> {
                    BrowserPrimaryButton(
                        label = "重新说话",
                        icon = BrowserIcons.Mic,
                        modifier = Modifier.weight(1.4f),
                        onClick = { startVoiceListening() }
                    )
                }
                else -> {
                    Spacer(Modifier.weight(1.4f))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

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
            .heightIn(max = 420.dp)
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
                    icon = if (activeTab?.isLoading == true) BrowserIcons.Close else BrowserIcons.Refresh,
                    label = if (activeTab?.isLoading == true) "停止" else "刷新",
                    enabled = activeTab?.url?.isNotBlank() == true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.let(runtime.tabPool::reloadOrStop)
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
                        activeTab?.let { tab -> runtime.scope.launch { runtime.tabPool.toggleReaderMode(tab) } }
                        onDismiss()
                    }
                )
                QuickActionTile(
                    icon = BrowserIcons.Desktop,
                    label = "桌面视图",
                    highlighted = activeTab?.desktopMode == true,
                    enabled = activeTab != null && activeTab.url.isNotBlank() && activeTab.pdfState == null && !activeTab.isPdfLoading,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        activeTab?.let { tab ->
                            tab.desktopMode = !tab.desktopMode
                            runtime.tabPool.applyUserAgentMode(tab)
                            runtime.persistTabsState()
                            runtime.tabPool.reloadPage(tab)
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
                            if (isBookmarked) {
                                runtime.removeBookmark(it.url)
                                BrowserFeedbackController.show("已取消收藏", BrowserToastKind.INFO)
                            } else {
                                runtime.addBookmark(it.url, it.title)
                                BrowserFeedbackController.show("已保存至书签", BrowserToastKind.SUCCESS)
                            }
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
            val downloadRevision by runtime.downloadFiles.revision.collectAsState()
            val tasks = runtime.tabPool.downloadTasks
            val downloadCount = remember(downloadRevision) {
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
                                if (tasks.isNotEmpty()) "下载中 ${tasks.count { !it.failed }} · 失败 ${tasks.count { it.failed }}"
                                else if (downloadCount > 0) "已保存 $downloadCount 个文件"
                                else "查看已下载的 PDF 与附件",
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

        BrowserSurfaceCard(
            cornerRadius = 15.dp,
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
                        Text("浏览器设置", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                        Text(
                            "搜索引擎、网站权限、AI 与伴读",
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

        // Prominent Phone -> Mac Chrome Handoff Card (when active tab is http/https)
        if (activeTab != null && !activeTab.isIncognito && MacChromeHandoffManager.isValidHttpUrl(activeTab.url)) {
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
                                    else -> "逐段翻译，保留原文"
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
private fun QuickActionTile(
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
            contentDescription = null,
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

private enum class TabGroup { NORMAL, PRIVATE, AGENT }

@Composable
fun DualPlaneTabGridSheet(
    runtime: BrowserRuntimeHub,
    onCompare: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val scope = rememberCoroutineScope()
    runtime.interactionObserver?.let { observe ->
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(view) {
            view.viewTreeObserver.registerFrameCommitCallback { observe("gridFrame") }
        }
    }
    var group by remember {
        mutableStateOf(when {
            pool.activeTab?.plane == TabPlane.AGENT -> TabGroup.AGENT
            pool.activeTab?.isIncognito == true -> TabGroup.PRIVATE
            else -> TabGroup.NORMAL
        })
    }
    val ordinary = pool.humanTabs.filterNot { it.isIncognito }.sortedByDescending { it.pinned }
    val privateTabs = pool.humanTabs.filter { it.isIncognito }
    val names = ordinary.map { it.groupName }.filter { it.isNotBlank() }.distinct()
    var groupFilter by remember(group) { mutableStateOf<String?>(null) }
    val selectedGroup = groupFilter?.takeIf { it in names }
    var editingTab by remember { mutableStateOf<BrowserTabItem?>(null) }
    var managing by remember { mutableStateOf(false) }
    val all = when (group) {
        TabGroup.NORMAL -> ordinary.filter { selectedGroup == null || it.groupName == selectedGroup }
        TabGroup.PRIVATE -> privateTabs
        TabGroup.AGENT -> pool.agentTabs
    }
    var searching by remember(group) { mutableStateOf(false) }
    var query by remember(group, searching) { mutableStateOf("") }
    var showClosed by remember { mutableStateOf(false) }
    var pendingClose by remember { mutableStateOf<List<BrowserTabItem>>(emptyList()) }
    val filter = query.trim()
    val list = all.filter { it.title.contains(filter, true) || it.url.contains(filter, true) }
    val httpHumanTabs = all.filter { MacChromeHandoffManager.isValidHttpUrl(it.url) }
    var batchSendingToMac by remember { mutableStateOf(false) }

    if (editingTab != null || managing) {
        val target = editingTab
        val initial = target?.groupName ?: selectedGroup.orEmpty()
        var name by remember(target, initial) { mutableStateOf(initial) }
        fun dismissEditor() {
            editingTab = null
            managing = false
        }
        fun applyName(value: String) {
            val targets = if (target != null) listOf(target) else all
            pool.assignGroup(targets, value)
            if (target == null) groupFilter = value.trim().ifBlank { null }
            dismissEditor()
        }
        AlertDialog(
            onDismissRequest = ::dismissEditor,
            title = { Text(if (target == null) "管理分组" else "移动标签页") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(24) },
                        singleLine = true, label = { Text("分组名称") })
                    if (target != null) {
                        TextButton(onClick = {
                            target.pinned = !target.pinned
                            runtime.persistTabsState()
                            dismissEditor()
                        }) { Text(if (target.pinned) "取消固定" else "固定标签页") }
                        names.filter { it != initial }.forEach { existing ->
                            Text(existing, Modifier.fillMaxWidth().clickable { applyName(existing) }.padding(14.dp))
                        }
                    }
                    if (initial.isNotBlank()) {
                        TextButton(onClick = { applyName("") }) {
                            Text(if (target == null) "解散分组，保留标签页" else "移出分组")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && name.trim() != initial &&
                    (target != null || name.trim() !in names), onClick = { applyName(name) }) {
                    Text(if (target == null) "重命名" else "保存分组")
                }
            },
            dismissButton = { TextButton(onClick = ::dismissEditor) { Text("取消") } }
        )
    }

    if (showClosed) {
        AlertDialog(
            onDismissRequest = { showClosed = false },
            title = { Text("最近关闭") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    pool.recentlyClosedTabs.forEach { page ->
                        Column(Modifier.fillMaxWidth().clickable {
                            if (pool.reopenClosedTab(page) != null) onDismiss()
                        }.padding(vertical = 10.dp)) {
                            Text(page.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (page.groupName.isNotBlank()) Text(page.groupName, fontSize = 12.sp, color = palette.accent)
                            Text(page.url, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showClosed = false }) { Text("关闭") } }
        )
    }
    if (pendingClose.isNotEmpty()) {
        val privateGroup = group == TabGroup.PRIVATE
        AlertDialog(
            onDismissRequest = { pendingClose = emptyList() },
            title = { Text("关闭 ${pendingClose.size} 个${if (privateGroup) "无痕" else "普通"}标签页？") },
            text = { Text(if (privateGroup) "关闭最后一个无痕页会结束本次会话，无法恢复。" else "最近关闭中最多保留 10 个普通网页，未提交的内容可能丢失。") },
            dismissButton = { TextButton(onClick = { pendingClose = emptyList() }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = {
                    pool.closeConfirmedGroup(pendingClose, privateGroup)
                    pendingClose = emptyList()
                    onDismiss()
                }) { Text("确认关闭") }
            }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrowserSlidingSegmentedBar(
                items = buildList {
                    add(BrowserSegmentItem(TabGroup.NORMAL, "普通 (${ordinary.size})"))
                    if (privateTabs.isNotEmpty() || group == TabGroup.PRIVATE) {
                        add(BrowserSegmentItem(TabGroup.PRIVATE, "无痕 (${privateTabs.size})"))
                    }
                    add(BrowserSegmentItem(TabGroup.AGENT, "青简协作 (${pool.agentTabs.size})",
                        dotColor = if (pool.agentAttentionCount > 0) palette.warning else null))
                },
                selected = group,
                onSelect = { group = it },
                modifier = Modifier.weight(1f)
            )
            BrowserCircleIconButton(
                icon = if (searching) BrowserIcons.Close else BrowserIcons.Search,
                contentDescription = if (searching) "结束搜索" else "搜索标签页",
                onClick = { searching = !searching }
            )
        }
        if (group == TabGroup.NORMAL && names.isNotEmpty() && !searching) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf<String?>(null) + names).forEach { name ->
                        val chosen = selectedGroup == name
                        Text(name ?: "全部", fontSize = 13.sp,
                            color = if (chosen) palette.accent else palette.textSecondary,
                            modifier = Modifier.clip(CircleShape)
                                .background(if (chosen) palette.accentSoft else palette.subtleSurface)
                                .clickable { groupFilter = name }.padding(horizontal = 14.dp, vertical = 9.dp))
                    }
                }
                if (selectedGroup != null) TextButton(onClick = { managing = true }) { Text("管理分组") }
            }
        }
        if (searching) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("搜索本组标题或网址") },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }

        if (group == TabGroup.NORMAL && !searching) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrowserSecondaryButton(
                    label = "多标签查证",
                    icon = BrowserIcons.Layers,
                    height = 34.dp,
                    onClick = onCompare
                )
                if (httpHumanTabs.size > 1) {
                    BrowserSecondaryButton(
                        label = if (batchSendingToMac) "推送中…" else if (selectedGroup == null) "推送全部到 Mac" else "推送本组到 Mac",
                        icon = BrowserIcons.Desktop,
                        contentColor = palette.accent,
                        height = 34.dp,
                        enabled = !batchSendingToMac,
                        onClick = {
                            batchSendingToMac = true
                            val targets = httpHumanTabs.map { it.url to it.title.ifBlank { it.url } }
                            scope.launch {
                                val res = runtime.macChromeHandoff.sendBatchToMacChrome(targets)
                                batchSendingToMac = false
                                val msg = when {
                                    res.openedCount > 0 && res.queuedCount == 0 ->
                                        "已推送 ${res.openedCount} 个标签到 ${res.peerName.ifBlank { "Mac" }} Chrome"
                                    res.queuedCount > 0 && res.openedCount == 0 ->
                                        "Mac 离线，已暂存 ${res.queuedCount} 个标签待同步"
                                    res.succeededCount > 0 ->
                                        "已打开 ${res.openedCount} 个，离线暂存 ${res.queuedCount} 个"
                                    else -> "未能推送标签到 Mac Chrome"
                                }
                                val kind = when {
                                    res.openedCount > 0 -> BrowserToastKind.SUCCESS
                                    res.queuedCount > 0 -> BrowserToastKind.INFO
                                    else -> BrowserToastKind.WARNING
                                }
                                BrowserFeedbackController.show(msg, kind)
                                if (res.succeededCount > 0) {
                                    onDismiss()
                                }
                            }
                        }
                    )
                }
            }
        }
        if (group == TabGroup.NORMAL && !searching && pool.recentlyClosedTabs.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pool.lastUndoableClosedTab != null) {
                    TextButton(onClick = {
                        pool.undoCloseLastTab()
                        onDismiss()
                    }) { Text("撤销关闭标签") }
                }
                TextButton(onClick = { showClosed = true }) { Text("最近关闭") }
            }
        }
        if (list.isEmpty()) {
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (filter.isNotEmpty()) "本组没有匹配的标签页"
                    else if (group == TabGroup.NORMAL) "没有打开的普通标签页"
                    else if (group == TabGroup.PRIVATE) "本次无痕会话已结束"
                    else "青简后台静默查证网页时，协作标签会独立收纳于此，绝不打断或污染你的日常标签。",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
            }
        } else {
            val activeIndex = list.indexOfFirst { it.tabId == pool.activeTabId }.coerceAtLeast(0)
            val gridState = androidx.compose.runtime.key(group, selectedGroup, filter) {
                androidx.compose.foundation.lazy.grid.rememberLazyGridState(initialFirstVisibleItemIndex = activeIndex / 2 * 2)
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 390.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(list, key = { it.tabId }) { tab ->
                    val isActive = pool.activeTabId == tab.tabId
                    val host = runCatching { Uri.parse(tab.url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
                    val monogram = (host.firstOrNull() ?: tab.title.firstOrNull() ?: '新').uppercaseChar()

                    val preview = pool.preview(tab)
                    var drag by remember(tab) { mutableFloatStateOf(0f) }
                    val swipe = if (group == TabGroup.NORMAL && !tab.pinned && tab.url.startsWith("http")) {
                        Modifier.pointerInput(tab) {
                            detectHorizontalDragGestures(
                                onDragStart = { drag = 0f },
                                onDragCancel = { drag = 0f },
                                onDragEnd = {
                                    val close = kotlin.math.abs(drag) >= size.width * 0.4f
                                    drag = 0f
                                    if (close && tab in pool.tabs) pool.closeTab(tab.tabId)
                                }
                            ) { change, dx ->
                                change.consume()
                                drag = (drag + dx).coerceIn(-size.width.toFloat(), size.width.toFloat())
                            }
                        }.offset { IntOffset(drag.toInt(), 0) }
                    } else Modifier
                    BrowserSurfaceCard(
                        modifier = swipe,
                        cornerRadius = 16.dp,
                        containerColor = if (isActive) palette.accentSoft else palette.cardSurface,
                        borderColor = if (isActive) palette.accent else palette.hairline,
                        contentPadding = PaddingValues(12.dp),
                        onClick = {
                            pool.activeTabId = tab.tabId
                            runtime.persistTabsState()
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
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                SiteFaviconAvatar(
                                    faviconStore = runtime.faviconStore,
                                    url = tab.url,
                                    fallbackText = monogram.toString(),
                                    isIncognito = tab.isIncognito,
                                    size = 22.dp,
                                    fontSize = 11.sp
                                )
                                Text(
                                    host.ifBlank { if (tab.isIncognito) "无痕页" else "起始页" },
                                    fontSize = 11.sp,
                                    color = palette.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (tab.isIncognito) {
                                    Text(
                                        text = "无痕",
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.accent,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(palette.accentSoft)
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (tab.plane == TabPlane.HUMAN && !tab.isIncognito && MacChromeHandoffManager.isValidHttpUrl(tab.url)) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
                                                scope.launch {
                                                    val outcome = runtime.macChromeHandoff.sendUrlToMacChrome(
                                                        url = tab.url,
                                                        title = tab.title.ifBlank { tab.url }
                                                    )
                                                    val kind = when (outcome.status) {
                                                        MacHandoffStatus.OPENED_ON_MAC,
                                                        MacHandoffStatus.OPENED_ON_MAC_BACKGROUND -> BrowserToastKind.SUCCESS
                                                        MacHandoffStatus.QUEUED_OFFLINE -> BrowserToastKind.INFO
                                                        else -> BrowserToastKind.WARNING
                                                    }
                                                    BrowserFeedbackController.show(outcome.message, kind)
                                                }
                                            }
                                    ) {
                                        Icon(
                                            BrowserIcons.Desktop,
                                            contentDescription = "发送到 Mac Chrome",
                                            tint = palette.accent,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .browserBounceClick(scaleDown = 0.85f, shape = CircleShape) {
                                            pool.closeTab(tab.tabId)
                                        }
                                ) {
                                    Icon(BrowserIcons.Close, contentDescription = "关闭标签：${tab.title.ifBlank { tab.url }}", tint = palette.textTertiary, modifier = Modifier.size(13.dp))
                                }
                            }
                        }

                        // Deferred capture must not move cards underneath a finger.
                        val reservePreview = isActive && group == TabGroup.NORMAL && tab.webView != null &&
                            tab.url.startsWith("http") && tab.pdfState == null && !tab.readerModeActive
                        if (!searching && (preview != null || reservePreview)) {
                            Spacer(Modifier.height(8.dp))
                            val frame = Modifier.fillMaxWidth().height(68.dp).clip(RoundedCornerShape(8.dp))
                            if (preview != null) {
                                Image(preview.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                                    modifier = frame)
                            } else {
                                Box(frame.background(palette.subtleSurface), contentAlignment = Alignment.Center) {
                                    Icon(BrowserIcons.Globe, null, tint = palette.textTertiary)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            tab.title.ifBlank { "新标签页" },
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 2,
                            minLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (group == TabGroup.NORMAL && !searching) {
                            Row(Modifier.fillMaxWidth().clickable { editingTab = tab }.padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(BrowserIcons.Layers, null, tint = palette.accent, modifier = Modifier.size(14.dp))
                                Text((if (tab.pinned) "已固定 · " else "") + tab.groupName.ifBlank { "加入分组" }, fontSize = 12.sp, color = palette.accent,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (tab.awaitingHumanLogin) {
                            Spacer(Modifier.height(6.dp))
                            Text("● 等待本人登录接手", fontSize = 11.sp, color = palette.warning, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (group != TabGroup.AGENT && !searching && all.size > 1 && all.any { !it.pinned }) {
                BrowserCircleIconButton(
                    icon = BrowserIcons.Trash,
                    contentDescription = if (all.any { it.pinned }) "关闭本组未固定的标签页" else "关闭本组全部标签页",
                    size = 38.dp,
                    iconSize = 17.dp,
                    containerColor = palette.subtleSurface,
                    borderColor = palette.hairline,
                    onClick = { pendingClose = all.filterNot { it.pinned } }
                )
            }
            BrowserSecondaryButton(
                label = "+ 无痕标签",
                icon = BrowserIcons.Lock,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (pool.openPrivateTab("") != null) {
                        BrowserFeedbackController.show("已开启独立无痕标签", BrowserToastKind.INFO)
                    }
                    onDismiss()
                }
            )
            BrowserPrimaryButton(
                label = "新建标签页",
                icon = BrowserIcons.Plus,
                modifier = Modifier.weight(1f),
                onClick = {
                    val created = pool.openHumanTab("", switchToTab = true)
                    if (selectedGroup != null) pool.assignGroup(listOf(created), selectedGroup)
                    onDismiss()
                }
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * 4. Bookmarks & History Sheet (Search, Inline Rename/Delete, Clear History)
 */
@Composable
fun BookmarksAndHistorySheet(
    runtime: BrowserRuntimeHub,
    onNavigate: (String) -> Unit
) {
    val palette = BrowserTheme.colors
    var tab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var editingBookmarkUrl by remember { mutableStateOf<String?>(null) }
    var editingBookmarkTitle by remember { mutableStateOf("") }
    var showConfirmClearHistory by remember { mutableStateOf(false) }

    val needle = searchQuery.trim()
    val filteredBookmarks = remember(runtime.bookmarks.toList(), needle) {
        if (needle.isEmpty()) runtime.bookmarks.toList()
        else runtime.bookmarks.filter {
            it.title.contains(needle, ignoreCase = true) || it.url.contains(needle, ignoreCase = true)
        }
    }
    val filteredHistory = remember(runtime.history.toList(), needle) {
        if (needle.isEmpty()) runtime.history.toList()
        else runtime.history.filter {
            it.title.contains(needle, ignoreCase = true) || it.url.contains(needle, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        BrowserSlidingSegmentedBar(
            items = listOf(
                BrowserSegmentItem(0, "书签 (${runtime.bookmarks.size})"),
                BrowserSegmentItem(1, "浏览历史 (${runtime.history.size})")
            ),
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("搜索书签或历史…", fontSize = 13.sp) },
            leadingIcon = {
                Icon(
                    imageVector = BrowserIcons.Search,
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    BrowserCircleIconButton(
                        icon = BrowserIcons.Close,
                        contentDescription = "清除搜索",
                        size = 26.dp,
                        iconSize = 13.dp,
                        onClick = { searchQuery = "" }
                    )
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        if (tab == 1 && runtime.history.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                BrowserSecondaryButton(
                    label = "清空历史",
                    icon = BrowserIcons.Trash,
                    contentColor = palette.warning,
                    height = 32.dp,
                    onClick = { showConfirmClearHistory = true }
                )
            }
        }

        if (tab == 0) {
            if (filteredBookmarks.isEmpty()) {
                BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (needle.isNotEmpty()) "未找到包含「$needle」的书签" else "暂无收藏的书签",
                        fontSize = 13.sp,
                        color = palette.textSecondary
                    )
                }
            } else {
                filteredBookmarks.take(60).forEach { entry ->
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                        onClick = { onNavigate(entry.url) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                SiteFaviconAvatar(
                                    faviconStore = runtime.faviconStore,
                                    url = entry.url,
                                    fallbackIcon = BrowserIcons.Bookmark,
                                    isIncognito = false,
                                    size = 28.dp,
                                    iconSize = 15.dp,
                                    contentColor = palette.accent
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        entry.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        entry.url,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 11.5.sp,
                                        color = palette.textTertiary
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                TextButton(
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    onClick = {
                                        editingBookmarkUrl = entry.url
                                        editingBookmarkTitle = entry.title
                                    }
                                ) {
                                    Text("重命名", fontSize = 11.5.sp, color = palette.accent)
                                }
                                BrowserCircleIconButton(
                                    icon = BrowserIcons.Trash,
                                    contentDescription = "删除书签",
                                    size = 30.dp,
                                    iconSize = 14.5.dp,
                                    contentColor = palette.textTertiary,
                                    onClick = {
                                        runtime.removeBookmark(entry.url)
                                        BrowserFeedbackController.show("已移除书签", BrowserToastKind.INFO)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        } else {
            if (filteredHistory.isEmpty()) {
                BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (needle.isNotEmpty()) "未找到包含「$needle」的浏览历史" else "暂无历史浏览记录",
                        fontSize = 13.sp,
                        color = palette.textSecondary
                    )
                }
            } else {
                filteredHistory.take(60).forEach { entry ->
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                        onClick = { onNavigate(entry.url) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SiteFaviconAvatar(
                                faviconStore = runtime.faviconStore,
                                url = entry.url,
                                fallbackIcon = BrowserIcons.History,
                                isIncognito = false,
                                size = 28.dp,
                                iconSize = 15.dp,
                                contentColor = palette.textTertiary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    entry.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    entry.url,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.5.sp,
                                    color = palette.textTertiary
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showConfirmClearHistory) {
        AlertDialog(
            onDismissRequest = { showConfirmClearHistory = false },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("清空浏览历史？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("将清除全部浏览历史和最近关闭的网页记录，此操作无法撤销。", fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmClearHistory = false
                        runtime.clearHistory()
                        BrowserFeedbackController.show("已清空浏览历史记录", BrowserToastKind.INFO)
                    }
                ) {
                    Text("确认清空", color = palette.danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmClearHistory = false }) {
                    Text("取消", color = palette.textSecondary)
                }
            }
        )
    }

    editingBookmarkUrl?.let { targetUrl ->
        AlertDialog(
            onDismissRequest = { editingBookmarkUrl = null },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("重命名书签", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(targetUrl, fontSize = 11.5.sp, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    OutlinedTextField(
                        value = editingBookmarkTitle,
                        onValueChange = { editingBookmarkTitle = it },
                        placeholder = { Text("输入新的书签标题", fontSize = 13.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editingBookmarkTitle.trim().isNotEmpty(),
                    onClick = {
                        runtime.updateBookmarkTitle(targetUrl, editingBookmarkTitle.trim())
                        editingBookmarkUrl = null
                        BrowserFeedbackController.show("已更新书签标题", BrowserToastKind.SUCCESS)
                    }
                ) {
                    Text("保存", color = palette.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingBookmarkUrl = null }) {
                    Text("取消", color = palette.textSecondary)
                }
            }
        )
    }
}

/**
 * 5. QingJian AI Companion & Background Multi-Page Verification Sheet (`✦`)
 */
@Composable
fun QingJianCompanionSheet(
    runtime: BrowserRuntimeHub,
    onCompare: () -> Unit,
    activeTab: BrowserTabItem?,
    focusedTaskId: String?,
    initialQuestion: String? = null,
    autoStartOnOpen: Boolean = false,
    onSelectTask: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    val pendingReviewList = runtime.ambientVault.pendingItems
    val comparison = runtime.tabComparison
    val allSavedTasks = runtime.localCoordinator.allTasksSnapshot().filter { it.selectedTabs.isEmpty() }
    var modeTab by remember {
        mutableIntStateOf(
            when {
                !initialQuestion.isNullOrBlank() || autoStartOnOpen || !activeTab?.selectedText.isNullOrBlank() -> 1
                pendingReviewList.isNotEmpty() -> 0
                comparison.busy || focusedTaskId != null || allSavedTasks.isNotEmpty() -> 2
                else -> 0
            }
        )
    }
    var isModelRunning by remember { mutableStateOf(false) }
    var isCapturingCurrent by remember { mutableStateOf(false) }

    val aiCfg = remember { runtime.aiClient.loadConfig() }
    val currentTask = focusedTaskId?.let { runtime.localCoordinator.getTask(it) } ?: allSavedTasks.firstOrNull()

    LaunchedEffect(autoStartOnOpen, initialQuestion) {
        if (autoStartOnOpen && activeTab != null) {
            modeTab = 1
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(BrowserIcons.Sparkles, contentDescription = null, tint = palette.accent, modifier = Modifier.size(20.dp))
                Column {
                    Text("青简伴读与知识沉淀", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                    Text(
                        if (aiCfg.isLiveModelConfigured) "实时模型：${aiCfg.effectiveModel}" else "未配模型 Key · 点右侧设置配置 Gemini",
                        fontSize = 11.5.sp,
                        color = if (aiCfg.isLiveModelConfigured) palette.textSecondary else palette.warning
                    )
                }
            }
            BrowserSecondaryButton(
                label = if (aiCfg.isLiveModelConfigured) "模型设置" else "配 Gemini",
                icon = BrowserIcons.Settings,
                height = 32.dp,
                onClick = onOpenSettings
            )
        }

        if (activeTab != null && runtime.youtubeSubtitles.supports(activeTab)) {
            YoutubeSubtitleControls(runtime, activeTab, aiCfg, onOpenSettings, onDismiss)
        }

        val activeRelatedCount = activeTab?.url?.takeIf { it.startsWith("http") }?.let {
            runtime.vaultRelatedLookup.getCachedHitsForUrl(it).size
        } ?: 0
        val hasMemoryDot = activeRelatedCount > 0 || runtime.ambientVault.queuedForMacCount > 0

        BrowserSlidingSegmentedBar(
            items = listOf(
                BrowserSegmentItem(
                    0,
                    "待审 (${pendingReviewList.size})",
                    dotColor = if (pendingReviewList.isNotEmpty()) palette.accent else null
                ),
                BrowserSegmentItem(1, "伴读对话"),
                BrowserSegmentItem(
                    2,
                    "多标签查证",
                    dotColor = if (comparison.busy) palette.accent else null
                ),
                BrowserSegmentItem(
                    3,
                    "记忆 (${runtime.curatedVaultNotes.size})",
                    dotColor = if (hasMemoryDot) palette.accent else null
                )
            ),
            selected = modeTab,
            onSelect = { modeTab = it },
            modifier = Modifier.fillMaxWidth()
        )

        when (modeTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (activeTab != null && activeTab.url.isNotBlank()) {
                        BrowserSecondaryButton(
                            label = if (isCapturingCurrent) "提取并提炼中…" else "+ 采入当前网页/视频",
                            icon = BrowserIcons.Sparkles,
                            enabled = !isCapturingCurrent,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                scope.launch {
                                    isCapturingCurrent = true
                                    runtime.tabPool.captureTabForAmbientOrManualReview(activeTab, forceManual = true)
                                    isCapturingCurrent = false
                                    BrowserFeedbackController.show("已将当前内容提取至待审沉淀箱", BrowserToastKind.SUCCESS)
                                }
                            }
                        )
                    }
                    if (pendingReviewList.size > 1) {
                        BrowserPrimaryButton(
                            label = "一键全过审 (${pendingReviewList.size})",
                            icon = BrowserIcons.Check,
                            onClick = {
                                scope.launch {
                                    val cnt = runtime.ambientVault.approveAllPending()
                                    BrowserFeedbackController.show("已将 $cnt 条内容经青简同步写入个人知识库", BrowserToastKind.SUCCESS)
                                }
                            }
                        )
                    }
                }

                if (pendingReviewList.isEmpty()) {
                    BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("待审沉淀箱为空", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "你在浏览深度文章、arXiv 论文（默认停留满 ${runtime.settings.ambientDwellSeconds} 秒）或观看 YouTube / Bilibili 视频时，AI 会在后台无感提取正文或字幕并在此生成待审卡片；你点「审核通过」后即自动按规范写入电脑 Vault。",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                            lineHeight = 19.sp
                        )
                    }
                } else {
                    pendingReviewList.forEach { item ->
                        val domain = runCatching { Uri.parse(item.canonicalUrl).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
                        val videoClock = if (item.sourceKind == VaultSourceKind.VIDEO && item.videoWatchedSec > 0) {
                            " · ${AmbientVaultManager.formatSecondsClock(item.videoWatchedSec)}"
                        } else ""

                        BrowserSurfaceCard(
                            cornerRadius = 16.dp,
                            borderColor = palette.accent.copy(alpha = 0.35f),
                            contentPadding = PaddingValues(13.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "${item.sourceKind.badge}$videoClock · $domain",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.accent
                                )
                                if (item.captionStatus.startsWith("available")) {
                                    Text("✓ 已含网页字幕", fontSize = 11.sp, color = palette.success)
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                item.title,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )

                            if (item.takeaways.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                item.takeaways.forEach { bullet ->
                                    Text(
                                        "• $bullet",
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.5.sp,
                                        color = palette.textSecondary
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                VaultTriageChoice.entries.forEach { choice ->
                                    val selected = item.triage == choice
                                    val cShape = RoundedCornerShape(12.dp)
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .height(27.dp)
                                            .browserBounceClick(scaleDown = 0.94f, shape = cShape) {
                                                runtime.ambientVault.updateDraftReviewFields(item.captureId, triage = choice)
                                            }
                                            .background(if (selected) palette.accentSoft else palette.subtleSurface, cShape)
                                            .border(if (selected) 0.8.dp else 0.5.dp, if (selected) palette.accent else palette.hairline, cShape)
                                            .padding(horizontal = 9.dp)
                                    ) {
                                        Text(
                                            choice.label,
                                            fontSize = 11.5.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) palette.accent else palette.textSecondary
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = item.personalThought,
                                onValueChange = {
                                    runtime.ambientVault.updateDraftReviewFields(item.captureId, personalThought = it)
                                },
                                placeholder = {
                                    Text("可选：补一句个人判断或灵感（独立存入 03_ideas/seeds/）", fontSize = 12.sp)
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                BrowserPrimaryButton(
                                    label = "审核通过 · 入知识库",
                                    icon = BrowserIcons.Check,
                                    height = 36.dp,
                                    modifier = Modifier.weight(1.6f),
                                    onClick = {
                                        scope.launch {
                                            val delivered = runtime.ambientVault.approveAndDeposit(item.captureId)
                                            val updated = runtime.ambientVault.items.firstOrNull { it.captureId == item.captureId }
                                            val (msg, kind) = when (updated?.deliveryState) {
                                                AmbientVaultManager.DELIVERY_DEPOSITED -> {
                                                    val firstPath = updated.depositedPaths.firstOrNull().orEmpty()
                                                    val suffix = if (firstPath.isNotBlank()) "：$firstPath" else ""
                                                    "✓ 已静默落盘 Mac Vault$suffix" to BrowserToastKind.SUCCESS
                                                }
                                                AmbientVaultManager.DELIVERY_QUEUED_FOR_MAC -> {
                                                    "⏳ Mac 当前离线，已排入静默入库队列" to BrowserToastKind.INFO
                                                }
                                                AmbientVaultManager.DELIVERY_SHARE_FALLBACK -> {
                                                    "✓ 已经青简通道自动沉淀至个人知识库" to BrowserToastKind.SUCCESS
                                                }
                                                else -> {
                                                    if (delivered) {
                                                        "✓ 已经青简通道自动沉淀至个人知识库" to BrowserToastKind.SUCCESS
                                                    } else {
                                                        "已归档至本机知识库记录（未检测到手机端青简 App）" to BrowserToastKind.INFO
                                                    }
                                                }
                                            }
                                            BrowserFeedbackController.show(msg, kind)
                                        }
                                    }
                                )
                                BrowserSecondaryButton(
                                    label = "忽略",
                                    icon = BrowserIcons.Close,
                                    height = 36.dp,
                                    modifier = Modifier.weight(0.8f),
                                    onClick = {
                                        runtime.ambientVault.dismissReviewItem(item.captureId)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                CompanionChatPanel(
                    runtime = runtime,
                    activeTab = activeTab,
                    initialQuestion = initialQuestion,
                    autoStartOnOpen = autoStartOnOpen,
                    onOpenSettings = onOpenSettings,
                    onDismiss = onDismiss
                )
            }

            2 -> {
                val latestComparison = comparison.task
                val latestBusy = latestComparison != null && comparison.isTaskBusy(latestComparison.taskId)
                val latestProgress = MobileTabComparison.formatProgressBadge(latestComparison, latestBusy)
                val recentComparisons = comparison.historyTasks

                BrowserSurfaceCard(
                    cornerRadius = 16.dp,
                    borderColor = palette.accent.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Icon(BrowserIcons.Layers, contentDescription = null, tint = palette.accent, modifier = Modifier.size(17.dp))
                            Text(
                                "多标签查证工作台",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary
                            )
                        }
                        if (latestProgress != null) {
                            Text(
                                "查证中 $latestProgress",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent
                            )
                        } else if (latestComparison != null) {
                            val statusText = when (latestComparison.state) {
                                TaskState.COMPLETED -> "已完成"
                                TaskState.CANCELLED -> "已取消"
                                else -> "已就绪 ${latestComparison.adoptedSnapshots.size}/${latestComparison.pageTargets.size}"
                            }
                            Text(
                                statusText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (latestComparison.state == TaskState.COMPLETED) palette.success else palette.textSecondary
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    if (latestComparison != null) {
                        Text(
                            text = latestComparison.question,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        val ans = latestComparison.finalAnswer
                        val detail = if (ans != null) {
                            val supported = ans.claims.count { it.judgment == ClaimJudgment.SUPPORTED }
                            val conflicts = ans.claims.count { it.judgment == ClaimJudgment.CONFLICT }
                            val restricted = ans.claims.count { it.judgment == ClaimJudgment.RESTRICTED }
                            "来源 ${latestComparison.pageTargets.size} 页 · 一致 $supported · 差异 $restricted · 冲突 $conflicts"
                        } else {
                            "来源 ${latestComparison.pageTargets.size} 页 · 已采入 ${latestComparison.adoptedSnapshots.size} 页"
                        }
                        Text(detail, fontSize = 12.sp, color = palette.textSecondary)
                    } else {
                        Text(
                            "勾选 2–4 个已打开标签页或补充粘贴外部 URL，自动抽取正文与表格进行跨页对照，支持原文锚定高亮、Markdown 导出与知识库归档。",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                            lineHeight = 18.5.sp
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    BrowserPrimaryButton(
                        label = "打开多标签查证工作台",
                        icon = BrowserIcons.Layers,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onCompare
                    )
                }

                if (recentComparisons.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("最近查证记录", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                        recentComparisons.take(4).forEach { hist ->
                            BrowserSurfaceCard(
                                cornerRadius = 13.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                onClick = {
                                    comparison.openResult(hist.taskId)
                                    onCompare()
                                }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        hist.question,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "${hist.pageTargets.size} 页 ›",
                                        fontSize = 11.5.sp,
                                        color = palette.accent
                                    )
                                }
                            }
                        }
                    }
                }

                if (allSavedTasks.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        allSavedTasks.take(4).forEach { bgTask ->
                            val selectedBg = bgTask.taskId == currentTask?.taskId
                            val bgChipShape = RoundedCornerShape(12.dp)
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(28.dp)
                                    .browserBounceClick(scaleDown = 0.94f, shape = bgChipShape) {
                                        onSelectTask(bgTask.taskId)
                                    }
                                    .background(if (selectedBg) palette.accentSoft else palette.subtleSurface, bgChipShape)
                                    .border(0.6.dp, if (selectedBg) palette.accent else palette.hairline, bgChipShape)
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text(
                                    bgTask.taskId.take(14),
                                    fontSize = 11.5.sp,
                                    color = if (selectedBg) palette.accent else palette.textSecondary
                                )
                            }
                        }
                    }
                }

                currentTask?.let { task ->
                    BrowserSurfaceCard {
                        Text("后台预读任务 ${task.taskId} · 状态：${task.state}", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = palette.accent)
                        Spacer(Modifier.height(4.dp))
                        Text("已就绪页面：${task.adoptedSnapshots.keys.joinToString().ifEmpty { "后台采集中…" }}", fontSize = 12.sp, color = palette.textSecondary)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BrowserPrimaryButton(
                                label = if (task.adoptedSnapshots.size < task.pageTargets.size) "仅用已就绪页回答" else "汇总生成核验结论",
                                enabled = !isModelRunning && task.adoptedSnapshots.isNotEmpty(),
                                onClick = {
                                    scope.launch {
                                        isModelRunning = true
                                        try {
                                            val precomputed = withContext(Dispatchers.IO) {
                                                runtime.aiClient.generateVerifiedAnswerBlocking(
                                                    task = task,
                                                    adopted = task.adoptedSnapshots,
                                                    missingPages = task.pageTargets.keys.filter { it !in task.adoptedSnapshots.keys },
                                                    targetUsed = task.requestedTarget
                                                )
                                            }
                                            runtime.localCoordinator.generateAndCommitAnswer(
                                                taskId = task.taskId,
                                                onlyAvailableEvidence = task.adoptedSnapshots.size < task.pageTargets.size
                                            ) { _, _, _ -> precomputed }
                                        } finally {
                                            isModelRunning = false
                                        }
                                    }
                                }
                            )
                            BrowserSecondaryButton(
                                label = "取消",
                                onClick = { runtime.agentEngine.cancelFromBrowserUi(task.taskId, runtime.localCoordinator) }
                            )
                        }

                        task.finalAnswer?.let { ans ->
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = palette.hairline)
                            Spacer(Modifier.height(10.dp))
                            Text(ans.markdownSummary, fontSize = 13.5.sp, lineHeight = 21.sp, color = palette.textPrimary)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ans.claims.flatMap { it.citations }.forEach { cit ->
                                    BrowserSecondaryButton(
                                        label = "核对原文 [${cit.pageId}]",
                                        icon = BrowserIcons.ExternalLink,
                                        height = 32.dp,
                                        onClick = {
                                            scope.launch {
                                                val res = runtime.agentEngine.showSource(task.taskId, cit.pageId, cit.snapshotId, cit.selector.quoteId)
                                                val targetUrl = task.pageTargets[cit.pageId].orEmpty()
                                                val t = runtime.tabPool.tabs.firstOrNull {
                                                    it.boundTaskId == task.taskId && it.boundPageId == cit.pageId
                                                } ?: runtime.tabPool.openOrReuseAgentTab(task.taskId, cit.pageId, targetUrl)
                                                if (res is ShowSourceResult.HighlightedInPage) {
                                                    runtime.tabPool.focusTabForHandoff(t.tabId, "✦ 引用原文核对 [${cit.pageId}]")
                                                    runtime.tabPool.highlightQuoteInTab(t, res.locate.matchedExact, res.locate.blockAnchor)
                                                    onDismiss()
                                                } else if (res is ShowSourceResult.HistoricalFallbackShown) {
                                                    BrowserFeedbackController.show("网页已更新，历史引文：「${res.fallback.savedQuote}」")
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            3 -> {
                MemoryAndVaultPanel(
                    runtime = runtime,
                    activeTab = activeTab,
                    onOpenUrl = { targetUrl ->
                        if (activeTab != null && activeTab.plane == TabPlane.HUMAN) {
                            runtime.tabPool.navigateTab(activeTab, targetUrl)
                        } else {
                            runtime.tabPool.openHumanTab(targetUrl, switchToTab = true)
                        }
                    },
                    onDismiss = onDismiss
                )
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

/**
 * 6. Zero-USB Real-Device Forensics & Fault Injection Lab Sheet
 */
@Composable
fun DiagnosticsAndFaultLabSheet(runtime: BrowserRuntimeHub) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    var subOrKeyInput by remember { mutableStateOf("") }
    var currentAiCfg by remember { mutableStateOf(runtime.aiClient.loadConfig()) }
    val exitRecords = remember { DeviceForensicsAndReporter.readHistoricalExitInfos(ctx, 5) }

    val faults = runtime.faultController
    var holdReceipt by remember { mutableStateOf(faults.holdStartReadReceipt) }
    var holdModel by remember { mutableStateOf(faults.holdModelAnswerCommit) }
    var offlineIpc by remember { mutableStateOf(faults.ipcChannelOffline) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("P1–P4 真机诊断与免 ADB 验收台", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
        BrowserSurfaceCard {
            Text("进程 PID：${DeviceForensicsAndReporter.currentProcessPid} · ${runtime.webViewProviderSummary}", fontSize = 12.sp, color = palette.textSecondary)
            Text("门禁状态：${runtime.proxyReadyStatus}", fontSize = 12.sp, color = palette.success)
            Text("节点优选：${runtime.router.describeSelection()}", fontSize = 12.sp, color = palette.accent)
            Text("模型配置：${currentAiCfg.provider} (${currentAiCfg.effectiveModel})", fontSize = 12.sp, color = palette.warning)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            BrowserPrimaryButton(
                label = "导出报告至青简",
                icon = BrowserIcons.Share,
                modifier = Modifier.weight(1f),
                onClick = { DeviceForensicsAndReporter.exportAndShareReport(ctx, runtime, targetQingJianDirectly = true) }
            )
            BrowserSecondaryButton(
                label = "分享报告 (微信)",
                modifier = Modifier.weight(1f),
                onClick = { DeviceForensicsAndReporter.exportAndShareReport(ctx, runtime, targetQingJianDirectly = false) }
            )
        }

        BrowserSecondaryButton(
            label = "从剪贴板一键导入订阅 / 节点 / API Key",
            icon = BrowserIcons.Copy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                    runCatching {
                        val msg = runtime.importSmartConfigPayload(clipText)
                        currentAiCfg = runtime.aiClient.loadConfig()
                        BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                    }.onFailure {
                        BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                    }
                }
            }
        )

        OutlinedTextField(
            value = subOrKeyInput,
            onValueChange = { subOrKeyInput = it },
            placeholder = { Text("粘贴订阅 URL / 节点 / AIza... / sk-...", fontSize = 13.sp) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (subOrKeyInput.isNotBlank()) {
            BrowserPrimaryButton(
                label = "确认导入配置",
                icon = BrowserIcons.Check,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        runCatching {
                            val msg = runtime.importSmartConfigPayload(subOrKeyInput)
                            currentAiCfg = runtime.aiClient.loadConfig()
                            subOrKeyInput = ""
                            BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                        }.onFailure {
                            BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                        }
                    }
                }
            )
        }

        HorizontalDivider(color = palette.hairline)
        Text("应用内自动更新源配置 (OTA)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        var repoInput by remember { mutableStateOf(runtime.otaManager.githubRepo) }
        var lanUrlInput by remember { mutableStateOf(runtime.otaManager.macLanManifestUrl) }
        OutlinedTextField(
            value = repoInput,
            onValueChange = { repoInput = it },
            label = { Text("GitHub Releases 仓库 (owner/repo)") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = lanUrlInput,
            onValueChange = { lanUrlInput = it },
            label = { Text("Mac 局域网开发源 (可选，如 http://192.168.x.x:18680)") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            BrowserSecondaryButton(
                label = "保存更新源",
                icon = BrowserIcons.Check,
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.otaManager.githubRepo = repoInput
                    runtime.otaManager.macLanManifestUrl = lanUrlInput
                    BrowserFeedbackController.show("已保存 OTA 更新源配置", BrowserToastKind.SUCCESS)
                }
            )
            BrowserPrimaryButton(
                label = "立即检查更新",
                icon = BrowserIcons.ArrowUpCircle,
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.otaManager.githubRepo = repoInput
                    runtime.otaManager.macLanManifestUrl = lanUrlInput
                    runtime.otaManager.checkForUpdates(manual = true)
                    BrowserFeedbackController.show("已触发双源更新检查", BrowserToastKind.INFO)
                }
            )
        }

        HorizontalDivider(color = palette.hairline)
        Text("历史进程退出记录 (ApplicationExitInfo)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        if (exitRecords.isEmpty()) {
            Text("暂无旧进程退出记录", fontSize = 12.sp, color = palette.textTertiary)
        } else {
            exitRecords.forEach { e ->
                Text("旧 PID ${e.pid} · ${e.reasonLabel} · ${e.timestampFormatted}", fontSize = 11.5.sp, color = palette.textSecondary)
            }
        }
        BrowserSecondaryButton(
            label = "落盘并模拟后台进程回收 (验证 P4 恢复)",
            contentColor = palette.danger,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch { DeviceForensicsAndReporter.flushAndSimulateProcessDeath(ctx as? Activity, runtime) }
            }
        )

        if (BuildConfig.ENABLE_FAULT_LAB) {
            HorizontalDivider(color = palette.hairline)
            Text("P4 竞态故障注入开关", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("暂扣 startRead 回执 (P4-3)", fontSize = 12.5.sp)
                Switch(checked = holdReceipt, onCheckedChange = { holdReceipt = it; faults.holdStartReadReceipt = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("暂扣模型回答入库提交 (P4-5)", fontSize = 12.5.sp)
                Switch(checked = holdModel, onCheckedChange = { holdModel = it; faults.holdModelAnswerCommit = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("模拟跨应用同步通道离线 (P4-6)", fontSize = 12.5.sp)
                Switch(checked = offlineIpc, onCheckedChange = { offlineIpc = it; faults.ipcChannelOffline = it })
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
