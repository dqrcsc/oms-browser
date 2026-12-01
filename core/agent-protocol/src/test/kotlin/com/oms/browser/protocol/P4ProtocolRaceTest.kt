package com.oms.browser.protocol

import com.oms.browser.page.InteractiveNode
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.page.TextQuoteLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * G0 Mandatory Deterministic Test Suite covering P3-4, P4-1 through P4-7, Reverse-Order Control,
 * L2/L3 `snapshotRevision` & Sensitive Action Guardrails, and TTL Snapshot Purge.
 */
class P4ProtocolRaceTest {

    private val fakeClock = AtomicLong(1_764_000_000_000L)

    private val defaultScope = ScopePolicy(
        capabilityLevel = CapabilityLevel.L2_SCOPED_NAV,
        allowedHosts = setOf("release.example.com", "help.example.com"),
        allowedProcessingTargets = setOf(ProcessingTarget.ON_DEVICE, ProcessingTarget.MAC_OMSD)
    )

    private fun makeSnapshot(id: String, url: String, title: String, sentence: String): LReadSnapshot {
        return LReadSnapshot(
            snapshotId = id,
            canonicalUrl = url,
            title = title,
            capturedAtMs = fakeClock.get(),
            blocks = listOf(PageBlock("b001", "p", sentence))
        )
    }

    private fun buildSimpleAnswer(
        task: TaskRecord,
        adopted: Map<String, LReadSnapshot>,
        missing: List<String>
    ): VerifiedAnswer {
        val claims = ArrayList<ClaimItem>()
        adopted["A"]?.let { sa ->
            val q = TextQuoteLocator.createSelectorFromBlock("EA", sa.blocks.first(), sa.blocks.first().plainText)
            claims.add(ClaimItem("支持离线阅读", ClaimJudgment.SUPPORTED, listOf(CitationItem("A", sa.snapshotId, q))))
        }
        if ("B" in adopted) {
            val sb = adopted.getValue("B")
            val q = TextQuoteLocator.createSelectorFromBlock("EB", sb.blocks.first(), sb.blocks.first().plainText)
            claims.add(ClaimItem("安卓首次使用需联网下载", ClaimJudgment.RESTRICTED, listOf(CitationItem("B", sb.snapshotId, q))))
        } else {
            claims.add(ClaimItem("安卓首次使用条件尚未核实", ClaimJudgment.UNVERIFIED))
        }
        val summary = claims.joinToString("；") { it.statement }
        return VerifiedAnswer(
            answerId = "ANS-${task.taskId}-${task.modelInvocationCount}",
            taskId = task.taskId,
            markdownSummary = summary,
            claims = claims,
            adoptedSnapshotIds = adopted.values.map { it.snapshotId },
            unverifiedPages = missing,
            processingTargetUsed = task.requestedTarget,
            publishedAtMs = fakeClock.get()
        )
    }

    @Test
    fun `P3-4 ScopePolicy blocks unauthorized target hosts and disallowed cloud model routing`() {
        val browserDisk = BrowserPersistentDiskState()
        val qjDisk = QingJianPersistentDiskState()
        val browser = BrowserAgentEngine(browserDisk, nowMs = fakeClock::get)
        val coordinator = QingJianTaskCoordinator(qjDisk, browser, nowMs = fakeClock::get)

        // 1. Out-of-scope URL rejected
        val outOfScope = browser.startRead("T-SEC", "P1", "https://evil.attacker.org/steal", defaultScope)
        assertTrue(outOfScope is ProtocolCallResult.UnauthorizedScope)

        // 2. Local-only policy rejects CLOUD_PROVIDER
        val snap = makeSnapshot("S-LOCAL", "https://release.example.com/v2", "发布说明", "机密内测说明")
        val cloudAttempt = coordinator.startSelectionOrPageQA(
            taskId = "Q-CLOUD-DENY",
            scenario = TaskScenario.PAGE_QA,
            question = "总结内测计划",
            snapshot = snap,
            scopePolicy = defaultScope, // only ON_DEVICE & MAC_OMSD allowed
            requestedTarget = ProcessingTarget.CLOUD_PROVIDER
        )
        assertTrue(cloudAttempt is ProtocolCallResult.UnauthorizedScope)
        assertEquals(0, coordinator.totalTaskCount())
    }

