package com.oms.browser.ui

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.CompanionChatMessage
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.tabs.BrowserTabItem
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
 * Per-tab in-memory conversation state so closing and reopening `✦` preserves
 * the tab's multi-turn chat history and captured `LReadSnapshot` for citation jump-back.
 */
class TabCompanionSession(
    val messages: SnapshotStateList<CompanionChatMessage> = mutableStateListOf()
) {
    var capturedSnapshot: LReadSnapshot? = null
    var capturedUrl: String = ""
}

object CompanionChatSessionStore {
    private val sessions = LinkedHashMap<String, TabCompanionSession>()

    fun getOrCreate(tabId: String): TabCompanionSession {
        return sessions.getOrPut(tabId) { TabCompanionSession() }
    }

    fun clear(tabId: String) {
        sessions[tabId]?.messages?.clear()
    }
}

private val QUICK_FOLLOW_UP_PROMPTS = listOf(
    "总结核心要点",
    "列出关键数据与限制",
    "翻译为中文要点"
)

@Composable
fun CompanionChatPanel(
    runtime: BrowserRuntimeHub,
    activeTab: BrowserTabItem?,
    initialQuestion: String? = null,
    autoStartOnOpen: Boolean = false,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BrowserTheme.colors
    val scope = rememberCoroutineScope()
    val aiCfg = remember { runtime.aiClient.loadConfig() }
    val tabKey = activeTab?.tabId ?: "__no_tab__"
    val session = remember(tabKey) { CompanionChatSessionStore.getOrCreate(tabKey) }

    var targetChoice by remember(aiCfg.isLiveModelConfigured) {
        mutableStateOf(
            if (aiCfg.isLiveModelConfigured) ProcessingTarget.CLOUD_PROVIDER
            else ProcessingTarget.ON_DEVICE
        )
    }
    var questionInput by remember(initialQuestion) {
        mutableStateOf(
            initialQuestion?.takeIf { it.isNotBlank() }
                ?: if (session.messages.isEmpty()) "提炼核心论点、关键数据及未说明的前置限制" else ""
        )
    }
    var isStreaming by remember { mutableStateOf(false) }
    var streamingBuffer by remember { mutableStateOf("") }
    var activeSignal by remember { mutableStateOf<CancellationSignal?>(null) }
    var lastAutoStartToken by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeSignal?.cancel()
            activeSignal = null
        }
    }

    suspend fun ensureSnapshotForTab(tab: BrowserTabItem): LReadSnapshot? {
        val snapId = "snap_chat_${System.currentTimeMillis()}"
        if (tab.selectedText.isNotBlank()) {
            val selSnap = LReadSnapshot(
                snapshotId = snapId,
                canonicalUrl = tab.url,
                title = tab.title,
                completeness = ContentCompleteness.SELECTION_ONLY,
                blocks = listOf(PageBlock("sel_1", "blockquote", tab.selectedText))
            )
            session.capturedSnapshot = selSnap
            session.capturedUrl = tab.url
            return selSnap
        }
        val cached = session.capturedSnapshot
        if (cached != null && session.capturedUrl == tab.url && cached.completeness != ContentCompleteness.SELECTION_ONLY) {
            return cached
        }
        val captured = runtime.tabPool.captureLReadSnapshotFromTab(tab, snapId)
        if (captured != null) {
            session.capturedSnapshot = captured
            session.capturedUrl = tab.url
            runtime.persistSnapshotFile(captured)
        }
        return captured
    }

    fun submitQuestion(rawPrompt: String) {
        val tab = activeTab ?: return
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || isStreaming) return

        val priorHistory = session.messages.toList()
        session.messages.add(CompanionChatMessage(role = "user", content = prompt))
        questionInput = ""
        streamingBuffer = ""
        isStreaming = true
        val signal = CancellationSignal()
        activeSignal = signal

        scope.launch {
            try {
                val snap = ensureSnapshotForTab(tab)
                if (snap == null) {
                    session.messages.add(
                        CompanionChatMessage(
                            role = "assistant",
                            content = "未能从当前页面提取可读内容，请等待网页加载完成后重试。"
                        )
                    )
                    return@launch
                }

                val accumulated = StringBuilder()
                val finalOutput = withContext(Dispatchers.IO) {
                    runtime.aiClient.streamCompanionChatBlocking(
                        snapshot = snap,
                        history = priorHistory,
                        question = prompt,
                        target = targetChoice,
                        onDelta = { delta ->
                            accumulated.append(delta)
                            val partial = accumulated.toString()
                            scope.launch(Dispatchers.Main) {
                                streamingBuffer = partial
                            }
                        },
                        signal = signal
                    )
                }
                val committed = finalOutput.ifBlank { accumulated.toString() }
                if (committed.isNotBlank()) {
                    session.messages.add(CompanionChatMessage(role = "assistant", content = committed))
                }
            } catch (_: OperationCanceledException) {
                val partial = streamingBuffer.trim()
                if (partial.isNotEmpty()) {
                    session.messages.add(
                        CompanionChatMessage(
                            role = "assistant",
                            content = "$partial\n\n> 已停止生成"
                        )
                    )
                }
            } catch (err: Throwable) {
                val partial = streamingBuffer.trim()
                val errText = err.message ?: "请检查代理节点或 API Key"
                val content = if (partial.isNotEmpty()) {
                    "$partial\n\n> 流式中断：$errText"
                } else {
                    "调用异常：$errText"
                }
                session.messages.add(CompanionChatMessage(role = "assistant", content = content))
            } finally {
                streamingBuffer = ""
                isStreaming = false
                if (activeSignal === signal) {
                    activeSignal = null
                }
            }
        }
    }

    fun handleAnchorClick(anchorId: String) {
        val tab = activeTab ?: return
        val snap = session.capturedSnapshot
        val matchedBlock = snap?.blocks?.firstOrNull { it.anchorId == anchorId }
        val matchedTable = snap?.tables?.firstOrNull { it.anchorId == anchorId }
        val quoteCandidate = when {
            matchedBlock != null -> matchedBlock.plainText
            anchorId == "sel_1" && tab.selectedText.isNotBlank() -> tab.selectedText
            matchedTable != null -> matchedTable.caption.ifBlank {
                matchedTable.headers.firstOrNull().orEmpty()
            }
            else -> ""
        }
        scope.launch {
            runtime.tabPool.highlightQuoteInTab(
                tab = tab,
                exactQuote = quoteCandidate.take(48),
                blockAnchor = anchorId,
                expectedUrl = tab.url
            )
            onDismiss()
        }
    }

    LaunchedEffect(autoStartOnOpen, initialQuestion, tabKey) {
        val token = "$tabKey|${initialQuestion.orEmpty()}"
        if (autoStartOnOpen && activeTab != null && lastAutoStartToken != token) {
            lastAutoStartToken = token
            val autoPrompt = initialQuestion?.takeIf { it.isNotBlank() }
                ?: "提炼核心论点、关键数据及未说明的前置限制"
            submitQuestion(autoPrompt)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Honest target selector: local excerpt vs configured cloud API
        BrowserSlidingSegmentedBar(
            items = listOf(
                BrowserSegmentItem(ProcessingTarget.ON_DEVICE, "仅本机摘录"),
                BrowserSegmentItem(
                    ProcessingTarget.CLOUD_PROVIDER,
                    "云端 API",
                    dotColor = if (aiCfg.isLiveModelConfigured) palette.success else palette.warning
                )
            ),
            selected = targetChoice,
            onSelect = { targetChoice = it },
            modifier = Modifier.fillMaxWidth(),
            height = 32.dp
        )

        val targetHost = remember(aiCfg.effectiveBaseUrl) {
            runCatching { Uri.parse(aiCfg.effectiveBaseUrl).host.orEmpty() }.getOrDefault("")
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    targetChoice == ProcessingTarget.ON_DEVICE ->
                        "本机关键词定位与原文摘录 · 零数据外发云端"
                    aiCfg.isLiveModelConfigured ->
                        "云端流式：${targetHost.ifBlank { aiCfg.provider.name }} · ${aiCfg.effectiveModel}"
                    else ->
                        "未配置云端 Key · 发送时将自动回退本机原文摘录"
                },
                fontSize = 11.5.sp,
                color = if (targetChoice == ProcessingTarget.CLOUD_PROVIDER && !aiCfg.isLiveModelConfigured) {
                    palette.warning
                } else {
                    palette.textSecondary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (targetChoice == ProcessingTarget.CLOUD_PROVIDER && !aiCfg.isLiveModelConfigured) {
                Text(
                    text = "去配置 ›",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accent,
                    modifier = Modifier
                        .browserBounceClick(scaleDown = 0.94f, shape = RoundedCornerShape(8.dp)) {
                            onOpenSettings()
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        // Selected-text quote card if the user highlighted text on the page
        if (!activeTab?.selectedText.isNullOrBlank()) {
            BrowserSurfaceCard(
                cornerRadius = 14.dp,
                containerColor = palette.accentSoft,
                borderColor = palette.accent.copy(alpha = 0.45f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(
                    text = "选中原文：「${activeTab?.selectedText?.take(140)}」",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = palette.textPrimary
                )
            }
        }

        // Multi-turn conversation history
        if (session.messages.isEmpty() && !isStreaming) {
            BrowserSurfaceCard(
                cornerRadius = 14.dp,
                containerColor = palette.subtleSurface,
                contentPadding = PaddingValues(13.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (activeTab != null && activeTab.url.isNotBlank()) {
                        "针对《${activeTab.title.ifBlank { activeTab.url }}》开启多轮伴读对话"
                    } else {
                        "打开任意网页后即可开启带原文锚点的多轮伴读对话"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "每条回答中的 [#b00X] 引文标签均可点击直跳网页原文高亮核对，关闭面板再打开仍会保留本页对话上下文。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = palette.textSecondary
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                session.messages.forEach { msg ->
                    if (msg.role == "user") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            BrowserSurfaceCard(
                                cornerRadius = 15.dp,
                                containerColor = palette.accentSoft,
                                borderColor = palette.accent.copy(alpha = 0.4f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                                modifier = Modifier.fillMaxWidth(0.88f)
                            ) {
                                Text(
                                    text = msg.content,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary
                                )
                            }
                        }
                    } else {
                        BrowserSurfaceCard(
                            cornerRadius = 15.dp,
                            contentPadding = PaddingValues(13.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            MarkdownAndCitationsView(
                                markdown = msg.content,
                                onClickBlockAnchor = ::handleAnchorClick
                            )
                        }
                    }
                }

                if (isStreaming) {
                    BrowserSurfaceCard(
                        cornerRadius = 15.dp,
                        borderColor = palette.accent.copy(alpha = 0.55f),
                        contentPadding = PaddingValues(13.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (streamingBuffer.isBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = palette.accent
                                )
                                Text(
                                    text = if (targetChoice == ProcessingTarget.ON_DEVICE) {
                                        "正在本机检索原文块锚点…"
                                    } else {
                                        "正在提取块锚点并接收流式回答…"
                                    },
                                    fontSize = 12.5.sp,
                                    color = palette.accent
                                )
                            }
                        } else {
                            MarkdownAndCitationsView(
                                markdown = "$streamingBuffer▌",
                                onClickBlockAnchor = ::handleAnchorClick
                            )
                        }
                    }
                }
            }
        }

        // Quick follow-up chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QUICK_FOLLOW_UP_PROMPTS.forEach { chipPrompt ->
                val chipShape = RoundedCornerShape(13.dp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(29.dp)
                        .browserBounceClick(enabled = !isStreaming && activeTab != null, scaleDown = 0.94f, shape = chipShape) {
                            submitQuestion(chipPrompt)
                        }
                        .background(palette.subtleSurface, chipShape)
                        .border(0.6.dp, palette.hairline, chipShape)
                        .padding(horizontal = 10.dp)
                ) {
                    Text(
                        text = chipPrompt,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textSecondary
                    )
                }
            }
        }

        // Composer
        OutlinedTextField(
            value = questionInput,
            onValueChange = { questionInput = it },
            placeholder = { Text("继续追问本页内容或核验细节…", fontSize = 13.sp) },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isStreaming) {
                BrowserSecondaryButton(
                    label = "停止生成",
                    icon = BrowserIcons.Close,
                    contentColor = palette.danger,
                    modifier = Modifier.weight(1f),
                    onClick = { activeSignal?.cancel() }
                )
            } else {
                BrowserPrimaryButton(
                    label = if (session.messages.isEmpty()) "提取并提问" else "发送追问",
                    icon = BrowserIcons.Sparkles,
                    enabled = activeTab != null && questionInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    onClick = { submitQuestion(questionInput) }
                )
            }

            if (session.messages.isNotEmpty() && !isStreaming) {
                BrowserSecondaryButton(
                    label = "清空对话",
                    icon = BrowserIcons.Trash,
                    onClick = {
                        CompanionChatSessionStore.clear(tabKey)
                        BrowserFeedbackController.show("已清空本页伴读对话")
                    }
                )
            }

            if (session.messages.any { it.role == "assistant" } && activeTab != null && !isStreaming) {
                BrowserSecondaryButton(
                    label = "存入知识库",
                    icon = BrowserIcons.Layers,
                    onClick = {
                        val transcript = session.messages.joinToString("\n\n") { m ->
                            val prefix = if (m.role == "user") "### 提问" else "### 青简回答"
                            "$prefix\n${m.content}"
                        }
                        runtime.saveNoteToVault(
                            title = activeTab.title,
                            url = activeTab.url,
                            markdown = transcript,
                            handoffToQingJianApp = true
                        )
                        BrowserFeedbackController.show("已归档对话并同步青简知识库", BrowserToastKind.SUCCESS)
                    }
                )
            }
        }
    }
}
