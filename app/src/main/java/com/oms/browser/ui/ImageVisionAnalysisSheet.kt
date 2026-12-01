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

internal data class VisionModePreset(
    val label: String,
    val prompt: String
)

internal val VISION_MODE_PRESETS = listOf(
    VisionModePreset(
        label = "核心解图",
        prompt = "请用简洁清晰的中文 Markdown 解读这张图片的核心内容、关键结构或主要结论；若图中存在数值、坐标轴或对比表，请同时提炼要点。"
    ),
    VisionModePreset(
        label = "提取表格数据",
        prompt = "请精确提取图中所有图表、坐标轴、对比指标或表格里的数值与图例，还原为标准 Markdown 表格（注明单位），并补充 2~3 条关键数据趋势结论。"
    ),
    VisionModePreset(
        label = "翻译图中文字",
        prompt = "请按版面或模块顺序列出图中文字，并准确翻译为自然流畅的简体中文，保留专业术语与专有名词原文对照。"
    )
)

@Composable
internal fun ImageVisionAnalysisSheetContent(
    runtime: BrowserRuntimeHub,
    imageUrl: String,
    pageTitle: String,
    pageUrl: String,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()

    var selectedModeIndex by remember(imageUrl) { mutableIntStateOf(0) }
    var customPrompt by remember(imageUrl) { mutableStateOf("") }
    var cachedImage by remember(imageUrl) { mutableStateOf<Pair<ByteArray, String>?>(null) }
    var isLoading by remember(imageUrl) { mutableStateOf(false) }
    var loadingStatus by remember(imageUrl) { mutableStateOf("") }
    var resultMarkdown by remember(imageUrl) { mutableStateOf("") }
    var errorMessage by remember(imageUrl) { mutableStateOf<String?>(null) }
    var activeSignal by remember(imageUrl) { mutableStateOf<CancellationSignal?>(null) }

    DisposableEffect(imageUrl) {
        onDispose {
            activeSignal?.cancel()
            activeSignal = null
        }
    }

    fun startAnalysis(promptText: String, modeIndex: Int) {
        activeSignal?.cancel()
        val signal = CancellationSignal()
        activeSignal = signal
        selectedModeIndex = modeIndex
        isLoading = true
        errorMessage = null

        scope.launch {
            try {
                val (imgBytes, mimeType) = cachedImage ?: run {
                    loadingStatus = "正在按站代理抓取并压缩图片…"
                    val fetched = runtime.tabPool.fetchAndCompressImageForVision(imageUrl)
                    signal.throwIfCanceled()
                    cachedImage = fetched
                    fetched
                }
                loadingStatus = "✦ 青简正在解读图像与图表数据…"
                val analysis = withContext(Dispatchers.IO) {
                    runtime.aiClient.analyzeImageBlocking(
                        imageBytes = imgBytes,
                        mimeType = mimeType,
                        prompt = promptText,
                        pageTitle = pageTitle,
                        pageUrl = pageUrl,
                        signal = signal
                    )
                }
                signal.throwIfCanceled()
                resultMarkdown = analysis.ifBlank { "模型未返回可显示的解读内容，请尝试调整提示词后重试。" }
            } catch (_: OperationCanceledException) {
                BrowserFeedbackController.show("已停止图像分析", BrowserToastKind.INFO)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                errorMessage = err.message ?: "图像分析失败，请检查代理节点或模型密钥"
            } finally {
                if (activeSignal === signal) {
                    activeSignal = null
                    isLoading = false
                    loadingStatus = ""
                }
            }
        }
    }

    LaunchedEffect(imageUrl) {
        startAnalysis(VISION_MODE_PRESETS[0].prompt, 0)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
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
                    imageVector = BrowserIcons.Sparkles,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "青简解图 · 多模态视觉分析",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    val metaLabel = cachedImage?.let { (bytes, mime) ->
                        "已安全压缩 · ${mime.removePrefix("image/").uppercase()} · ${(bytes.size / 1024).coerceAtLeast(1)} KB"
                    } ?: imageUrl.take(72)
                    Text(
                        text = metaLabel,
                        fontSize = 11.5.sp,
                        color = palette.textTertiary,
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
                onClick = {
                    activeSignal?.cancel()
                    onDismiss()
                }
            )
        }

        // Quick Mode Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VISION_MODE_PRESETS.forEachIndexed { idx, preset ->
                val selected = selectedModeIndex == idx && customPrompt.isBlank()
                val chipShape = RoundedCornerShape(16.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .height(34.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = chipShape) {
                            customPrompt = ""
                            startAnalysis(preset.prompt, idx)
                        }
                        .background(
                            if (selected) palette.accentSoft else palette.subtleSurface,
                            chipShape
                        )
                        .border(
                            width = 0.8.dp,
                            color = if (selected) palette.accent else palette.hairline,
                            shape = chipShape
                        )
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = preset.label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) palette.accent else palette.textPrimary
                    )
                }
            }
        }

        // Custom Follow-Up Prompt Input + Re-analyze Button
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customPrompt,
                onValueChange = { customPrompt = it },
                placeholder = {
                    Text(
                        text = "自定义追问（如：提取横纵轴数值并对比最高与最低项）…",
                        fontSize = 13.sp,
                        color = palette.textTertiary
                    )
                },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                BrowserPrimaryButton(
                    label = "重新分析",
                    icon = BrowserIcons.Refresh,
                    enabled = !isLoading,
                    height = 36.dp,
                    onClick = {
                        val effectivePrompt = customPrompt.trim()
                            .ifBlank { VISION_MODE_PRESETS[selectedModeIndex].prompt }
                        startAnalysis(effectivePrompt, selectedModeIndex)
                    }
                )
            }
        }

        // Loading Indicator with Stop Action
        if (isLoading) {
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.accentSoft,
                borderColor = palette.accent.copy(alpha = 0.4f),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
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
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent
                        )
                        Text(
                            text = loadingStatus.ifBlank { "正在分析图片…" },
                            fontSize = 13.sp,
                            color = palette.textPrimary
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    BrowserSecondaryButton(
                        label = "停止",
                        contentColor = palette.danger,
                        height = 32.dp,
                        onClick = { activeSignal?.cancel() }
                    )
                }
            }
        }

        // Error Card
        errorMessage?.let { errText ->
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.warningSoft,
                borderColor = palette.warning.copy(alpha = 0.5f),
                contentPadding = PaddingValues(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = errText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = palette.textPrimary
                    )
                    if (!runtime.aiClient.loadConfig().isLiveModelConfigured) {
                        BrowserPrimaryButton(
                            label = "前往设置配置 Key",
                            icon = BrowserIcons.Settings,
                            height = 34.dp,
                            onClick = onOpenSettings
                        )
                    }
                }
            }
        }

        // Rendered Markdown Result + Copy / Save to Vault Actions
        if (resultMarkdown.isNotBlank()) {
            BrowserSurfaceCard(
                cornerRadius = 16.dp,
                containerColor = palette.cardSurface,
                borderColor = palette.hairline,
                contentPadding = PaddingValues(14.dp)
            ) {
                MarkdownAndCitationsView(
                    markdown = resultMarkdown,
                    onClickBlockAnchor = {}
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BrowserSecondaryButton(
                    label = "复制结论",
                    icon = BrowserIcons.Copy,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("vision_analysis", resultMarkdown))
                        BrowserFeedbackController.show("已复制解图结论", BrowserToastKind.SUCCESS)
                    }
                )
                BrowserPrimaryButton(
                    label = "存入知识库",
                    icon = BrowserIcons.Bookmark,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val modeLabel = VISION_MODE_PRESETS.getOrNull(selectedModeIndex)?.label ?: "解图"
                        val noteMd = buildString {
                            appendLine("## 图像解读（$modeLabel）")
                            appendLine()
                            if (imageUrl.startsWith("http", ignoreCase = true)) {
                                appendLine("图片链接：$imageUrl")
                                appendLine()
                            }
                            appendLine(resultMarkdown)
                        }.trim()
                        runtime.saveNoteToVault(
                            title = "解图 · ${pageTitle.ifBlank { "网页图片" }}",
                            url = pageUrl.ifBlank { imageUrl },
                            markdown = noteMd,
                            handoffToQingJianApp = false
                        )
                        BrowserFeedbackController.show("已将解图结论存入知识库", BrowserToastKind.SUCCESS)
                    }
                )
            }
        }

        Spacer(Modifier.height(10.dp))
    }
}
