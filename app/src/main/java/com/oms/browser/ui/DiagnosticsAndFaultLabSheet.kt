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
 * 6. Zero-USB Real-Device Forensics & Fault Injection Lab Sheet
 */
@Composable
fun DiagnosticsAndFaultLabSheet(runtime: BrowserRuntimeHub) {
    val ctx = LocalContext.current
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    var subOrKeyInput by remember { mutableStateOf("") }
    var currentAiCfg by remember { mutableStateOf(runtime.aiClient.loadConfig()) }
    val exitRecords = remember { DeviceForensicsAndReporter.readHistoricalExitInfos(ctx, 5) }

    val faults = runtime.faultController
    var holdReceipt by remember { mutableStateOf(faults.holdStartReadReceipt) }
    var holdModel by remember { mutableStateOf(faults.holdModelAnswerCommit) }
    var offlineIpc by remember { mutableStateOf(faults.ipcChannelOffline) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("P1–P4 真机诊断与免 ADB 验收台", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
        BrowserSurfaceCard {
            Text("进程 PID：${DeviceForensicsAndReporter.currentProcessPid} · ${runtime.webViewProviderSummary}", fontSize = 12.sp, color = palette.textSecondary)
            Text("门禁状态：${runtime.proxyReadyStatus}", fontSize = 12.sp, color = palette.success)
            Text("节点优选：${runtime.router.describeSelection()}", fontSize = 12.sp, color = palette.accent)
            Text("模型配置：${currentAiCfg.provider} (${currentAiCfg.effectiveModel})", fontSize = 12.sp, color = palette.warning)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            BrowserPrimaryButton(
                label = "导出报告至青简",
                icon = BrowserIcons.Share,
                modifier = Modifier.weight(1f),
                onClick = { DeviceForensicsAndReporter.exportAndShareReport(ctx, runtime, targetQingJianDirectly = true) }
            )
            BrowserSecondaryButton(
                label = "分享报告 (微信)",
                modifier = Modifier.weight(1f),
                onClick = { DeviceForensicsAndReporter.exportAndShareReport(ctx, runtime, targetQingJianDirectly = false) }
            )
        }

        BrowserSecondaryButton(
            label = "从剪贴板一键导入订阅 / 节点 / API Key",
            icon = BrowserIcons.Copy,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                    runCatching {
                        val msg = runtime.importSmartConfigPayload(clipText)
                        currentAiCfg = runtime.aiClient.loadConfig()
                        BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                    }.onFailure {
                        BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                    }
                }
            }
        )

        OutlinedTextField(
            value = subOrKeyInput,
            onValueChange = { subOrKeyInput = it },
            placeholder = { Text("粘贴订阅 URL / 节点 / AIza... / sk-...", fontSize = 13.sp) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (subOrKeyInput.isNotBlank()) {
            BrowserPrimaryButton(
                label = "确认导入配置",
                icon = BrowserIcons.Check,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        runCatching {
                            val msg = runtime.importSmartConfigPayload(subOrKeyInput)
                            currentAiCfg = runtime.aiClient.loadConfig()
                            subOrKeyInput = ""
                            BrowserFeedbackController.show(msg, BrowserToastKind.SUCCESS)
                        }.onFailure {
                            BrowserFeedbackController.show("导入失败：${it.message}", BrowserToastKind.WARNING)
                        }
                    }
                }
            )
        }

        HorizontalDivider(color = palette.hairline)
        Text("应用内自动更新源配置 (OTA)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        var repoInput by remember { mutableStateOf(runtime.otaManager.githubRepo) }
        var lanUrlInput by remember { mutableStateOf(runtime.otaManager.macLanManifestUrl) }
        OutlinedTextField(
            value = repoInput,
            onValueChange = { repoInput = it },
            label = { Text("GitHub Releases 仓库 (owner/repo)") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = lanUrlInput,
            onValueChange = { lanUrlInput = it },
            label = { Text("Mac 局域网开发源 (可选，如 http://192.168.x.x:18680)") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            BrowserSecondaryButton(
                label = "保存更新源",
                icon = BrowserIcons.Check,
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.otaManager.githubRepo = repoInput
                    runtime.otaManager.macLanManifestUrl = lanUrlInput
                    BrowserFeedbackController.show("已保存 OTA 更新源配置", BrowserToastKind.SUCCESS)
                }
            )
            BrowserPrimaryButton(
                label = "立即检查更新",
                icon = BrowserIcons.ArrowUpCircle,
                modifier = Modifier.weight(1f),
                onClick = {
                    runtime.otaManager.githubRepo = repoInput
                    runtime.otaManager.macLanManifestUrl = lanUrlInput
                    runtime.otaManager.checkForUpdates(manual = true)
                    BrowserFeedbackController.show("已触发双源更新检查", BrowserToastKind.INFO)
                }
            )
        }

        HorizontalDivider(color = palette.hairline)
        Text("历史进程退出记录 (ApplicationExitInfo)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
        if (exitRecords.isEmpty()) {
            Text("暂无旧进程退出记录", fontSize = 12.sp, color = palette.textTertiary)
        } else {
            exitRecords.forEach { e ->
                Text("旧 PID ${e.pid} · ${e.reasonLabel} · ${e.timestampFormatted}", fontSize = 11.5.sp, color = palette.textSecondary)
            }
        }
        BrowserSecondaryButton(
            label = "落盘并模拟后台进程回收 (验证 P4 恢复)",
            contentColor = palette.danger,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch { DeviceForensicsAndReporter.flushAndSimulateProcessDeath(ctx as? Activity, runtime) }
            }
        )

        if (BuildConfig.ENABLE_FAULT_LAB) {
            HorizontalDivider(color = palette.hairline)
            Text("P4 竞态故障注入开关", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textSecondary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("暂扣 startRead 回执 (P4-3)", fontSize = 12.5.sp)
                Switch(checked = holdReceipt, onCheckedChange = { holdReceipt = it; faults.holdStartReadReceipt = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("暂扣模型回答入库提交 (P4-5)", fontSize = 12.5.sp)
                Switch(checked = holdModel, onCheckedChange = { holdModel = it; faults.holdModelAnswerCommit = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("模拟跨应用同步通道离线 (P4-6)", fontSize = 12.5.sp)
                Switch(checked = offlineIpc, onCheckedChange = { offlineIpc = it; faults.ipcChannelOffline = it })
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
