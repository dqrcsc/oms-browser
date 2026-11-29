package com.oms.browser.tabs

import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.page.BrowserDocumentScripts
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

class MobileTabComparison(private val runtime: BrowserRuntimeHub) {
    private val coordinator get() = runtime.localCoordinator
    private val pool get() = runtime.tabPool
    var task by mutableStateOf(coordinator.allTasksSnapshot().filter { it.selectedTabs.isNotEmpty() }.maxByOrNull { it.updatedAtMs })
        private set
    val missingReasons = mutableStateMapOf<String, String>()
    var busy by mutableStateOf(false)
        private set
    private var activeJob: Job? = null
    private var activeSignal: CancellationSignal? = null
    var message by mutableStateOf("")
        private set

    fun start(tabs: List<BrowserTabItem>, question: String, cloud: AiEndpointConfig?, id: String = "tabs_${UUID.randomUUID()}"): Boolean {
        if (busy || tabs.size !in 2..4 || question.isBlank() || tabs.distinctBy { it.tabId }.size != tabs.size) return false
        val urls = linkedMapOf<String, String>()
        val sources = linkedMapOf<String, SelectedTabSource>()
        tabs.forEachIndexed { index, tab ->
            val uri = Uri.parse(tab.url)
            if (tab !in pool.humanTabs || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
                message = "所选页面已关闭或地址已变更，请重新选择"
                return false
            }
            val page = ('A' + index).toString()
            urls[page] = tab.url
            sources[page] = SelectedTabSource(tab.tabId, tab.documentId)
        }
        val target = if (cloud == null) ProcessingTarget.ON_DEVICE else ProcessingTarget.CLOUD_PROVIDER
        val policy = ScopePolicy(allowedHosts = urls.values.mapNotNull { Uri.parse(it).host }.toSet(),
            allowSubdomains = false, allowedProcessingTargets = setOf(target))
        val created = coordinator.createMultiPageVerificationTask(id, question, urls, policy, target, selectedTabs = sources)
        if (created !is ProtocolCallResult.Ok) {
            message = "无法创建查证任务"
            return false
        }
        tabs.forEach { it.comparisonDocument = it.documentId }
        missingReasons.clear()
        task = created.value
        runWork(id) { signal ->
            for ((page, source) in sources) {
                if (coordinator.getTask(id)?.state == TaskState.CANCELLED) return@runWork
                val tab = pool.humanTabs.find { it.tabId == source.tabId }
                val url = urls.getValue(page)
                if (tab == null || tab.documentId != source.documentId || tab.url != url) {
                    missingReasons[page] = "页面已关闭或改变，请重新选择"
                    continue
                }
                if (tab.webView == null || tab.isLoading) {
                    missingReasons[page] = "请打开页面并等待加载完成"
                    continue
                }
                val snapshot = withTimeoutOrNull(8_000) {
                    pool.captureLReadSnapshotFromTab(tab, "s_${UUID.randomUUID()}", expectedUrl = url)
                }
                when {
                    tab !in pool.humanTabs || tab.documentId != source.documentId || tab.url != url ->
                        missingReasons[page] = "采集时页面已变更"
                    snapshot?.completeness == ContentCompleteness.LOGIN_REQUIRED -> missingReasons[page] = "请到原页登录并重新确认材料"
                    snapshot == null || snapshot.blocks.isEmpty() -> missingReasons[page] = "未取得可用正文或表格"
                    else -> withContext(Dispatchers.IO) { coordinator.onPageEvidenceDelivered(id, page, snapshot) }
                }
                task = coordinator.getTask(id)
            }
            val current = coordinator.getTask(id) ?: return@runWork
            if (current.state == TaskState.CANCELLED) return@runWork
            if (current.adoptedSnapshots.size == urls.size) generate(id, false, cloud, signal)
            else message = "部分页面未就绪。请检查登录、页面变更或重新选择来源。"
        }
        return true
    }

