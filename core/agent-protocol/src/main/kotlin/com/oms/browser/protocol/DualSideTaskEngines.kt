package com.oms.browser.protocol

import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.page.PageSearchMode
import com.oms.browser.page.PageSearchResult
import com.oms.browser.page.QuoteLocateOutcome
import com.oms.browser.page.TextQuoteLocator
import com.oms.browser.page.TextQuoteSelector

/**
 * Durable storage backing simulating Android SQLite/disk state across `am kill` process restarts.
 * Keeps `BrowserPersistentDiskState` and `QingJianPersistentDiskState` strictly separated (just like two APKs!).
 */
class BrowserPersistentDiskState {
    val pageRecords = LinkedHashMap<String, PageReadRecord>() // key = "$taskId|$pageId"
    val snapshotsById = LinkedHashMap<String, LReadSnapshot>()
    val observationsByPageKey = LinkedHashMap<String, InteractivePageObservation>()
    val stoppedTaskTombstones = LinkedHashMap<String, Pair<String, Long>>() // taskId -> (reason, stoppedAtMs)
    val offlinePendingCancelTaskIds = LinkedHashSet<String>()
    val purgedSnapshotTombstones = LinkedHashMap<String, Long>() // snapshotId -> purgedAtMs
}

class QingJianPersistentDiskState {
    val tasks = LinkedHashMap<String, TaskRecord>()
    val terminalTaskTombstones = LinkedHashMap<String, Pair<TaskState, Long>>() // taskId -> (finalState, ts)
}

/**
 * Browser-side authoritative page & snapshot engine (`com.oms.browser`).
 */
