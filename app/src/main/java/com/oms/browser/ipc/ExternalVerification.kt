package com.oms.browser.ipc

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import com.oms.browser.ai.AiEndpointConfig
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.protocol.CitationItem
import com.oms.browser.protocol.TaskState
import com.oms.browser.tabs.BrowserTabItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Only the signature-protected Messenger and the browser's own consent UI enter this class, on main. */
class ExternalVerification(context: Context, private val runtime: BrowserRuntimeHub) {
    private val prefs = context.getSharedPreferences("verification_grants_v1", Context.MODE_PRIVATE)
    val grants = mutableStateMapOf<String, JSONObject>()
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
    private fun fail(code: String) = JSONObject().put("ok", false).put("code", code).put("retryable", false)
    private fun ok() = JSONObject().put("ok", true)
    fun phase(g: JSONObject): String = if (g.getString("phase") in setOf("AWAITING_SELECTION", "TASK_AVAILABLE") &&
        System.currentTimeMillis() >= g.getLong("until")) "EXPIRED" else g.getString("phase")

    fun stopSharing(id: String) {
        val g = grants[id] ?: return
        val next = if (phase(g) == "AWAITING_SELECTION") "DECLINED" else "REVOKED"
        if (g.getString("phase") == "TASK_AVAILABLE" && runtime.localCoordinator.getTask(id) != null)
            runtime.tabComparison.cancelTask(id, "SHARING_REVOKED")
        save(changed(g).put("phase", next).removeSourceRequest())
    }

    private fun JSONObject.removeSourceRequest() = apply { remove("sourceRequest") }

    fun approve(id: String, tabs: List<BrowserTabItem>, materials: Boolean, displayedConfig: AiEndpointConfig): Boolean {
        val g = grants[id] ?: return false
        if (phase(g) != "AWAITING_SELECTION") return false
        // A process death between task creation and saving consent must never rebind old evidence.
        if (runtime.localCoordinator.getTask(id) != null) {
            stopSharing(id)
            return false
        }
        val cloud = if (g.getString("target") == "CLOUD_PROVIDER")
            displayedConfig.takeIf { it.isLiveModelConfigured && it == runtime.aiClient.loadConfig() } ?: return false else null
        if (!runtime.tabComparison.start(tabs, g.getString("question"), cloud, id)) return false
        save(changed(g).put("phase", "TASK_AVAILABLE").put("materials", materials)
            .put("until", System.currentTimeMillis() + 30 * 60_000))
        return true
    }

    private fun targets() = buildList {
        add("ON_DEVICE")
        if (runtime.aiClient.loadConfig().isLiveModelConfigured) add("CLOUD_PROVIDER")
    }

