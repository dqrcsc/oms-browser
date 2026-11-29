package com.oms.browser.ui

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.data.MemorySearchHit
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.vault.AmbientVaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val relatedHits = if (activeUrl.startsWith("http")) {
        runtime.vaultRelatedLookup.getCachedHitsForUrl(activeUrl)
    } else {
        emptyList()
    }
    val approvedItems = runtime.ambientVault.approvedHistoryItems
    val queuedCount = runtime.ambientVault.queuedForMacCount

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

        if (approvedItems.isEmpty() && runtime.curatedVaultNotes.isEmpty() && relatedHits.isEmpty()) {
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
