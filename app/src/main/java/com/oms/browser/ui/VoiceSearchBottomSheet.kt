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
 * 7. Multimodal AI Voice Direct Search Sheet (`🎙️ 语音直搜 Google / arXiv`)
 */
@Composable
fun VoiceSearchBottomSheet(
    runtime: BrowserRuntimeHub,
    initialEngine: SearchEngineTarget,
    activeTab: BrowserTabItem?,
    onCompleted: () -> Unit,
    onSwitchToKeyboard: (SearchEngineTarget) -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    var selectedEngine by remember(initialEngine) { mutableStateOf(initialEngine) }
    val voiceState by runtime.voiceController.state.collectAsState()
    val aiCfg = remember { runtime.aiClient.loadConfig() }

    fun startVoiceListening() {
        val preferRawWav = aiCfg.provider == AiProviderKind.GEMINI && aiCfg.apiKey.isNotBlank()
        runtime.voiceController.startCapture(
            preferRawWavCapture = preferRawWav,
            onWavCaptured = { wavBytes ->
                scope.launch {
                    runCatching {
                        val plan = runtime.executeVoiceWavSearch(
                            wavBytes = wavBytes,
                            preferredEngine = selectedEngine,
                            targetTab = activeTab
                        )
                        BrowserFeedbackController.show("🎙️ ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        runtime.voiceController.markIdle()
                        onCompleted()
                    }.onFailure { err ->
                        runtime.voiceController.markError(err.message ?: "语音检索失败，请检查代理或模型配置")
                    }
                }
            },
            onSystemTranscriptCaptured = { spokenText ->
                scope.launch {
                    runCatching {
                        val plan = runtime.executeSmartSearch(
                            rawInput = spokenText,
                            preferredEngine = selectedEngine,
                            targetTab = activeTab
                        )
                        BrowserFeedbackController.show("🎙️ 「${spokenText.take(18)}」 → ${plan.summaryBadge}", BrowserToastKind.SUCCESS)
                        runtime.voiceController.markIdle()
                        onCompleted()
                    }.onFailure { err ->
                        runtime.voiceController.markError(err.message ?: "检索路由失败")
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        startVoiceListening()
    }

    DisposableEffect(Unit) {
        onDispose {
            runtime.voiceController.cancel()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("AI 语音直达检索", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                Text(
                    if (aiCfg.provider == AiProviderKind.GEMINI && aiCfg.apiKey.isNotBlank())
                        "Gemini 原生多模态听音 · 自动识别 arXiv / Google 与中英术语"
                    else
                        "语音输入 · 自动改写检索式并直达结果页",
                    fontSize = 11.5.sp,
                    color = palette.textSecondary
                )
            }
            TextButton(onClick = { onSwitchToKeyboard(selectedEngine) }) {
                Text("改用打字", fontSize = 12.5.sp, color = palette.accent)
            }
        }

        // Engine Scope Selector
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                SearchEngineTarget.AUTO_AI,
                SearchEngineTarget.ARXIV,
                SearchEngineTarget.GOOGLE,
                SearchEngineTarget.SCHOLAR,
                SearchEngineTarget.GITHUB
            ).forEach { eng ->
                val active = selectedEngine == eng
                val shape = RoundedCornerShape(15.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .browserBounceClick(scaleDown = 0.94f, shape = shape) { selectedEngine = eng }
                        .background(if (active) palette.accentSoft else palette.subtleSurface, shape)
                        .border(if (active) 0.9.dp else 0.5.dp, if (active) palette.accent else palette.hairline, shape)
                        .padding(horizontal = 11.dp)
                ) {
                    Text(
                        eng.shortLabel,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) palette.accent else palette.textSecondary
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Animated Pulse Microphone Orb
        val level = (voiceState as? VoiceCaptureState.Listening)?.level ?: 0.1f
        val outerRingDp = (76f + level * 36f).dp
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(116.dp)) {
            if (voiceState is VoiceCaptureState.Listening) {
                Box(
                    modifier = Modifier
                        .size(outerRingDp)
                        .background(palette.accent.copy(alpha = 0.16f), CircleShape)
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(68.dp)
                    .browserBounceClick(scaleDown = 0.92f, shape = CircleShape) {
                        when (voiceState) {
                            is VoiceCaptureState.Listening -> runtime.voiceController.finishAndSubmit()
                            is VoiceCaptureState.Error, VoiceCaptureState.Idle -> startVoiceListening()
                            is VoiceCaptureState.Processing -> Unit
                        }
                    }
                    .background(palette.accent, CircleShape)
            ) {
                if (voiceState is VoiceCaptureState.Processing) {
                    CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.4.dp, color = Color.White)
                } else {
                    Icon(BrowserIcons.Mic, contentDescription = "录音控制", tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
        }

        when (val st = voiceState) {
            is VoiceCaptureState.Listening -> {
                val secs = st.elapsedDeciseconds / 10
                val tenths = st.elapsedDeciseconds % 10
                Text(
                    text = if (st.partialTranscript.isNotBlank()) "「${st.partialTranscript}」"
                    else "正在聆听… (${secs}.${tenths}s · 说完自动跳转或点击图标立即检索)",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary
                )
            }
            is VoiceCaptureState.Processing -> {
                Text(st.hint, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = palette.accent)
            }
            is VoiceCaptureState.Error -> {
                Text(st.message, fontSize = 13.sp, color = palette.warning)
            }
            VoiceCaptureState.Idle -> {
                Text("准备就绪", fontSize = 13.sp, color = palette.textSecondary)
            }
        }

        BrowserSurfaceCard(
            cornerRadius = 14.dp,
            containerColor = palette.subtleSurface,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("试试直接这样说：", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            Spacer(Modifier.height(4.dp))
            Text("• “帮我找最近半年关于 KV cache 压缩的 arXiv 论文”", fontSize = 12.sp, color = palette.textPrimary)
            Text("• “Google 搜一下 Android 16 RoleManager 默认应用变更”", fontSize = 12.sp, color = palette.textPrimary)
            Text("• “GitHub 上搜一下轻量级本地端侧语音识别开源库”", fontSize = 12.sp, color = palette.textPrimary)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BrowserSecondaryButton(
                label = "取消",
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.voiceController.cancel()
                    onCompleted()
                }
            )
            when (voiceState) {
                is VoiceCaptureState.Listening -> {
                    BrowserPrimaryButton(
                        label = "说完了 · 立即直搜",
                        icon = BrowserIcons.Sparkles,
                        modifier = Modifier.weight(1.4f),
                        onClick = { runtime.voiceController.finishAndSubmit() }
                    )
                }
                is VoiceCaptureState.Error -> {
                    BrowserPrimaryButton(
                        label = "重新说话",
                        icon = BrowserIcons.Mic,
                        modifier = Modifier.weight(1.4f),
                        onClick = { startVoiceListening() }
                    )
                }
                else -> {
                    Spacer(Modifier.weight(1.4f))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
