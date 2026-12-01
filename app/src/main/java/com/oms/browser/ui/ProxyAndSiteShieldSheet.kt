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
                                    // App scope: closing the sheet below would cancel the sheet's own scope.
                                    tab?.let { runtime.scope.launch { runtime.tabPool.toggleReaderMode(it) } }
                                    onDismiss()
                                }
                            )
                            BrowserSecondaryButton(
                                label = "展开折叠元素",
                                icon = BrowserIcons.Layers,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    tab?.let { runtime.scope.launch { runtime.tabPool.restoreHiddenElementsOnTab(it) } }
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
                                runtime.tabPool.clearSiteDataForHost(host)
                                BrowserFeedbackController.show("已清除 $host 的 Cookie 与站点缓存", BrowserToastKind.SUCCESS)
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