    fun answerAvailable(cloud: AiEndpointConfig?) {
        val current = task ?: return
        if (busy || current.adoptedSnapshots.isEmpty() || current.state in setOf(TaskState.CANCELLED, TaskState.COMPLETED)) return
        runWork(current.taskId) { generate(current.taskId, current.adoptedSnapshots.size != current.pageTargets.size, cloud, it) }
    }

    private suspend fun generate(id: String, partial: Boolean, cloud: AiEndpointConfig?, signal: CancellationSignal) = withContext(Dispatchers.IO) {
        coordinator.generateAndCommitAnswer(id, partial) { frozen, snapshots, missing ->
            check(coordinator.getTask(id)?.state != TaskState.CANCELLED) { "任务已取消" }
            runtime.aiClient.compareSelectedTabs(frozen, snapshots, missing, cloud, signal)
        }
        Unit
    }

    private fun runWork(id: String, work: suspend (CancellationSignal) -> Unit) {
        busy = true
        message = ""
        val signal = CancellationSignal()
        activeSignal = signal
        activeJob = runtime.scope.launch {
            try {
                work(signal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!signal.isCanceled) message = "查证未完成：" + (e.message?.take(160) ?: "读取或生成失败")
            } finally {
                task = coordinator.getTask(id)
                activeSignal = null
                activeJob = null
                busy = false
            }
        }
    }

    fun openResult(id: String) {
        if (busy) return
        coordinator.getTask(id)?.takeIf { it.selectedTabs.isNotEmpty() }?.let { task = it }
    }

    fun cancel() {
        val current = task ?: return
        cancelTask(current.taskId, "USER_CANCELLED")
    }

    fun cancelTask(id: String, reason: String): TaskRecord {
        val record = coordinator.cancelTask(id, reason) {
            if (task?.taskId == id) activeSignal?.cancel()
        }
        if (task?.taskId == id) {
            if (record.state == TaskState.CANCELLED) activeJob?.cancel()
            task = record
            message = ""
        }
        return record
    }

    /** Null means a live match. Otherwise return the historical excerpt for display in the sheet. */
    suspend fun reveal(record: TaskRecord, cit: CitationItem): String? {
        val snap = record.adoptedSnapshots[cit.pageId] ?: return "来源已清理"
        val historical = "历史摘录（${java.util.Date(snap.capturedAtMs)}）\n${snap.title}\n${cit.selector.exact}"
        val source = record.selectedTabs[cit.pageId] ?: return historical
        val tab = pool.humanTabs.find { it.tabId == source.tabId } ?: return historical
        val url = record.pageTargets[cit.pageId]
        if (snap.snapshotId != cit.snapshotId || tab.documentId != source.documentId || tab.url != url || tab.isLoading) return historical
        val row = cit.tableRow
        val col = cit.tableColumn
        val result = if (row != null && col != null) {
            val table = snap.tables.singleOrNull { it.anchorId == cit.selector.blockAnchor } ?: return historical
            if (row !in table.rows.indices) return historical
            val label = table.rowLabel(row)
            val args = JSONObject().put("url", url).put("anchor", table.anchorId).put("row", row).put("column", col)
                .put("legacyGrid", table.rowHeaderColumns.isEmpty())
                .put("label", label).put("exact", cit.selector.exact).put("caption", table.caption)
                .put("header", table.headers.getOrNull(col).orEmpty())
            pool.evaluateJs(tab, BrowserDocumentScripts.buildHighlightTableCellScript(args.toString()))
        } else {
            pool.highlightQuoteInTab(tab, cit.selector.exact, cit.selector.blockAnchor, url)
        }
        if (result != "LOCATED_UNIQUE" || tab.documentId != source.documentId || tab.url != url) return historical
        tab.readerModeActive = false
        pool.focusTabForHandoff(tab.tabId, "查证原文 · ${snap.title}")
        tab.comparisonReturnTaskId = record.taskId
        return null
    }
}