    fun rpc(code: Int, req: JSONObject): JSONObject {
        val owner = req.getString("verificationOwner")
        if (owner.isBlank() || owner.length > 200) return fail("INVALID_ARGUMENT")
        if (code == 110) return ok().put("feature", "multiTabVerify.v1").put("maxSources", 4)
            .put("processingTargets", JSONArray(targets())).put("authenticatedReturn", true)
        if (code == 111) {
            val key = req.optString("requestId")
            val q = req.optString("question").trim()
            val target = req.optString("target", "ON_DEVICE")
            if (!Regex("[A-Za-z0-9._-]{1,128}").matches(key) || q.length !in 1..1000) return fail("INVALID_ARGUMENT")
            val existing = grants.values.find { it.getString("owner") == owner && it.getString("requestId") == key }
            if (existing != null) {
                if (q != existing.getString("question") || target != existing.getString("target")) return fail("CONFLICT")
                return status(existing)
            }
            if (target !in targets()) return fail("TARGET_UNAVAILABLE")
            val now = System.currentTimeMillis()
            // Keep terminal replay keys for one day, without retaining page content in this store.
            grants.values.filter { now - it.getLong("until") > 86_400_000 }.forEach {
                val id = it.getString("taskId")
                prefs.edit().remove(id).apply()
                grants.remove(id)
            }
            if (grants.size >= 128 || grants.values.count { phase(it) == "AWAITING_SELECTION" } >= 4)
                return fail("REQUEST_LIMIT")
            return status(save(JSONObject().put("taskId", "ext_${UUID.randomUUID()}").put("owner", owner)
                .put("peerName", req.optString("peerName", "Mac")).put("requestId", key).put("question", q).put("target", target).put("until", now + 300_000)
                .put("phase", "AWAITING_SELECTION")))
        }
        val id = req.optString("taskId")
        val g = grants[id]?.takeIf { it.getString("owner") == owner } ?: return fail("SCOPE_DENIED")
        val current = phase(g)
        if (code == 113) {
            if (current == "TASK_AVAILABLE" && runtime.tabComparison.cancelTask(id, "CANCELLED_BY_AGENT").state == TaskState.COMPLETED) return get(g, req)
            if (current == "AWAITING_SELECTION" || current == "TASK_AVAILABLE") save(changed(g).put("phase", "CANCELLED"))
            return status(grants.getValue(id))
        }
        if (code == 112) return if (current == "TASK_AVAILABLE") get(g, req) else status(g)
        if (current != "TASK_AVAILABLE") return fail("SCOPE_DENIED")
        val task = runtime.localCoordinator.getTask(id) ?: return fail("SNAPSHOT_EXPIRED")
        if (task.state == TaskState.CANCELLED) return fail("SCOPE_DENIED")
        val page = req.optString("pageId")
        val snap = task.adoptedSnapshots[page]?.takeIf { it.snapshotId == req.optString("snapshotId") }
            ?: return fail("SCOPE_DENIED")
        if (code == 104) {
            val cit = task.finalAnswer?.claims?.flatMap { it.citations }?.find {
                it.pageId == page && it.snapshotId == snap.snapshotId && it.selector.quoteId == req.optString("quoteId")
            } ?: return fail("QUOTE_NOT_FOUND")
            if (req.optString("operation") == "showSource") {
                val requestId = req.optString("requestId").ifBlank { UUID.randomUUID().toString() }
                val request = citation(cit).put("requestId", requestId)
                save(changed(g).put("sourceRequest", request))
                return ok().put("status", "OPEN_REQUESTED").put("requestId", requestId)
            }
            return ok().put("citation", citation(cit)).put("capturedAtMs", snap.capturedAtMs)
                .put("url", UaAndUrlSanitizer.redactShareableUrl(snap.canonicalUrl))
        }
        if (code != 103 || !g.optBoolean("materials")) return fail("SCOPE_DENIED")
        val query = req.optString("query")
        val mode = req.optString("mode", "KEYWORD")
        val items: List<JSONObject> = when (mode) {
            "TABLE" -> snap.tables.flatMap { table -> table.rows.mapIndexedNotNull { index, row ->
                if ((row + table.headers + table.caption).none { it.contains(query, true) }) null
                else JSONObject().put("anchorId", table.anchorId).put("caption", table.caption)
                    .put("headers", JSONArray(table.headers)).put("rows", JSONArray().put(
                        JSONObject().put("rowIndex", index).put("rowHeaderColumns", JSONArray(table.labelColumns(index))).put("cells", JSONArray(row))))
            } }
            "KEYWORD" -> snap.blocks.filter { it.markdown.contains(query, true) }.map {
                JSONObject().put("anchorId", it.anchorId).put("markdown", it.markdown)
            }
            "LINKS" -> snap.links.filter { it.text.contains(query, true) || it.href.contains(query, true) }.map {
                JSONObject().put("text", it.text).put("href", UaAndUrlSanitizer.redactShareableUrl(it.href)).put("blockAnchor", it.blockAnchor)
            }
            else -> return fail("INVALID_ARGUMENT")
        }
        val key = when (mode) { "TABLE" -> "tables"; "LINKS" -> "links"; else -> "blocks" }
        return paged(ok().put("mode", mode).put("blocks", JSONArray()).put("captureCoverage", JSONObject()
            .put("state", snap.completeness.name).put("note", snap.completenessNote)), key, items, req)
    }