    @Test
    fun `P4-1 and P4-2 dual-process kill reuses A snapshot with zero re-fetch and resumes only B`() {
        val browserDisk = BrowserPersistentDiskState()
        val qjDisk = QingJianPersistentDiskState()
        val faults = FaultInjectionController()

        // --- Process Generation 1 (Before `am kill`) ---
        run {
            val browser1 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
            val coord1 = QingJianTaskCoordinator(qjDisk, browser1, faults, fakeClock::get)

            coord1.createMultiPageVerificationTask(
                taskId = "T-RECOVER-1",
                question = "安卓是否支持离线阅读，首次使用有什么条件？",
                pageTargets = linkedMapOf(
                    "A" to "https://release.example.com/notes",
                    "B" to "https://help.example.com/android"
                ),
                scopePolicy = defaultScope
            )
            coord1.dispatchReadsToBrowser("T-RECOVER-1")

            val snapA = makeSnapshot("SA-1", "https://release.example.com/notes", "发布说明", "新增离线阅读")
            val selectorA = TextQuoteLocator.createSelectorFromBlock("EA", snapA.blocks.first(), "新增离线阅读")
            browser1.sealPageSnapshot(
                "T-RECOVER-1",
                "A",
                "https://release.example.com/notes",
                snapA,
                listOf(selectorA),
                coord1::onPageEvidenceDelivered
            )
            browser1.markPageWaitingLogin("T-RECOVER-1", "B", "id.help.example.com")

            assertEquals(1, browser1.getRead("T-RECOVER-1", "A").first?.captureAttemptCount)
            assertNull(coord1.getTask("T-RECOVER-1")?.finalAnswer)
        }

        // --- Process Generation 2 (Both `com.oms.browser` and `com.oms.client` killed and cold-restarted!) ---
        val browser2 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
        val coord2 = QingJianTaskCoordinator(qjDisk, browser2, faults, fakeClock::get)

        val recovered = coord2.recoverTaskAfterRestart("T-RECOVER-1")
        assertNotNull(recovered)
        assertEquals(TaskState.WAITING_USER, recovered!!.state)
        assertEquals("SA-1", recovered.adoptedSnapshots["A"]?.snapshotId)
        assertEquals(1, browser2.getRead("T-RECOVER-1", "A").first?.captureAttemptCount)

        // User completes login on B in foreground MutableContextWrapper WebView and taps "继续读取"
        val snapB = makeSnapshot("SB-1", "https://help.example.com/android", "安卓帮助", "安卓首次使用需联网下载")
        val selectorB = TextQuoteLocator.createSelectorFromBlock("EB", snapB.blocks.first(), "安卓首次使用需联网下载")
        browser2.sealPageSnapshot(
            "T-RECOVER-1",
            "B",
            "https://help.example.com/android",
            snapB,
            listOf(selectorB),
            coord2::onPageEvidenceDelivered
        )

        val completed = coord2.generateAndCommitAnswer("T-RECOVER-1", onlyAvailableEvidence = false, ::buildSimpleAnswer)
        assertNotNull(completed?.finalAnswer)
        assertEquals(TaskState.COMPLETED, completed!!.state)
        assertEquals(1, completed.answerPublishCount)
        assertEquals("A MUST NOT be re-captured", 1, browser2.getRead("T-RECOVER-1", "A").first?.captureAttemptCount)
        assertEquals(1, browser2.getRead("T-RECOVER-1", "B").first?.captureAttemptCount)
        assertEquals(1, coord2.totalTaskCount())

        // Both citations jump back cleanly
        assertTrue(browser2.showSource("T-RECOVER-1", "A", "SA-1", "EA") is ShowSourceResult.HighlightedInPage)
        assertTrue(browser2.showSource("T-RECOVER-1", "B", "SB-1", "EB") is ShowSourceResult.HighlightedInPage)
    }

