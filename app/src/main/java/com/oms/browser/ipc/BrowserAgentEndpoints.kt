package com.oms.browser.ipc

import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.OmsBrowserApplication
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.PageSearchMode
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.protocol.ActOnPageVerdict
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.PageActionCommand
import com.oms.browser.protocol.PageActionType
import com.oms.browser.protocol.PageReadState
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.ProtocolCallResult
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.protocol.ShowSourceResult
import com.oms.browser.protocol.TaskState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * Same-signature protected control-plane Service (`com.oms.permission.BROWSER_AGENT_IPC`).
 *
 * When `com.oms.client` binds with `Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT`,
 * Xiaomi HyperOS promotes `com.oms.browser` to foreground/visible priority during background L1/L2 reads!
 */
class BrowserAgentService : Service() {

    companion object {
        const val MSG_START_READ = 101
        const val MSG_GET_READ = 102
        const val MSG_SEARCH_IN_PAGE = 103
        const val MSG_SHOW_SOURCE = 104
        const val MSG_STOP_READS = 105
        const val MSG_OBSERVE_PAGE = 106
        const val MSG_ACT_ON_PAGE = 107
        const val MSG_SYNC_PROXY_SUB = 108
        const val MSG_SYNC_AI_AND_CONFIG = 109
        const val MSG_EXPLORE_CAPABILITIES = 114
        const val MSG_EXPLORE_REQUEST = 115
        const val MSG_EXPLORE_GET = 116
        const val MSG_EXPLORE_READ = 117
        const val MSG_EXPLORE_CANCEL = 118
        const val MSG_AGENT_UTILITY = 119
        const val MSG_RPC_REPLY = 200
        private const val MAX_DOWNLOAD_TO_MAC_BYTES = OmsHostBridgeClient.MAX_INBOX_BYTES
    }

