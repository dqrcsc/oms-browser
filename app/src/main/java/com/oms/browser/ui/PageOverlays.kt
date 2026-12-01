package com.oms.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.TextQuoteLocator
import com.oms.browser.pdf.PdfDocumentEngine
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.proxy.RouteAction
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.TabPlane
import com.oms.browser.vault.AmbientVaultManager
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserFloatingToastHost
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTabCounterButton
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserThemeController
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.browserBounceClick
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SelectionFloatingActionBar(
    selectedLength: Int,
    onAskQingJian: () -> Unit,
    onSaveVault: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.barSurface)
            .border(0.6.dp, palette.accent.copy(alpha = 0.5f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        BrowserPrimaryButton(
            label = "问青简 ($selectedLength 字)",
            icon = BrowserIcons.Sparkles,
            height = 36.dp,
            onClick = onAskQingJian
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserSecondaryButton(label = "存知识库", height = 34.dp, onClick = onSaveVault)
            BrowserCircleIconButton(icon = BrowserIcons.Copy, contentDescription = "复制", size = 34.dp, iconSize = 16.dp, containerColor = palette.subtleSurface, onClick = onCopy)
            BrowserCircleIconButton(icon = BrowserIcons.Close, contentDescription = "关闭", size = 34.dp, iconSize = 16.dp, onClick = onDismiss)
        }
    }
}

@Composable
internal fun FindInPageBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit
) {
    val palette = BrowserTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.subtleSurface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(BrowserIcons.Search, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(color = palette.textPrimary, fontSize = 14.sp),
            cursorBrush = SolidColor(palette.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) Text("在网页中查找…", color = palette.textTertiary, fontSize = 14.sp)
                inner()
            }
        )
        BrowserCircleIconButton(icon = BrowserIcons.ArrowUp, contentDescription = "上一个", size = 30.dp, iconSize = 15.dp, onClick = onPrev)
        BrowserCircleIconButton(icon = BrowserIcons.ArrowDown, contentDescription = "下一个", size = 30.dp, iconSize = 15.dp, onClick = onNext)
        BrowserCircleIconButton(icon = BrowserIcons.Close, contentDescription = "关闭查找", size = 30.dp, iconSize = 15.dp, onClick = onClose)
    }
}