    @Test
    fun `P4-3 dropped startRead receipt plus process restart plus 3x replay stays strictly idempotent and rejects URL mutation`() {
        val browserDisk = BrowserPersistentDiskState()
        val qjDisk = QingJianPersistentDiskState()
        val faults = FaultInjectionController()

        val browser1 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
        val coord1 = QingJianTaskCoordinator(qjDisk, browser1, faults, fakeClock::get)

        coord1.createMultiPageVerificationTask(
            taskId = "T-IDEM",
            question = "查证问题",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a", "B" to "https://help.example.com/b"),
            scopePolicy = defaultScope
        )
        faults.holdStartReadReceipt = true
        val firstDispatch = coord1.dispatchReadsToBrowser("T-IDEM")
        assertTrue(firstDispatch["B"] is ProtocolCallResult.ReceiptHeldTimeout)

        // Simulate restart while receipt was lost, then replay identical `startRead` 3 times!
        faults.holdStartReadReceipt = false
        val browser2 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
        val r1 = browser2.startRead("T-IDEM", "B", "https://help.example.com/b", defaultScope)
        val r2 = browser2.startRead("T-IDEM", "B", "https://help.example.com/b", defaultScope)
        val r3 = faults.lastStartReadReplayAction!!.invoke()
        assertTrue(r1 is ProtocolCallResult.Ok && r2 is ProtocolCallResult.Ok && r3 is ProtocolCallResult.Ok)
        assertEquals(2, browserDisk.pageRecords.size) // Only PA and PB exist!

        // Mutating URL under same `(T-IDEM, B)` MUST return Conflict!
        val conflict = browser2.startRead("T-IDEM", "B", "https://help.example.com/different-page", defaultScope)
        assertTrue(conflict is ProtocolCallResult.Conflict)
    }

    @Test
    fun `P4-4 and P4-5 cancellation before evidence or model commit produces ZERO published answers even after late release`() {
        val faults = FaultInjectionController()
        val browser = BrowserAgentEngine(faultController = faults, nowMs = fakeClock::get)
        val coord = QingJianTaskCoordinator(browserEngine = browser, faultController = faults, nowMs = fakeClock::get)

        // --- Case P4-4: B evidence held in-flight, user cancels first ---
        coord.createMultiPageVerificationTask(
            taskId = "T-CANCEL-EVIDENCE",
            question = "查证取消",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a", "B" to "https://help.example.com/b"),
            scopePolicy = defaultScope
        )
        coord.dispatchReadsToBrowser("T-CANCEL-EVIDENCE")
        faults.holdEvidenceForPage("B", true)

        val snapA = makeSnapshot("SA-4", "https://release.example.com/a", "A", "新增离线阅读")
        val snapB = makeSnapshot("SB-4", "https://help.example.com/b", "B", "首次需联网")
        browser.sealPageSnapshot("T-CANCEL-EVIDENCE", "A", snapA.canonicalUrl, snapA, emptyList(), coord::onPageEvidenceDelivered)
        browser.sealPageSnapshot("T-CANCEL-EVIDENCE", "B", snapB.canonicalUrl, snapB, emptyList(), coord::onPageEvidenceDelivered)

        // Cancel committed BEFORE B's held evidence arrives
        coord.cancelTask("T-CANCEL-EVIDENCE")
        faults.releaseAllHeldEvidence()
        // Replay stale startRead after stopReads tombstone
        val staleStart = browser.startRead("T-CANCEL-EVIDENCE", "B", snapB.canonicalUrl, defaultScope)
        assertEquals(PageReadState.STOPPED, (staleStart as ProtocolCallResult.Ok).value.state)

        val finalT4 = coord.getTask("T-CANCEL-EVIDENCE")!!
        assertEquals(TaskState.CANCELLED, finalT4.state)
        assertNull(finalT4.finalAnswer)
        assertEquals(0, finalT4.answerPublishCount)

        // --- Case P4-5: Model answer held in-flight, user cancels before commit ---
        faults.resetAll()
        coord.createMultiPageVerificationTask(
            taskId = "T-CANCEL-MODEL",
            question = "模型在途取消",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a"),
            scopePolicy = defaultScope
        )
        coord.dispatchReadsToBrowser("T-CANCEL-MODEL")
        browser.sealPageSnapshot("T-CANCEL-MODEL", "A", snapA.canonicalUrl, snapA, emptyList(), coord::onPageEvidenceDelivered)

        faults.holdModelAnswerCommit = true
        coord.generateAndCommitAnswer("T-CANCEL-MODEL", onlyAvailableEvidence = false, ::buildSimpleAnswer)
        coord.cancelTask("T-CANCEL-MODEL")

        // Late model result released -> MUST be discarded!
        val releasedCommits = faults.releaseAllHeldModelCommits()
        assertEquals(1, releasedCommits)
        val finalT5 = coord.getTask("T-CANCEL-MODEL")!!
        assertEquals(TaskState.CANCELLED, finalT5.state)
        assertNull(finalT5.finalAnswer)
        assertEquals(0, finalT5.answerPublishCount)
    }