    private fun status(g: JSONObject) = ok().put("taskId", g.getString("taskId")).put("phase", phase(g))

    private fun citation(c: CitationItem) = JSONObject().put("pageId", c.pageId).put("snapshotId", c.snapshotId)
        .put("quoteId", c.selector.quoteId).put("anchorId", c.selector.blockAnchor).put("exact", c.selector.exact)
        .put("rowIndex", c.tableRow).put("columnIndex", c.tableColumn)

    suspend fun openSource(id: String): String? {
        val g = grants[id] ?: return null
        if (phase(g) != "TASK_AVAILABLE") return null
        val r = g.optJSONObject("sourceRequest") ?: return null
        val task = runtime.localCoordinator.getTask(id) ?: return null
        val cit = task.finalAnswer?.claims?.flatMap { it.citations }?.find { it.selector.quoteId == r.optString("quoteId") &&
            it.snapshotId == r.optString("snapshotId") && it.pageId == r.optString("pageId") }
        val fallback = cit?.let { runtime.tabComparison.reveal(task, it) }
        val outcome = when {
            cit == null -> "QUOTE_NOT_FOUND"
            fallback == null -> "LIVE_MATCH"
            else -> "HISTORICAL"
        }
        if (grants[id] === g) save(changed(g).removeSourceRequest().put("lastSourceResult",
            JSONObject().put("requestId", r.getString("requestId")).put("status", outcome)))
        return fallback
    }

    private fun get(g: JSONObject, req: JSONObject): JSONObject {
        val task = runtime.localCoordinator.getTask(g.getString("taskId")) ?: return fail("SNAPSHOT_EXPIRED")
        if (task.state == TaskState.CANCELLED) return status(save(changed(g).put("phase", "CANCELLED")))
        val result = status(g).put("taskVersion", task.taskVersion).put("state", task.state.name)
            .put("materialsAllowed", g.getBoolean("materials")).put("lastSourceResult", g.optJSONObject("lastSourceResult"))
        result.put("pages", JSONArray(task.pageTargets.keys.map { page ->
            val snap = task.adoptedSnapshots[page]
            JSONObject().put("pageId", page).put("snapshotId", snap?.snapshotId).put("title", snap?.title)
                .put("state", if (snap != null) "READY" else "MISSING")
                .put("reason", if (snap == null && runtime.tabComparison.task?.taskId == task.taskId)
                    runtime.tabComparison.missingReasons[page] else null)
        }))
        val answer = task.finalAnswer ?: return result
        result.put("answerId", answer.answerId).put("summary", answer.markdownSummary)
            .put("processingTargetUsed", answer.processingTargetUsed.name).put("unverifiedPages", JSONArray(answer.unverifiedPages))
        return paged(result, "comparisonRows", answer.claims.map { claim ->
            JSONObject().put("statement", claim.statement).put("judgment", claim.judgment.name)
                .put("citations", JSONArray(claim.citations.map(::citation)))
        }, req)
    }

    private fun paged(out: JSONObject, key: String, items: List<JSONObject>, req: JSONObject): JSONObject {
        val offset = req.optInt("cursor", 0)
        val limit = req.optInt("limit", 20)
        if (offset !in 0..items.size || limit !in 1..50) return fail("INVALID_ARGUMENT")
        val arr = JSONArray()
        out.put(key, arr)
        var size = out.toString().toByteArray().size
        var index = offset
        while (index < items.size && index - offset < limit) {
            size += items[index].toString().toByteArray().size + 1
            if (size > 48 * 1024) {
                if (index == offset) return fail("ITEM_TOO_LARGE")
                break
            }
            arr.put(items[index++])
        }
        return out.put("nextCursor", if (index < items.size) index else JSONObject.NULL)
    }
}