class BrowserAgentEngine(
    private val disk: BrowserPersistentDiskState = BrowserPersistentDiskState(),
    val faultController: FaultInjectionController = FaultInjectionController(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val persistenceFile: java.io.File? = null,
    loadOnInit: Boolean = true,
    private val persistScheduler: ((() -> Unit) -> Unit)? = null
) {
    private val lock = Any()

    @Volatile
    private var diskLoaded: Boolean = !loadOnInit && persistenceFile == null

    init {
        if (loadOnInit) {
            ensureLoaded()
        }
    }

    /** Loads persisted browser state once; safe to invoke from an IO or Binder thread. */
    fun ensureLoaded() {
        if (diskLoaded) return
        synchronized(lock) {
            if (diskLoaded) return
            if (persistenceFile != null) {
                DurableProtocolStoreIo.loadBrowserStateInto(disk, persistenceFile)
            }
            diskLoaded = true
        }
    }

    fun flushToDisk() = synchronized(lock) {
        if (persistenceFile != null) {
            DurableProtocolStoreIo.saveBrowserStateAtomically(disk, persistenceFile)
        }
    }

    internal fun scheduleFlushToDisk() {
        if (persistenceFile == null) return
        val scheduler = persistScheduler
        if (scheduler != null) {
            scheduler { flushToDisk() }
        } else {
            flushToDisk()
        }
    }

    private fun pageKey(taskId: String, pageId: String): String = "$taskId|$pageId"

    fun startRead(
        taskId: String,
        pageId: String,
        targetUrl: String,
        scopePolicy: ScopePolicy
    ): ProtocolCallResult<PageReadRecord> {
        faultController.lastStartReadReplayAction = {
            startReadInternal(taskId, pageId, targetUrl, scopePolicy, bypassReceiptHold = true)
        }
        return startReadInternal(taskId, pageId, targetUrl, scopePolicy, bypassReceiptHold = false)
    }

    private fun startReadInternal(
        taskId: String,
        pageId: String,
        targetUrl: String,
        scopePolicy: ScopePolicy,
        bypassReceiptHold: Boolean
    ): ProtocolCallResult<PageReadRecord> = synchronized(lock) {
        if (scopePolicy.protocolVersion != PROTOCOL_VERSION) {
            return ProtocolCallResult.UnauthorizedScope("Unsupported protocol version: ${scopePolicy.protocolVersion}")
        }
        if (scopePolicy.isExpired(nowMs())) {
            return ProtocolCallResult.UnauthorizedScope("ScopePolicy expired for task $taskId")
        }
        if (!scopePolicy.isUrlAllowed(targetUrl)) {
            return ProtocolCallResult.UnauthorizedScope("Target URL outside ScopePolicy allowedHosts: $targetUrl")
        }

        // Tombstone wins even if `stopReads` arrived BEFORE or AFTER `startRead`!
        disk.stoppedTaskTombstones[taskId]?.let { (reason, _) ->
            val key = pageKey(taskId, pageId)
            val prev = disk.pageRecords[key]
            val stoppedRec = if (prev != null) {
                prev.copy(state = PageReadState.STOPPED, pauseOrErrorReason = reason, updatedAtMs = nowMs())
            } else {
                PageReadRecord(
                    taskId = taskId,
                    pageId = pageId,
                    targetUrl = targetUrl.trim(),
                    scopePolicy = scopePolicy,
                    pageVersion = 1L,
                    state = PageReadState.STOPPED,
                    pauseOrErrorReason = reason,
                    updatedAtMs = nowMs()
                ).also { disk.pageRecords[key] = it }
            }
            return ProtocolCallResult.Ok(stoppedRec)
        }

        val key = pageKey(taskId, pageId)
        val existing = disk.pageRecords[key]
        if (existing != null) {
            if (existing.targetUrl != targetUrl.trim()) {
                return ProtocolCallResult.Conflict(
                    "PageId $pageId in task $taskId already bound to ${existing.targetUrl}, cannot rebind to $targetUrl"
                )
            }
            // Idempotent replay: return existing record WITHOUT triggering an extra page load/capture!
            return if (!bypassReceiptHold && faultController.holdStartReadReceipt) {
                ProtocolCallResult.ReceiptHeldTimeout("Simulated startRead receipt timeout after registration")
            } else {
                ProtocolCallResult.Ok(existing)
            }
        }

        val created = PageReadRecord(
            taskId = taskId,
            pageId = pageId,
            targetUrl = targetUrl.trim(),
            scopePolicy = scopePolicy,
            pageVersion = 1L,
            state = PageReadState.REGISTERED,
            updatedAtMs = nowMs()
        )
        disk.pageRecords[key] = created
        scheduleFlushToDisk()

        if (!bypassReceiptHold && faultController.holdStartReadReceipt) {
            return ProtocolCallResult.ReceiptHeldTimeout("Simulated startRead receipt timeout after registration")
        }
        return ProtocolCallResult.Ok(created)
    }

    fun getRead(taskId: String, pageId: String): Pair<PageReadRecord?, LReadSnapshot?> = synchronized(lock) {
        val rec = disk.pageRecords[pageKey(taskId, pageId)] ?: return null to null
        val snap = rec.snapshotId?.let { disk.snapshotsById[it] }
        rec to snap
    }

    fun allPageRecordsSnapshot(): List<PageReadRecord> = synchronized(lock) {
        disk.pageRecords.values.sortedByDescending { it.updatedAtMs }
    }

    fun markPageWaitingLogin(taskId: String, pageId: String, loginHost: String): PageReadRecord? = synchronized(lock) {
        val key = pageKey(taskId, pageId)
        val cur = disk.pageRecords[key] ?: return null
        if (taskId in disk.stoppedTaskTombstones || cur.state == PageReadState.STOPPED) return cur
        val updated = cur.copy(
            pageVersion = cur.pageVersion + 1,
            state = PageReadState.WAITING_USER_LOGIN,
            pauseOrErrorReason = "需要本人在浏览器登录 ($loginHost)",
            updatedAtMs = nowMs()
        )
        disk.pageRecords[key] = updated
        scheduleFlushToDisk()
        updated
    }

    fun markPageRetryableProxyError(taskId: String, pageId: String, reason: String): PageReadRecord? = synchronized(lock) {
        val key = pageKey(taskId, pageId)
        val cur = disk.pageRecords[key] ?: return null
        if (taskId in disk.stoppedTaskTombstones || cur.state == PageReadState.STOPPED) return cur
        val updated = cur.copy(
            pageVersion = cur.pageVersion + 1,
            state = PageReadState.RETRYABLE_ERROR,
            pauseOrErrorReason = reason,
            updatedAtMs = nowMs()
        )
        disk.pageRecords[key] = updated
        scheduleFlushToDisk()
        updated
    }

    /**
     * Seals an immutable `L-Read` snapshot for `(taskId, pageId)`.
     * Verifies final redirected URL is still within [ScopePolicy]; if redirected out of scope, suspends!
     */
    fun sealPageSnapshot(
        taskId: String,
        pageId: String,
        finalUrl: String,
        snapshot: LReadSnapshot,
        quotes: List<TextQuoteSelector> = emptyList(),
        coordinatorHook: ((String, String, LReadSnapshot) -> Unit)? = null
    ): ProtocolCallResult<PageReadRecord> {
        val updatedRecord: PageReadRecord
        synchronized(lock) {
            val key = pageKey(taskId, pageId)
            val cur = disk.pageRecords[key]
                ?: return ProtocolCallResult.Conflict("Unregistered page ($taskId, $pageId)")
            if (taskId in disk.stoppedTaskTombstones || cur.state == PageReadState.STOPPED) {
                return ProtocolCallResult.Ok(cur.copy(state = PageReadState.STOPPED))
            }
            if (cur.scopePolicy.isExpired(nowMs())) {
                return ProtocolCallResult.UnauthorizedScope("Scope expired before sealing snapshot")
            }
            if (!cur.scopePolicy.isUrlAllowed(finalUrl)) {
                val paused = cur.copy(
                    pageVersion = cur.pageVersion + 1,
                    state = PageReadState.WAITING_USER_CONFIRM,
                    pauseOrErrorReason = "页面跳转到未授权域名: $finalUrl",
                    updatedAtMs = nowMs()
                )
                disk.pageRecords[key] = paused
                return ProtocolCallResult.UnauthorizedScope("Redirected outside authorized hosts: $finalUrl")
            }

            disk.snapshotsById[snapshot.snapshotId] = snapshot
            updatedRecord = cur.copy(
                pageVersion = cur.pageVersion + 1,
                state = PageReadState.READY,
                pauseOrErrorReason = "",
                captureAttemptCount = cur.captureAttemptCount + 1,
                snapshotId = snapshot.snapshotId,
                completeness = snapshot.completeness,
                quotes = quotes.associateBy { it.quoteId },
                updatedAtMs = nowMs()
            )
            disk.pageRecords[key] = updatedRecord
            scheduleFlushToDisk()
        }

        if (coordinatorHook != null) {
            if (faultController.shouldHoldEvidence(pageId) || faultController.ipcChannelOffline) {
                faultController.enqueueHeldEvidence {
                    val stillStopped = synchronized(lock) { taskId in disk.stoppedTaskTombstones }
                    if (!stillStopped) {
                        coordinatorHook(taskId, pageId, snapshot)
                    }
                }
            } else {
                coordinatorHook(taskId, pageId, snapshot)
            }
        }
        return ProtocolCallResult.Ok(updatedRecord)
    }

    fun registerLocalSelectionOrPageSnapshot(snapshot: LReadSnapshot) = synchronized(lock) {
        disk.snapshotsById[snapshot.snapshotId] = snapshot
    }

    fun searchInPage(
        taskId: String,
        pageId: String,
        snapshotId: String,
        query: String,
        mode: PageSearchMode
    ): PageSearchResult? = synchronized(lock) {
        val rec = disk.pageRecords[pageKey(taskId, pageId)] ?: return null
        if (rec.snapshotId != snapshotId) return null
        val snap = disk.snapshotsById[snapshotId] ?: return null
        TextQuoteLocator.searchInSnapshot(snap, query, mode)
    }

    fun showSource(
        taskId: String,
        pageId: String,
        snapshotId: String,
        quoteId: String,
        currentLivePageBlocks: List<PageBlock>? = null
    ): ShowSourceResult = synchronized(lock) {
        if (snapshotId in disk.purgedSnapshotTombstones) {
            return ShowSourceResult.SourcePurged(pageId, "来源摘录已按保留期清理")
        }
        val snap = disk.snapshotsById[snapshotId]
            ?: return ShowSourceResult.SourcePurged(pageId, "未找到来源快照 ($snapshotId)")
        val rec = disk.pageRecords[pageKey(taskId, pageId)]
        val selector = rec?.quotes?.get(quoteId) ?: snap.blocks.firstOrNull()?.let { firstBlk ->
            TextQuoteLocator.createSelectorFromBlock(quoteId, firstBlk, firstBlk.plainText.take(40))
        } ?: return ShowSourceResult.SourcePurged(pageId, "未找到引文锚点 ($quoteId)")

        val blocksToSearch = currentLivePageBlocks ?: snap.blocks
        return when (val loc = TextQuoteLocator.locateInBlocks(blocksToSearch, selector, snap.capturedAtMs)) {
            is QuoteLocateOutcome.LocatedUnique -> ShowSourceResult.HighlightedInPage(pageId, loc)
            is QuoteLocateOutcome.FallbackHistoricalQuote -> ShowSourceResult.HistoricalFallbackShown(pageId, loc)
        }
    }

    fun stopReads(taskId: String, reason: String): List<PageReadRecord> = synchronized(lock) {
        disk.stoppedTaskTombstones[taskId] = reason to nowMs()
        val affected = ArrayList<PageReadRecord>()
        for ((k, rec) in disk.pageRecords.entries) {
            if (rec.taskId == taskId && rec.state != PageReadState.READY && rec.state != PageReadState.STOPPED) {
                val stopped = rec.copy(
                    pageVersion = rec.pageVersion + 1,
                    state = PageReadState.STOPPED,
                    pauseOrErrorReason = reason,
                    updatedAtMs = nowMs()
                )
                disk.pageRecords[k] = stopped
                affected.add(stopped)
            }
        }
        scheduleFlushToDisk()
        affected
    }

    /**
     * User clicks Cancel inside Browser UI (`P4-6`): stops local reads immediately even when QingJian is offline!
     */
    fun cancelFromBrowserUi(
        taskId: String,
        coordinator: QingJianTaskCoordinator?
    ): ProtocolCallResult<TaskRecord> {
        stopReads(taskId, "USER_CANCELLED_IN_BROWSER")
        if (coordinator == null || faultController.ipcChannelOffline) {
            synchronized(lock) {
                disk.offlinePendingCancelTaskIds.add(taskId)
                scheduleFlushToDisk()
            }
            return ProtocolCallResult.OfflinePendingSync("取消待同步")
        }
        synchronized(lock) {
            disk.offlinePendingCancelTaskIds.remove(taskId)
            scheduleFlushToDisk()
        }
        return ProtocolCallResult.Ok(coordinator.cancelTask(taskId, "USER_CANCELLED_IN_BROWSER"))
    }

    fun hasPendingOfflineCancel(taskId: String): Boolean = synchronized(lock) {
        taskId in disk.offlinePendingCancelTaskIds
    }

    fun syncPendingOfflineCancelsTo(coordinator: QingJianTaskCoordinator): List<TaskRecord> {
        if (faultController.ipcChannelOffline) return emptyList()
        val pending = synchronized(lock) {
            val copy = disk.offlinePendingCancelTaskIds.toList()
            disk.offlinePendingCancelTaskIds.clear()
            scheduleFlushToDisk()
            copy
        }
        return pending.map { tid ->
            coordinator.cancelTask(tid, "SYNCED_OFFLINE_BROWSER_CANCEL")
        }
    }

    // L2 & L3 Controlled Observation & Guarded Actions
    fun updateInteractiveObservation(taskId: String, pageId: String, observation: InteractivePageObservation) = synchronized(lock) {
        disk.observationsByPageKey[pageKey(taskId, pageId)] = observation
    }

    fun observePage(taskId: String, pageId: String): InteractivePageObservation? = synchronized(lock) {
        disk.observationsByPageKey[pageKey(taskId, pageId)]
    }

    fun actOnPage(
        taskId: String,
        pageId: String,
        expectedRevision: Long,
        command: PageActionCommand
    ): ActOnPageVerdict = synchronized(lock) {
        if (taskId in disk.stoppedTaskTombstones) {
            return ActOnPageVerdict.RejectedStoppedOrInvalid("Task $taskId has been stopped")
        }
        val key = pageKey(taskId, pageId)
        val rec = disk.pageRecords[key]
            ?: return ActOnPageVerdict.RejectedStoppedOrInvalid("Page $pageId not registered")
        if (rec.scopePolicy.capabilityLevel < CapabilityLevel.L2_SCOPED_NAV) {
            return ActOnPageVerdict.RejectedStoppedOrInvalid("Scope capability ${rec.scopePolicy.capabilityLevel} does not permit actOnPage")
        }
        val obs = disk.observationsByPageKey[key]
            ?: return ActOnPageVerdict.RejectedStoppedOrInvalid("No active observation for $pageId")

        // Guardrail 1: Stale snapshotRevision check
        if (obs.snapshotRevision != expectedRevision) {
            return ActOnPageVerdict.StaleSnapshot(expectedRevision, obs.snapshotRevision)
        }

        // Guardrail 2: Out-of-scope domain navigation check
        val targetNextUrl = command.resultingUrlHint
        if (!targetNextUrl.isNullOrBlank() && !rec.scopePolicy.isUrlAllowed(targetNextUrl)) {
            disk.pageRecords[key] = rec.copy(
                pageVersion = rec.pageVersion + 1,
                state = PageReadState.WAITING_USER_CONFIRM,
                pauseOrErrorReason = "待确认跨出授权域名: $targetNextUrl",
                updatedAtMs = nowMs()
            )
            return ActOnPageVerdict.SuspendedOutOfScopeHost(targetNextUrl)
        }

        // Guardrail 3: L3 Sensitive button / password / external submit hard-interception
        if (command.elementId.isNotEmpty()) {
            val node = obs.nodes.firstOrNull { it.elementId == command.elementId }
                ?: return ActOnPageVerdict.RejectedStoppedOrInvalid("Unknown elementId ${command.elementId}")
            if (!node.href.isBlank() && !rec.scopePolicy.isUrlAllowed(node.href)) {
                disk.pageRecords[key] = rec.copy(
                    pageVersion = rec.pageVersion + 1,
                    state = PageReadState.WAITING_USER_CONFIRM,
                    pauseOrErrorReason = "链接跨出授权域: ${node.href}",
                    updatedAtMs = nowMs()
                )
                return ActOnPageVerdict.SuspendedOutOfScopeHost(node.href)
            }
            if (node.isSensitiveL3Action || obs.isLoginOrCaptchaWall) {
                disk.pageRecords[key] = rec.copy(
                    pageVersion = rec.pageVersion + 1,
                    state = PageReadState.WAITING_USER_CONFIRM,
                    pauseOrErrorReason = "命中敏感操作需本人确认: ${node.label}",
                    updatedAtMs = nowMs()
                )
                return ActOnPageVerdict.SuspendedL3ConfirmRequired(node.elementId, node.label)
            }
        }

        val nextRev = obs.snapshotRevision + 1
        disk.observationsByPageKey[key] = obs.copy(snapshotRevision = nextRev)
        ActOnPageVerdict.Executed(nextRev)
    }

    fun purgeExpiredSnapshots(
        activeTtlMs: Long = DEFAULT_ACTIVE_SNAPSHOT_TTL_MS,
        tombstoneTtlMs: Long = DEFAULT_TOMBSTONE_TTL_MS
    ): Int = synchronized(lock) {
        val current = nowMs()
        var purged = 0
        val iter = disk.snapshotsById.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (current - entry.value.capturedAtMs > activeTtlMs) {
                disk.purgedSnapshotTombstones[entry.key] = current
                iter.remove()
                purged++
            }
        }
        val removedStopped = disk.stoppedTaskTombstones.entries.removeIf { current - it.value.second > tombstoneTtlMs }
        val removedPurged = disk.purgedSnapshotTombstones.entries.removeIf { current - it.value > tombstoneTtlMs }
        val removedOldRecords = disk.pageRecords.entries.removeIf {
            it.value.state == PageReadState.STOPPED && current - it.value.updatedAtMs > tombstoneTtlMs
        }
        if (purged > 0 || removedStopped || removedPurged || removedOldRecords) {
            scheduleFlushToDisk()
        }
        purged
    }

    fun purgedSnapshotIdsSnapshot(): Set<String> = synchronized(lock) {
        disk.purgedSnapshotTombstones.keys.toSet()
    }
}