    @Test
    fun `P4-6 offline browser cancel syncs across restart and reverse-order control preserves completed answer`() {
        val browserDisk = BrowserPersistentDiskState()
        val qjDisk = QingJianPersistentDiskState()
        val faults = FaultInjectionController()

        val browser1 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
        val coord1 = QingJianTaskCoordinator(qjDisk, browser1, faults, fakeClock::get)

        coord1.createMultiPageVerificationTask(
            taskId = "T-OFFLINE-CANCEL",
            question = "离线取消测试",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a", "B" to "https://help.example.com/b"),
            scopePolicy = defaultScope
        )
        coord1.dispatchReadsToBrowser("T-OFFLINE-CANCEL")

        // Channel goes offline, user taps Cancel inside Browser UI
        faults.ipcChannelOffline = true
        val cancelRes = browser1.cancelFromBrowserUi("T-OFFLINE-CANCEL", coord1)
        assertTrue(cancelRes is ProtocolCallResult.OfflinePendingSync)
        assertTrue(browser1.hasPendingOfflineCancel("T-OFFLINE-CANCEL"))
        assertEquals(PageReadState.STOPPED, browser1.getRead("T-OFFLINE-CANCEL", "B").first?.state)

        // Browser killed & restarted while still remembering pending cancel -> channel comes back online!
        val browser2 = BrowserAgentEngine(browserDisk, faults, fakeClock::get)
        assertTrue(browser2.hasPendingOfflineCancel("T-OFFLINE-CANCEL"))
        faults.ipcChannelOffline = false
        browser2.syncPendingOfflineCancelsTo(coord1)
        assertEquals(TaskState.CANCELLED, coord1.getTask("T-OFFLINE-CANCEL")?.state)
        assertEquals(0, coord1.getTask("T-OFFLINE-CANCEL")?.answerPublishCount)

        // --- Reverse-Order Control: Answer committed FIRST, then offline cancel synced ---
        coord1.createMultiPageVerificationTask(
            taskId = "T-COMPLETED-FIRST",
            question = "完成在先对照",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a"),
            scopePolicy = defaultScope
        )
        coord1.dispatchReadsToBrowser("T-COMPLETED-FIRST")
        val snapA = makeSnapshot("SA-6", "https://release.example.com/a", "A", "新增离线阅读")
        browser2.sealPageSnapshot("T-COMPLETED-FIRST", "A", snapA.canonicalUrl, snapA, emptyList(), coord1::onPageEvidenceDelivered)
        coord1.generateAndCommitAnswer("T-COMPLETED-FIRST", onlyAvailableEvidence = false, ::buildSimpleAnswer)
        val originalAnsId = coord1.getTask("T-COMPLETED-FIRST")?.finalAnswer?.answerId
        assertNotNull(originalAnsId)

        // Late cancel arrives AFTER completion -> existing answer wins!
        val afterLateCancel = coord1.cancelTask("T-COMPLETED-FIRST", "LATE_OFFLINE_CANCEL")
        assertEquals(TaskState.COMPLETED, afterLateCancel.state)
        assertEquals(originalAnsId, afterLateCancel.finalAnswer?.answerId)
        assertEquals(1, afterLateCancel.answerPublishCount)
    }

    @Test
    fun `P4-7 partial answer freezes A evidence against late B and avoids duplicate LLM generation after restart`() {
        val faults = FaultInjectionController()
        val browser = BrowserAgentEngine(faultController = faults, nowMs = fakeClock::get)
        val coord = QingJianTaskCoordinator(browserEngine = browser, faultController = faults, nowMs = fakeClock::get)

        coord.createMultiPageVerificationTask(
            taskId = "T-PARTIAL-A",
            question = "离线条件查证",
            pageTargets = linkedMapOf("A" to "https://release.example.com/a", "B" to "https://help.example.com/b"),
            scopePolicy = defaultScope
        )
        coord.dispatchReadsToBrowser("T-PARTIAL-A")
        faults.holdEvidenceForPage("B", true)

        val snapA = makeSnapshot("SA-7", "https://release.example.com/a", "发布说明", "新增离线阅读")
        val snapB = makeSnapshot("SB-7", "https://help.example.com/b", "安卓帮助", "首次需联网")
        browser.sealPageSnapshot("T-PARTIAL-A", "A", snapA.canonicalUrl, snapA, emptyList(), coord::onPageEvidenceDelivered)
        browser.sealPageSnapshot("T-PARTIAL-A", "B", snapB.canonicalUrl, snapB, emptyList(), coord::onPageEvidenceDelivered)

        // User chooses "仅用已有材料 A 先回答"
        val partialDone = coord.generateAndCommitAnswer("T-PARTIAL-A", onlyAvailableEvidence = true, ::buildSimpleAnswer)!!
        assertEquals(TaskState.COMPLETED, partialDone.state)
        assertEquals(listOf("B"), partialDone.finalAnswer?.unverifiedPages)
        val frozenId = partialDone.finalAnswer!!.answerId
        val frozenText = partialDone.finalAnswer!!.markdownSummary

        // Release late B -> MUST NOT overwrite or republish!
        faults.releaseAllHeldEvidence()
        val afterLateB = coord.getTask("T-PARTIAL-A")!!
        assertEquals(frozenId, afterLateB.finalAnswer?.answerId)
        assertEquals(frozenText, afterLateB.finalAnswer?.markdownSummary)
        assertEquals(1, afterLateB.answerPublishCount)
        assertEquals(1, afterLateB.modelInvocationCount)

        // Calling generateAndCommitAnswer again after UI reconnect returns cached answer without invoking model!
        val refetched = coord.generateAndCommitAnswer("T-PARTIAL-A", onlyAvailableEvidence = true, ::buildSimpleAnswer)!!
        assertEquals(1, refetched.modelInvocationCount)
        assertEquals(1, refetched.answerPublishCount)
    }

