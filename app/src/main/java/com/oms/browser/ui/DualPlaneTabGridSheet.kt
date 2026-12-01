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
    val httpHumanTabs = pool.humanTabs.filter { !it.isIncognito && MacChromeHandoffManager.isValidHttpUrl(it.url) }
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectedPlane == TabPlane.HUMAN && list.size > 1) {
                BrowserCircleIconButton(
                    icon = BrowserIcons.Trash,
                    contentDescription = "清理全部并新建空白页",
                    size = 38.dp,
                    iconSize = 17.dp,
                    containerColor = palette.subtleSurface,
                    borderColor = palette.hairline,
                    onClick = {
                        list.map { it.tabId }.forEach { pool.closeTab(it) }
                        pool.openHumanTab("", switchToTab = true)
                        runtime.persistTabsState()
                        onDismiss()
                    }
                )
            }
            BrowserSecondaryButton(
                label = "+ 无痕标签",
                icon = BrowserIcons.Lock,
                modifier = Modifier.weight(1f),
                onClick = {
                    pool.openHumanTab("", switchToTab = true, isIncognito = true)
                    BrowserFeedbackController.show("已开启无痕标签（不记录历史与沉淀）", BrowserToastKind.INFO)
                    onDismiss()
                }
            )
            BrowserPrimaryButton(
                label = "新建标签页",
                icon = BrowserIcons.Plus,
                modifier = Modifier.weight(1f),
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