/**
 * QingJian-side authoritative task coordinator (`com.oms.client` / `omsd`).
 */
class QingJianTaskCoordinator(
    private val disk: QingJianPersistentDiskState = QingJianPersistentDiskState(),
    private val browserEngine: BrowserAgentEngine,
    val faultController: FaultInjectionController = browserEngine.faultController,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val persistenceFile: java.io.File? = null,
    loadOnInit: Boolean = true,
    private val persistScheduler: ((() -> Unit) -> Unit)? = null
) {
    private val lock = Any()

    @Volatile
    private var diskLoaded: Boolean = !loadOnInit && persistenceFile == null

    init {
        if (loadOnInit) {
            ensureLoaded()
        }
    }

    /** Loads persisted coordinator state once; safe to invoke from an IO thread. */
    fun ensureLoaded() {
        if (diskLoaded) return
        synchronized(lock) {
            if (diskLoaded) return
            if (persistenceFile != null) {
                DurableProtocolStoreIo.loadCoordinatorStateInto(disk, persistenceFile)
            }
            diskLoaded = true
        }
    }

    fun flushToDisk() = synchronized(lock) {
        if (persistenceFile != null) {
            DurableProtocolStoreIo.saveCoordinatorStateAtomically(disk, persistenceFile)
        }
    }

    private fun scheduleFlushToDisk() {
        if (persistenceFile == null) return
        val scheduler = persistScheduler
        if (scheduler != null) {
            scheduler { flushToDisk() }
        } else {
            flushToDisk()
        }
    }

    fun allTasksSnapshot(): List<TaskRecord> = synchronized(lock) {
        disk.tasks.values.sortedByDescending { it.updatedAtMs }
    }

    fun startSelectionOrPageQA(
        taskId: String,
        scenario: TaskScenario,
        question: String,
        snapshot: LReadSnapshot,
        scopePolicy: ScopePolicy,
        requestedTarget: ProcessingTarget,
        conversationId: String = ""
    ): ProtocolCallResult<TaskRecord> = synchronized(lock) {
        require(scenario == TaskScenario.SELECTION_QA || scenario == TaskScenario.PAGE_QA)
        if (!scopePolicy.isProcessingTargetAllowed(requestedTarget)) {
            return ProtocolCallResult.UnauthorizedScope(
                "ProcessingTarget $requestedTarget rejected by user ScopePolicy (${scopePolicy.allowedProcessingTargets})"
            )
        }
        val existing = disk.tasks[taskId]
        if (existing != null) {
            val existingSnapId = existing.adoptedSnapshots.values.firstOrNull()?.snapshotId
            if (existing.question != question.trim() || existingSnapId != snapshot.snapshotId) {
                return ProtocolCallResult.Conflict("Task $taskId already exists with different question or snapshot")
            }
            return ProtocolCallResult.Ok(existing)
        }

        browserEngine.registerLocalSelectionOrPageSnapshot(snapshot)
        browserEngine.scheduleFlushToDisk()
        val targets = linkedMapOf("P1" to snapshot.canonicalUrl)
        val adopted = linkedMapOf("P1" to snapshot)
        val created = TaskRecord(
            taskId = taskId,
            conversationId = conversationId,
            scenario = scenario,
            question = question.trim(),
            scopePolicy = scopePolicy,
            requestedTarget = requestedTarget,
            pageTargets = targets,
            taskVersion = 1L,
            state = TaskState.ACCEPTED,
            adoptedSnapshots = adopted,
            updatedAtMs = nowMs()
        )
        disk.tasks[taskId] = created
        scheduleFlushToDisk()
        ProtocolCallResult.Ok(created)
    }

    fun createMultiPageVerificationTask(
        taskId: String,
        question: String,
        pageTargets: LinkedHashMap<String, String>, // e.g. "A" -> urlA, "B" -> urlB
        scopePolicy: ScopePolicy,
        requestedTarget: ProcessingTarget = ProcessingTarget.ON_DEVICE,
        conversationId: String = "",
        selectedTabs: Map<String, SelectedTabSource> = emptyMap()
    ): ProtocolCallResult<TaskRecord> = synchronized(lock) {
        if (!scopePolicy.isProcessingTargetAllowed(requestedTarget)) {
            return ProtocolCallResult.UnauthorizedScope("ProcessingTarget $requestedTarget not allowed")
        }
        val existing = disk.tasks[taskId]
        if (existing != null) {
            if (existing.question != question.trim() || existing.pageTargets != pageTargets ||
                existing.selectedTabs != selectedTabs || existing.requestedTarget != requestedTarget) {
                return ProtocolCallResult.Conflict("Task $taskId already registered with different parameters")
            }
            return ProtocolCallResult.Ok(existing)
        }
        for ((_, url) in pageTargets) {
            if (!scopePolicy.isUrlAllowed(url)) {
                return ProtocolCallResult.UnauthorizedScope("URL outside ScopePolicy: $url")
            }
        }
        val created = TaskRecord(
            taskId = taskId,
            conversationId = conversationId,
            scenario = TaskScenario.MULTI_PAGE_VERIFY,
            question = question.trim(),
            scopePolicy = scopePolicy,
            requestedTarget = requestedTarget,
            pageTargets = LinkedHashMap(pageTargets),
            selectedTabs = selectedTabs.toMap(),
            taskVersion = 1L,
            state = TaskState.COLLECTING,
            updatedAtMs = nowMs()
        )
        disk.tasks[taskId] = created
        scheduleFlushToDisk()
        ProtocolCallResult.Ok(created)
    }

    fun dispatchReadsToBrowser(taskId: String): Map<String, ProtocolCallResult<PageReadRecord>> {
        val task = synchronized(lock) { disk.tasks[taskId] } ?: return emptyMap()
        val results = LinkedHashMap<String, ProtocolCallResult<PageReadRecord>>()
        for ((pageId, url) in task.pageTargets) {
            val alreadyAdopted = synchronized(lock) { pageId in (disk.tasks[taskId]?.adoptedSnapshots ?: emptyMap()) }
            if (alreadyAdopted) continue
            val (knownPageRec, knownSnap) = browserEngine.getRead(taskId, pageId)
            if (knownPageRec?.state == PageReadState.READY && knownSnap != null) {
                onPageEvidenceDelivered(taskId, pageId, knownSnap)
                results[pageId] = ProtocolCallResult.Ok(knownPageRec)
            } else {
                results[pageId] = browserEngine.startRead(taskId, pageId, url, task.scopePolicy)
            }
        }
        return results
    }

    /**
     * Reconciles task after dual-process death (`P4-1 / P4-2`):
     * Reuses already saved `SA` snapshot (`captureAttemptCount` stays 1!) and only surfaces remaining pages!
     */
    fun recoverTaskAfterRestart(taskId: String): TaskRecord? {
        val cur = synchronized(lock) { disk.tasks[taskId] } ?: return null
        if (cur.state in setOf(TaskState.COMPLETED, TaskState.CANCELLED, TaskState.FAILED)) {
            return cur
        }
        for ((pageId, _) in cur.pageTargets) {
            if (pageId in cur.adoptedSnapshots) continue
            val (rec, snap) = browserEngine.getRead(taskId, pageId)
            if (rec?.state == PageReadState.READY && snap != null) {
                onPageEvidenceDelivered(taskId, pageId, snap)
            } else if (rec?.state in setOf(PageReadState.WAITING_USER_LOGIN, PageReadState.WAITING_USER_CONFIRM, PageReadState.RETRYABLE_ERROR)) {
                synchronized(lock) {
                    val latest = disk.tasks[taskId] ?: return@synchronized
                    if (latest.state !in setOf(TaskState.COMPLETED, TaskState.CANCELLED)) {
                        disk.tasks[taskId] = latest.copy(
                            taskVersion = latest.taskVersion + 1,
                            state = TaskState.WAITING_USER,
                            pauseOrErrorReason = rec?.pauseOrErrorReason.orEmpty(),
                            updatedAtMs = nowMs()
                        )
                    }
                }
            }
        }
        return synchronized(lock) { disk.tasks[taskId] }
    }

    fun onPageEvidenceDelivered(taskId: String, pageId: String, snapshot: LReadSnapshot): Boolean = synchronized(lock) {
        val cur = disk.tasks[taskId] ?: return false
        // P4-4 & P4-7: Terminal states or frozen partial evidence NEVER adopt late snapshots!
        if (cur.state == TaskState.CANCELLED || cur.state == TaskState.COMPLETED || cur.frozenEvidencePageIds != null) {
            disk.tasks[taskId] = cur.copy(
                unadoptedLatePageIds = cur.unadoptedLatePageIds + pageId,
                updatedAtMs = nowMs()
            )
            return false
        }
        val nextAdopted = LinkedHashMap(cur.adoptedSnapshots)
        nextAdopted[pageId] = snapshot
        val allReady = cur.pageTargets.keys.all { it in nextAdopted }
        disk.tasks[taskId] = cur.copy(
            taskVersion = cur.taskVersion + 1,
            state = if (allReady) TaskState.GENERATING else cur.state,
            adoptedSnapshots = nextAdopted,
            updatedAtMs = nowMs()
        )
        scheduleFlushToDisk()
        true
    }

    /**
     * Generates and commits the single authoritative answer (`P4-5` & `P4-7` safe).
     * If an answer is already saved (e.g. UI crashed before seeing receipt), returns existing answer WITHOUT invoking model again!
     */
    fun generateAndCommitAnswer(
        taskId: String,
        onlyAvailableEvidence: Boolean = false,
        answerBuilder: (TaskRecord, Map<String, LReadSnapshot>, List<String>) -> VerifiedAnswer
    ): TaskRecord? {
        val snapshotForModel: Triple<TaskRecord, Map<String, LReadSnapshot>, List<String>> = synchronized(lock) {
            val cur = disk.tasks[taskId] ?: return null
            if (cur.state == TaskState.COMPLETED && cur.finalAnswer != null) {
                return cur // Never re-generate if finalAnswer already persisted!
            }
            if (cur.state == TaskState.CANCELLED) {
                return cur
            }
            val frozenPages = if (onlyAvailableEvidence) {
                cur.adoptedSnapshots.keys.toSet()
            } else {
                cur.pageTargets.keys.toSet()
            }
            if (onlyAvailableEvidence) {
                browserEngine.stopReads(taskId, "PARTIAL_ANSWER_CHOSEN")
            }
            val missingPages = cur.pageTargets.keys.filter { it !in cur.adoptedSnapshots }
            val generating = cur.copy(
                taskVersion = cur.taskVersion + 1,
                state = TaskState.GENERATING,
                frozenEvidencePageIds = if (onlyAvailableEvidence || cur.selectedTabs.isNotEmpty()) frozenPages else cur.frozenEvidencePageIds,
                modelInvocationCount = cur.modelInvocationCount + 1,
                updatedAtMs = nowMs()
            )
            disk.tasks[taskId] = generating
            scheduleFlushToDisk()
            Triple(generating, LinkedHashMap(generating.adoptedSnapshots), missingPages)
        }

        val candidateAnswer = answerBuilder(snapshotForModel.first, snapshotForModel.second, snapshotForModel.third)

        val commitBlock = {
            synchronized(lock) {
                val latest = disk.tasks[taskId]
                // Single-transaction CAS: if CANCELLED arrived while model was running (`P4-5`), drop answer!
                if (latest != null && latest.state != TaskState.CANCELLED && latest.finalAnswer == null) {
                    // Validate every citation belongs to adopted snapshots of this task!
                    val validSnapIds = latest.adoptedSnapshots.values.map { it.snapshotId }.toSet()
                    val allCitationsValid = candidateAnswer.claims.flatMap { it.citations }
                        .all { it.snapshotId in validSnapIds }
                    require(allCitationsValid) { "Answer cited unverified snapshot outside task $taskId" }

                    val done = latest.copy(
                        taskVersion = latest.taskVersion + 1,
                        state = TaskState.COMPLETED,
                        finalAnswer = candidateAnswer,
                        answerPublishCount = latest.answerPublishCount + 1,
                        updatedAtMs = nowMs()
                    )
                    disk.tasks[taskId] = done
                    disk.terminalTaskTombstones[taskId] = TaskState.COMPLETED to nowMs()
                    scheduleFlushToDisk()
                }
            }
        }

        if (faultController.holdModelAnswerCommit) {
            faultController.enqueueHeldModelCommit(commitBlock)
        } else {
            commitBlock()
        }
        return synchronized(lock) { disk.tasks[taskId] }
    }

    /**
     * Authoritative serial adjudication between `COMPLETED` and `CANCELLED` (`P4-4`, `P4-5`, `P4-6` & Reverse Control).
     */
    fun cancelTask(taskId: String, reason: String = "USER_CANCELLED", stopInFlight: () -> Unit = {}): TaskRecord = synchronized(lock) {
        val cur = disk.tasks[taskId]
            ?: throw IllegalArgumentException("Unknown taskId: $taskId")
        // Reverse order control: if `COMPLETED` committed first, preserve the single existing answer!
        if (cur.state == TaskState.COMPLETED && cur.finalAnswer != null) {
            return cur
        }
        if (cur.state == TaskState.CANCELLED) {
            return cur
        }
        // Close the transport gate under the same lock that arbitrates answer publication,
        // before stopping reads or writing either store.
        stopInFlight()
        browserEngine.stopReads(taskId, reason)
        val cancelled = cur.copy(
            taskVersion = cur.taskVersion + 1,
            state = TaskState.CANCELLED,
            pauseOrErrorReason = reason,
            finalAnswer = null,
            updatedAtMs = nowMs()
        )
        disk.tasks[taskId] = cancelled
        disk.terminalTaskTombstones[taskId] = TaskState.CANCELLED to nowMs()
        scheduleFlushToDisk()
        cancelled
    }

    fun getTask(taskId: String): TaskRecord? = synchronized(lock) {
        disk.tasks[taskId]
    }

    fun totalTaskCount(): Int = synchronized(lock) { disk.tasks.size }
}