    @Test
    fun `L2 and L3 actOnPage enforces snapshotRevision lock, allowedHosts boundary, and sensitive submit interception`() {
        val browser = BrowserAgentEngine(nowMs = fakeClock::get)
        browser.startRead("T-ACT", "P1", "https://help.example.com/form", defaultScope)
        browser.updateInteractiveObservation(
            "T-ACT",
            "P1",
            InteractivePageObservation(
                pageUrl = "https://help.example.com/form",
                title = "申请页",
                snapshotRevision = 5L,
                nodes = listOf(
                    InteractiveNode("@e1", "button", "button", "展开高级选项"),
                    InteractiveNode("@e2", "button", "button", "确认提交申请"),
                    InteractiveNode("@e3", "a", "link", "跳转外站", href = "https://untrusted.other.org")
                )
            )
        )

        // 1. Stale revision rejected
        assertTrue(
            browser.actOnPage("T-ACT", "P1", expectedRevision = 4L, PageActionCommand(PageActionType.CLICK, "@e1"))
                is ActOnPageVerdict.StaleSnapshot
        )

        // 2. Safe L2 click increments revision
        val okStep = browser.actOnPage("T-ACT", "P1", expectedRevision = 5L, PageActionCommand(PageActionType.CLICK, "@e1"))
        assertEquals(ActOnPageVerdict.Executed(6L), okStep)

        // 3. Out-of-scope link suspended
        assertTrue(
            browser.actOnPage("T-ACT", "P1", expectedRevision = 6L, PageActionCommand(PageActionType.CLICK, "@e3"))
                is ActOnPageVerdict.SuspendedOutOfScopeHost
        )

        // 4. L3 sensitive submit button hard-intercepted for human confirmation!
        assertTrue(
            browser.actOnPage("T-ACT", "P1", expectedRevision = 6L, PageActionCommand(PageActionType.CLICK, "@e2"))
                is ActOnPageVerdict.SuspendedL3ConfirmRequired
        )

        // 5. TTL snapshot purge transitions showSource cleanly to SOURCE_PURGED
        val snap = makeSnapshot("S-EXP", "https://help.example.com/form", "申请页", "测试文本")
        browser.sealPageSnapshot("T-ACT", "P1", "https://help.example.com/form", snap)
        fakeClock.addAndGet(DEFAULT_ACTIVE_SNAPSHOT_TTL_MS + 5_000L)
        assertEquals(1, browser.purgeExpiredSnapshots())
        assertTrue(browser.showSource("T-ACT", "P1", "S-EXP", "Q1") is ShowSourceResult.SourcePurged)
    }