    private val incomingMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val replyTo = msg.replyTo
            val reqJsonStr = msg.data?.getString("payload").orEmpty()
            val code = msg.what
            val uid = msg.sendingUid
            val app = OmsBrowserApplication.instance
            if (app == null) {
                sendReply(replyTo, JSONObject().put("ok", false).put("error", "APP_NOT_READY"))
                return
            }
            if (code in setOf(MSG_OBSERVE_PAGE, MSG_ACT_ON_PAGE, MSG_EXPLORE_READ, MSG_AGENT_UTILITY)) {
                app.runtime.scope.launch {
                    val respObj = runCatching { dispatchRpcAsync(app.runtime, code, reqJsonStr, uid) }
                        .getOrElse { err ->
                            JSONObject()
                                .put("ok", false)
                                .put("code", "INTERNAL_ERROR")
                                .put("message", err.message.orEmpty())
                        }
                    sendReply(replyTo, respObj)
                }
            } else {
                val respObj = dispatchRpcSync(app.runtime, code, reqJsonStr, uid)
                sendReply(replyTo, respObj)
            }
        }
    })

    private fun sendReply(replyTo: Messenger?, payload: JSONObject) {
        if (replyTo == null) return
        val reply = Message.obtain(null, MSG_RPC_REPLY)
        reply.data = Bundle().apply { putString("payload", payload.toString()) }
        runCatching { replyTo.send(reply) }
    }

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder

    private fun isTrustedClientUid(uid: Int): Boolean =
        packageManager.getPackagesForUid(uid)?.contains("com.oms.client") == true

    private fun scopeDenied(): JSONObject =
        JSONObject().put("ok", false).put("code", "SCOPE_DENIED").put("retryable", false)

    private fun isExploreScopedRequest(rt: BrowserRuntimeHub, req: JSONObject): Boolean {
        val taskId = req.optString("taskId")
        return taskId.startsWith("exp_") || rt.exploreController.hasGrant(taskId)
    }

    private fun dispatchRpcSync(rt: BrowserRuntimeHub, code: Int, rawJson: String, uid: Int): JSONObject {
        val req = runCatching { JSONObject(rawJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())

        if (code in 114..118) {
            if (!isTrustedClientUid(uid)) return scopeDenied()
            return rt.exploreController.rpc(code, req)
        }
        if (code in 110..113 || (req.has("verificationOwner") && code in setOf(MSG_SEARCH_IN_PAGE, MSG_SHOW_SOURCE))) {
            if (!isTrustedClientUid(uid) || !req.has("verificationOwner")) return scopeDenied()
            return rt.externalVerification.rpc(code, req)
        }
        if (req.optString("taskId").startsWith("ext_")) return JSONObject().put("ok", false).put("error", "SCOPE_DENIED")
        if (rt.localCoordinator.getTask(req.optString("taskId"))?.selectedTabs?.isNotEmpty() == true) {
            return JSONObject().put("ok", false).put("error", "SCOPE_DENIED")
        }
        return when (code) {
            MSG_START_READ -> {
                val taskId = req.optString("taskId")
                val pageId = req.optString("pageId")
                val targetUrl = req.optString("targetUrl")
                val hostsArr = req.optJSONArray("allowedHosts") ?: JSONArray()
                val hosts = HashSet<String>()
                for (i in 0 until hostsArr.length()) hosts.add(hostsArr.optString(i))
                if (hosts.isEmpty()) Uri.parse(targetUrl).host?.let { hosts.add(it) }
                val cap = runCatching {
                    CapabilityLevel.valueOf(req.optString("capabilityLevel", CapabilityLevel.L1_SCOPED_READ.name))
                }.getOrDefault(CapabilityLevel.L1_SCOPED_READ)

                val policy = ScopePolicy(
                    capabilityLevel = cap,
                    allowedHosts = hosts,
                    allowedProcessingTargets = setOf(ProcessingTarget.ON_DEVICE, ProcessingTarget.MAC_OMSD, ProcessingTarget.CLOUD_PROVIDER)
                )
                when (val res = rt.agentEngine.startRead(taskId, pageId, targetUrl, policy)) {
                    is ProtocolCallResult.Ok -> {
                        rt.tabPool.openOrReuseAgentTab(taskId, pageId, targetUrl)
                        JSONObject()
                            .put("ok", true)
                            .put("pageId", res.value.pageId)
                            .put("pageVersion", res.value.pageVersion)
                            .put("state", res.value.state.name)
                    }
                    is ProtocolCallResult.Conflict -> JSONObject().put("ok", false).put("error", "CONFLICT").put("message", res.message)
                    is ProtocolCallResult.UnauthorizedScope -> JSONObject().put("ok", false).put("error", "UNAUTHORIZED_SCOPE").put("message", res.message)
                    is ProtocolCallResult.ReceiptHeldTimeout -> JSONObject().put("ok", false).put("error", "RECEIPT_HELD")
                    is ProtocolCallResult.OfflinePendingSync -> JSONObject().put("ok", false).put("error", "OFFLINE")
                }
            }

            MSG_GET_READ -> {
                val taskId = req.optString("taskId")
                val pageId = req.optString("pageId")
                val (rec, snap) = rt.agentEngine.getRead(taskId, pageId)
                if (rec == null) {
                    JSONObject().put("ok", false).put("error", "NOT_FOUND")
                } else {
                    val out = JSONObject()
                        .put("ok", true)
                        .put("pageVersion", rec.pageVersion)
                        .put("state", rec.state.name)
                        .put("reason", rec.pauseOrErrorReason)
                        .put("captureAttemptCount", rec.captureAttemptCount)
                        .put("handoffUri", "oms-browser://handoff?taskId=$taskId&pageId=$pageId")
                    if (snap != null) {
                        out.put("snapshotId", snap.snapshotId)
                        out.put(
                            "snapshotContentUri",
                            "content://${applicationContext.packageName}.snapshots/snapshot/${snap.snapshotId}?taskId=$taskId"
                        )
                    }
                    out
                }
            }

            MSG_SEARCH_IN_PAGE -> {
                val res = rt.agentEngine.searchInPage(
                    taskId = req.optString("taskId"),
                    pageId = req.optString("pageId"),
                    snapshotId = req.optString("snapshotId"),
                    query = req.optString("query"),
                    mode = runCatching { PageSearchMode.valueOf(req.optString("mode", "KEYWORD")) }.getOrDefault(PageSearchMode.KEYWORD)
                )
                if (res == null) {
                    JSONObject().put("ok", false).put("error", "SNAPSHOT_NOT_FOUND")
                } else {
                    val arr = JSONArray()
                    res.matchedBlocks.forEach { b ->
                        arr.put(JSONObject().put("anchorId", b.anchorId).put("markdown", b.markdown))
                    }
                    JSONObject().put("ok", true).put("blocks", arr)
                }
            }

            MSG_SHOW_SOURCE -> {
                val taskId = req.optString("taskId")
                val pageId = req.optString("pageId")
                val snapshotId = req.optString("snapshotId")
                val quoteId = req.optString("quoteId")
                val outcome = rt.agentEngine.showSource(taskId, pageId, snapshotId, quoteId)
                val openIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("oms-browser://handoff?action=showSource&taskId=$taskId&pageId=$pageId&snapshotId=$snapshotId&quoteId=$quoteId")
                ).apply {
                    setPackage(packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(openIntent)
                when (outcome) {
                    is ShowSourceResult.HighlightedInPage ->
                        JSONObject().put("ok", true).put("status", "LOCATED").put("anchor", outcome.locate.blockAnchor)
                    is ShowSourceResult.HistoricalFallbackShown ->
                        JSONObject().put("ok", true).put("status", "HISTORICAL_FALLBACK").put("quote", outcome.fallback.savedQuote)
                    is ShowSourceResult.SourcePurged ->
                        JSONObject().put("ok", true).put("status", "SOURCE_PURGED").put("message", outcome.message)
                }
            }

            MSG_STOP_READS -> {
                val stopped = rt.agentEngine.stopReads(req.optString("taskId"), req.optString("reason", "STOPPED_BY_HOST"))
                JSONObject().put("ok", true).put("stoppedCount", stopped.size)
            }

            MSG_SYNC_PROXY_SUB -> {
                val count = rt.importSubscriptionTextOrNodes(
                    rawText = req.optString("rawSubscription"),
                    enableSubRules = req.optBoolean("enableSubRules", false)
                )
                JSONObject().put("ok", true).put("importedNodes", count)
            }

            MSG_SYNC_AI_AND_CONFIG -> {
                val key = req.optString("apiKey").trim()
                if (key.isNotEmpty()) {
                    val provStr = req.optString("provider", if (key.startsWith("AIza")) "GEMINI" else "OPENAI_COMPAT").uppercase()
                    val prov = if (provStr.contains("GEMINI")) com.oms.browser.ai.AiProviderKind.GEMINI else com.oms.browser.ai.AiProviderKind.OPENAI_COMPAT
                    rt.aiClient.saveConfig(
                        com.oms.browser.ai.AiEndpointConfig(
                            provider = prov,
                            apiKey = key,
                            baseUrl = req.optString("baseUrl"),
                            modelName = req.optString("model")
                        )
                    )
                }
                val rawSub = req.optString("rawSubscription").trim()
                val importedNodes = if (rawSub.isNotEmpty()) {
                    rt.importSubscriptionTextOrNodes(rawSub, req.optBoolean("enableSubRules", false))
                } else 0
                JSONObject().put("ok", true).put("importedNodes", importedNodes).put("aiKeyConfigured", key.isNotEmpty())
            }

            else -> JSONObject().put("ok", false).put("error", "UNKNOWN_OP_$code")
        }
    }

    private suspend fun dispatchRpcAsync(rt: BrowserRuntimeHub, code: Int, rawJson: String, uid: Int): JSONObject {
        val req = runCatching { JSONObject(rawJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())

        if (code == MSG_EXPLORE_READ) {
            if (!isTrustedClientUid(uid)) return scopeDenied()
            return rt.exploreController.rpcAsync(code, req)
        }

        if (code == MSG_AGENT_UTILITY) {
            if (!isTrustedClientUid(uid)) return scopeDenied()
            return handleUtilityRpc(rt, req)
        }

        if (code == MSG_OBSERVE_PAGE || code == MSG_ACT_ON_PAGE) {
            if (isExploreScopedRequest(rt, req) || req.has("verificationOwner")) {
                if (!isTrustedClientUid(uid)) return scopeDenied()
                return rt.exploreController.rpcAsync(code, req)
            }
            if (req.optString("taskId").startsWith("ext_")) return scopeDenied()
            if (rt.localCoordinator.getTask(req.optString("taskId"))?.selectedTabs?.isNotEmpty() == true) {
                return scopeDenied()
            }
            return when (code) {
                MSG_OBSERVE_PAGE -> handleLegacyObserve(rt, req)
                MSG_ACT_ON_PAGE -> handleLegacyAct(rt, req)
                else -> JSONObject().put("ok", false).put("error", "UNKNOWN_OP_$code")
            }
        }

        return dispatchRpcSync(rt, code, rawJson, uid)
    }

    private suspend fun handleLegacyObserve(rt: BrowserRuntimeHub, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val pageId = req.optString("pageId")
        val tab = rt.tabPool.tabs.firstOrNull { it.boundTaskId == taskId && it.boundPageId == pageId }
        val liveObs = tab?.let { rt.tabPool.observeLInteractFromTab(it) }
        val obs = if (liveObs != null) {
            rt.agentEngine.updateInteractiveObservation(taskId, pageId, liveObs)
            liveObs
        } else {
            rt.agentEngine.observePage(taskId, pageId)
        } ?: return JSONObject().put("ok", false).put("error", "OBSERVATION_NOT_FOUND")
        return JSONObject().put("ok", true).put("observation", serializeObservation(obs))
    }

    private suspend fun handleLegacyAct(rt: BrowserRuntimeHub, req: JSONObject): JSONObject {
        val taskId = req.optString("taskId")
        val pageId = req.optString("pageId")
        val expectedRevision = req.optLong("expectedRevision")
        val actionType = runCatching {
            PageActionType.valueOf(req.optString("actionType", "CLICK").uppercase())
        }.getOrDefault(PageActionType.CLICK)
        val cmd = PageActionCommand(
            actionType = actionType,
            elementId = req.optString("elementId"),
            inputValue = req.optString("inputValue"),
            resultingUrlHint = req.optString("resultingUrlHint").takeIf { it.isNotBlank() }
        )
        val verdict = rt.agentEngine.actOnPage(taskId, pageId, expectedRevision, cmd)
        val tab = rt.tabPool.tabs.firstOrNull { it.boundTaskId == taskId && it.boundPageId == pageId }
        if (verdict is ActOnPageVerdict.Executed && tab?.webView != null) {
            val exec = rt.tabPool.executePageActionOnTab(tab, cmd)
            return JSONObject()
                .put("ok", exec?.optBoolean("ok", true) ?: true)
                .put("status", exec?.optString("status", "EXECUTED") ?: "EXECUTED")
                .put("newRevision", verdict.newRevision)
                .put("currentUrl", exec?.optString("currentUrl", tab.url) ?: tab.url)
                .put("verdict", verdict.toString())
        }
        if (verdict is ActOnPageVerdict.SuspendedL3ConfirmRequired && tab?.webView != null) {
            rt.tabPool.highlightL3PrefillOnTab(tab, verdict.elementId, verdict.elementLabel)
            rt.tabPool.focusTabForHandoff(tab.tabId, "敏感操作待本人拍板：${verdict.elementLabel}")
        }
        return JSONObject().put("ok", true).put("verdict", verdict.toString())
    }

    private suspend fun handleUtilityRpc(rt: BrowserRuntimeHub, req: JSONObject): JSONObject {
        val op = req.optString("operation").trim().lowercase()
        val rawUrl = req.optString("url").trim()
        val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase().orEmpty()
        if ((scheme != "http" && scheme != "https") || parsed?.host.isNullOrBlank()) {
            return JSONObject().put("ok", false).put("code", "INVALID_ARGUMENT").put("retryable", false)
        }

        return when (op) {
            "handoff" -> {
                val tab = rt.tabPool.openHumanTab(rawUrl, switchToTab = true)
                val title = req.optString("title").trim()
                if (title.isNotEmpty()) tab.title = title
                JSONObject()
                    .put("ok", true)
                    .put("operation", "handoff")
                    .put("tabId", tab.tabId)
                    .put("url", tab.url)
            }

            "download_to_mac" -> {
                val peer = req.optString("peerMacId")
                if (peer.isBlank()) return scopeDenied()
                val dlRes = try {
                    rt.sessionDownloads.fetch(rawUrl, req.optString("filename"), req.optString("sessionApproval"),
                        MAX_DOWNLOAD_TO_MAC_BYTES, peer = peer)
                } catch (err: DownloadSessionException) {
                    return err.response
                } catch (err: SecurityException) {
                    // Private/loopback target, unresolvable host, blocked route or non-http redirect.
                    return JSONObject().put("ok", false).put("code", "DOWNLOAD_TARGET_DENIED")
                        .put("retryable", false).put("message", err.message.orEmpty())
                } catch (err: java.io.IOException) {
                    return JSONObject().put("ok", false).put("code", "DOWNLOAD_FAILED").put("retryable", true)
                }

                val requestedName = req.optString("filename").trim()
                val rawName = requestedName.ifBlank {
                    runCatching { Uri.parse(dlRes.finalUrl).lastPathSegment.orEmpty() }.getOrDefault("")
                }
                val safeName = rawName
                    .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
                    .trim('_', '.')
                    .take(120)
                    .ifBlank { "download_${System.currentTimeMillis()}.bin" }

                // Retain the local download and send the exact bytes of this request, including on name collisions.
                val file = try {
                    withContext(Dispatchers.IO) { saveDownload(rt.downloadsDir, safeName, dlRes.bytes) }
                } catch (e: java.io.IOException) {
                    return JSONObject().put("ok", false).put("code", "FILE_WRITE_FAILED").put("retryable", true)
                }
                val pushResp = rt.hostBridge.pushInboxFile(file, safeName, dlRes.contentType,
                    UaAndUrlSanitizer.redactShareableUrl(dlRes.finalUrl), expectedMacId = peer)
                JSONObject(pushResp.toString())
                    .put("operation", "download_to_mac")
                    .put("filename", safeName)
                    .put("sizeBytes", dlRes.bytes.size)
            }

            else -> JSONObject().put("ok", false).put("code", "INVALID_ARGUMENT").put("retryable", false)
        }
    }

    private fun saveDownload(downloadsDir: File, name: String, bytes: ByteArray): File {
        val stagingDir = File(downloadsDir, ".incoming").apply { mkdirs() }
        val staged = File.createTempFile("agent-", ".part", stagingDir)
        try {
            staged.writeBytes(bytes)
            val base = File(name)
            val ext = base.extension.let { if (it.isEmpty()) "" else ".$it" }
            var dest = File(downloadsDir, name)
            var suffix = 2
            while (!dest.createNewFile()) {
                dest = File(downloadsDir, "${base.nameWithoutExtension}_${suffix++}$ext")
            }
            if (!staged.renameTo(dest)) {
                dest.delete()
                throw java.io.IOException("Could not publish completed download")
            }
            return dest
        } finally {
            staged.delete()
        }
    }

    private fun serializeObservation(obs: InteractivePageObservation): JSONObject {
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

/**
 * Zero-copy snapshot stream provider (`ParcelFileDescriptor.MODE_READ_ONLY`) eliminating
 * Android Binder `TransactionTooLargeException` for large `L-Read` documents and tables,
 * hardened with unified grant/task authorization checks against revoked or expired scopes.
 */
class BrowserSnapshotProvider : ContentProvider() {

    companion object {
        private val TRUSTED_CALLERS = setOf("com.oms.browser", "com.oms.client")

        fun isSnapshotAccessAllowed(
            snapshotId: String,
            taskId: String?,
            callingPackage: String?,
            runtime: BrowserRuntimeHub
        ): Boolean {
            if (snapshotId.isBlank()) return false
            if (!callingPackage.isNullOrBlank() && callingPackage !in TRUSTED_CALLERS) {
                return false
            }
            // Ensure disk-persisted revocation/purge tombstones are hydrated even if an IPC query
            // arrives during the first milliseconds of cold start before async init completes.
            runtime.agentEngine.ensureLoaded()
            if (snapshotId in runtime.browserDisk.purgedSnapshotTombstones) {
                return false
            }

            // 1. Check L2/L3 Explore grant ownership
            val expOwner = runtime.exploreController.findTaskIdForSnapshot(snapshotId)
            val isExpScoped = expOwner != null ||
                taskId?.startsWith("exp_") == true ||
                snapshotId.startsWith("snap_exp_") ||
                snapshotId.startsWith("exp_")
            if (isExpScoped) {
                val effectiveExpTaskId = expOwner ?: taskId?.takeIf { it.startsWith("exp_") } ?: return false
                if (taskId != null && expOwner != null && taskId != expOwner) return false
                return runtime.exploreController.isSnapshotGrantActive(effectiveExpTaskId, snapshotId)
            }

            // 2. Check ExternalVerification grant ownership
            val extOwner = findExternalVerificationTaskId(snapshotId, runtime)
            val isExtScoped = extOwner != null ||
                taskId?.startsWith("ext_") == true ||
                snapshotId.startsWith("snap_ext_") ||
                snapshotId.startsWith("ext_")
            if (isExtScoped) {
                val effectiveExtTaskId = extOwner ?: taskId?.takeIf { it.startsWith("ext_") } ?: return false
                if (taskId != null && extOwner != null && taskId != extOwner) return false
                val grant = runtime.externalVerification.grants[effectiveExtTaskId] ?: return false
                if (runtime.externalVerification.phase(grant) != "TASK_AVAILABLE") return false
                if (effectiveExtTaskId in runtime.browserDisk.stoppedTaskTombstones) return false
                val task = runtime.localCoordinator.getTask(effectiveExtTaskId)
                if (task != null && task.state == TaskState.CANCELLED) return false
                return true
            }

            // 3. Check legacy BrowserAgentEngine task revocation/expiry
            if (!taskId.isNullOrBlank()) {
                if (taskId in runtime.browserDisk.stoppedTaskTombstones) return false
                // Resolve the real owner by snapshotId first: a forged or unrelated taskId must not
                // turn an owned snapshot into an "unknown legacy" one and bypass revocation.
                val owners = runtime.browserDisk.pageRecords.values.filter { it.snapshotId == snapshotId }
                if (owners.isNotEmpty() && owners.none { it.taskId == taskId }) return false
                val matching = owners.firstOrNull { it.taskId == taskId }
                if (matching != null && (matching.state == PageReadState.STOPPED || matching.scopePolicy.isExpired())) {
                    return false
                }
            } else {
                val matching = runtime.browserDisk.pageRecords.values.firstOrNull { it.snapshotId == snapshotId }
                if (matching != null &&
                    (matching.taskId in runtime.browserDisk.stoppedTaskTombstones ||
                        matching.state == PageReadState.STOPPED ||
                        matching.scopePolicy.isExpired())
                ) {
                    return false
                }
            }

            // 4. Preserve legacy compatibility for non-revoked snapshots
            return true
        }

        private fun findExternalVerificationTaskId(snapshotId: String, runtime: BrowserRuntimeHub): String? {
            for (grantId in runtime.externalVerification.grants.keys) {
                if (snapshotId.startsWith("snap_${grantId}_") || snapshotId == grantId) {
                    return grantId
                }
                val task = runtime.localCoordinator.getTask(grantId)
                if (task != null && task.adoptedSnapshots.values.any { it.snapshotId == snapshotId }) {
                    return grantId
                }
            }
            return null
        }
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("Snapshots are immutable and strictly read-only")
        }
        val snapshotId = uri.lastPathSegment?.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            ?: throw FileNotFoundException("Missing snapshotId in $uri")
        val taskId = uri.getQueryParameter("taskId")?.takeIf { it.isNotBlank() }
        // Fail closed: before the runtime is ready no grant state can be checked.
        val runtime = OmsBrowserApplication.instance?.runtime
            ?: throw SecurityException("Browser runtime not ready; snapshot access denied: $snapshotId")
        if (!isSnapshotAccessAllowed(snapshotId, taskId, callingPackage, runtime)) {
            throw SecurityException("Snapshot access denied or grant revoked/expired: $snapshotId")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val target = File(File(ctx.filesDir, "snapshots"), "$snapshotId.md")
        if (!target.exists()) {
            throw FileNotFoundException("Snapshot not found or purged: $snapshotId")
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val snapshotId = uri.lastPathSegment?.replace(Regex("""[^a-zA-Z0-9._-]"""), "_").orEmpty()
        val taskId = uri.getQueryParameter("taskId")?.takeIf { it.isNotBlank() }
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        val runtime = OmsBrowserApplication.instance?.runtime ?: return cursor
        if (!isSnapshotAccessAllowed(snapshotId, taskId, callingPackage, runtime)) {
            return cursor
        }
        val file = File(File(context?.filesDir, "snapshots"), "$snapshotId.md")
        if (file.exists()) {
            cursor.addRow(arrayOf(file.name, file.length()))
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "text/markdown"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
