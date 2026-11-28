package com.oms.browser.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.BuildConfig
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.ai.ModelConnectivityResult
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.ota.BrowserOtaUiState
import com.oms.browser.ui.theme.BrowserCircleIconButton
import com.oms.browser.ui.theme.BrowserFeedbackController
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSegmentItem
import com.oms.browser.ui.theme.BrowserSlidingSegmentedBar
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import com.oms.browser.ui.theme.BrowserToastKind
import com.oms.browser.ui.theme.browserBounceClick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-Class Settings & AI Configuration Hub (`⚙️ 浏览器设置与 AI 模型中心`)
 */
@Composable
fun BrowserSettingsSheet(
    runtime: BrowserRuntimeHub,
    onRequestSetDefaultBrowser: () -> Unit,
    onOpenProxyHub: () -> Unit,
    onOpenDiagnosticsLab: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()

    var savedCfg by remember { mutableStateOf(runtime.aiClient.loadConfig()) }
    var selectedProvider by remember {
        mutableStateOf(
            if (savedCfg.provider == AiProviderKind.OFFLINE_FIXTURE) AiProviderKind.GEMINI else savedCfg.provider
        )
    }
    var apiKeyInput by remember { mutableStateOf(savedCfg.apiKey) }
    var showPlainKey by remember { mutableStateOf(false) }
    var modelInput by remember(selectedProvider) {
        mutableStateOf(
            if (savedCfg.provider == selectedProvider && savedCfg.modelName.isNotBlank()) {
                savedCfg.modelName
            } else if (selectedProvider == AiProviderKind.GEMINI) {
                "gemini-2.5-flash"
            } else {
                "deepseek-chat"
            }
        )
    }
    var baseUrlInput by remember(selectedProvider) {
        mutableStateOf(
            if (savedCfg.provider == selectedProvider) savedCfg.baseUrl else ""
        )
    }
    var isTestingModel by remember { mutableStateOf(false) }
    var connectivityResult by remember { mutableStateOf<ModelConnectivityResult?>(null) }

    val geminiPresets = listOf(
        "gemini-2.5-flash" to "Flash 极速推荐",
        "gemini-2.5-pro" to "Pro 深度推理",
        "gemini-2.5-flash-lite" to "Lite 轻量低耗"
    )
    val openAiPresets = listOf(
        Triple("deepseek-chat", "https://api.deepseek.com/v1", "DeepSeek V3"),
        Triple("gpt-4o-mini", "https://api.openai.com/v1", "GPT-4o mini"),
        Triple("gpt-4.1-mini", "https://api.openai.com/v1", "GPT-4.1 mini")
    )

    fun buildCandidateConfig(): AiEndpointConfig {
        return AiEndpointConfig(
            provider = selectedProvider,
            apiKey = apiKeyInput.trim(),
            baseUrl = baseUrlInput.trim(),
            modelName = modelInput.trim()
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(BrowserIcons.Settings, contentDescription = null, tint = palette.accent, modifier = Modifier.size(21.dp))
                Column {
                    Text("浏览器设置与 AI 中心", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                    Text(
                        if (savedCfg.isLiveModelConfigured) {
                            "当前模型：${savedCfg.effectiveModel} (${savedCfg.maskedKeySummary})"
                        } else {
                            "尚未配置模型 Key · 配置后开启语音直搜与无感伴读"
                        },
                        fontSize = 11.5.sp,
                        color = if (savedCfg.isLiveModelConfigured) palette.success else palette.warning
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

        // One-Tap Smart Clipboard Sync Card
        BrowserSurfaceCard(
            cornerRadius = 15.dp,
            containerColor = palette.accentSoft,
            borderColor = palette.accent.copy(alpha = 0.45f),
            contentPadding = PaddingValues(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("跨端一键免手打导入", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                    Text(
                        "复制 AIza... 密钥、代理订阅链接或通过 Mac oms clip set 推送后点右侧即可自动识别保存",
                        fontSize = 11.5.sp,
                        color = palette.textSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                BrowserPrimaryButton(
                    label = "剪贴板导入",
                    icon = BrowserIcons.Copy,
                    height = 34.dp,
                    onClick = {
                        scope.launch {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                            runCatching {
                                val msg = runtime.importSmartConfigPayload(clipText)
                                val reloaded = runtime.aiClient.loadConfig()
                                savedCfg = reloaded
                                if (reloaded.isLiveModelConfigured) {
                                    selectedProvider = reloaded.provider
                                    apiKeyInput = reloaded.apiKey
                                    modelInput = reloaded.effectiveModel
                                    baseUrlInput = reloaded.baseUrl
                                }
                                BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                            }.onFailure {
                                BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                            }
                        }
                    }
                )
            }
        }

        // Section 1: Google Gemini & LLM Endpoint Configuration
        Text("1. Google Gemini 与大模型配置", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        BrowserSurfaceCard(contentPadding = PaddingValues(13.dp)) {
            BrowserSlidingSegmentedBar(
                items = listOf(
                    BrowserSegmentItem(AiProviderKind.GEMINI, "Google Gemini"),
                    BrowserSegmentItem(AiProviderKind.OPENAI_COMPAT, "OpenAI / DeepSeek"),
                    BrowserSegmentItem(AiProviderKind.OFFLINE_FIXTURE, "仅离线规则")
                ),
                selected = selectedProvider,
                onSelect = { selectedProvider = it },
                modifier = Modifier.fillMaxWidth(),
                height = 34.dp
            )

            if (selectedProvider != AiProviderKind.OFFLINE_FIXTURE) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = {
                        Text(
                            if (selectedProvider == AiProviderKind.GEMINI) "Google Gemini API Key (AIza...)"
                            else "API Key (sk-...)"
                        )
                    },
                    placeholder = {
                        Text(
                            if (selectedProvider == AiProviderKind.GEMINI) "粘贴 Google AI Studio 密钥 (硬件加密存储)"
                            else "粘贴接口密钥",
                            fontSize = 12.5.sp
                        )
                    },
                    visualTransformation = if (showPlainKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { showPlainKey = !showPlainKey }) {
                                Icon(
                                    BrowserIcons.Eye,
                                    contentDescription = "显示或隐藏密钥",
                                    tint = if (showPlainKey) palette.accent else palette.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            TextButton(onClick = {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
                                if (pasted.isNotEmpty()) apiKeyInput = pasted
                            }) {
                                Text("粘贴", fontSize = 12.sp, color = palette.accent)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))
                Text("快速选择模型：", fontSize = 11.5.sp, color = palette.textSecondary)
                Spacer(Modifier.height(5.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (selectedProvider == AiProviderKind.GEMINI) {
                        geminiPresets.forEach { (id, desc) ->
                            val active = modelInput.trim() == id
                            PresetChip(label = "$desc ($id)", active = active) {
                                modelInput = id
                            }
                        }
                    } else {
                        openAiPresets.forEach { (id, url, label) ->
                            val active = modelInput.trim() == id
                            PresetChip(label = label, active = active) {
                                modelInput = id
                                baseUrlInput = url
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    label = { Text("模型名称 (可手动填写新模型)") },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = baseUrlInput,
                    onValueChange = { baseUrlInput = it },
                    label = {
                        Text(
                            if (selectedProvider == AiProviderKind.GEMINI) "自定义接口地址 (留空默认走官方 Google API + 内置代理)"
                            else "接口 Base URL (如 https://api.deepseek.com/v1)"
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Text(
                    "离线模式下不调用云端大模型，检索走本地规则路由，伴读仅输出原文段落摘录。",
                    fontSize = 12.sp,
                    color = palette.textSecondary
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserPrimaryButton(
                    label = "加密保存配置",
                    icon = BrowserIcons.Check,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val next = buildCandidateConfig()
                        runtime.aiClient.saveConfig(next)
                        savedCfg = runtime.aiClient.loadConfig()
                        BrowserFeedbackController.show(
                            if (savedCfg.isLiveModelConfigured) "已保存 ${savedCfg.effectiveModel} 密钥配置"
                            else "已切换为离线规则模式",
                            BrowserToastKind.SUCCESS
                        )
                    }
                )
                if (selectedProvider != AiProviderKind.OFFLINE_FIXTURE) {
                    BrowserSecondaryButton(
                        label = if (isTestingModel) "测速中…" else "测试连通性",
                        icon = BrowserIcons.Zap,
                        enabled = !isTestingModel && apiKeyInput.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val cand = buildCandidateConfig()
                            runtime.aiClient.saveConfig(cand)
                            savedCfg = runtime.aiClient.loadConfig()
                            scope.launch {
                                isTestingModel = true
                                connectivityResult = null
                                val res = withContext(Dispatchers.IO) {
                                    runtime.aiClient.testModelConnectivityBlocking(cand)
                                }
                                connectivityResult = res
                                isTestingModel = false
                            }
                        }
                    )
                }
            }

            if (isTestingModel) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = palette.accent)
                    Text("正在通过内置分流网关探测模型响应…", fontSize = 12.sp, color = palette.accent)
                }
            }
            connectivityResult?.let { res ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = res.message,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (res.ok) palette.success else palette.warning
                )
                if (!res.ok && runtime.proxyNodeCount == 0 && selectedProvider == AiProviderKind.GEMINI) {
                    Spacer(Modifier.height(6.dp))
                    BrowserSecondaryButton(
                        label = "当前尚未导入代理节点 · 去导入订阅",
                        icon = BrowserIcons.ShieldAlert,
                        height = 32.dp,
                        onClick = {
                            onDismiss()
                            onOpenProxyHub()
                        }
                    )
                }
            }
        }

        // Section 2: Ambient Article / Paper / Video Capture & Vault Curation Policy
        Text("2. 无感伴读与个人知识库沉淀", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        BrowserSurfaceCard(contentPadding = PaddingValues(13.dp)) {
            SettingToggleRow(
                title = "阅读文章与论文时自动无感预采",
                subtitle = "有效停留达标后静默抓正文进「✦ 待审箱」，全程零弹窗打扰",
                checked = runtime.settings.ambientCaptureEnabled,
                onCheckedChange = { runtime.settings.updateAmbientCaptureEnabled(it) }
            )
            if (runtime.settings.ambientCaptureEnabled) {
                Spacer(Modifier.height(8.dp))
                Text("文章阅读停留触发时长：", fontSize = 12.sp, color = palette.textSecondary)
                Spacer(Modifier.height(6.dp))
                BrowserSlidingSegmentedBar(
                    items = listOf(
                        BrowserSegmentItem(15, "15 秒（灵敏）"),
                        BrowserSegmentItem(25, "25 秒（推荐）"),
                        BrowserSegmentItem(45, "45 秒（深读）")
                    ),
                    selected = runtime.settings.ambientDwellSeconds,
                    onSelect = { runtime.settings.updateAmbientDwellSeconds(it) },
                    modifier = Modifier.fillMaxWidth(),
                    height = 32.dp
                )
                Spacer(Modifier.height(10.dp))
                SettingToggleRow(
                    title = "观看视频自动捕获时间戳与字幕",
                    subtitle = "支持 YouTube 内嵌 CC 字幕自动提取及 Bilibili / 网页视频观看锚点",
                    checked = runtime.settings.ambientVideoCaptureEnabled,
                    onCheckedChange = { runtime.settings.updateAmbientVideoCaptureEnabled(it) }
                )
                Spacer(Modifier.height(10.dp))
                SettingToggleRow(
                    title = "后台自动用 AI 预提炼 3 条干货摘要",
                    subtitle = "开启后打开待审箱即可直接审阅要点并一键过审写入 Mac Vault",
                    checked = runtime.settings.ambientAiPreDigestEnabled,
                    onCheckedChange = { runtime.settings.updateAmbientAiPreDigestEnabled(it) }
                )
            }
        }

        // Section 3: Search, Shield, Default Browser & OTA Self-Update
        Text("3. 浏览偏好、默认浏览器与版本更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        BrowserSurfaceCard(contentPadding = PaddingValues(13.dp)) {
            Text("地址栏默认检索模式：", fontSize = 12.sp, color = palette.textSecondary)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                listOf(
                    SearchEngineTarget.AUTO_AI,
                    SearchEngineTarget.GOOGLE,
                    SearchEngineTarget.ARXIV,
                    SearchEngineTarget.BING
                ).forEach { eng ->
                    PresetChip(
                        label = eng.shortLabel,
                        active = runtime.settings.defaultSearchEngine == eng
                    ) {
                        runtime.settings.updateDefaultSearchEngine(eng)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            SettingToggleRow(
                title = "保守广告净化与防网页强跳 App",
                subtitle = "拦截已知广告脚本与未经点击授权的第三方 App 唤起",
                checked = runtime.settings.adBlockEnabled,
                onCheckedChange = { runtime.settings.updateAdBlockEnabled(it) }
            )

            Spacer(Modifier.height(12.dp))
            val otaState = runtime.otaManager.uiState
            val otaLabel = when (otaState) {
                is BrowserOtaUiState.ReadyToInstall -> "🚀 安装 v${otaState.meta.versionName}"
                is BrowserOtaUiState.Downloading -> "下载中 ${otaState.percent}%"
                is BrowserOtaUiState.Checking -> "检查中…"
                else -> "v${BuildConfig.VERSION_NAME} · 检查更新"
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserSecondaryButton(
                    label = if (runtime.isDefaultBrowser) "✓ 已是默认浏览器" else "设为默认浏览器",
                    icon = if (runtime.isDefaultBrowser) BrowserIcons.Check else BrowserIcons.Globe,
                    contentColor = if (runtime.isDefaultBrowser) palette.success else palette.textPrimary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onRequestSetDefaultBrowser()
                    }
                )
                BrowserSecondaryButton(
                    label = otaLabel,
                    icon = BrowserIcons.ArrowUpCircle,
                    modifier = Modifier.weight(1f),
                    onClick = { runtime.otaManager.triggerDownloadOrInstall() }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                onDismiss()
                onOpenProxyHub()
            }) {
                Text("管理代理节点池 (${runtime.proxyNodeCount}) ›", fontSize = 12.sp, color = palette.accent)
            }
            TextButton(onClick = {
                onDismiss()
                onOpenDiagnosticsLab()
            }) {
                Text("P1–P4 开发者诊断与 OTA 源 ›", fontSize = 12.sp, color = palette.textTertiary)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = BrowserTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Text(subtitle, fontSize = 11.5.sp, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PresetChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val palette = BrowserTheme.colors
    val shape = RoundedCornerShape(14.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(30.dp)
            .browserBounceClick(scaleDown = 0.94f, shape = shape, onClick = onClick)
            .background(if (active) palette.accentSoft else palette.subtleSurface, shape)
            .border(if (active) 0.9.dp else 0.5.dp, if (active) palette.accent else palette.hairline, shape)
            .padding(horizontal = 11.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) palette.accent else palette.textSecondary
        )
    }
}