    @Test
    fun `file-backed atomic persistence survives real disk reload across simulated process kills`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("oms_p4_disk_test").toFile()
        try {
            val browserFile = java.io.File(tmpDir, "browser_state.json")
            val coordFile = java.io.File(tmpDir, "coord_state.json")

            run {
                val b1 = BrowserAgentEngine(persistenceFile = browserFile, nowMs = fakeClock::get)
                val c1 = QingJianTaskCoordinator(browserEngine = b1, persistenceFile = coordFile, nowMs = fakeClock::get)
                c1.createMultiPageVerificationTask(
                    taskId = "T-DISK-1",
                    question = "磁盘落盘恢复验证",
                    pageTargets = linkedMapOf("A" to "https://release.example.com/a", "B" to "https://help.example.com/b"),
                    scopePolicy = defaultScope
                )
                c1.dispatchReadsToBrowser("T-DISK-1")
                val snapA = makeSnapshot("SA-DISK", "https://release.example.com/a", "发布页", "离线阅读支持已就绪")
                val qA = TextQuoteLocator.createSelectorFromBlock("EA-DISK", snapA.blocks.first(), "离线阅读支持已就绪")
                b1.sealPageSnapshot("T-DISK-1", "A", snapA.canonicalUrl, snapA, listOf(qA), c1::onPageEvidenceDelivered)
                b1.markPageWaitingLogin("T-DISK-1", "B", "id.help.example.com")
            }

            // Brand-new empty memory states hydrated strictly from `browser_state.json` & `coord_state.json`!
            val b2 = BrowserAgentEngine(persistenceFile = browserFile, nowMs = fakeClock::get)
            val c2 = QingJianTaskCoordinator(browserEngine = b2, persistenceFile = coordFile, nowMs = fakeClock::get)

            val restoredTask = c2.recoverTaskAfterRestart("T-DISK-1")
            assertNotNull(restoredTask)
            assertEquals(TaskState.WAITING_USER, restoredTask!!.state)
            assertEquals("SA-DISK", restoredTask.adoptedSnapshots["A"]?.snapshotId)
            assertEquals(1, b2.getRead("T-DISK-1", "A").first?.captureAttemptCount)
            assertEquals(PageReadState.WAITING_USER_LOGIN, b2.getRead("T-DISK-1", "B").first?.state)
            assertTrue(b2.showSource("T-DISK-1", "A", "SA-DISK", "EA-DISK") is ShowSourceResult.HighlightedInPage)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `atomic persistence preserves backup on corruption and supports deferred load plus purge flush`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("oms_p4_backup_test").toFile()
        try {
            val browserFile = java.io.File(tmpDir, "browser_state.json")
            val coordFile = java.io.File(tmpDir, "coord_state.json")

            // Generation 1 written to primary
            val b1 = BrowserAgentEngine(persistenceFile = browserFile, nowMs = fakeClock::get)
            val c1 = QingJianTaskCoordinator(browserEngine = b1, persistenceFile = coordFile, nowMs = fakeClock::get)
            c1.createMultiPageVerificationTask(
                taskId = "T-BAK-1",
                question = "备份恢复验证",
                pageTargets = linkedMapOf("A" to "https://release.example.com/v1"),
                scopePolicy = defaultScope
            )
            c1.dispatchReadsToBrowser("T-BAK-1")
            val snap1 = makeSnapshot("S-BAK-1", "https://release.example.com/v1", "V1", "第一代快照")
            b1.sealPageSnapshot("T-BAK-1", "A", snap1.canonicalUrl, snap1)

            // Generation 2 replaces primary and preserves Generation 1 in .bak
            val snap2 = makeSnapshot("S-BAK-2", "https://release.example.com/v2", "V2", "第二代快照")
            b1.sealPageSnapshot("T-BAK-1", "A", snap2.canonicalUrl, snap2)
            assertTrue(DurableProtocolStoreIo.backupFileFor(browserFile).exists())

            // Simulate power-loss corruption of primary file -> reload recovers cleanly from .bak
            browserFile.writeText("{corrupted-half-written", Charsets.UTF_8)
            val recovered = BrowserAgentEngine(persistenceFile = browserFile, loadOnInit = false, nowMs = fakeClock::get)
            assertTrue("Deferred loadOnInit=false must not read disk in constructor", recovered.allPageRecordsSnapshot().isEmpty())
            recovered.ensureLoaded()
            assertEquals(1, recovered.allPageRecordsSnapshot().size)
            assertEquals("S-BAK-1", recovered.getRead("T-BAK-1", "A").second?.snapshotId)

            // Advancing clock beyond TTL and purging flushes the pruned state to disk
            fakeClock.addAndGet(DEFAULT_ACTIVE_SNAPSHOT_TTL_MS + 10_000L)
            assertEquals(1, recovered.purgeExpiredSnapshots())
            val afterPurge = BrowserAgentEngine(persistenceFile = browserFile, nowMs = fakeClock::get)
            assertTrue(afterPurge.showSource("T-BAK-1", "A", "S-BAK-1", "Q1") is ShowSourceResult.SourcePurged)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