@Composable
internal fun ReaderModeViewport(
    snapshot: LReadSnapshot,
    bilingualActive: Boolean = false,
    bilingualTranslations: Map<String, String> = emptyMap(),
    onToggleBilingual: () -> Unit = {},
    onExitReader: () -> Unit
) {
    val palette = BrowserTheme.colors
    var fontScale by remember { mutableFloatStateOf(1.0f) }
    val tablesByAnchor = remember(snapshot) { snapshot.tables.associateBy { it.anchorId } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .padding(horizontal = 20.dp),
        contentPadding = PaddingValues(vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(BrowserIcons.BookOpen, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                    Text("素笺清爽阅读", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    BrowserSecondaryButton(
                        label = if (bilingualActive) "原文" else "双语",
                        icon = BrowserIcons.Translate,
                        contentColor = if (bilingualActive) palette.accent else palette.textPrimary,
                        height = 30.dp,
                        onClick = onToggleBilingual
                    )
                    BrowserSecondaryButton(label = "A-", height = 30.dp, onClick = { fontScale = (fontScale - 0.1f).coerceAtLeast(0.85f) })
                    BrowserSecondaryButton(label = "A+", height = 30.dp, onClick = { fontScale = (fontScale + 0.1f).coerceAtMost(1.4f) })
                    BrowserSecondaryButton(label = "退出阅读", height = 30.dp, onClick = onExitReader)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                snapshot.title,
                fontSize = (21 * fontScale).sp,
                lineHeight = (29 * fontScale).sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            if (snapshot.author.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(snapshot.author, fontSize = 12.5.sp, color = palette.textTertiary)
            }
            HorizontalDivider(modifier = Modifier.padding(top = 12.dp), color = palette.hairline)
        }
        items(snapshot.blocks, key = { it.anchorId }) { blk ->
            val tbl = tablesByAnchor[blk.anchorId]
            if (tbl != null) {
                BrowserSurfaceCard(containerColor = palette.subtleSurface) {
                    Column(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        if (tbl.caption.isNotBlank()) {
                            Text(tbl.caption, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = palette.textPrimary)
                            Spacer(Modifier.height(4.dp))
                        }
                        Text(tbl.toMarkdownTable(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = palette.textPrimary)
                    }
                }
            } else {
                val baseSp = when (blk.tag) {
                    "h1" -> 19.5f
                    "h2" -> 17.5f
                    "h3" -> 16f
                    else -> 15.5f
                } * fontScale
                val translated = if (bilingualActive) bilingualTranslations[blk.anchorId] else null
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = blk.plainText,
                        fontSize = baseSp.sp,
                        lineHeight = (baseSp * 1.68f).sp,
                        fontWeight = if (blk.tag.startsWith("h")) FontWeight.SemiBold else FontWeight.Normal,
                        fontFamily = if (blk.tag == "pre") FontFamily.Monospace else FontFamily.Default,
                        color = palette.textPrimary
                    )
                    if (!translated.isNullOrBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .height(18.dp)
                                    .padding(top = 3.dp)
                                    .background(Color(0xFF0F766E), RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = translated,
                                fontSize = (baseSp * 0.94f).sp,
                                lineHeight = (baseSp * 1.6f).sp,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RouteErrorStateView(
    runtime: BrowserRuntimeHub,
    tab: BrowserTabItem,
    onRetry: () -> Unit,
    onAddStrictProxyAndRetry: (String) -> Unit,
    onOpenProxyNodes: () -> Unit
) {
    val err = tab.loadError ?: return
    val palette = BrowserTheme.colors
    val hasNodes = runtime.proxyNodeCount > 0

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BrowserSurfaceCard(cornerRadius = 20.dp, contentPadding = PaddingValues(20.dp)) {
            if (err.routeAction == RouteAction.STRICT_PROXY) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(BrowserIcons.ShieldAlert, contentDescription = null, tint = palette.warning, modifier = Modifier.size(22.dp))
                    Text(
                        if (!hasNodes) "尚未配置代理节点" else "代理节点未能建立连接",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "目标域名 ${err.failedHost} 已启用严格防泄漏保护，不会静默回退本地直连。",
                    fontSize = 13.sp,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "连接阶段：${err.gatewayStage ?: "阻断"} · ${err.gatewayDetail.ifBlank { err.description }}",
                    fontSize = 12.sp,
                    color = palette.textTertiary
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrowserPrimaryButton(
                        label = if (!hasNodes) "前往导入代理节点" else "切换或测速节点",
                        icon = BrowserIcons.Zap,
                        onClick = onOpenProxyNodes
                    )
                    BrowserSecondaryButton(label = "重试本页", icon = BrowserIcons.Refresh, onClick = onRetry)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(BrowserIcons.Globe, contentDescription = null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Text("直连响应超时或连接重置", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                }
                Spacer(Modifier.height(8.dp))
                Text("${err.failedHost} (${err.description})", fontSize = 12.5.sp, color = palette.textSecondary)
                Spacer(Modifier.height(14.dp))
                BrowserPrimaryButton(
                    label = "将 ${err.failedHost} 加入强制代理并重试",
                    icon = BrowserIcons.ShieldCheck,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onAddStrictProxyAndRetry(err.failedHost) }
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrowserSecondaryButton(label = "仅重试直连", modifier = Modifier.weight(1f), onClick = onRetry)
                    BrowserSecondaryButton(label = "管理节点池", modifier = Modifier.weight(1f), onClick = onOpenProxyNodes)
                }
            }
        }
    }
}

@Composable
internal fun ContextMenuActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = BrowserTheme.colors.textPrimary,
    onClick: () -> Unit
) {
    BrowserSurfaceCard(
        cornerRadius = 14.dp,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        onClick = onClick
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}
