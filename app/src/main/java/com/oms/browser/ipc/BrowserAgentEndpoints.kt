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
import com.oms.browser.OmsBrowserApplication
import com.oms.browser.page.PageSearchMode
import com.oms.browser.protocol.CapabilityLevel
import com.oms.browser.protocol.PageActionCommand
import com.oms.browser.protocol.PageActionType
import com.oms.browser.protocol.ProcessingTarget
import com.oms.browser.protocol.ProtocolCallResult
import com.oms.browser.protocol.ScopePolicy
import com.oms.browser.protocol.ShowSourceResult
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
        const val MSG_RPC_REPLY = 200
    }

    private val incomingMessenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val replyTo = msg.replyTo
            val reqJsonStr = msg.data?.getString("payload").orEmpty()
            val respObj = dispatchRpc(msg.what, reqJsonStr, msg.sendingUid)
            if (replyTo != null) {
                val reply = Message.obtain(null, MSG_RPC_REPLY)
                reply.data = Bundle().apply { putString("payload", respObj.toString()) }
                runCatching { replyTo.send(reply) }
            }
        }
    })

    override fun onBind(intent: Intent?): IBinder = incomingMessenger.binder

    private fun dispatchRpc(code: Int, rawJson: String, uid: Int): JSONObject {
        val app = OmsBrowserApplication.instance ?: return JSONObject().put("ok", false).put("error", "APP_NOT_READY")
        val rt = app.runtime
        val req = runCatching { JSONObject(rawJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())

        if (code in 110..113 || req.has("verificationOwner")) {
            if (packageManager.getPackagesForUid(uid)?.contains("com.oms.client") != true || !req.has("verificationOwner"))
                return JSONObject().put("ok", false).put("code", "SCOPE_DENIED").put("retryable", false)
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
                            "content://${applicationContext.packageName}.snapshots/snapshot/${snap.snapshotId}"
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
                val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(
                    "oms-browser://handoff?action=showSource&taskId=$taskId&pageId=$pageId&snapshotId=$snapshotId&quoteId=$quoteId"
                )).apply {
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

            MSG_ACT_ON_PAGE -> {
                val verdict = rt.agentEngine.actOnPage(
                    taskId = req.optString("taskId"),
                    pageId = req.optString("pageId"),
                    expectedRevision = req.optLong("expectedRevision"),
                    command = PageActionCommand(
                        actionType = PageActionType.valueOf(req.optString("actionType", "CLICK")),
                        elementId = req.optString("elementId"),
                        inputValue = req.optString("inputValue")
                    )
                )
                JSONObject().put("ok", true).put("verdict", verdict.toString())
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
}

/**
 * Zero-copy snapshot stream provider (`ParcelFileDescriptor.MODE_READ_ONLY`) eliminating
 * Android Binder `TransactionTooLargeException` for large `L-Read` documents and tables.
 */
class BrowserSnapshotProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("Snapshots are immutable and strictly read-only")
        }
        val snapshotId = uri.lastPathSegment?.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            ?: throw FileNotFoundException("Missing snapshotId in $uri")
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
        val file = File(File(context?.filesDir, "snapshots"), "$snapshotId.md")
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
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
