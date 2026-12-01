package com.oms.browser.ipc

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.page.InteractiveNode
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.protocol.ActOnPageVerdict
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.PageActionCommand
import com.oms.browser.protocol.PageActionType
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.ProtocolCallResult
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.tabs.BrowserTabItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ExploreActionExecResult(
    val ok: Boolean,
    val status: String,
    val currentUrl: String = "",
    val snapshotRevision: Long = 1L
)

data class PendingL3Confirmation(
    val taskId: String,
    val pageId: String,
    val elementId: String,
    val label: String,
    val actionType: PageActionType,
    val inputValue: String,
    val expectedRevision: Long,
    val tabId: String,
    val documentId: String,
    val pageUrl: String,
    val target: InteractiveNode,
    val confirmationId: String = UUID.randomUUID().toString(),
    val requestedAtMs: Long = System.currentTimeMillis()
)

private fun PendingL3Confirmation.domGuard() = JSONObject()
    .put("id", confirmationId)
    .put("url", pageUrl)
    .put("revision", expectedRevision)
    .put("tag", target.tag)
    .put("role", target.role)
    .put("label", target.label)
    .put("href", target.href)
    .put("value", target.currentValue)

interface ExploreWebViewExecutor {
    suspend fun observeTab(tab: BrowserTabItem): InteractivePageObservation?
    suspend fun executeActionOnTab(tab: BrowserTabItem, command: PageActionCommand, confirmation: PendingL3Confirmation? = null): ExploreActionExecResult
    suspend fun highlightL3Target(tab: BrowserTabItem, confirmation: PendingL3Confirmation): Boolean
    suspend fun captureSnapshotFromTab(tab: BrowserTabItem, snapshotId: String): LReadSnapshot?
    suspend fun waitForSpaQuiet(tab: BrowserTabItem, quietMs: Long = 600L, maxWaitMs: Long = 4_000L)
}

class DefaultExploreWebViewExecutor(
    private val runtime: BrowserRuntimeHub
) : ExploreWebViewExecutor {

    override suspend fun observeTab(tab: BrowserTabItem): InteractivePageObservation? {
        return runtime.tabPool.observeLInteractFromTab(tab)
    }

    override suspend fun executeActionOnTab(
        tab: BrowserTabItem,
        command: PageActionCommand,
        confirmation: PendingL3Confirmation?
    ): ExploreActionExecResult {
        val raw = runtime.tabPool.executePageActionOnTab(tab, command, confirmation?.domGuard())
            ?: return ExploreActionExecResult(ok = false, status = "WEBVIEW_UNAVAILABLE", currentUrl = tab.url)
        return ExploreActionExecResult(
            ok = raw.optBoolean("ok", false),
            status = raw.optString("status", "UNKNOWN"),
            currentUrl = raw.optString("currentUrl", tab.url),
            snapshotRevision = raw.optLong("snapshotRevision", 1L)
        )
    }

    override suspend fun highlightL3Target(tab: BrowserTabItem, confirmation: PendingL3Confirmation): Boolean {
        return runtime.tabPool.highlightL3PrefillOnTab(tab, confirmation.elementId, confirmation.label, confirmation.domGuard())
    }

    override suspend fun captureSnapshotFromTab(tab: BrowserTabItem, snapshotId: String): LReadSnapshot? {
        return runtime.tabPool.captureLReadSnapshotFromTab(tab, snapshotId)
    }

    override suspend fun waitForSpaQuiet(tab: BrowserTabItem, quietMs: Long, maxWaitMs: Long) {
        if (tab.webView == null) return
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            delay(250L)
            if (!tab.isLoading && tab.progress >= 90) {
                val quiet = runtime.tabPool.evaluateJs(
                    tab,
                    "(Date.now() - (window.__omsLastMutationMs || 0)) >= $quietMs"
                )
                if (quiet == "true") break
            }
        }
    }
}

/**
 * Manages single-shot per-task L2/L3 domain grants, background `AGENT` tab observation/execution,
 * step budgets (`<= 15`), TTL (`<= 15 min`), out-of-scope / CAPTCHA pauses, L3 human confirmation
 * bars, and instant revocation.
 */
