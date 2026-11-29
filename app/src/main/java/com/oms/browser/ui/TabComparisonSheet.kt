package com.oms.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.TaskState
import com.oms.browser.tabs.MobileTabComparison
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.browserBounceClick
import kotlinx.coroutines.launch

private data class PickedTab(val url: String, val documentId: String)

@Composable
internal fun TabComparisonSheet(
    runtime: BrowserRuntimeHub,
    chooseSources: Boolean,
    externalId: String? = null,
    dismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val pool = runtime.tabPool
    val comparison = runtime.tabComparison
    val task = comparison.task
    val historyTasks = comparison.historyTasks
    val scope = rememberCoroutineScope()

    val currentTaskBusy = task != null && comparison.isTaskBusy(task.taskId)
    var editing by remember {
        mutableStateOf(externalId != null || task == null || (chooseSources && !currentTaskBusy))
    }
    val grant = externalId?.let { runtime.externalVerification.grants[it] }
    var consentError by remember { mutableStateOf("") }
    var materials by remember { mutableStateOf(false) }
    val picked = remember { mutableStateMapOf<String, PickedTab>() }
    var extraUrlInput by remember { mutableStateOf("") }
    var question by remember { mutableStateOf(task?.question ?: "这些页面的要求有哪些一致和不同？") }
    var cloud by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf("") }

    val config = remember(editing, task?.taskId) { runtime.aiClient.loadConfig() }
    val destination = "${Uri.parse(config.effectiveBaseUrl).host} · ${config.effectiveModel}"
    val progressBadge = MobileTabComparison.formatProgressBadge(task, currentTaskBusy)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // SuJian Header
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .background(palette.accentSoft, RoundedCornerShape(10.dp))
                ) {
                    Icon(
                        imageVector = BrowserIcons.Layers,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "多标签查证",
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = when {
                            grant != null -> "桌面 Agent 授权请求 · 本地确认来源"
                            progressBadge != null -> "正在采集与对照 ($progressBadge) · 可关闭继续浏览"
                            else -> "多页结构化对照 · 原文锚定 · 冲突可查"
                        },
                        fontSize = 11.5.sp,
                        color = if (progressBadge != null) palette.accent else palette.textSecondary,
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
                onClick = dismiss
            )
        }

        // Horizontal history switcher chips when viewing results
        if (!editing && externalId == null && historyTasks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                historyTasks.take(8).forEach { hist ->
                    val isCurrent = hist.taskId == task?.taskId
                    val isHistBusy = comparison.isTaskBusy(hist.taskId)
                    val dotColor = when {
                        isHistBusy -> palette.accent
                        hist.state == TaskState.COMPLETED -> palette.success
                        hist.state == TaskState.CANCELLED -> palette.textTertiary
                        else -> palette.warning
                    }
                    val chipShape = RoundedCornerShape(15.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .height(30.dp)
                            .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
                                comparison.openResult(hist.taskId)
                                history = ""
                            }
                            .background(if (isCurrent) palette.accentSoft else palette.subtleSurface, chipShape)
                            .border(
                                width = if (isCurrent) 0.9.dp else 0.5.dp,
                                color = if (isCurrent) palette.accent else palette.hairline,
                                shape = chipShape
                            )
                            .padding(horizontal = 10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(dotColor, CircleShape)
                        )
                        Text(
                            text = hist.question.take(14).ifBlank { hist.taskId.take(10) },
                            fontSize = 11.5.sp,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isCurrent) palette.accent else palette.textSecondary,
                            maxLines = 1
                        )
                    }
                }
                val newChipShape = RoundedCornerShape(15.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .height(30.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = newChipShape) {
                            picked.clear()
                            editing = true
                            history = ""
                        }
                        .background(palette.subtleSurface, newChipShape)
                        .border(0.5.dp, palette.hairline, newChipShape)
                        .padding(horizontal = 10.dp)
                ) {
                    Icon(BrowserIcons.Plus, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(12.dp))
                    Text("新查证", fontSize = 11.5.sp, color = palette.textSecondary, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (editing && externalId != null && (grant == null || runtime.externalVerification.phase(grant) != "AWAITING_SELECTION")) {
            BrowserSurfaceCard(
                containerColor = palette.subtleSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("这次共享请求已结束", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.textSecondary)
            }
        } else if (editing) {
            if (grant != null) {
                BrowserSurfaceCard(
                    containerColor = palette.accentSoft,
                    borderColor = palette.accent.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(BrowserIcons.Desktop, contentDescription = null, tint = palette.accent, modifier = Modifier.size(15.dp))
                        Text(
                            "${grant.optString("peerName", "Mac")} 的桌面 Agent · ${grant.getString("question")}",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "允许配对的 Mac 收到所选页的比较结果和原文引句，有效期 30 分钟。",
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(materials, role = Role.Checkbox) { materials = it }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = materials, onCheckedChange = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "同时允许检索所选页的表格、正文和链接",
                            fontSize = 12.5.sp,
                            color = palette.textPrimary
                        )
                    }
                }
            }

            // Open tabs checkbox list (front and center)
            Text(
                text = "选择 2–4 个已打开的页面",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textSecondary
            )

            val eligibleTabs = pool.humanTabs.filter { Uri.parse(it.url).scheme in setOf("http", "https") }
            if (eligibleTabs.isEmpty()) {
                BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "当前没有已打开的网页标签。可以先打开 2–4 个网页，或在下方粘贴外部链接加入对比。",
                        fontSize = 12.5.sp,
                        color = palette.textSecondary
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    eligibleTabs.forEach { tab ->
                        val selected = picked.containsKey(tab.tabId)
                        val rowShape = RoundedCornerShape(14.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(
                                    value = selected,
                                    enabled = selected || picked.size < 4,
                                    role = Role.Checkbox,
                                    onValueChange = { enabled ->
                                        if (enabled) picked[tab.tabId] = PickedTab(tab.url, tab.documentId)
                                        else picked.remove(tab.tabId)
                                    }
                                )
                                .background(if (selected) palette.accentSoft else palette.cardSurface, rowShape)
                                .border(
                                    width = if (selected) 0.9.dp else 0.6.dp,
                                    color = if (selected) palette.accent.copy(alpha = 0.7f) else palette.hairline,
                                    shape = rowShape
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = selected,
                                onCheckedChange = null,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tab.title.ifBlank { tab.url },
                                    fontSize = 13.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = palette.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = tab.url,
                                    fontSize = 11.sp,
                                    color = palette.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (tab.webView == null) {
                                    Text(
                                        text = "休眠标签 · 查证时将自动唤醒",
                                        fontSize = 10.5.sp,
                                        color = palette.accent
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Optional extra external URL input row (phone-initiated comparisons)
            if (grant == null) {
                BrowserSurfaceCard(
                    cornerRadius = 14.dp,
                    containerColor = palette.subtleSurface,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "补充粘贴外部 URL（可选）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = extraUrlInput,
                            onValueChange = { extraUrlInput = it },
                            placeholder = { Text("https://…", fontSize = 12.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                        BrowserSecondaryButton(
                            label = "加入",
                            icon = BrowserIcons.Plus,
                            height = 38.dp,
                            enabled = extraUrlInput.isNotBlank() && picked.size < 4,
                            onClick = {
                                val raw = extraUrlInput.trim()
                                if (!MacChromeHandoffManager.isValidHttpUrl(raw)) {
                                    BrowserFeedbackController.show("仅支持 http:// 或 https:// 链接", BrowserToastKind.WARNING)
                                } else {
                                    val opened = pool.openHumanTab(raw, switchToTab = false)
                                    picked[opened.tabId] = PickedTab(opened.url, opened.documentId)
                                    extraUrlInput = ""
                                    BrowserFeedbackController.show("已在后台打开并加入对比来源", BrowserToastKind.SUCCESS)
                                }
                            }
                        )
                    }
                }

                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    label = { Text("比较什么？") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (config.isLiveModelConfigured) {
                    val cloudRowShape = RoundedCornerShape(14.dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = cloud, role = Role.Checkbox, onValueChange = { cloud = it })
                            .background(if (cloud) palette.accentSoft else palette.cardSurface, cloudRowShape)
                            .border(0.6.dp, if (cloud) palette.accent.copy(alpha = 0.5f) else palette.hairline, cloudRowShape)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Checkbox(checked = cloud, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "允许将所选页的正文和表格发送到 $destination",
                            fontSize = 12.5.sp,
                            color = palette.textPrimary
                        )
                    }
                }
            }

            if (grant?.optString("target") == "CLOUD_PROVIDER") {
                Text(
                    "将所选页正文和表格发送到 $destination 生成比较",
                    fontSize = 12.sp,
                    color = palette.textSecondary
                )
            } else if (!cloud) {
                Text(
                    "本机按表格字段对照；未调用模型。",
                    fontSize = 12.sp,
                    color = palette.textTertiary
                )
            }

            val selectedTabs = pool.humanTabs.filter { picked[it.tabId] == PickedTab(it.url, it.documentId) }
            if (selectedTabs.size != picked.size) {
                Text("所选页面已变化，请重新勾选。", fontSize = 12.sp, color = palette.warning)
            }

            val canStart = (externalId == null || !comparison.isTaskBusy(externalId)) &&
                selectedTabs.size == picked.size &&
                picked.size in 2..4 &&
                question.isNotBlank()

            BrowserPrimaryButton(
                label = if (grant == null) "开始查证（${picked.size} 页）" else "授权并查证（${picked.size} 页）",
                icon = BrowserIcons.Sparkles,
                enabled = canStart,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val started = if (externalId != null) {
                        runtime.externalVerification.approve(externalId, selectedTabs, materials, config)
                    } else {
                        comparison.start(selectedTabs, question.trim(), if (cloud) config else null)
                    }
                    if (started) {
                        editing = false
                        history = ""
                        consentError = ""
                    } else if (externalId != null) {
                        consentError = "未能授权，请检查页面或模型配置后重新打开请求。"
                    }
                }
            )
        } else if (task != null) {
            val useCloud = task.requestedTarget == ProcessingTarget.CLOUD_PROVIDER

            // Task Summary Card
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val (stateLabel, stateFg, stateBg) = when {
                        task.state == TaskState.CANCELLED -> Triple("已取消", palette.danger, palette.dangerSoft)
                        task.state == TaskState.COMPLETED -> Triple("已完成", palette.success, palette.successSoft)
                        currentTaskBusy -> Triple(
                            progressBadge?.let { "查证中 $it" } ?: "查证中",
                            palette.accent,
                            palette.accentSoft
                        )
                        else -> Triple("待补齐页面", palette.warning, palette.warningSoft)
                    }
                    StatusPill(label = stateLabel, textColor = stateFg, backgroundColor = stateBg)
                    Text(
                        text = if (useCloud) "云端对照" else "本机对照",
                        fontSize = 11.5.sp,
                        color = palette.textTertiary,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = task.question,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    lineHeight = 22.sp
                )
                if (currentTaskBusy && task.state != TaskState.CANCELLED) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent
                        )
                        Text(
                            "正在查证，可关闭面板继续阅读",
                            fontSize = 12.sp,
                            color = palette.accent
                        )
                    }
                }
            }

            // Source Status Cards
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("来源页面状态", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
                task.pageTargets.forEach { (page, url) ->
                    val snap = task.adoptedSnapshots[page]
                    val reason = comparison.missingReason(task.taskId, page)
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        containerColor = if (snap != null) palette.cardSurface else palette.warningSoft,
                        borderColor = if (snap != null) palette.hairline else palette.warning.copy(alpha = 0.45f),
                        contentPadding = PaddingValues(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "$page · ${snap?.title ?: url}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            StatusPill(
                                label = if (snap != null) "已读" else "未就绪",
                                textColor = if (snap != null) palette.success else palette.warning,
                                backgroundColor = if (snap != null) palette.successSoft else palette.warning.copy(alpha = 0.18f)
                            )
                        }
                        if (snap == null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = reason ?: "未就绪",
                                fontSize = 12.sp,
                                color = palette.textSecondary
                            )
                            if (task.state !in setOf(TaskState.CANCELLED, TaskState.COMPLETED)) {
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    BrowserSecondaryButton(
                                        label = "去打开 / 登录",
                                        icon = BrowserIcons.ExternalLink,
                                        height = 33.dp,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            if (comparison.focusMissingPageForUser(task.taskId, page)) {
                                                dismiss()
                                            } else {
                                                BrowserFeedbackController.show("原标签页已关闭", BrowserToastKind.WARNING)
                                            }
                                        }
                                    )
                                    BrowserPrimaryButton(
                                        label = "续读此页",
                                        icon = BrowserIcons.Refresh,
                                        height = 33.dp,
                                        enabled = !currentTaskBusy,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            comparison.resumeSinglePage(
                                                taskId = task.taskId,
                                                pageId = page,
                                                cloud = if (useCloud) config else null
                                            )
                                        }
                                    )
                                }
                            }
                        }
                        if (!snap?.completenessNote.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "采集范围有限：${snap?.completenessNote}",
                                fontSize = 11.5.sp,
                                color = palette.textTertiary
                            )
                        }
                    }
                }
            }

            if (task.state !in setOf(TaskState.CANCELLED, TaskState.COMPLETED)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!currentTaskBusy && task.adoptedSnapshots.isNotEmpty()) {
                        if (useCloud) {
                            Text("继续将已就绪材料发送到 $destination", fontSize = 12.sp, color = palette.textSecondary)
                        }
                        BrowserPrimaryButton(
                            label = if (task.modelInvocationCount > 0) "重新生成（上次结果未确认）" else "仅用已就绪页面生成",
                            icon = BrowserIcons.Sparkles,
                            enabled = !useCloud || config.isLiveModelConfigured,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { comparison.answerAvailable(if (useCloud) config else null) }
                        )
                    }
                    BrowserSecondaryButton(
                        label = "取消查证",
                        contentColor = palette.danger,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { comparison.cancelTask(task.taskId, "USER_CANCELLED") }
                    )
                }
            }

            // Completed Answer & Structured Claims
            task.finalAnswer?.let { answer ->
                BrowserSurfaceCard(
                    cornerRadius = 16.dp,
                    containerColor = palette.cardSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = answer.markdownSummary,
                        fontSize = 13.5.sp,
                        lineHeight = 20.5.sp,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BrowserSecondaryButton(
                            label = "复制 Markdown",
                            icon = BrowserIcons.Copy,
                            height = 35.dp,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val md = MobileTabComparison.exportTaskAsMarkdown(task)
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("comparison_markdown", md))
                                BrowserFeedbackController.show("已复制 Markdown 对照表", BrowserToastKind.SUCCESS)
                            }
                        )
                        BrowserPrimaryButton(
                            label = "存入知识库",
                            icon = BrowserIcons.Layers,
                            height = 35.dp,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val md = MobileTabComparison.exportTaskAsMarkdown(task)
                                val firstUrl = task.pageTargets.values.firstOrNull().orEmpty()
                                runtime.saveNoteToVault(
                                    title = "多标签查证：${task.question.take(40)}",
                                    url = firstUrl,
                                    markdown = md,
                                    handoffToQingJianApp = true
                                )
                                BrowserFeedbackController.show("已将查证对照表存入知识库", BrowserToastKind.SUCCESS)
                            }
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    answer.claims.forEach { claim ->
                        val (judgment, fg, bg) = when (claim.judgment) {
                            ClaimJudgment.SUPPORTED -> Triple("一致", palette.success, palette.successSoft)
                            ClaimJudgment.CONFLICT -> Triple("冲突", palette.danger, palette.dangerSoft)
                            ClaimJudgment.RESTRICTED -> Triple("取值或适用条件不同", palette.warning, palette.warningSoft)
                            ClaimJudgment.UNVERIFIED -> Triple("待核实", palette.textTertiary, palette.subtleSurface)
                        }
                        BrowserSurfaceCard(
                            cornerRadius = 15.dp,
                            contentPadding = PaddingValues(13.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = claim.statement,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                StatusPill(label = judgment, textColor = fg, backgroundColor = bg)
                            }
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
                            Spacer(Modifier.height(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                task.pageTargets.keys.forEach { page ->
                                    val cit = claim.citations.singleOrNull { it.pageId == page }
                                    if (cit == null) {
                                        Text(
                                            text = "$page · 未找到可核对的依据",
                                            fontSize = 12.5.sp,
                                            color = palette.textTertiary
                                        )
                                    } else {
                                        val citShape = RoundedCornerShape(11.dp)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .browserBounceClick(scaleDown = 0.97f, shape = citShape) {
                                                    scope.launch {
                                                        val fallback = comparison.reveal(task, cit)
                                                        if (fallback == null) dismiss() else history = fallback
                                                    }
                                                }
                                                .background(palette.subtleSurface, citShape)
                                                .border(0.5.dp, palette.hairline, citShape)
                                                .padding(horizontal = 11.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = "$page · ${cit.selector.exact}\u3000查看原文",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = palette.accent,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Icon(
                                                imageVector = BrowserIcons.ExternalLink,
                                                contentDescription = null,
                                                tint = palette.accent,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!currentTaskBusy && externalId == null) {
                BrowserSecondaryButton(
                    label = "重新选择材料",
                    icon = BrowserIcons.Refresh,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        picked.clear()
                        task.selectedTabs.values.forEach { source ->
                            pool.humanTabs.find { it.tabId == source.tabId && it.documentId == source.documentId }?.let {
                                picked[it.tabId] = PickedTab(it.url, it.documentId)
                            }
                        }
                        editing = true
                        history = ""
                    }
                )
            }
        }

        if (consentError.isNotEmpty()) {
            Text(consentError, fontSize = 12.5.sp, color = palette.danger)
        }
        if (comparison.message.isNotEmpty()) {
            Text(comparison.message, fontSize = 12.5.sp, color = palette.warning)
        }
        Spacer(Modifier.height(8.dp))
    }

    if (history.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { history = "" },
            containerColor = palette.sheetSurface,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("当前页面无法定位", fontWeight = FontWeight.SemiBold) },
            text = { Text(history, fontSize = 13.sp, lineHeight = 20.sp) },
            confirmButton = {
                TextButton(onClick = { history = "" }) {
                    Text("返回比较", color = palette.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun StatusPill(
    label: String,
    textColor: Color,
    backgroundColor: Color
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .background(backgroundColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1
        )
    }
}
