package com.oms.browser.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.ai.AiProviderKind
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserTheme

@Composable
internal fun YoutubeSubtitleControls(
    runtime: BrowserRuntimeHub,
    tab: BrowserTabItem,
    config: AiEndpointConfig,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val subtitles = runtime.youtubeSubtitles
    val enabled = subtitles.isEnabled(tab)
    var choosing by remember(tab.tabId, tab.documentId, tab.url) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrowserSecondaryButton(label = "双语字幕", onClick = { choosing = true })
            if (enabled) {
                TextButton(onClick = { subtitles.stop() }) { Text("关闭字幕") }
                if (subtitles.canRetry) {
                    TextButton(onClick = { subtitles.retry() }) { Text("重试") }
                }
            }
        }
        if (enabled && subtitles.status.isNotBlank()) {
            Text(subtitles.status, color = BrowserTheme.colors.textSecondary, fontSize = 13.sp)
        }
    }

    if (choosing) {
        val start: (AiEndpointConfig?) -> Unit = { approved ->
            subtitles.start(tab, approved)
            choosing = false
            onDismiss()
        }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("双语字幕") },
            text = {
                Column {
                    if (config.isLiveModelConfigured) {
                        val provider = if (config.provider == AiProviderKind.GEMINI) "Google Gemini" else "OpenAI 兼容服务"
                        val host = Uri.parse(config.effectiveBaseUrl).host.orEmpty()
                        Text("开启翻译后，当前视频的字幕文本将发送至 $provider（$host），由模型 ${config.effectiveModel} 翻译成简体中文。")
                    } else {
                        Text("当前可以显示视频原文字幕。配置翻译模型后，可在这里开启中文字幕。")
                    }
                    TextButton(onClick = { start(null) }) { Text("只看原文") }
                }
            },
            confirmButton = {
                if (config.isLiveModelConfigured) {
                    TextButton(onClick = { start(config) }) { Text("开启翻译") }
                } else {
                    TextButton(onClick = {
                        choosing = false
                        onOpenSettings()
                    }) { Text("配置模型") }
                }
            },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text("取消") } }
        )
    }
}

@Composable
internal fun FullscreenYoutubeSubtitles(original: String, translation: String, modifier: Modifier = Modifier) {
    if (original.isBlank()) return
    Column(
        modifier = modifier
            .fillMaxWidth(0.9f)
            .padding(bottom = 54.dp)
            .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(original, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
        if (translation.isNotBlank()) {
            Text(translation, color = Color(0xffffe49a), fontSize = 18.sp, textAlign = TextAlign.Center)
        }
    }
}
