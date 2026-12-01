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
    var isModelRunning by remember { mutableStateOf(false) }
    var isCapturingCurrent by remember { mutableStateOf(false) }

    val aiCfg = remember { runtime.aiClient.loadConfig() }
    val allSavedTasks = runtime.localCoordinator.allTasksSnapshot().filter { it.selectedTabs.isEmpty() }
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
