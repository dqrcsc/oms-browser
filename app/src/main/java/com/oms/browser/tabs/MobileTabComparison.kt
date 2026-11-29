package com.oms.browser.tabs

import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.page.BrowserDocumentScripts
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.protocol.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MobileTabComparison(private val runtime: BrowserRuntimeHub) {
    private val coordinator get() = runtime.localCoordinator
    private val pool get() = runtime.tabPool

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeSignals = ConcurrentHashMap<String, CancellationSignal>()
    val activeTaskIds = mutableStateMapOf<String, Boolean>()

    private var tasksRevision by mutableIntStateOf(0)

    var task by mutableStateOf(
        coordinator.allTasksSnapshot()
            .filter { it.selectedTabs.isNotEmpty() }
            .maxByOrNull { it.updatedAtMs }
    )
        private set

    val missingReasons = mutableStateMapOf<String, String>()
    private val missingReasonsByTask = mutableStateMapOf<String, MutableMap<String, String>>()

    var pendingResumeTarget by mutableStateOf<Pair<String, String>?>(null)
        private set

    val busy: Boolean
        get() = activeTaskIds.isNotEmpty()

    fun isTaskBusy(id: String): Boolean = activeTaskIds[id] == true

    val historyTasks: List<TaskRecord>
        get() {
            tasksRevision
            return coordinator.allTasksSnapshot()
                .filter { it.selectedTabs.isNotEmpty() }
                .sortedByDescending { it.updatedAtMs }
        }

    val progressSummary: String?
        get() {
            val active = task?.takeIf { isTaskBusy(it.taskId) }
                ?: historyTasks.firstOrNull { isTaskBusy(it.taskId) }
            return formatProgressBadge(active, active != null && isTaskBusy(active.taskId))
        }

    var message by mutableStateOf("")
        private set

    fun missingReason(taskId: String, pageId: String): String? =
        missingReasonsByTask[taskId]?.get(pageId)
            ?: if (task?.taskId == taskId) missingReasons[pageId] else null

    private fun setMissingReason(taskId: String, pageId: String, reason: String) {
        val map = missingReasonsByTask.getOrPut(taskId) { mutableStateMapOf() }
        map[pageId] = reason
        if (task?.taskId == taskId) {
            missingReasons[pageId] = reason
        }
    }

    private fun clearMissingReason(taskId: String, pageId: String) {
        missingReasonsByTask[taskId]?.remove(pageId)
        if (task?.taskId == taskId) {
            missingReasons.remove(pageId)
        }
    }

    private fun syncMissingReasonsFor(taskId: String) {
        missingReasons.clear()
        missingReasonsByTask[taskId]?.let { missingReasons.putAll(it) }
    }

    private fun refreshDisplayedTask(id: String) {
        if (task == null || task?.taskId == id) {
            task = coordinator.getTask(id)
        }
    }

    fun start(
        tabs: List<BrowserTabItem>,
        question: String,
        cloud: AiEndpointConfig?,
        id: String = "tabs_${UUID.randomUUID()}"
    ): Boolean {
        if (isTaskBusy(id) || tabs.size !in 2..4 || question.isBlank() || tabs.distinctBy { it.tabId }.size != tabs.size) {
            return false
        }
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
        val policy = ScopePolicy(
            allowedHosts = urls.values.mapNotNull { Uri.parse(it).host }.toSet(),
            allowSubdomains = false,
            allowedProcessingTargets = setOf(target)
        )
        val created = coordinator.createMultiPageVerificationTask(
            id, question, urls, policy, target, selectedTabs = sources
        )
        if (created !is ProtocolCallResult.Ok) {
            message = "无法创建查证任务"
            return false
        }
        tabs.forEach { it.comparisonDocument = it.documentId }
        missingReasonsByTask[id] = mutableStateMapOf()
        task = created.value
        syncMissingReasonsFor(id)
        tasksRevision++

        runWork(id) { signal ->
            for ((page, source) in sources) {
                if (coordinator.getTask(id)?.state == TaskState.CANCELLED) return@runWork
                val tab = pool.humanTabs.find { it.tabId == source.tabId }
                val url = urls.getValue(page)
                val wasColdTab = tab != null && tab.webView == null
                if (tab == null || (!wasColdTab && tab.documentId != source.documentId) || tab.url != url) {
                    setMissingReason(id, page, "页面已关闭或改变，请重新选择")
                    continue
                }
                if (tab.webView == null || tab.isLoading) {
                    val woke = pool.wakeTabForCapture(tab)
                    if (!woke || tab.webView == null || tab.isLoading) {
                        setMissingReason(id, page, "请打开页面并等待加载完成")
                        continue
                    }
                }
                val expectedDocId = if (wasColdTab) tab.documentId else source.documentId
                if (wasColdTab) {
                    tab.comparisonDocument = tab.documentId
                }
                val snapshot = withTimeoutOrNull(8_000) {
                    pool.captureLReadSnapshotFromTab(tab, "s_${UUID.randomUUID()}", expectedUrl = url)
                }
                when {
                    tab !in pool.humanTabs || tab.documentId != expectedDocId || tab.url != url ->
                        setMissingReason(id, page, "采集时页面已变更")
                    snapshot?.completeness == ContentCompleteness.LOGIN_REQUIRED ->
                        setMissingReason(id, page, "请到原页登录并重新确认材料")
                    snapshot == null || snapshot.blocks.isEmpty() ->
                        setMissingReason(id, page, "未取得可用正文或表格")
                    else -> {
                        withContext(Dispatchers.IO) { coordinator.onPageEvidenceDelivered(id, page, snapshot) }
                        clearMissingReason(id, page)
                    }
                }
                refreshDisplayedTask(id)
                tasksRevision++
            }
            val current = coordinator.getTask(id) ?: return@runWork
            if (current.state == TaskState.CANCELLED) return@runWork
            if (current.adoptedSnapshots.size == urls.size) {
                generate(id, false, cloud, signal)
            } else {
                message = "部分页面未就绪。可点击「去打开 / 登录」处理后点「续读此页」。"
            }
        }
        return true
    }

    fun focusMissingPageForUser(taskId: String, pageId: String): Boolean {
        val record = coordinator.getTask(taskId) ?: return false
        val source = record.selectedTabs[pageId] ?: return false
        val tab = pool.humanTabs.find { it.tabId == source.tabId } ?: return false
        tab.readerModeActive = false
        pool.focusTabForHandoff(tab.tabId, "请在此页完成加载/登录后点右侧续读")
        tab.comparisonReturnTaskId = record.taskId
        pendingResumeTarget = taskId to pageId
        if (tab.webView == null && tab.url.startsWith("http")) {
            pool.navigateTab(tab, tab.url, preserveRestoreScroll = true)
        }
        return true
    }

    fun resumeSinglePage(taskId: String, pageId: String, cloud: AiEndpointConfig?) {
        val current = coordinator.getTask(taskId) ?: return
        if (isTaskBusy(taskId) || current.state in setOf(TaskState.CANCELLED, TaskState.COMPLETED)) return
        if (pageId !in current.pageTargets || pageId in current.adoptedSnapshots) return

        if (pendingResumeTarget == (taskId to pageId)) {
            pendingResumeTarget = null
        }
        task = current
        syncMissingReasonsFor(taskId)

        runWork(taskId) { signal ->
            if (coordinator.getTask(taskId)?.state == TaskState.CANCELLED) return@runWork
            val source = current.selectedTabs[pageId]
            val tab = source?.let { s -> pool.humanTabs.find { it.tabId == s.tabId } }
            val originalUrl = current.pageTargets.getValue(pageId)
            if (tab == null) {
                setMissingReason(taskId, pageId, "原标签页已关闭，请重新选择来源")
                message = "页面 $pageId 对应标签已关闭"
                return@runWork
            }
            if (!current.scopePolicy.isUrlAllowed(tab.url)) {
                setMissingReason(taskId, pageId, "页面已跳转到授权范围之外，请返回原页后重试")
                message = "页面 $pageId 已离开原站点范围"
                return@runWork
            }
            if (tab.webView == null || tab.isLoading) {
                val woke = pool.wakeTabForCapture(tab)
                if (!woke || tab.webView == null || tab.isLoading) {
                    setMissingReason(taskId, pageId, "请打开页面并等待加载完成")
                    message = "页面 $pageId 尚未加载完成"
                    return@runWork
                }
            }
            val expectedUrl = tab.url.ifBlank { originalUrl }
            val snapshot = withTimeoutOrNull(8_000) {
                pool.captureLReadSnapshotFromTab(tab, "s_${UUID.randomUUID()}", expectedUrl = expectedUrl)
            }
            when {
                tab !in pool.humanTabs ->
                    setMissingReason(taskId, pageId, "采集时页面已关闭")
                snapshot?.completeness == ContentCompleteness.LOGIN_REQUIRED ->
                    setMissingReason(taskId, pageId, "请到原页登录并重新确认材料")
                snapshot == null || snapshot.blocks.isEmpty() ->
                    setMissingReason(taskId, pageId, "未取得可用正文或表格")
                else -> {
                    tab.comparisonDocument = tab.documentId
                    withContext(Dispatchers.IO) {
                        coordinator.onPageEvidenceDelivered(taskId, pageId, snapshot)
                    }
                    clearMissingReason(taskId, pageId)
                }
            }
            val updated = coordinator.getTask(taskId) ?: return@runWork
            refreshDisplayedTask(taskId)
            tasksRevision++
            if (updated.state == TaskState.CANCELLED) return@runWork
            if (updated.adoptedSnapshots.size == updated.pageTargets.size) {
                generate(taskId, false, cloud, signal)
            } else if (pageId in updated.adoptedSnapshots) {
                message = "已续读页面 $pageId（${updated.adoptedSnapshots.size}/${updated.pageTargets.size} 已就绪）"
            }
        }
    }

    fun answerAvailable(cloud: AiEndpointConfig?) {
        val current = task ?: return
        if (isTaskBusy(current.taskId) || current.adoptedSnapshots.isEmpty() ||
            current.state in setOf(TaskState.CANCELLED, TaskState.COMPLETED)
        ) return
        runWork(current.taskId) {
            generate(current.taskId, current.adoptedSnapshots.size != current.pageTargets.size, cloud, it)
        }
    }

    private suspend fun generate(
        id: String,
        partial: Boolean,
        cloud: AiEndpointConfig?,
        signal: CancellationSignal
    ) = withContext(Dispatchers.IO) {
        coordinator.generateAndCommitAnswer(id, partial) { frozen, snapshots, missing ->
            check(coordinator.getTask(id)?.state != TaskState.CANCELLED) { "任务已取消" }
            runtime.aiClient.compareSelectedTabs(frozen, snapshots, missing, cloud, signal)
        }
        Unit
    }

    private fun runWork(id: String, work: suspend (CancellationSignal) -> Unit) {
        activeTaskIds[id] = true
        message = ""
        val signal = CancellationSignal()
        activeSignals[id] = signal
        var jobRef: Job? = null
        val job = runtime.scope.launch(start = CoroutineStart.LAZY) {
            try {
                work(signal)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!signal.isCanceled) message = "查证未完成：" + (e.message?.take(160) ?: "读取或生成失败")
            } finally {
                activeSignals.remove(id, signal)
                jobRef?.let { activeJobs.remove(id, it) }
                if (!activeJobs.containsKey(id)) {
                    activeTaskIds.remove(id)
                }
                refreshDisplayedTask(id)
                tasksRevision++
            }
        }
        jobRef = job
        activeJobs[id] = job
        job.start()
    }

    fun openResult(id: String) {
        coordinator.getTask(id)?.takeIf { it.selectedTabs.isNotEmpty() }?.let {
            task = it
            syncMissingReasonsFor(it.taskId)
        }
    }

    fun cancel() {
        val current = task ?: return
        cancelTask(current.taskId, "USER_CANCELLED")
    }

    fun cancelTask(id: String, reason: String): TaskRecord {
        val record = coordinator.cancelTask(id, reason) {
            activeSignals[id]?.cancel()
        }
        if (record.state == TaskState.CANCELLED) {
            activeJobs[id]?.cancel()
            if (pendingResumeTarget?.first == id) {
                pendingResumeTarget = null
            }
        }
        if (task?.taskId == id) {
            task = record
            message = ""
        }
        tasksRevision++
        return record
    }

    fun exportTaskAsMarkdown(record: TaskRecord): String = Companion.exportTaskAsMarkdown(record)

    fun formatProgressBadge(record: TaskRecord?, isBusy: Boolean): String? =
        Companion.formatProgressBadge(record, isBusy)

    /** Null means a live match. Otherwise return the historical excerpt for display in the sheet. */
    suspend fun reveal(record: TaskRecord, cit: CitationItem): String? {
        val snap = record.adoptedSnapshots[cit.pageId] ?: return "来源已清理"
        val historical = "历史摘录（${java.util.Date(snap.capturedAtMs)}）\n${snap.title}\n${cit.selector.exact}"
        val source = record.selectedTabs[cit.pageId] ?: return historical
        val tab = pool.humanTabs.find { it.tabId == source.tabId } ?: return historical
        val url = record.pageTargets[cit.pageId]
        if (snap.snapshotId != cit.snapshotId || tab.documentId != source.documentId || tab.url != url || tab.isLoading) {
            return historical
        }
        val row = cit.tableRow
        val col = cit.tableColumn
        val result = if (row != null && col != null) {
            val table = snap.tables.singleOrNull { it.anchorId == cit.selector.blockAnchor } ?: return historical
            if (row !in table.rows.indices) return historical
            val label = table.rowLabel(row)
            val args = JSONObject()
                .put("url", url)
                .put("anchor", table.anchorId)
                .put("row", row)
                .put("column", col)
                .put("legacyGrid", table.rowHeaderColumns.isEmpty())
                .put("label", label)
                .put("exact", cit.selector.exact)
                .put("caption", table.caption)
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

    companion object {
        fun formatProgressBadge(record: TaskRecord?, isBusy: Boolean): String? {
            if (!isBusy || record == null) return null
            if (record.state in setOf(TaskState.COMPLETED, TaskState.CANCELLED, TaskState.FAILED)) return null
            if (record.pageTargets.isEmpty()) return null
            return "${record.adoptedSnapshots.size}/${record.pageTargets.size}"
        }

        fun exportTaskAsMarkdown(record: TaskRecord): String = buildString {
            fun escapeCell(raw: String): String =
                raw.replace("\r\n", " ").replace("\n", " ").replace("|", "\\|").trim()

            appendLine("# ${record.question}")
            appendLine()

            val answer = record.finalAnswer
            if (answer != null && answer.markdownSummary.isNotBlank()) {
                appendLine(answer.markdownSummary.trim())
                appendLine()
            }

            val pageIds = record.pageTargets.keys.toList()
            if (answer != null && answer.claims.isNotEmpty() && pageIds.isNotEmpty()) {
                appendLine("## 查证对照表")
                appendLine()
                val headers = listOf("核查项", "结论") + pageIds
                appendLine("| ${headers.joinToString(" | ")} |")
                appendLine("| ${headers.joinToString(" | ") { "---" }} |")
                answer.claims.forEach { claim ->
                    val label = when (claim.judgment) {
                        ClaimJudgment.SUPPORTED -> "一致"
                        ClaimJudgment.CONFLICT -> "冲突"
                        ClaimJudgment.RESTRICTED -> "条件不同"
                        ClaimJudgment.UNVERIFIED -> "待核实"
                    }
                    val pageCells = pageIds.map { page ->
                        val values = claim.citations
                            .filter { it.pageId == page }
                            .map { it.selector.exact.trim() }
                            .filter { it.isNotEmpty() }
                        if (values.isEmpty()) "—" else escapeCell(values.joinToString("；"))
                    }
                    val rowCells = listOf(escapeCell(claim.statement), label) + pageCells
                    appendLine("| ${rowCells.joinToString(" | ")} |")
                }
                appendLine()
            }

            if (answer != null && answer.unverifiedPages.isNotEmpty()) {
                appendLine("> 未就绪/未核实页面：${answer.unverifiedPages.joinToString("、")}")
                appendLine()
            }

            appendLine("## 来源页面")
            appendLine()
            record.pageTargets.forEach { (page, url) ->
                val title = record.adoptedSnapshots[page]?.title?.takeIf { it.isNotBlank() }
                if (title != null) {
                    appendLine("- **$page**：[$title]($url)")
                } else {
                    appendLine("- **$page**：$url")
                }
            }
        }.trimEnd()
    }
}
