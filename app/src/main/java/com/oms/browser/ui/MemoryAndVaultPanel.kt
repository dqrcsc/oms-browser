package com.oms.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.data.MemorySearchHit
import com.oms.browser.data.SavedSnapshotSummary
import com.oms.browser.page.SnapshotDiffReport
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.vault.AmbientVaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SuJian Memory & Vault Panel (`✦` Tab 3: `记忆与已存`):
 * 1. Live SQLite FTS5 search over browser history, bookmarks, ambient captures, and curated notes;
 * 2. Passive Mac Vault related-notes cards for the active reading tab (zero popups);
 * 3. Approved ambient items with real Mac Vault delivery receipts (`DEPOSITED` / `QUEUED_FOR_MAC`)
 *    plus 1-tap silent sync flush;
 * 4. Local curated notes archive.
 */
@Composable
fun MemoryAndVaultPanel(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()

    var searchQuery by remember { mutableStateOf("") }
    var searchHits by remember { mutableStateOf<List<MemorySearchHit>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var isFlushingVault by remember { mutableStateOf(false) }

    LaunchedEffect(searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            searchHits = emptyList()
            isSearching = false
            return@LaunchedEffect
        }
        isSearching = true
        delay(160L)
        searchHits = withContext(Dispatchers.IO) {
            runCatching { runtime.db.searchMemoryFts(q, limit = 25) }.getOrDefault(emptyList())
        }
        isSearching = false
    }

    val activeUrl = activeTab?.url.orEmpty()
    val canCaptureActiveTab = activeTab != null && (
        activeUrl.startsWith("http://") ||
            activeUrl.startsWith("https://") ||
            activeTab.pdfState != null
        )
    val relatedHits = if (activeUrl.startsWith("http")) {
        runtime.vaultRelatedLookup.getCachedHitsForUrl(activeUrl)
    } else {
        emptyList()
    }
    val approvedItems = runtime.ambientVault.approvedHistoryItems
    val queuedCount = runtime.ambientVault.queuedForMacCount
    val savedBaselines = runtime.snapshotMonitor.baselines
    val latestDiff = runtime.snapshotMonitor.latestDiff

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Live FTS5 Local Memory Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text("搜历史、书签、已采正文与笔记…", fontSize = 13.sp, color = palette.textTertiary)
            },
            leadingIcon = {
                Icon(
                    BrowserIcons.Search,
                    contentDescription = "搜索记忆",
                    tint = palette.accent,
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    BrowserCircleIconButton(
                        icon = BrowserIcons.Close,
                        contentDescription = "清空搜索",
                        size = 28.dp,
                        iconSize = 14.dp,
                        containerColor = palette.subtleSurface,
                        onClick = { searchQuery = "" }
                    )
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        if (searchQuery.trim().isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (isSearching) "正在全文检索本地记忆…" else "检索命中 (${searchHits.size})",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary
                )
            }
            if (!isSearching && searchHits.isEmpty()) {
                BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "未在历史、书签、已采正文或笔记中检索到「${searchQuery.trim()}」。",
                        fontSize = 12.5.sp,
                        color = palette.textSecondary
                    )
                }
            } else {
                searchHits.forEach { hit ->
                    val typeLabel = when (hit.docType) {
                        "bookmark" -> "书签"
                        "history" -> "历史"
                        "ambient" -> "已采正文"
                        "vault_note" -> "精选笔记"
                        else -> hit.docType
                    }
                    val canOpen = hit.url.startsWith("http://") || hit.url.startsWith("https://")
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                        onClick = if (canOpen) {
                            {
                                onOpenUrl(hit.url)
                                onDismiss()
                            }
                        } else null
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.accentSoft)
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = typeLabel,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.accent
                                )
                            }
                            if (canOpen) {
                                val host = runCatching {
                                    Uri.parse(hit.url).host?.removePrefix("www.").orEmpty()
                                }.getOrDefault("")
                                if (host.isNotEmpty()) {
                                    Text(
                                        text = host,
                                        fontSize = 11.sp,
                                        color = palette.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = hit.title.ifBlank { hit.url },
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (hit.snippet.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = hit.snippet,
                                fontSize = 12.sp,
                                lineHeight = 17.5.sp,
                                color = palette.textSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            return@Column
        }

        // 2. Passive Mac Vault Related Notes (zero popups; surfaced gently when current tab matches Vault)
        if (relatedHits.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Vault 相关记忆 (${relatedHits.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.accent
                    )
                    Text(
                        text = "关联当前页面",
                        fontSize = 11.sp,
                        color = palette.textTertiary
                    )
                }
                relatedHits.forEach { rel ->
                    val kindLabel = when (rel.kind.lowercase()) {
                        "input" -> "输入原料"
                        "idea" -> "想法种子"
                        else -> "知识笔记"
                    }
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        containerColor = palette.accentSoft.copy(alpha = 0.45f),
                        borderColor = palette.accent.copy(alpha = 0.35f),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = kindLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent
                            )
                            Text(
                                text = rel.relativePath,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = palette.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = rel.title,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (rel.excerpt.isNotBlank()) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = rel.excerpt,
                                fontSize = 12.sp,
                                lineHeight = 17.5.sp,
                                color = palette.textSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = palette.hairline)
        }

        // 2b. Snapshot Revisit Diff Monitoring Section
        SnapshotMonitorSection(
            runtime = runtime,
            activeTab = activeTab,
            canCaptureActiveTab = canCaptureActiveTab,
            baselines = savedBaselines,
            latestDiff = latestDiff,
            onOpenUrl = onOpenUrl,
            onDismiss = onDismiss
        )
        HorizontalDivider(color = palette.hairline)

        // 3. Approved Ambient Items & Silent Mac Vault Delivery Receipts
        if (approvedItems.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "知识库落盘回执 (${approvedItems.size})",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textSecondary
                    )
                    if (queuedCount > 0) {
                        BrowserSecondaryButton(
                            label = if (isFlushingVault) "同步中…" else "立即同步 ($queuedCount)",
                            icon = BrowserIcons.Refresh,
                            height = 30.dp,
                            contentColor = palette.warning,
                            enabled = !isFlushingVault,
                            onClick = {
                                isFlushingVault = true
                                scope.launch {
                                    val flushed = runtime.ambientVault.flushPendingVaultDeposits()
                                    isFlushingVault = false
                                    if (flushed > 0) {
                                        BrowserFeedbackController.show(
                                            "✓ 已静默落盘 $flushed 条内容到 Mac Vault",
                                            BrowserToastKind.SUCCESS
                                        )
                                    } else {
                                        BrowserFeedbackController.show(
                                            "Mac 仍处于离线状态，重连后会自动静默入库",
                                            BrowserToastKind.INFO
                                        )
                                    }
                                }
                            }
                        )
                    }
                }

                approvedItems.take(20).forEach { item ->
                    val canOpen = item.canonicalUrl.startsWith("http://") || item.canonicalUrl.startsWith("https://")
                    val isDeposited = item.deliveryState == AmbientVaultManager.DELIVERY_DEPOSITED
                    val isQueued = item.deliveryState == AmbientVaultManager.DELIVERY_QUEUED_FOR_MAC
                    BrowserSurfaceCard(
                        cornerRadius = 14.dp,
                        contentPadding = PaddingValues(12.dp),
                        onClick = if (canOpen) {
                            {
                                onOpenUrl(item.canonicalUrl)
                                onDismiss()
                            }
                        } else null
                    ) {
                        Text(
                            text = "${item.sourceKind.badge} · ${item.title}",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        when {
                            isDeposited && item.depositedPaths.isNotEmpty() -> {
                                val primaryPath = item.depositedPaths.first()
                                val extraSuffix = if (item.depositedPaths.size > 1) {
                                    " (+${item.depositedPaths.size - 1})"
                                } else ""
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.successSoft)
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "✓ 已落盘 Mac Vault: $primaryPath$extraSuffix",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = palette.success,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            isQueued -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.warningSoft)
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "⏳ 等待 Mac 重连静默入库",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.warning
                                    )
                                }
                            }
                            item.deliveryState == AmbientVaultManager.DELIVERY_SHARE_FALLBACK -> {
                                Text(
                                    text = "↗ 已通过青简 App 分享通道投递",
                                    fontSize = 11.sp,
                                    color = palette.accent
                                )
                            }
                            else -> {
                                Text(
                                    text = "已记录于本机知识库",
                                    fontSize = 11.sp,
                                    color = palette.textTertiary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Local Curated Notes
        if (runtime.curatedVaultNotes.isNotEmpty()) {
            if (approvedItems.isNotEmpty()) {
                HorizontalDivider(color = palette.hairline)
            }
            Text(
                text = "本机摘录与归档笔记 (${runtime.curatedVaultNotes.size})",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textSecondary
            )
            runtime.curatedVaultNotes.take(30).forEach { n ->
                val canOpen = n.url.startsWith("http://") || n.url.startsWith("https://")
                BrowserSurfaceCard(
                    cornerRadius = 14.dp,
                    contentPadding = PaddingValues(12.dp),
                    onClick = if (canOpen) {
                        {
                            onOpenUrl(n.url)
                            onDismiss()
                        }
                    } else null
                ) {
                    Text(
                        text = n.title,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp,
                        color = palette.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (n.summaryMarkdown.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = n.summaryMarkdown.take(200),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = palette.textSecondary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (approvedItems.isEmpty() && runtime.curatedVaultNotes.isEmpty() && relatedHits.isEmpty() && savedBaselines.isEmpty()) {
            BrowserSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "暂无已归档记忆。可在上方直接检索浏览历史与书签，或在「待审」过审入库后查看 Mac Vault 静默落盘回执。",
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = palette.textSecondary
                )
            }
        }
    }
}

@Composable
private fun SnapshotMonitorSection(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
    canCaptureActiveTab: Boolean,
    baselines: List<SavedSnapshotSummary>,
    latestDiff: SnapshotDiffReport?,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val isWorking = runtime.snapshotMonitor.isWorking

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "网页快照变更监控 (Diff)",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textSecondary
            )
            if (baselines.isNotEmpty()) {
                Text(
                    text = "${baselines.size} 个基线",
                    fontSize = 11.sp,
                    color = palette.textTertiary
                )
            }
        }

        if (canCaptureActiveTab && activeTab != null) {
            BrowserPrimaryButton(
                label = if (isWorking) "正在提取结构化快照…" else "+ 保存当前页为基线快照",
                icon = BrowserIcons.Plus,
                enabled = !isWorking,
                containerColor = palette.accent,
                contentColor = palette.onAccent,
                height = 38.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        val saved = runtime.snapshotMonitor.captureAndSaveCurrentTab(activeTab)
                        if (saved != null) {
                            BrowserFeedbackController.show(
                                "✓ 已保存基线快照：${saved.title.take(24)}",
                                BrowserToastKind.SUCCESS
                            )
                        } else {
                            BrowserFeedbackController.show(
                                "当前页暂未提取到可对比的结构化正文或表格",
                                BrowserToastKind.WARNING
                            )
                        }
                    }
                }
            )
        }

        if (latestDiff != null) {
            SnapshotDiffResultCard(
                diff = latestDiff,
                onCopyDiff = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("snapshot_diff", latestDiff.toMarkdownSummary()))
                    BrowserFeedbackController.show("✓ 已复制结构化 Diff 报告", BrowserToastKind.SUCCESS)
                },
                onSaveToVault = {
                    runtime.saveNoteToVault(
                        title = "变更对比：${latestDiff.baselineTitle.ifBlank { latestDiff.url }}",
                        url = latestDiff.url,
                        markdown = latestDiff.toMarkdownSummary(),
                        handoffToQingJianApp = false
                    )
                    BrowserFeedbackController.show("✓ Diff 报告已存入本机知识库", BrowserToastKind.SUCCESS)
                },
                onClose = { runtime.snapshotMonitor.clearLatestDiff() }
            )
        }

        if (baselines.isEmpty()) {
            BrowserSurfaceCard(
                cornerRadius = 14.dp,
                contentPadding = PaddingValues(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "保存价格页、公告或论文基线快照后，重访时可一键对比正文增删与表格数值变动。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = palette.textSecondary
                )
            }
        } else {
            baselines.take(20).forEach { baseline ->
                val host = runCatching {
                    Uri.parse(baseline.canonicalUrl).host?.removePrefix("www.").orEmpty()
                }.getOrDefault("")
                val timeLabel = remember(baseline.capturedAtMs) {
                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(baseline.capturedAtMs))
                }
                val canOpen = baseline.canonicalUrl.startsWith("http://") || baseline.canonicalUrl.startsWith("https://")
                BrowserSurfaceCard(
                    cornerRadius = 14.dp,
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = baseline.title.ifBlank { baseline.canonicalUrl },
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = timeLabel,
                            fontSize = 11.sp,
                            color = palette.textTertiary,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = buildString {
                            if (host.isNotEmpty()) append("$host · ")
                            append("${baseline.blockCount} 段 · ${baseline.tableCount} 表格")
                        },
                        fontSize = 11.5.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (canOpen) {
                            BrowserSecondaryButton(
                                label = "打开",
                                icon = BrowserIcons.ExternalLink,
                                height = 30.dp,
                                onClick = {
                                    onOpenUrl(baseline.canonicalUrl)
                                    onDismiss()
                                }
                            )
                        }
                        BrowserSecondaryButton(
                            label = "对比当前页",
                            icon = BrowserIcons.Layers,
                            height = 30.dp,
                            contentColor = palette.accent,
                            enabled = canCaptureActiveTab && activeTab != null && !isWorking,
                            onClick = {
                                val targetTab = activeTab ?: return@BrowserSecondaryButton
                                scope.launch {
                                    val report = runtime.snapshotMonitor.diffBaselineAgainstTab(
                                        baselineId = baseline.snapshotId,
                                        tab = targetTab
                                    )
                                    if (report == null) {
                                        BrowserFeedbackController.show(
                                            "无法提取当前页快照，请确认页面已加载完成",
                                            BrowserToastKind.WARNING
                                        )
                                    } else if (!report.hasChanges) {
                                        BrowserFeedbackController.show(
                                            "✓ 对比完成：未检测到内容变动",
                                            BrowserToastKind.SUCCESS
                                        )
                                    } else {
                                        BrowserFeedbackController.show(
                                            "检测到 +${report.addedBlocks.size} / -${report.removedBlocks.size} 段、${report.changedTableCells.size} 处表格变动",
                                            BrowserToastKind.INFO
                                        )
                                    }
                                }
                            }
                        )
                        BrowserSecondaryButton(
                            label = "删除",
                            icon = BrowserIcons.Trash,
                            height = 30.dp,
                            contentColor = palette.danger,
                            onClick = {
                                runtime.snapshotMonitor.deleteBaseline(baseline.snapshotId)
                                BrowserFeedbackController.show("已删除基线快照", BrowserToastKind.INFO)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotDiffResultCard(
    diff: SnapshotDiffReport,
    onCopyDiff: () -> Unit,
    onSaveToVault: () -> Unit,
    onClose: () -> Unit
) {
    val palette = BrowserTheme.colors
    BrowserSurfaceCard(
        cornerRadius = 14.dp,
        containerColor = palette.subtleSurface,
        borderColor = palette.strongBorder,
        contentPadding = PaddingValues(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "对比结果 · ${diff.baselineTitle.ifBlank { diff.url }}",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            BrowserCircleIconButton(
                icon = BrowserIcons.Close,
                contentDescription = "关闭对比结果",
                size = 26.dp,
                iconSize = 14.dp,
                containerColor = palette.cardSurface,
                onClick = onClose
            )
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DiffSemanticChip(
                label = "新增 ${diff.addedBlocks.size}",
                textColor = palette.success,
                bgColor = palette.successSoft
            )
            DiffSemanticChip(
                label = "删除 ${diff.removedBlocks.size}",
                textColor = palette.danger,
                bgColor = palette.dangerSoft
            )
            DiffSemanticChip(
                label = "表格数值变动 ${diff.changedTableCells.size}",
                textColor = palette.warning,
                bgColor = palette.warningSoft
            )
        }

        Spacer(Modifier.height(8.dp))

        if (!diff.hasChanges) {
            Text(
                text = "✓ 当前页面与基线快照一致，未检测到正文或表格数值变动。",
                fontSize = 12.sp,
                lineHeight = 17.5.sp,
                color = palette.success
            )
        } else {
            if (diff.changedTableCells.isNotEmpty()) {
                diff.changedTableCells.take(5).forEach { cell ->
                    Text(
                        text = "• [${cell.tableLabel}] ${cell.rowLabel} · ${cell.columnHeader}: ${cell.beforeValue.ifEmpty { "—" }} → ${cell.afterValue.ifEmpty { "—" }}",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = palette.warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (diff.changedTableCells.size > 5) {
                    Text(
                        text = "…其余 ${diff.changedTableCells.size - 5} 处表格变动已包含在完整报告中",
                        fontSize = 11.sp,
                        color = palette.textTertiary
                    )
                }
            }
            if (diff.addedBlocks.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                diff.addedBlocks.take(3).forEach { added ->
                    Text(
                        text = "+ $added",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = palette.success,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (diff.removedBlocks.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                diff.removedBlocks.take(3).forEach { removed ->
                    Text(
                        text = "- $removed",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = palette.danger,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BrowserSecondaryButton(
                label = "复制 Diff",
                icon = BrowserIcons.Copy,
                height = 32.dp,
                onClick = onCopyDiff
            )
            BrowserSecondaryButton(
                label = "存入知识库",
                icon = BrowserIcons.Bookmark,
                height = 32.dp,
                contentColor = palette.accent,
                onClick = onSaveToVault
            )
        }
    }
}

@Composable
private fun DiffSemanticChip(
    label: String,
    textColor: Color,
    bgColor: Color
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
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