class BrowserExploreController(
    context: Context,
    private val runtime: BrowserRuntimeHub,
    private val executor: ExploreWebViewExecutor = DefaultExploreWebViewExecutor(runtime),
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val FEATURE_NAME = "scopedExplore.v1"
        const val DEFAULT_PAGE_ID = "E1"
        const val MAX_ALLOWED_STEPS = 15
        const val MAX_TTL_MINUTES = 15
        const val MAX_TTL_MS = MAX_TTL_MINUTES * 60_000L
        private const val PENDING_APPROVAL_TTL_MS = 5 * 60_000L
        private const val REPLAY_RETENTION_MS = 86_400_000L
        private const val MAX_GRANTS_STORED = 128
        private const val MAX_PENDING_APPROVALS = 4
        private val REQUEST_ID_REGEX = Regex("[A-Za-z0-9._-]{1,128}")
        private val ALLOWED_LEVELS = setOf(
            CapabilityLevel.L2_SCOPED_NAV.name,
            CapabilityLevel.L3_GUARDED_ACT.name
        )
    }

    private val prefs = context.applicationContext.getSharedPreferences("explore_grants_v1", Context.MODE_PRIVATE)
    val grants = mutableStateMapOf<String, JSONObject>()
    val pendingL3Confirmations = mutableStateMapOf<String, PendingL3Confirmation>()
    private val confirmingTasks = mutableSetOf<String>()

    init {
        prefs.all.forEach { (id, raw) ->
            runCatching { JSONObject(raw as String) }.getOrNull()?.let { grants[id] = it }
        }
    }

    private fun save(g: JSONObject): JSONObject {
        val id = g.getString("taskId")
        check(prefs.edit().putString(id, g.toString()).commit())
        grants[id] = g
        return g
    }

    private fun changed(g: JSONObject) = JSONObject(g.toString())
    private fun ok() = JSONObject().put("ok", true)
    private fun fail(code: String) = JSONObject().put("ok", false).put("code", code).put("retryable", false)

    fun hasGrant(taskId: String): Boolean = taskId.isNotBlank() && grants.containsKey(taskId)

    fun phase(g: JSONObject): String {
        val raw = g.optString("phase", "EXPIRED")
        return if (raw in setOf("AWAITING_APPROVAL", "ACTIVE") && nowMs() >= g.optLong("until", 0L)) {
            "EXPIRED"
        } else {
            raw
        }
    }

    fun allowedHostsOf(g: JSONObject): List<String> {
        val arr = g.optJSONArray("allowedHosts") ?: return emptyList()
        return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }

    private fun scopePolicyOf(g: JSONObject): ScopePolicy {
        val cap = runCatching {
            CapabilityLevel.valueOf(g.optString("capabilityLevel", CapabilityLevel.L2_SCOPED_NAV.name))
        }.getOrDefault(CapabilityLevel.L2_SCOPED_NAV)
        return ScopePolicy(
            capabilityLevel = cap,
            allowedHosts = allowedHostsOf(g).toSet(),
            allowSubdomains = true,
            allowedProcessingTargets = setOf(
                ProcessingTarget.ON_DEVICE,
                ProcessingTarget.MAC_OMSD,
                ProcessingTarget.CLOUD_PROVIDER
            ),
            expiresAtMs = g.optLong("until", 0L)
        )
    }

    fun pendingL3ForTab(tab: BrowserTabItem?): PendingL3Confirmation? {
        if (tab == null) return null
        val boundTask = tab.boundTaskId ?: return null
        return pendingL3Confirmations[boundTask]
    }

    fun hasPendingL3ForTab(tab: BrowserTabItem): Boolean = pendingL3ForTab(tab) != null

    fun registerSnapshotForTask(taskId: String, snapshotId: String) {
        val g = grants[taskId] ?: return
        val copy = changed(g)
        val arr = copy.optJSONArray("snapshotIds") ?: JSONArray()
        var exists = false
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == snapshotId) {
                exists = true
                break
            }
        }
        if (!exists) arr.put(snapshotId)
        copy.put("snapshotIds", arr)
        copy.put("lastSnapshotId", snapshotId)
        save(copy)
    }

    fun findTaskIdForSnapshot(snapshotId: String): String? {
        if (snapshotId.isBlank()) return null
        for ((taskId, g) in grants.entries) {
            if (g.optString("lastSnapshotId") == snapshotId) return taskId
            val arr = g.optJSONArray("snapshotIds")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    if (arr.optString(i) == snapshotId) return taskId
                }
            }
            if (snapshotId.startsWith("snap_${taskId}_") || snapshotId.startsWith("snap_exp_${taskId}_")) {
                return taskId
            }
        }
        return null
    }

    fun isSnapshotGrantActive(taskId: String, snapshotId: String): Boolean {
        val g = grants[taskId] ?: return false
        if (phase(g) != "ACTIVE") return false
        if (taskId in runtime.browserDisk.stoppedTaskTombstones) return false
        val ownerOfSnap = findTaskIdForSnapshot(snapshotId)
        return ownerOfSnap == null || ownerOfSnap == taskId
    }

    // --- Human UI Consent & Control Methods ---

    fun approveExplore(taskId: String): Boolean {
        val g = grants[taskId] ?: return false
        if (phase(g) != "AWAITING_APPROVAL") return false
        val startUrl = g.optString("startUrl").trim()
        val ttlMs = g.optLong("ttlMs", MAX_TTL_MS).coerceIn(60_000L, MAX_TTL_MS)
        val expiresAt = nowMs() + ttlMs
        val updated = changed(g)
            .put("phase", "ACTIVE")
            .put("state", "ACTIVE")
            .put("until", expiresAt)
            .put("approvedAtMs", nowMs())
            .put("pauseReason", "")

        val policy = scopePolicyOf(updated)
        val startRes = runtime.agentEngine.startRead(taskId, DEFAULT_PAGE_ID, startUrl, policy)
        if (startRes !is ProtocolCallResult.Ok) {
            return false
        }
        save(updated)
        runtime.tabPool.openOrReuseAgentTab(taskId, DEFAULT_PAGE_ID, startUrl)
        return true
    }

    fun rejectExplore(taskId: String) {
        val g = grants[taskId] ?: return
        if (phase(g) != "AWAITING_APPROVAL") return
        pendingL3Confirmations.remove(taskId)
        save(
            changed(g)
                .put("phase", "DECLINED")
                .put("state", "DECLINED")
                .put("pauseReason", "DECLINED_BY_USER")
        )
    }

    fun stopExplore(taskId: String, reason: String = "REVOKED_BY_USER") {
        val g = grants[taskId] ?: return
        val nextPhase = if (phase(g) == "AWAITING_APPROVAL") "DECLINED" else "REVOKED"
        pendingL3Confirmations.remove(taskId)
        runtime.agentEngine.stopReads(taskId, reason)
        save(
            changed(g)
                .put("phase", nextPhase)
                .put("state", nextPhase)
                .put("pauseReason", reason)
        )
    }

    fun dismissL3Action(taskId: String) {
        val removed = pendingL3Confirmations.remove(taskId) ?: return
        val g = grants[taskId] ?: return
        if (phase(g) == "ACTIVE") {
            save(
                changed(g)
                    .put("state", "ACTIVE")
                    .put("pauseReason", "本人已拦截取消敏感操作：${removed.label}")
            )
        }
    }

    fun confirmL3Action(taskId: String): Boolean = runBlocking {
        val pending = pendingL3Confirmations[taskId] ?: return@runBlocking false
        confirmL3ActionAsync(taskId, pending.confirmationId).optBoolean("ok", false)
    }

    suspend fun confirmL3ActionAsync(taskId: String, confirmationId: String): JSONObject {
        val pending = pendingL3Confirmations[taskId]?.takeIf { it.confirmationId == confirmationId }
            ?: return fail("STALE_CONFIRMATION")
        if (!confirmingTasks.add(taskId)) return fail("ACTION_IN_PROGRESS")
        return try {
            executeConfirmedAction(pending)
        } finally {
            confirmingTasks.remove(taskId)
        }
    }

    private suspend fun executeConfirmedAction(pending: PendingL3Confirmation): JSONObject {
        val taskId = pending.taskId
        val g = grants[taskId] ?: return fail("SCOPE_DENIED")
        if (phase(g) != "ACTIVE") {
            pendingL3Confirmations.remove(taskId)
            return fail("SCOPE_DENIED")
        }
        fun stale(): JSONObject {
            if (pendingL3Confirmations[taskId] === pending) {
                pendingL3Confirmations.remove(taskId)
                save(changed(grants.getValue(taskId)).put("state", "ACTIVE").put("pauseReason", "页面或控件已变化，请重新观察并确认"))
            }
            return fail("STALE_CONFIRMATION")
        }
        val stepCount = g.optInt("stepCount", 0)
        val maxSteps = g.optInt("maxSteps", MAX_ALLOWED_STEPS).coerceIn(1, MAX_ALLOWED_STEPS)
        if (stepCount >= maxSteps) {
            pendingL3Confirmations.remove(taskId)
            return fail("STEP_LIMIT_REACHED")
        }

        val tab = runtime.tabPool.tabs.firstOrNull { it.tabId == pending.tabId && it.boundTaskId == taskId }
            ?: return stale()
        if (tab.documentId != pending.documentId || !scopePolicyOf(g).isUrlAllowed(pending.pageUrl)) return stale()
        val live = executor.observeTab(tab)
        if (pendingL3Confirmations[taskId] !== pending || phase(grants.getValue(taskId)) != "ACTIVE" ||
            taskId in runtime.browserDisk.stoppedTaskTombstones) return fail("SCOPE_DENIED")
        val liveTarget = live?.nodes?.firstOrNull { it.elementId == pending.elementId }
        if (tab.documentId != pending.documentId || !runtime.tabPool.tabs.contains(tab) ||
            live == null || live.pageUrl != pending.pageUrl || live.snapshotRevision != pending.expectedRevision ||
            live.isLoginOrCaptchaWall || liveTarget?.copy(inViewport = pending.target.inViewport) != pending.target
        ) return stale()

        val cmd = PageActionCommand(
            actionType = pending.actionType,
            elementId = pending.elementId,
            inputValue = pending.inputValue
        )
        pendingL3Confirmations.remove(taskId)

        val execRes = executor.executeActionOnTab(tab, cmd, pending)
        if (phase(grants.getValue(taskId)) != "ACTIVE") return fail("SCOPE_DENIED")
        if (!execRes.ok) {
            save(
                changed(g)
                    .put("state", "ACTIVE")
                    .put("pauseReason", "L3 执行失败: ${execRes.status}")
            )
            return fail(execRes.status.ifBlank { "EXECUTION_FAILED" })
        }

        executor.waitForSpaQuiet(tab, quietMs = 600L, maxWaitMs = 4_000L)
        if (phase(grants.getValue(taskId)) != "ACTIVE") return fail("SCOPE_DENIED")
        val nextSteps = stepCount + 1
        val finalUrl = execRes.currentUrl.ifBlank { tab.url.ifBlank { g.optString("currentUrl") } }
        val policy = scopePolicyOf(g)
        val outOfScopeAfter = finalUrl.isNotBlank() && !policy.isUrlAllowed(finalUrl)

        val prevObs = runtime.agentEngine.observePage(taskId, pending.pageId)
        val nextRev = maxOf((prevObs?.snapshotRevision ?: pending.expectedRevision) + 1L, execRes.snapshotRevision)
        if (prevObs != null) {
            runtime.agentEngine.updateInteractiveObservation(
                taskId,
                pending.pageId,
                prevObs.copy(pageUrl = finalUrl.ifBlank { prevObs.pageUrl }, snapshotRevision = nextRev)
            )
        }

        save(
            changed(g)
                .put("stepCount", nextSteps)
                .put("currentUrl", finalUrl)
                .put("state", if (outOfScopeAfter) "WAITING_USER_CONFIRM" else "ACTIVE")
                .put("pauseReason", if (outOfScopeAfter) "执行后跳转至未授权域名: $finalUrl" else "")
        )
        tab.returnToTaskBanner = null

        return ok()
            .put("status", "EXECUTED")
            .put("newRevision", nextRev)
            .put("currentUrl", finalUrl)
            .put("stepCount", nextSteps)
            .put("maxSteps", maxSteps)
    }

    // --- RPC Dispatch (Synchronous wrapper + Suspend engine) ---

    fun rpc(code: Int, req: JSONObject): JSONObject = runBlocking {
        rpcAsync(code, req)
    }

    suspend fun rpcAsync(code: Int, req: JSONObject): JSONObject {
        val owner = req.optString("verificationOwner").ifBlank { req.optString("owner", "local") }.trim()
        if (owner.isBlank() || owner.length > 200) return fail("INVALID_ARGUMENT")

        return when (code) {
            BrowserAgentService.MSG_EXPLORE_CAPABILITIES -> handleCapabilities()
            BrowserAgentService.MSG_EXPLORE_REQUEST -> handleRequest(owner, req)
            BrowserAgentService.MSG_EXPLORE_GET -> handleGet(owner, req)
            BrowserAgentService.MSG_OBSERVE_PAGE -> handleObserve(owner, req)
            BrowserAgentService.MSG_ACT_ON_PAGE -> handleAct(owner, req)
            BrowserAgentService.MSG_EXPLORE_READ -> handleRead(owner, req)
            BrowserAgentService.MSG_EXPLORE_CANCEL -> handleCancel(owner, req)
            else -> fail("UNSUPPORTED_OPERATION")
        }
    }

    private fun handleCapabilities(): JSONObject = ok()
        .put("feature", FEATURE_NAME)
        .put("maxSteps", MAX_ALLOWED_STEPS)
        .put("maxTtlMinutes", MAX_TTL_MINUTES)
        .put("levels", JSONArray(listOf(CapabilityLevel.L2_SCOPED_NAV.name, CapabilityLevel.L3_GUARDED_ACT.name)))

    private fun handleRequest(owner: String, req: JSONObject): JSONObject {
        val requestId = req.optString("requestId").trim()
        val question = req.optString("question").trim()
        val startUrl = req.optString("startUrl").trim()
        val capLevel = req.optString("capabilityLevel", CapabilityLevel.L2_SCOPED_NAV.name).trim()
        if (!REQUEST_ID_REGEX.matches(requestId) || question.length !in 1..1000) {
            return fail("INVALID_ARGUMENT")
        }
        if (capLevel !in ALLOWED_LEVELS) {
            return fail("INVALID_ARGUMENT")
        }
        val parsedUri = runCatching { Uri.parse(startUrl) }.getOrNull()
        val scheme = parsedUri?.scheme?.lowercase().orEmpty()
        val startHost = parsedUri?.host?.trim()?.lowercase().orEmpty()
        if ((scheme != "http" && scheme != "https") || startHost.isEmpty()) {
            return fail("INVALID_ARGUMENT")
        }

        val hostsArr = req.optJSONArray("allowedHosts") ?: return fail("INVALID_ARGUMENT")
        val normalizedHosts = LinkedHashSet<String>()
        for (i in 0 until hostsArr.length()) {
            val h = hostsArr.optString(i).trim().removePrefix("*.").trimEnd('.').lowercase()
            if (h.isNotEmpty() && !h.contains("/") && !h.contains(" ")) {
                normalizedHosts.add(h)
            }
        }
        if (normalizedHosts.isEmpty()) {
            return fail("INVALID_ARGUMENT")
        }
        val candidatePolicy = ScopePolicy(
            capabilityLevel = CapabilityLevel.valueOf(capLevel),
            allowedHosts = normalizedHosts
        )
        if (!candidatePolicy.isUrlAllowed(startUrl)) {
            return fail("INVALID_ARGUMENT")
        }

        val maxSteps = req.optInt("maxSteps", MAX_ALLOWED_STEPS).coerceIn(1, MAX_ALLOWED_STEPS)
        val ttlMinutes = req.optInt("ttlMinutes", MAX_TTL_MINUTES).coerceIn(1, MAX_TTL_MINUTES)
        val ttlMs = (ttlMinutes * 60_000L).coerceAtMost(MAX_TTL_MS)

        // Idempotent check on (owner, requestId)
        val existing = grants.values.find {
            it.optString("owner") == owner && it.optString("requestId") == requestId
        }
        if (existing != null) {
            val existingHosts = allowedHostsOf(existing).toSet()
            if (existing.optString("question") != question ||
                existing.optString("startUrl") != startUrl ||
                existing.optString("capabilityLevel") != capLevel ||
                existingHosts != normalizedHosts
            ) {
                return fail("CONFLICT")
            }
            return buildStatusJson(existing)
        }

        // Cleanup old expired records
        val now = nowMs()
        grants.values.filter { now - it.optLong("until", 0L) > REPLAY_RETENTION_MS }.forEach {
            val id = it.getString("taskId")
            prefs.edit().remove(id).apply()
            grants.remove(id)
            pendingL3Confirmations.remove(id)
        }
        if (grants.size >= MAX_GRANTS_STORED ||
            grants.values.count { phase(it) == "AWAITING_APPROVAL" } >= MAX_PENDING_APPROVALS
        ) {
            return fail("REQUEST_LIMIT")
        }

        val taskId = "exp_${UUID.randomUUID()}"
        val grant = JSONObject()
            .put("taskId", taskId)
            .put("owner", owner)
            .put("peerName", req.optString("peerName", "Mac"))
            .put("requestId", requestId)
            .put("question", question)
            .put("startUrl", startUrl)
            .put("currentUrl", startUrl)
            .put("allowedHosts", JSONArray(normalizedHosts.toList()))
            .put("capabilityLevel", capLevel)
            .put("maxSteps", maxSteps)
            .put("stepCount", 0)
            .put("ttlMs", ttlMs)
            .put("until", now + PENDING_APPROVAL_TTL_MS)
            .put("phase", "AWAITING_APPROVAL")
            .put("state", "AWAITING_APPROVAL")
            .put("pauseReason", "")
            .put("snapshotIds", JSONArray())

        return buildStatusJson(save(grant))
    }

    private fun handleGet(owner: String, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val g = grants[taskId]?.takeIf { it.optString("owner") == owner } ?: return fail("SCOPE_DENIED")
        return buildStatusJson(g)
    }

    private suspend fun handleObserve(owner: String, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val g = grants[taskId]?.takeIf { it.optString("owner") == owner } ?: return fail("SCOPE_DENIED")
        if (phase(g) != "ACTIVE") return fail("SCOPE_DENIED")
        if (taskId in runtime.browserDisk.stoppedTaskTombstones) return fail("SCOPE_DENIED")

        val policy = scopePolicyOf(g)
        val tab = resolveExploreTab(taskId, g)
        if (tab.url.isNotBlank() && !policy.isUrlAllowed(tab.url)) {
            save(
                changed(g)
                    .put("state", "WAITING_USER_CONFIRM")
                    .put("currentUrl", tab.url)
                    .put("pauseReason", "页面跳转到未授权域名: ${tab.url}")
            )
            return fail("OUT_OF_SCOPE")
                .put("state", "WAITING_USER_CONFIRM")
                .put("blockedUrl", tab.url)
        }

        val observedDocument = tab.documentId
        val liveObservation = executor.observeTab(tab)
        if (tab.documentId != observedDocument) return fail("STALE_SNAPSHOT")
        if (phase(grants.getValue(taskId)) != "ACTIVE") return fail("SCOPE_DENIED")
        val obs = liveObservation ?: runtime.agentEngine.observePage(taskId, DEFAULT_PAGE_ID)
            ?: return fail("OBSERVATION_UNAVAILABLE")

        if (obs.pageUrl.isNotBlank() && !policy.isUrlAllowed(obs.pageUrl)) {
            save(
                changed(g)
                    .put("state", "WAITING_USER_CONFIRM")
                    .put("currentUrl", obs.pageUrl)
                    .put("pauseReason", "页面跳转到未授权域名: ${obs.pageUrl}")
            )
            return fail("OUT_OF_SCOPE")
                .put("state", "WAITING_USER_CONFIRM")
                .put("blockedUrl", obs.pageUrl)
        }

        runtime.agentEngine.updateInteractiveObservation(taskId, DEFAULT_PAGE_ID, obs)
        val obsJson = observationToJson(obs)

        val nextState: String
        val nextReason: String
        if (obs.isLoginOrCaptchaWall) {
            tab.awaitingHumanLogin = true
            val host = runCatching { Uri.parse(obs.pageUrl).host.orEmpty() }.getOrDefault(obs.pageUrl)
            runtime.agentEngine.markPageWaitingLogin(taskId, DEFAULT_PAGE_ID, host)
            nextState = "WAITING_USER_LOGIN"
            nextReason = "检测到登录墙或验证码，需本人接管（禁止自动绕过）"
        } else {
            tab.awaitingHumanLogin = false
            nextState = if (pendingL3Confirmations.containsKey(taskId)) "WAITING_USER_CONFIRM" else "ACTIVE"
            nextReason = if (pendingL3Confirmations.containsKey(taskId)) g.optString("pauseReason") else ""
        }

        save(
            changed(g)
                .put("state", nextState)
                .put("pauseReason", nextReason)
                .put("currentUrl", obs.pageUrl.ifBlank { g.optString("currentUrl") })
                .put("lastObservation", obsJson)
                .put("observedDocument", if (liveObservation != null) observedDocument else "")
        )

        return ok()
            .put("taskId", taskId)
            .put("state", nextState)
            .put("pauseReason", nextReason)
            .put("observation", obsJson)
    }

    private suspend fun handleAct(owner: String, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val g = grants[taskId]?.takeIf { it.optString("owner") == owner } ?: return fail("SCOPE_DENIED")
        if (phase(g) != "ACTIVE") return fail("SCOPE_DENIED")
        if (taskId in runtime.browserDisk.stoppedTaskTombstones) return fail("SCOPE_DENIED")

        if (taskId in confirmingTasks) return fail("ACTION_IN_PROGRESS")
        pendingL3Confirmations[taskId]?.let { pending ->
            return ok()
                .put("status", "AWAITING_L3_CONFIRM")
                .put("state", "WAITING_USER_CONFIRM")
                .put("elementId", pending.elementId)
                .put("label", pending.label)
        }

        if (g.optString("state") == "WAITING_USER_LOGIN") {
            return fail("WAITING_USER_LOGIN")
                .put("state", "WAITING_USER_LOGIN")
                .put("message", "当前处于登录墙或验证码状态，请由本人接管后重新 observe")
        }

        val stepCount = g.optInt("stepCount", 0)
        val maxSteps = g.optInt("maxSteps", MAX_ALLOWED_STEPS).coerceIn(1, MAX_ALLOWED_STEPS)
        if (stepCount >= maxSteps) {
            return fail("STEP_LIMIT_REACHED")
                .put("stepCount", stepCount)
                .put("maxSteps", maxSteps)
        }

        val actionType = runCatching {
            PageActionType.valueOf(req.optString("actionType", "CLICK").trim().uppercase())
        }.getOrNull() ?: return fail("INVALID_ARGUMENT")

        val elementId = req.optString("elementId").trim()
        val inputValue = req.optString("inputValue")
        val resultingUrlHint = req.optString("resultingUrlHint").trim().takeIf { it.isNotEmpty() }

        val currentObs = runtime.agentEngine.observePage(taskId, DEFAULT_PAGE_ID)
        if (currentObs != null && currentObs.isLoginOrCaptchaWall) {
            save(
                changed(g)
                    .put("state", "WAITING_USER_LOGIN")
                    .put("pauseReason", "检测到登录墙或验证码，禁止自动执行")
            )
            return fail("WAITING_USER_LOGIN")
                .put("state", "WAITING_USER_LOGIN")
        }

        val expectedRevision = if (req.has("expectedRevision")) {
            req.optLong("expectedRevision")
        } else {
            currentObs?.snapshotRevision ?: 1L
        }

        val command = PageActionCommand(
            actionType = actionType,
            elementId = elementId,
            inputValue = inputValue,
            resultingUrlHint = resultingUrlHint
        )

        val tab = resolveExploreTab(taskId, g)
        when (val verdict = runtime.agentEngine.actOnPage(taskId, DEFAULT_PAGE_ID, expectedRevision, command)) {
            is ActOnPageVerdict.SuspendedL3ConfirmRequired -> {
                if (g.optString("observedDocument") != tab.documentId) return fail("STALE_SNAPSHOT")
                val target = currentObs?.nodes?.firstOrNull { it.elementId == verdict.elementId } ?: return fail("STALE_SNAPSHOT")
                val pending = PendingL3Confirmation(
                    taskId = taskId,
                    pageId = DEFAULT_PAGE_ID,
                    elementId = verdict.elementId,
                    label = verdict.elementLabel,
                    actionType = actionType,
                    inputValue = inputValue,
                    expectedRevision = expectedRevision,
                    tabId = tab.tabId,
                    documentId = tab.documentId,
                    pageUrl = currentObs.pageUrl,
                    target = target,
                    requestedAtMs = nowMs()
                )
                pendingL3Confirmations[taskId] = pending
                save(
                    changed(g)
                        .put("state", "WAITING_USER_CONFIRM")
                        .put("pauseReason", "敏感操作待本人拍板：${verdict.elementLabel}")
                )
                val highlighted = executor.highlightL3Target(tab, pending)
                if (pendingL3Confirmations[taskId] !== pending) return fail("STALE_CONFIRMATION")
                if (!highlighted || tab.documentId != pending.documentId) {
                    pendingL3Confirmations.remove(taskId)
                    save(changed(grants.getValue(taskId)).put("state", "ACTIVE")
                        .put("pauseReason", "页面或控件已变化，请重新观察并确认"))
                    return fail("STALE_SNAPSHOT")
                }
                runtime.tabPool.focusTabForHandoff(tab.tabId, "敏感操作待本人拍板：${verdict.elementLabel}")
                return ok()
                    .put("status", "AWAITING_L3_CONFIRM")
                    .put("state", "WAITING_USER_CONFIRM")
                    .put("elementId", verdict.elementId)
                    .put("label", verdict.elementLabel)
            }

            is ActOnPageVerdict.SuspendedOutOfScopeHost -> {
                save(
                    changed(g)
                        .put("state", "WAITING_USER_CONFIRM")
                        .put("pauseReason", "目标跨出授权域名: ${verdict.blockedUrl}")
                )
                return fail("OUT_OF_SCOPE")
                    .put("status", "SUSPENDED_OUT_OF_SCOPE")
                    .put("state", "WAITING_USER_CONFIRM")
                    .put("blockedUrl", verdict.blockedUrl)
            }

            is ActOnPageVerdict.StaleSnapshot -> {
                return fail("STALE_SNAPSHOT")
                    .put("expectedRevision", verdict.expectedRevision)
                    .put("actualRevision", verdict.actualRevision)
            }

            is ActOnPageVerdict.RejectedStoppedOrInvalid -> {
                return fail("ACTION_REJECTED")
                    .put("message", verdict.reason)
            }

            is ActOnPageVerdict.Executed -> {
                val execRes = executor.executeActionOnTab(tab, command)
                if (!execRes.ok) {
                    return fail(execRes.status.ifBlank { "EXECUTION_FAILED" })
                        .put("currentUrl", execRes.currentUrl)
                }
                executor.waitForSpaQuiet(tab, quietMs = 600L, maxWaitMs = 4_000L)

                val nextSteps = stepCount + 1
                val finalUrl = execRes.currentUrl.ifBlank { tab.url.ifBlank { g.optString("currentUrl") } }
                val policy = scopePolicyOf(g)
                val outOfScopeAfter = finalUrl.isNotBlank() && !policy.isUrlAllowed(finalUrl)

                val finalRev = maxOf(verdict.newRevision, execRes.snapshotRevision)
                runtime.agentEngine.observePage(taskId, DEFAULT_PAGE_ID)?.let { obs ->
                    runtime.agentEngine.updateInteractiveObservation(
                        taskId,
                        DEFAULT_PAGE_ID,
                        obs.copy(pageUrl = finalUrl.ifBlank { obs.pageUrl }, snapshotRevision = finalRev)
                    )
                }

                save(
                    changed(g)
                        .put("stepCount", nextSteps)
                        .put("currentUrl", finalUrl)
                        .put("state", if (outOfScopeAfter) "WAITING_USER_CONFIRM" else "ACTIVE")
                        .put("pauseReason", if (outOfScopeAfter) "执行后跳转至未授权域名: $finalUrl" else "")
                )

                return ok()
                    .put("status", "EXECUTED")
                    .put("newRevision", finalRev)
                    .put("currentUrl", finalUrl)
                    .put("stepCount", nextSteps)
                    .put("maxSteps", maxSteps)
                    .put("state", if (outOfScopeAfter) "WAITING_USER_CONFIRM" else "ACTIVE")
            }
        }
    }

    private suspend fun handleRead(owner: String, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val g = grants[taskId]?.takeIf { it.optString("owner") == owner } ?: return fail("SCOPE_DENIED")
        if (phase(g) != "ACTIVE") return fail("SCOPE_DENIED")
        if (taskId in runtime.browserDisk.stoppedTaskTombstones) return fail("SCOPE_DENIED")
        if (g.optString("state") == "WAITING_USER_LOGIN") {
            return fail("WAITING_USER_LOGIN").put("state", "WAITING_USER_LOGIN")
        }

        val tab = resolveExploreTab(taskId, g)
        val snapId = "snap_${taskId}_${nowMs()}"
        val snap = executor.captureSnapshotFromTab(tab, snapId) ?: return fail("CAPTURE_FAILED")

        val policy = scopePolicyOf(g)
        if (snap.canonicalUrl.isNotBlank() && !policy.isUrlAllowed(snap.canonicalUrl)) {
            save(
                changed(g)
                    .put("state", "WAITING_USER_CONFIRM")
                    .put("currentUrl", snap.canonicalUrl)
                    .put("pauseReason", "页面跳转到未授权域名: ${snap.canonicalUrl}")
            )
            return fail("OUT_OF_SCOPE")
                .put("state", "WAITING_USER_CONFIRM")
                .put("blockedUrl", snap.canonicalUrl)
        }

        runtime.persistSnapshotFile(snap)
        runtime.agentEngine.registerLocalSelectionOrPageSnapshot(snap)
        registerSnapshotForTask(taskId, snap.snapshotId)

        val blocksArr = JSONArray()
        var approxBytes = 0
        for (b in snap.blocks) {
            val item = JSONObject()
                .put("anchorId", b.anchorId)
                .put("tag", b.tag)
                .put("markdown", b.markdown)
            approxBytes += item.toString().length
            if (approxBytes > 32 * 1024) break
            blocksArr.put(item)
        }

        val tablesArr = JSONArray()
        for (t in snap.tables.take(10)) {
            val rowsArr = JSONArray()
            t.rows.take(50).forEach { r -> rowsArr.put(JSONArray(r)) }
            tablesArr.put(
                JSONObject()
                    .put("anchorId", t.anchorId)
                    .put("caption", t.caption)
                    .put("headers", JSONArray(t.headers))
                    .put("rows", rowsArr)
            )
        }

        val safeUrl = UaAndUrlSanitizer.redactShareableUrl(snap.canonicalUrl).ifBlank { snap.canonicalUrl }
        return ok()
            .put("taskId", taskId)
            .put("snapshotId", snap.snapshotId)
            .put(
                "snapshotContentUri",
                "content://com.oms.browser.snapshots/snapshot/${snap.snapshotId}?taskId=$taskId"
            )
            .put("title", snap.title)
            .put("url", safeUrl)
            .put("completeness", snap.completeness.name)
            .put("blocks", blocksArr)
            .put("tables", tablesArr)
    }

    private fun handleCancel(owner: String, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val g = grants[taskId]?.takeIf { it.optString("owner") == owner } ?: return fail("SCOPE_DENIED")
        val currentPhase = phase(g)
        if (currentPhase in setOf("CANCELLED", "REVOKED", "DECLINED", "EXPIRED")) {
            return buildStatusJson(g)
        }
        pendingL3Confirmations.remove(taskId)
        runtime.agentEngine.stopReads(taskId, "CANCELLED_BY_AGENT")
        val updated = save(
            changed(g)
                .put("phase", "CANCELLED")
                .put("state", "CANCELLED")
                .put("pauseReason", "CANCELLED_BY_AGENT")
        )
        return buildStatusJson(updated)
    }

    private fun resolveExploreTab(taskId: String, g: JSONObject): BrowserTabItem {
        val existing = runtime.tabPool.tabs.firstOrNull {
            it.boundTaskId == taskId && it.boundPageId == DEFAULT_PAGE_ID
        }
        if (existing != null) return existing
        return runtime.tabPool.openOrReuseAgentTab(
            taskId = taskId,
            pageId = DEFAULT_PAGE_ID,
            targetUrl = g.optString("currentUrl").ifBlank { g.optString("startUrl") }
        )
    }

    private fun buildStatusJson(g: JSONObject): JSONObject {
        val taskId = g.getString("taskId")
        val resolvedPhase = phase(g)
        val pending = pendingL3Confirmations[taskId]
        val out = ok()
            .put("taskId", taskId)
            .put("phase", resolvedPhase)
            .put("state", if (resolvedPhase == "EXPIRED") "EXPIRED" else g.optString("state", resolvedPhase))
            .put("stepCount", g.optInt("stepCount", 0))
            .put("maxSteps", g.optInt("maxSteps", MAX_ALLOWED_STEPS))
            .put("ttlMs", g.optLong("ttlMs", MAX_TTL_MS))
            .put("allowedHosts", g.optJSONArray("allowedHosts") ?: JSONArray())
            .put("capabilityLevel", g.optString("capabilityLevel", CapabilityLevel.L2_SCOPED_NAV.name))
            .put("currentUrl", g.optString("currentUrl"))
            .put("pauseReason", g.optString("pauseReason"))
        if (pending != null && resolvedPhase == "ACTIVE") {
            out.put(
                "pendingL3Confirmation",
                JSONObject()
                    .put("elementId", pending.elementId)
                    .put("label", pending.label)
                    .put("actionType", pending.actionType.name)
            )
        } else {
            out.put("pendingL3Confirmation", JSONObject.NULL)
        }
        if (g.has("lastObservation") && resolvedPhase == "ACTIVE") {
            out.put("lastObservation", g.optJSONObject("lastObservation"))
        } else {
            out.put("lastObservation", JSONObject.NULL)
        }
        val lastSnap = g.optString("lastSnapshotId")
        out.put("lastSnapshotId", if (lastSnap.isNotBlank() && resolvedPhase == "ACTIVE") lastSnap else JSONObject.NULL)
        return out
    }

    private fun observationToJson(obs: InteractivePageObservation): JSONObject {
        val nodesArr = JSONArray()
        obs.nodes.forEach { n ->
            nodesArr.put(
                JSONObject()
                    .put("elementId", n.elementId)
                    .put("tag", n.tag)
                    .put("role", n.role)
                    .put("label", n.label)
                    .put("href", n.href)
                    .put("currentValue", n.currentValue)
                    .put("inViewport", n.inViewport)
                    .put("isSensitiveL3Action", n.isSensitiveL3Action)
            )
        }
        return JSONObject()
            .put("pageUrl", obs.pageUrl)
            .put("title", obs.title)
            .put("snapshotRevision", obs.snapshotRevision)
            .put("isLoginOrCaptchaWall", obs.isLoginOrCaptchaWall)
            .put("nodes", nodesArr)
    }
}
