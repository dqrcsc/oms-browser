package com.oms.browser

import android.content.Context
import android.net.Uri
import com.oms.browser.ipc.BrowserExploreController
import com.oms.browser.ipc.BrowserSnapshotProvider
import com.oms.browser.ipc.ExploreActionExecResult
import com.oms.browser.ipc.PendingL3Confirmation
import com.oms.browser.ipc.ExploreWebViewExecutor
import com.oms.browser.page.InteractiveNode
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.protocol.PageActionCommand
import com.oms.browser.protocol.PageReadRecord
import com.oms.browser.protocol.PageReadState
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.tabs.BrowserTabItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class L2L3AgentExecutionTest {

    private lateinit var app: OmsBrowserApplication

    private class FakeExploreExecutor(
        var nextObservation: InteractivePageObservation? = null,
        var nextSnapshot: LReadSnapshot? = null,
        var nextExecResult: ExploreActionExecResult = ExploreActionExecResult(
            ok = true,
            status = "EXECUTED",
            currentUrl = "https://docs.example.com/guide",
            snapshotRevision = 2L
        )
    ) : ExploreWebViewExecutor {
        val executedCommands = ArrayList<PageActionCommand>()
        val highlightedTargets = ArrayList<Pair<String, String>>()

        override suspend fun observeTab(tab: BrowserTabItem): InteractivePageObservation? = nextObservation

        override suspend fun executeActionOnTab(
            tab: BrowserTabItem,
            command: PageActionCommand,
            confirmation: PendingL3Confirmation?
        ): ExploreActionExecResult {
            executedCommands.add(command)
            return nextExecResult
        }

        override suspend fun highlightL3Target(tab: BrowserTabItem, confirmation: PendingL3Confirmation): Boolean {
            highlightedTargets.add(confirmation.elementId to confirmation.label)
            return true
        }

        override suspend fun captureSnapshotFromTab(tab: BrowserTabItem, snapshotId: String): LReadSnapshot? =
            nextSnapshot?.copy(snapshotId = snapshotId)

        override suspend fun waitForSpaQuiet(tab: BrowserTabItem, quietMs: Long, maxWaitMs: Long) = Unit
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as OmsBrowserApplication
        app.getSharedPreferences("explore_grants_v1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("verification_grants_v1", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun makeRequestJson(
        owner: String = "mac-1/session-1",
        requestId: String = "req-1",
        startUrl: String = "https://docs.example.com/start",
        allowedHosts: List<String> = listOf("docs.example.com"),
        capabilityLevel: String = "L3_GUARDED_ACT",
        maxSteps: Int = 5,
        ttlMinutes: Int = 15
    ): JSONObject = JSONObject()
        .put("verificationOwner", owner)
        .put("requestId", requestId)
        .put("question", "查找 2.4 版本的离线缓存上限并整理")
        .put("startUrl", startUrl)
        .put("allowedHosts", JSONArray(allowedHosts))
        .put("capabilityLevel", capabilityLevel)
        .put("maxSteps", maxSteps)
        .put("ttlMinutes", ttlMinutes)

    @Test
    fun `single-shot domain scope requires approval before observe or act and clamps budget and ttl`() {
        val fakeExec = FakeExploreExecutor(
            nextObservation = InteractivePageObservation(
                pageUrl = "https://docs.example.com/start",
                title = "Docs",
                snapshotRevision = 1L,
                nodes = listOf(InteractiveNode("@e1", "button", "button", "展开详情"))
            )
        )
        val controller = BrowserExploreController(app, app.runtime, executor = fakeExec)

        val caps = controller.rpc(114, JSONObject().put("verificationOwner", "mac-1/s1"))
        assertTrue(caps.getBoolean("ok"))
        assertEquals("scopedExplore.v1", caps.getString("feature"))
        assertEquals(15, caps.getInt("maxSteps"))
        assertEquals(15, caps.getInt("maxTtlMinutes"))

        val req = makeRequestJson(maxSteps = 99, ttlMinutes = 120)
        val created = controller.rpc(115, req)
        assertTrue(created.getBoolean("ok"))
        assertEquals("AWAITING_APPROVAL", created.getString("phase"))
        val taskId = created.getString("taskId")
        assertTrue(taskId.startsWith("exp_"))
        assertEquals(15, created.getInt("maxSteps"))
        assertTrue(created.getLong("ttlMs") <= 15L * 60_000L)

        // Idempotent replay returns same taskId
        val replay = controller.rpc(115, req)
        assertEquals(taskId, replay.getString("taskId"))

        // Cannot observe or act before approval -> SCOPE_DENIED
        val preObserve = controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId))
        assertFalse(preObserve.getBoolean("ok"))
        assertEquals("SCOPE_DENIED", preObserve.getString("code"))

        val preAct = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e1")
                .put("expectedRevision", 1L)
        )
        assertFalse(preAct.getBoolean("ok"))
        assertEquals("SCOPE_DENIED", preAct.getString("code"))

        // Approve transitions to ACTIVE
        assertTrue(controller.approveExplore(taskId))
        val statusAfterApprove = controller.rpc(116, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId))
        assertEquals("ACTIVE", statusAfterApprove.getString("phase"))
        assertEquals("ACTIVE", statusAfterApprove.getString("state"))

        // Now observe succeeds
        val obsRes = controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId))
        assertTrue(obsRes.getBoolean("ok"))
        assertEquals(1, obsRes.getJSONObject("observation").getJSONArray("nodes").length())
    }

    @Test
    fun `step budget exhaustion returns STEP_LIMIT_REACHED`() {
        val fakeExec = FakeExploreExecutor(
            nextObservation = InteractivePageObservation(
                pageUrl = "https://docs.example.com/start",
                title = "Docs",
                snapshotRevision = 1L,
                nodes = listOf(InteractiveNode("@e1", "button", "button", "下一页"))
            )
        )
        val controller = BrowserExploreController(app, app.runtime, executor = fakeExec)
        val taskId = controller.rpc(115, makeRequestJson(requestId = "req-budget", maxSteps = 2)).getString("taskId")
        assertTrue(controller.approveExplore(taskId))
        assertTrue(controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId)).getBoolean("ok"))

        // Step 1
        fakeExec.nextExecResult = ExploreActionExecResult(true, "EXECUTED", "https://docs.example.com/p2", 2L)
        val s1 = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e1")
                .put("expectedRevision", 1L)
        )
        assertTrue(s1.getBoolean("ok"))
        assertEquals("EXECUTED", s1.getString("status"))
        assertEquals(1, s1.getInt("stepCount"))

        // Step 2
        fakeExec.nextExecResult = ExploreActionExecResult(true, "EXECUTED", "https://docs.example.com/p3", 3L)
        val s2 = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e1")
                .put("expectedRevision", 2L)
        )
        assertTrue(s2.getBoolean("ok"))
        assertEquals(2, s2.getInt("stepCount"))

        // Step 3 exceeds maxSteps=2 -> STEP_LIMIT_REACHED
        val s3 = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e1")
                .put("expectedRevision", 3L)
        )
        assertFalse(s3.getBoolean("ok"))
        assertEquals("STEP_LIMIT_REACHED", s3.getString("code"))
        assertEquals(2, fakeExec.executedCommands.size)
    }

    @Test
    fun `out-of-scope URL and CAPTCHA or login wall pause cleanly and never auto-bypass`() {
        val fakeExec = FakeExploreExecutor(
            nextObservation = InteractivePageObservation(
                pageUrl = "https://docs.example.com/start",
                title = "Docs",
                snapshotRevision = 1L,
                nodes = listOf(
                    InteractiveNode("@e1", "a", "link", "外部跳转", href = "https://evil-other.org/phish"),
                    InteractiveNode("@e2", "button", "button", "普通按钮")
                ),
                isLoginOrCaptchaWall = false
            )
        )
        val controller = BrowserExploreController(app, app.runtime, executor = fakeExec)
        val taskId = controller.rpc(115, makeRequestJson(requestId = "req-guard")).getString("taskId")
        assertTrue(controller.approveExplore(taskId))
        assertTrue(controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId)).getBoolean("ok"))

        // Out-of-scope link click pauses to WAITING_USER_CONFIRM and never executes
        val outOfScopeAct = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e1")
                .put("expectedRevision", 1L)
        )
        assertFalse(outOfScopeAct.getBoolean("ok"))
        assertEquals("WAITING_USER_CONFIRM", outOfScopeAct.getString("state"))
        assertEquals(0, fakeExec.executedCommands.size)

        // CAPTCHA / Login wall observation pauses to WAITING_USER_LOGIN and blocks act
        fakeExec.nextObservation = InteractivePageObservation(
            pageUrl = "https://docs.example.com/verify",
            title = "Security Check",
            snapshotRevision = 2L,
            nodes = listOf(InteractiveNode("@e2", "button", "button", "继续")),
            isLoginOrCaptchaWall = true
        )
        val captchaObs = controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId))
        assertTrue(captchaObs.getBoolean("ok"))
        assertEquals("WAITING_USER_LOGIN", captchaObs.getString("state"))

        val captchaAct = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e2")
                .put("expectedRevision", 2L)
        )
        assertFalse(captchaAct.getBoolean("ok"))
        assertEquals("WAITING_USER_LOGIN", captchaAct.getString("state"))
        assertEquals(0, fakeExec.executedCommands.size)
    }

    @Test
    fun `L3 sensitive action suspends into pendingL3Confirmation and only executes after human confirmL3Action`() {
        val fakeExec = FakeExploreExecutor(
            nextObservation = InteractivePageObservation(
                pageUrl = "https://docs.example.com/order",
                title = "Order",
                snapshotRevision = 1L,
                nodes = listOf(InteractiveNode("@e9", "button", "button", "确认提交订单"))
            ),
            nextExecResult = ExploreActionExecResult(true, "EXECUTED", "https://docs.example.com/order/done", 2L)
        )
        val controller = BrowserExploreController(app, app.runtime, executor = fakeExec)
        val taskId = controller.rpc(115, makeRequestJson(requestId = "req-l3")).getString("taskId")
        assertTrue(controller.approveExplore(taskId))
        assertTrue(controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId)).getBoolean("ok"))

        val actRes = controller.rpc(
            107,
            JSONObject()
                .put("verificationOwner", "mac-1/session-1")
                .put("taskId", taskId)
                .put("actionType", "CLICK")
                .put("elementId", "@e9")
                .put("expectedRevision", 1L)
        )
        assertTrue(actRes.getBoolean("ok"))
        assertEquals("AWAITING_L3_CONFIRM", actRes.getString("status"))
        assertEquals("@e9", actRes.getString("elementId"))
        assertEquals("确认提交订单", actRes.getString("label"))
        // Must NOT have executed automatically!
        assertEquals(0, fakeExec.executedCommands.size)
        // Must have highlighted element without clicking
        assertEquals(listOf("@e9" to "确认提交订单"), fakeExec.highlightedTargets)
        assertNotNull(controller.pendingL3Confirmations[taskId])

        // Only after explicit human confirmL3Action does it execute!
        assertTrue(controller.confirmL3Action(taskId))
        assertNull(controller.pendingL3Confirmations[taskId])
        assertFalse(controller.confirmL3Action(taskId))
        assertEquals(1, fakeExec.executedCommands.size)
        assertEquals("@e9", fakeExec.executedCommands.first().elementId)

        val stateAfter = controller.rpc(116, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId))
        assertEquals("ACTIVE", stateAfter.getString("state"))
        assertEquals(1, stateAfter.getInt("stepCount"))
    }

    @Test
    fun `confirmation expires on reload revision change or changed target`() {
        val original = InteractivePageObservation(
            pageUrl = "https://docs.example.com/start",
            title = "Docs",
            snapshotRevision = 1L,
            nodes = listOf(InteractiveNode("@e1", "button", "button", "提交反馈"))
        )
        for (change in listOf("reload", "revision", "target")) {
            val fake = FakeExploreExecutor(nextObservation = original)
            val controller = BrowserExploreController(app, app.runtime, executor = fake)
            val id = controller.rpc(115, makeRequestJson(requestId = "stale-$change")).getString("taskId")
            assertTrue(controller.approveExplore(id))
            val rpc = JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", id)
            assertTrue(controller.rpc(106, rpc).getBoolean("ok"))
            val action = JSONObject(rpc.toString()).put("elementId", "@e1").put("actionType", "CLICK").put("expectedRevision", 1L)
            assertEquals("AWAITING_L3_CONFIRM", controller.rpc(107, action).getString("status"))
            when (change) {
                "reload" -> app.runtime.tabPool.tabs.first { it.boundTaskId == id }.documentId = "reloaded"
                "revision" -> fake.nextObservation = original.copy(snapshotRevision = 2)
                "target" -> fake.nextObservation = original.copy(nodes = listOf(original.nodes.single().copy(label = "提交新反馈")))
            }
            assertFalse(change, controller.confirmL3Action(id))
            assertTrue(change, fake.executedCommands.isEmpty())
            assertNull(controller.pendingL3Confirmations[id])
            assertEquals(0, controller.rpc(116, rpc).getInt("stepCount"))
            controller.stopExplore(id)
        }
    }

    @Test
    fun `revocation via stopExplore and cancel immediately blocks observe, act, and read`() {
        val fakeExec = FakeExploreExecutor(
            nextObservation = InteractivePageObservation(
                pageUrl = "https://docs.example.com/start",
                title = "Docs",
                snapshotRevision = 1L,
                nodes = listOf(InteractiveNode("@e1", "button", "button", "展开"))
            ),
            nextSnapshot = LReadSnapshot(
                snapshotId = "snap_placeholder",
                canonicalUrl = "https://docs.example.com/start",
                title = "Docs",
                blocks = listOf(PageBlock("b001", "p", "测试正文内容"))
            )
        )
        val controller = BrowserExploreController(app, app.runtime, executor = fakeExec)

        // Case 1: UI stopExplore -> REVOKED
        val taskId1 = controller.rpc(115, makeRequestJson(requestId = "req-revoke-1")).getString("taskId")
        assertTrue(controller.approveExplore(taskId1))
        controller.stopExplore(taskId1)

        val g1 = controller.rpc(116, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId1))
        assertEquals("REVOKED", g1.getString("phase"))
        assertEquals("SCOPE_DENIED", controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId1)).getString("code"))
        assertEquals("SCOPE_DENIED", controller.rpc(107, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId1).put("actionType", "SCROLL")).getString("code"))
        assertEquals("SCOPE_DENIED", controller.rpc(117, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId1)).getString("code"))

        // Case 2: Agent cancel (118) -> CANCELLED
        val taskId2 = controller.rpc(115, makeRequestJson(requestId = "req-revoke-2")).getString("taskId")
        assertTrue(controller.approveExplore(taskId2))
        val cancelRes = controller.rpc(118, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId2))
        assertTrue(cancelRes.getBoolean("ok"))
        assertEquals("CANCELLED", cancelRes.getString("phase"))
        assertEquals("SCOPE_DENIED", controller.rpc(106, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId2)).getString("code"))
        assertEquals("SCOPE_DENIED", controller.rpc(117, JSONObject().put("verificationOwner", "mac-1/session-1").put("taskId", taskId2)).getString("code"))
    }

    @Test
    fun `BrowserSnapshotProvider rejects revoked or expired explore and external verification snapshots while preserving legacy snapshots`() {
        val runtime = app.runtime
        val expTaskId = runtime.exploreController.rpc(115, makeRequestJson(requestId = "req-snap-auth")).getString("taskId")
        assertTrue(runtime.exploreController.approveExplore(expTaskId))
        val expSnap = LReadSnapshot(
            snapshotId = "snap_${expTaskId}_1",
            canonicalUrl = "https://docs.example.com/start",
            title = "Docs",
            blocks = listOf(PageBlock("b001", "p", "Explore content"))
        )
        runtime.persistSnapshotFile(expSnap)
        runtime.exploreController.registerSnapshotForTask(expTaskId, expSnap.snapshotId)

        // Active explore snapshot is allowed
        assertTrue(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = expSnap.snapshotId,
                taskId = expTaskId,
                callingPackage = "com.oms.client",
                runtime = runtime
            )
        )
        // Untrusted caller package rejected
        assertFalse(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = expSnap.snapshotId,
                taskId = expTaskId,
                callingPackage = "com.evil.other",
                runtime = runtime
            )
        )

        // Revoking explore task immediately denies snapshot access (even if taskId omitted!)
        runtime.exploreController.stopExplore(expTaskId)
        assertFalse(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = expSnap.snapshotId,
                taskId = expTaskId,
                callingPackage = "com.oms.client",
                runtime = runtime
            )
        )
        assertFalse(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = expSnap.snapshotId,
                taskId = null,
                callingPackage = "com.oms.client",
                runtime = runtime
            )
        )

        // Expired ExternalVerification grant denies snapshot access
        val extTaskId = "ext_expired_snap_task"
        val extGrant = JSONObject()
            .put("taskId", extTaskId)
            .put("owner", "mac/s1")
            .put("requestId", "r_exp")
            .put("question", "Compare")
            .put("target", "ON_DEVICE")
            .put("until", System.currentTimeMillis() - 10_000L)
            .put("phase", "TASK_AVAILABLE")
            .put("materials", true)
        app.getSharedPreferences("verification_grants_v1", Context.MODE_PRIVATE)
            .edit().putString(extTaskId, extGrant.toString()).commit()
        runtime.externalVerification.grants[extTaskId] = extGrant
        val extSnapId = "snap_${extTaskId}_A"
        runtime.persistSnapshotFile(
            LReadSnapshot(
                snapshotId = extSnapId,
                canonicalUrl = "https://docs.example.com/a",
                title = "A",
                blocks = listOf(PageBlock("b001", "p", "Secret"))
            )
        )
        assertFalse(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = extSnapId,
                taskId = extTaskId,
                callingPackage = "com.oms.client",
                runtime = runtime
            )
        )

        // Legacy non-revoked snapshot remains accessible for backwards compatibility
        val legacySnap = LReadSnapshot(
            snapshotId = "snap_legacy_ok_1",
            canonicalUrl = "https://docs.example.com/legacy",
            title = "Legacy",
            blocks = listOf(PageBlock("b001", "p", "Legacy paragraph"))
        )
        runtime.persistSnapshotFile(legacySnap)
        assertTrue(
            BrowserSnapshotProvider.isSnapshotAccessAllowed(
                snapshotId = legacySnap.snapshotId,
                taskId = null,
                callingPackage = "com.oms.client",
                runtime = runtime
            )
        )

        // A snapshot owned by a stopped legacy task must not be readable by presenting an unrelated taskId.
        val ownedSnap = LReadSnapshot(
            snapshotId = "snap_owned_legacy_1",
            canonicalUrl = "https://docs.example.com/owned",
            title = "Owned",
            blocks = listOf(PageBlock("b001", "p", "Owned paragraph"))
        )
        runtime.persistSnapshotFile(ownedSnap)
        runtime.browserDisk.pageRecords["task_owner|page_1"] = PageReadRecord(
            taskId = "task_owner",
            pageId = "page_1",
            targetUrl = ownedSnap.canonicalUrl,
            scopePolicy = ScopePolicy(allowedHosts = setOf("docs.example.com")),
            pageVersion = 1L,
            state = PageReadState.STOPPED,
            snapshotId = ownedSnap.snapshotId
        )
        for (presented in listOf("task_owner", "task_forged_other", null)) {
            assertFalse(
                "taskId=$presented must not bypass the owner's revocation",
                BrowserSnapshotProvider.isSnapshotAccessAllowed(
                    snapshotId = ownedSnap.snapshotId,
                    taskId = presented,
                    callingPackage = "com.oms.client",
                    runtime = runtime
                )
            )
        }
        runtime.browserDisk.pageRecords.remove("task_owner|page_1")

        // ContentProvider openFile throws SecurityException and query returns empty cursor on revoked snapshot
        val provider = Robolectric.setupContentProvider(
            BrowserSnapshotProvider::class.java,
            "${app.packageName}.snapshots"
        )
        val revokedUri = Uri.parse("content://${app.packageName}.snapshots/snapshot/${expSnap.snapshotId}?taskId=$expTaskId")
        val queryCursor = provider.query(revokedUri, null, null, null, null)
        assertEquals(0, queryCursor.count)
        queryCursor.close()

        var threwSecurity = false
        try {
            provider.openFile(revokedUri, "r")
        } catch (_: SecurityException) {
            threwSecurity = true
        }
        assertTrue("Revoked snapshot openFile must throw SecurityException", threwSecurity)

        // Legacy snapshot still opens cleanly via ContentProvider
        val legacyUri = Uri.parse("content://${app.packageName}.snapshots/snapshot/${legacySnap.snapshotId}")
        val legacyCursor = provider.query(legacyUri, null, null, null, null)
        assertEquals(1, legacyCursor.count)
        legacyCursor.close()
        provider.openFile(legacyUri, "r").close()
    }
}
