package com.oms.browser.ui

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.protocol.ClaimJudgment
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.TaskState
import kotlinx.coroutines.launch

private data class PickedTab(val url: String, val documentId: String)

@Composable
internal fun TabComparisonSheet(runtime: BrowserRuntimeHub, chooseSources: Boolean, externalId: String? = null, dismiss: () -> Unit) {
    val pool = runtime.tabPool
    val comparison = runtime.tabComparison
    val task = comparison.task
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(externalId != null || task == null || (chooseSources && !comparison.busy)) }
    val grant = externalId?.let { runtime.externalVerification.grants[it] }
    var consentError by remember { mutableStateOf("") }
    var materials by remember { mutableStateOf(false) }
    val picked = remember { mutableStateMapOf<String, PickedTab>() }
    var question by remember { mutableStateOf(task?.question ?: "这些页面的要求有哪些一致和不同？") }
    var cloud by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf("") }
    val config = remember(editing, task?.taskId) { runtime.aiClient.loadConfig() }
    val destination = "${Uri.parse(config.effectiveBaseUrl).host} · ${config.effectiveModel}"
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("多标签查证", style = MaterialTheme.typography.titleLarge)
        if (editing && externalId != null && (grant == null || runtime.externalVerification.phase(grant) != "AWAITING_SELECTION")) {
            Text("这次共享请求已结束")
        } else if (editing) {
            if (grant != null) {
                Text("${grant.optString("peerName", "Mac")} 的桌面 Agent · ${grant.getString("question")}")
                Text("允许配对的 Mac 收到所选页的比较结果和原文引句，有效期 30 分钟。")
                Row(Modifier.toggleable(materials, role = Role.Checkbox) { materials = it }.padding(vertical = 6.dp)) {
                    Checkbox(materials, null)
                    Text("同时允许检索所选页的表格、正文和链接")
                }
            }
            Text("选择 2–4 个已打开的页面")
            pool.humanTabs.filter { Uri.parse(it.url).scheme in setOf("http", "https") }.forEach { tab ->
                val selected = picked.containsKey(tab.tabId)
                Row(Modifier.fillMaxWidth().toggleable(value = selected, enabled = selected || picked.size < 4,
                    role = Role.Checkbox, onValueChange = { enabled ->
                        if (enabled) picked[tab.tabId] = PickedTab(tab.url, tab.documentId) else picked.remove(tab.tabId)
                    }).padding(vertical = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(selected, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp))
                    Column { Text(tab.title, maxLines = 2); Text(tab.url, maxLines = 1, style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (grant == null) OutlinedTextField(question, { question = it }, label = { Text("比较什么？") }, modifier = Modifier.fillMaxWidth())
            if (grant == null && config.isLiveModelConfigured) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(cloud, onCheckedChange = { cloud = it })
                    Text("允许将所选页的正文和表格发送到 $destination")
                }
            }
            if (grant?.optString("target") == "CLOUD_PROVIDER") Text("将所选页正文和表格发送到 $destination 生成比较")
            else if (!cloud) Text("本机按表格字段对照；未调用模型。")
            val selectedTabs = pool.humanTabs.filter { picked[it.tabId] == PickedTab(it.url, it.documentId) }
            if (selectedTabs.size != picked.size) Text("所选页面已变化，请重新勾选。")
            Button(enabled = !comparison.busy && selectedTabs.size == picked.size && picked.size in 2..4 && question.isNotBlank(),
                onClick = {
                    val started = if (externalId != null) runtime.externalVerification.approve(externalId, selectedTabs, materials, config)
                        else comparison.start(selectedTabs, question.trim(), if (cloud) config else null)
                    if (started) {
                        editing = false
                        history = ""
                    } else if (externalId != null) {
                        consentError = "未能授权，请检查页面或模型配置后重新打开请求。"
                    }
                }) { Text(if (grant == null) "开始查证（${picked.size} 页）" else "授权并查证（${picked.size} 页）") }
        } else if (task != null) {
            Text(task.question, style = MaterialTheme.typography.titleMedium)
            task.pageTargets.forEach { (page, url) ->
                val snap = task.adoptedSnapshots[page]
                Text("$page · ${snap?.title ?: url} · ${if (snap != null) "已读" else comparison.missingReasons[page] ?: "未就绪"}")
                if (!snap?.completenessNote.isNullOrBlank()) Text("采集范围有限：${snap?.completenessNote}")
            }
            if (task.state == TaskState.CANCELLED) Text("已取消")
            if (comparison.busy && task.state != TaskState.CANCELLED) Text("正在查证，可关闭面板继续阅读")
            if (task.state !in setOf(TaskState.CANCELLED, TaskState.COMPLETED)) {
                val useCloud = task.requestedTarget == ProcessingTarget.CLOUD_PROVIDER
                if (!comparison.busy && task.adoptedSnapshots.isNotEmpty()) {
                    if (useCloud) Text("继续将已就绪材料发送到 $destination")
                    Button(onClick = { comparison.answerAvailable(if (useCloud) config else null) },
                        enabled = !useCloud || config.isLiveModelConfigured) {
                        Text(if (task.modelInvocationCount > 0) "重新生成（上次结果未确认）" else "仅用已就绪页面生成")
                    }
                }
                TextButton(onClick = comparison::cancel) { Text("取消查证") }
            }
            task.finalAnswer?.let { answer ->
                Text(answer.markdownSummary)
                answer.claims.forEach { claim ->
                    HorizontalDivider()
                    val judgment = when (claim.judgment) {
                        ClaimJudgment.SUPPORTED -> "一致"
                        ClaimJudgment.CONFLICT -> "冲突"
                        ClaimJudgment.RESTRICTED -> "取值或适用条件不同"
                        ClaimJudgment.UNVERIFIED -> "待核实"
                    }
                    Text("${claim.statement} · $judgment", style = MaterialTheme.typography.titleMedium)
                    task.pageTargets.keys.forEach { page ->
                        val cit = claim.citations.singleOrNull { it.pageId == page }
                        if (cit == null) Text("$page · 未找到可核对的依据")
                        else TextButton(onClick = {
                            scope.launch {
                                val fallback = comparison.reveal(task, cit)
                                if (fallback == null) dismiss() else history = fallback
                            }
                        }) { Text("$page · ${cit.selector.exact}　查看原文") }
                    }
                }
            }
            if (!comparison.busy && externalId == null) TextButton(onClick = {
                picked.clear()
                task.selectedTabs.values.forEach { source ->
                    pool.humanTabs.find { it.tabId == source.tabId && it.documentId == source.documentId }?.let {
                        picked[it.tabId] = PickedTab(it.url, it.documentId)
                    }
                }
                editing = true; history = ""
            }) { Text("重新选择材料") }
        }
        if (consentError.isNotEmpty()) Text(consentError)
        if (comparison.message.isNotEmpty()) Text(comparison.message)
    }
    if (history.isNotBlank()) AlertDialog(onDismissRequest = { history = "" }, title = { Text("当前页面无法定位") },
        text = { Text(history) }, confirmButton = { TextButton(onClick = { history = "" }) { Text("返回比较") } })
}
