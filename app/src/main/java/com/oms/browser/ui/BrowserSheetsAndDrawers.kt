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
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.protocol.ShowSourceResult
import com.oms.browser.protocol.TaskScenario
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
        mutableIntStateOf(if (nodeViews.isEmpty() && initialTab == 0) 1 else initialTab)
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
    val voiceState by runtime.voiceController.state.collectAsState()
    val aiCfg = remember { runtime.aiClient.loadConfig() }

    fun startVoiceListening() {
        val preferRawWav = aiCfg.provider == AiProviderKind.GEMINI && aiCfg.apiKey.isNotBlank()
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
                        activeTab?.let { scope.launch { runtime.tabPool.toggleReaderMode(it) } }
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

/**
 * 3. Modern 2-Column Browser Tab Card Grid (`我的标签` vs `✦ 青简协作`)
 */
@Composable
fun DualPlaneTabGridSheet(
    runtime: BrowserRuntimeHub,
    onCompare: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val scope = rememberCoroutineScope()
    var selectedPlane by remember {
        mutableStateOf(if (pool.agentAttentionCount > 0) TabPlane.AGENT else TabPlane.HUMAN)
    }
    val list = if (selectedPlane == TabPlane.HUMAN) pool.humanTabs else pool.agentTabs
    val httpHumanTabs = pool.humanTabs.filter { MacChromeHandoffManager.isValidHttpUrl(it.url) }
    var batchSendingToMac by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BrowserSlidingSegmentedBar(
            items = listOf(
                BrowserSegmentItem(TabPlane.HUMAN, "我的标签 (${pool.humanTabs.size})"),
                BrowserSegmentItem(
                    TabPlane.AGENT,
                    "✦ 青简协作 (${pool.agentTabs.size})",
                    dotColor = if (pool.agentAttentionCount > 0) palette.warning else null
                )
            ),
            selected = selectedPlane,
            onSelect = { selectedPlane = it },
            modifier = Modifier.fillMaxWidth()
        )

        if (selectedPlane == TabPlane.HUMAN) {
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
                        label = if (batchSendingToMac) "推送中…" else "推送全部到 Mac",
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
        if (list.isEmpty()) {
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (selectedPlane == TabPlane.HUMAN) "当前没有打开的浏览标签"
                    else "青简后台静默查证网页时，协作标签会独立收纳于此，绝不打断或污染你的日常标签。",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().heightIn(max = 390.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(list, key = { it.tabId }) { tab ->
                    val isActive = pool.activeTabId == tab.tabId
                    val host = runCatching { Uri.parse(tab.url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
                    val monogram = (host.firstOrNull() ?: tab.title.firstOrNull() ?: '新').uppercaseChar()

                    BrowserSurfaceCard(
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
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .background(palette.subtleSurface, CircleShape)
                                ) {
                                    Text(monogram.toString(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = palette.accent)
                                }
                                Text(
                                    host.ifBlank { "起始页" },
                                    fontSize = 11.sp,
                                    color = palette.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (tab.plane == TabPlane.HUMAN && MacChromeHandoffManager.isValidHttpUrl(tab.url)) {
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
                                            runtime.persistTabsState()
                                        }
                                ) {
                                    Icon(BrowserIcons.Close, contentDescription = "关闭标签", tint = palette.textTertiary, modifier = Modifier.size(13.dp))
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectedPlane == TabPlane.HUMAN && list.size > 1) {
                BrowserSecondaryButton(
                    label = "新建空白页并清理",
                    icon = BrowserIcons.Trash,
                    onClick = {
                        list.map { it.tabId }.forEach { pool.closeTab(it) }
                        pool.openHumanTab("", switchToTab = true)
                        runtime.persistTabsState()
                        onDismiss()
                    }
                )
            } else {
                Spacer(Modifier.width(4.dp))
            }
            BrowserPrimaryButton(
                label = "新建标签页",
                icon = BrowserIcons.Plus,
                onClick = {
                    pool.openHumanTab("", switchToTab = true)
                    runtime.persistTabsState()
                    onDismiss()
                }
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * 4. Bookmarks & History Sheet
 */
@Composable
fun BookmarksAndHistorySheet(
    runtime: BrowserRuntimeHub,
    onNavigate: (String) -> Unit
) {
    val palette = BrowserTheme.colors
    var tab by remember { mutableIntStateOf(0) }
    val items = if (tab == 0) runtime.bookmarks.map { it.title to it.url } else runtime.history.map { it.title to it.url }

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

        if (items.isEmpty()) {
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (tab == 0) "暂无收藏的书签" else "暂无历史浏览记录",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
            }
        } else {
            items.take(40).forEach { (title, url) ->
                BrowserSurfaceCard(
                    cornerRadius = 14.dp,
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                    onClick = { onNavigate(url) }
                ) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                    Spacer(Modifier.height(2.dp))
                    Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.5.sp, color = palette.textTertiary)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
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
    var modeTab by remember {
        mutableIntStateOf(
            when {
                !initialQuestion.isNullOrBlank() || autoStartOnOpen || !activeTab?.selectedText.isNullOrBlank() -> 1
                pendingReviewList.isNotEmpty() -> 0
                comparison.busy || focusedTaskId != null -> 2
                else -> 0
            }
        )
    }
    var targetChoice by remember { mutableStateOf(ProcessingTarget.ON_DEVICE) }
    var questionInput by remember(initialQuestion) {
        mutableStateOf(initialQuestion?.takeIf { it.isNotBlank() } ?: "提炼核心论点、关键数据及未说明的前置限制")
    }
    var qaResponseText by remember { mutableStateOf("") }
    var isModelRunning by remember { mutableStateOf(false) }
    var isCapturingCurrent by remember { mutableStateOf(false) }

    val aiCfg = remember { runtime.aiClient.loadConfig() }
    val allSavedTasks = runtime.localCoordinator.allTasksSnapshot().filter { it.selectedTabs.isEmpty() }
    val currentTask = focusedTaskId?.let { runtime.localCoordinator.getTask(it) } ?: allSavedTasks.firstOrNull()

    suspend fun runSinglePageOrSelectionQa() {
        if (activeTab == null || isModelRunning) return
        isModelRunning = true
        try {
            val snapId = "snap_qa_${System.currentTimeMillis()}"
            val snap = if (activeTab.selectedText.isNotBlank()) {
                LReadSnapshot(
                    snapshotId = snapId,
                    canonicalUrl = activeTab.url,
                    title = activeTab.title,
                    completeness = ContentCompleteness.SELECTION_ONLY,
                    blocks = listOf(PageBlock("sel_1", "blockquote", activeTab.selectedText))
                )
            } else {
                runtime.tabPool.captureLReadSnapshotFromTab(activeTab, snapId)
            }
            if (snap != null) {
                runtime.persistSnapshotFile(snap)
                val host = runCatching { Uri.parse(activeTab.url).host.orEmpty() }.getOrDefault("local")
                val tid = "QA_${System.currentTimeMillis()}"
                runtime.localCoordinator.startSelectionOrPageQA(
                    taskId = tid,
                    scenario = if (activeTab.selectedText.isNotBlank()) TaskScenario.SELECTION_QA else TaskScenario.PAGE_QA,
                    question = questionInput,
                    snapshot = snap,
                    scopePolicy = ScopePolicy(
                        allowedHosts = setOf(host),
                        allowedProcessingTargets = setOf(targetChoice)
                    ),
                    requestedTarget = targetChoice
                )
                val taskRec = runtime.localCoordinator.getTask(tid)
                if (taskRec != null) {
                    val verified = withContext(Dispatchers.IO) {
                        runtime.aiClient.generateVerifiedAnswerBlocking(
                            task = taskRec,
                            adopted = linkedMapOf("P1" to snap),
                            missingPages = emptyList(),
                            targetUsed = targetChoice
                        )
                    }
                    runtime.localCoordinator.generateAndCommitAnswer(tid, onlyAvailableEvidence = false) { _, _, _ -> verified }
                    qaResponseText = verified.markdownSummary
                }
            }
        } catch (err: Throwable) {
            qaResponseText = "模型调用异常：${err.message ?: "请检查代理节点或 API Key"}"
        } finally {
            isModelRunning = false
        }
    }

    LaunchedEffect(autoStartOnOpen, initialQuestion) {
        if (autoStartOnOpen && activeTab != null) {
            modeTab = 1
            runSinglePageOrSelectionQa()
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
                BrowserSegmentItem(3, "已存 (${runtime.curatedVaultNotes.size})")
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
                                            BrowserFeedbackController.show(
                                                if (delivered) "✓ 已经青简通道自动沉淀至个人知识库"
                                                else "已归档至本机知识库记录（未检测到手机端青简 App）",
                                                BrowserToastKind.SUCCESS
                                            )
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
                BrowserSlidingSegmentedBar(
                    items = listOf(
                        BrowserSegmentItem(ProcessingTarget.ON_DEVICE, "内置代理直连"),
                        BrowserSegmentItem(ProcessingTarget.MAC_OMSD, "Mac 重脑协同"),
                        BrowserSegmentItem(ProcessingTarget.CLOUD_PROVIDER, "云端 API")
                    ),
                    selected = targetChoice,
                    onSelect = { targetChoice = it },
                    modifier = Modifier.fillMaxWidth(),
                    height = 32.dp
                )
                Spacer(Modifier.height(6.dp))
                if (!activeTab?.selectedText.isNullOrBlank()) {
                    BrowserSurfaceCard(containerColor = palette.accentSoft, borderColor = palette.accent.copy(alpha = 0.45f)) {
                        Text(
                            "选中原文：「${activeTab?.selectedText?.take(140)}」",
                            fontSize = 12.5.sp,
                            color = palette.textPrimary
                        )
                    }
                }
                OutlinedTextField(
                    value = questionInput,
                    onValueChange = { questionInput = it },
                    placeholder = { Text("输入你想让青简核验或提炼的问题…", fontSize = 13.sp) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (isModelRunning) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = palette.accent)
                        Text("正在提取块锚点并生成带引用结论…", fontSize = 12.sp, color = palette.accent)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    BrowserPrimaryButton(
                        label = "提取并提问",
                        icon = BrowserIcons.Sparkles,
                        enabled = !isModelRunning && activeTab != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            scope.launch { runSinglePageOrSelectionQa() }
                        }
                    )
                    if (qaResponseText.isNotBlank() && activeTab != null) {
                        BrowserSecondaryButton(
                            label = "存知识库",
                            icon = BrowserIcons.Layers,
                            onClick = {
                                runtime.saveNoteToVault(activeTab.title, activeTab.url, qaResponseText, handoffToQingJianApp = true)
                                BrowserFeedbackController.show("已归档并同步青简知识库", BrowserToastKind.SUCCESS)
                            }
                        )
                    }
                }
                    if (qaResponseText.isNotBlank()) {
                        BrowserSurfaceCard {
                            Text(qaResponseText, fontSize = 13.5.sp, lineHeight = 21.sp, color = palette.textPrimary)
                        }
                    }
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
                if (runtime.curatedVaultNotes.isEmpty()) {
                    BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Text("暂无已归档笔记，选中网页段落即可一键沉淀至知识库。", fontSize = 13.sp, color = palette.textSecondary)
                    }
                } else {
                    runtime.curatedVaultNotes.forEach { n ->
                        BrowserSurfaceCard {
                            Text(n.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = palette.textPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text(n.summaryMarkdown.take(200), fontSize = 12.5.sp, color = palette.textSecondary)
                        }
                    }
                }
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
