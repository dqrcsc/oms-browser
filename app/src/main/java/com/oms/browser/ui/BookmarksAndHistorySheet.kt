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
                    onClick = {
                        runtime.clearHistory()
                        BrowserFeedbackController.show("已清空浏览历史记录", BrowserToastKind.INFO)
                    }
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
        Spacer(Modifier.height(12.dp))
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
