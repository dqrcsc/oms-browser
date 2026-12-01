package com.oms.browser.protocol

import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.ExtractedLink
import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.page.TextQuoteSelector
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Pure-Kotlin minimal JSON parser & writer (zero third-party dependencies in JVM `:core:agent-protocol`)
 * for crash-safe persistence (`tmp` + `fsync` + `.bak` + atomic move) across Android `am kill` / power loss.
 */
object DurableProtocolStoreIo {

    fun saveBrowserStateAtomically(state: BrowserPersistentDiskState, file: File) {
        val root = linkedMapOf<String, Any?>(
            "pageRecords" to state.pageRecords.values.map { serializePageRecord(it) },
            "snapshots" to state.snapshotsById.values.map { serializeSnapshot(it) },
            "stoppedTombstones" to state.stoppedTaskTombstones.map { (tid, pair) ->
                linkedMapOf("taskId" to tid, "reason" to pair.first, "ts" to pair.second)
            },
            "offlinePendingCancels" to state.offlinePendingCancelTaskIds.toList(),
            "purgedSnapshots" to state.purgedSnapshotTombstones.map { (sid, ts) ->
                linkedMapOf("snapshotId" to sid, "ts" to ts)
            }
        )
        writeAtomicText(file, SimpleJsonCodec.stringify(root))
    }

    fun loadBrowserStateInto(state: BrowserPersistentDiskState, file: File) {
        val root = readPrimaryThenBackup(file).firstNotNullOfOrNull { raw ->
            runCatching { SimpleJsonCodec.parseObjectStrict(raw) }.getOrNull()
        } ?: return

        state.pageRecords.clear()
        state.snapshotsById.clear()
        state.stoppedTaskTombstones.clear()
        state.offlinePendingCancelTaskIds.clear()
        state.purgedSnapshotTombstones.clear()

        (root["snapshots"] as? List<*>)?.forEach { item ->
            (item as? Map<*, *>)?.let(::deserializeSnapshot)?.let { snap ->
                state.snapshotsById[snap.snapshotId] = snap
            }
        }
        (root["pageRecords"] as? List<*>)?.forEach { item ->
            (item as? Map<*, *>)?.let(::deserializePageRecord)?.let { rec ->
                state.pageRecords["${rec.taskId}|${rec.pageId}"] = rec
            }
        }
        (root["stoppedTombstones"] as? List<*>)?.forEach { item ->
            val m = item as? Map<*, *> ?: return@forEach
            val tid = m["taskId"]?.toString().orEmpty()
            if (tid.isNotEmpty()) {
                state.stoppedTaskTombstones[tid] = m["reason"]?.toString().orEmpty() to (m["ts"].asLong(0L))
            }
        }
        (root["offlinePendingCancels"] as? List<*>)?.forEach { item ->
            val tid = item?.toString().orEmpty()
            if (tid.isNotEmpty()) state.offlinePendingCancelTaskIds.add(tid)
        }
        (root["purgedSnapshots"] as? List<*>)?.forEach { item ->
            val m = item as? Map<*, *> ?: return@forEach
            val sid = m["snapshotId"]?.toString().orEmpty()
            if (sid.isNotEmpty()) state.purgedSnapshotTombstones[sid] = m["ts"].asLong(0L)
        }
    }

    fun saveCoordinatorStateAtomically(state: QingJianPersistentDiskState, file: File) {
        val root = linkedMapOf<String, Any?>(
            "tasks" to state.tasks.values.map { serializeTaskRecord(it) },
            "terminalTombstones" to state.terminalTaskTombstones.map { (tid, pair) ->
                linkedMapOf("taskId" to tid, "state" to pair.first.name, "ts" to pair.second)
            }
        )
        writeAtomicText(file, SimpleJsonCodec.stringify(root))
    }

    fun loadCoordinatorStateInto(state: QingJianPersistentDiskState, file: File) {
        val root = readPrimaryThenBackup(file).firstNotNullOfOrNull { raw ->
            runCatching { SimpleJsonCodec.parseObjectStrict(raw) }.getOrNull()
        } ?: return

        state.tasks.clear()
        state.terminalTaskTombstones.clear()

        (root["tasks"] as? List<*>)?.forEach { item ->
            (item as? Map<*, *>)?.let(::deserializeTaskRecord)?.let { t ->
                state.tasks[t.taskId] = t
            }
        }
        (root["terminalTombstones"] as? List<*>)?.forEach { item ->
            val m = item as? Map<*, *> ?: return@forEach
            val tid = m["taskId"]?.toString().orEmpty()
            val st = runCatching { TaskState.valueOf(m["state"]?.toString().orEmpty()) }.getOrNull()
            if (tid.isNotEmpty() && st != null) {
                state.terminalTaskTombstones[tid] = st to m["ts"].asLong(0L)
            }
        }
    }

    fun backupFileFor(target: File): File = File(target.parentFile, "${target.name}.bak")

    /**
     * Reads [target] first and `${target.name}.bak` second, skipping missing or empty files, so a
     * reader can recover the last good generation if a crash left the primary unreadable.
     */
    fun readPrimaryThenBackup(target: File): List<String> {
        val out = ArrayList<String>(2)
        for (candidate in listOf(target, backupFileFor(target))) {
            if (candidate.exists() && candidate.isFile && candidate.length() > 0L) {
                runCatching { candidate.readText(Charsets.UTF_8) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { out.add(it) }
            }
        }
        return out
    }

    /**
     * Writes [content] to a sibling `.tmp` file, flushes and `fsync`s its file descriptor,
     * preserves the existing non-empty [target] as `.bak` without ever removing [target], and
     * atomically moves `.tmp` over [target]. Never falls back to truncating [target] in place.
     */
    fun writeAtomicText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val bytes = content.toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (target.exists() && target.isFile && target.length() > 0L) {
                preserveBackup(target, backupFileFor(target))
            }
            moveAtomically(tmp, target)
        } catch (t: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw t
        }
    }

    private fun preserveBackup(source: File, backup: File) {
        // Hard-linking is O(1) and keeps [source] untouched while updating [backup].
        val linked = runCatching {
            val bakTmp = File(backup.parentFile, "${backup.name}.link")
            Files.deleteIfExists(bakTmp.toPath())
            Files.createLink(bakTmp.toPath(), source.toPath())
            moveAtomically(bakTmp, backup)
            true
        }.getOrDefault(false)
        if (linked) return

        // Fallback for filesystems without hard links: copy + fsync + atomic replace.
        runCatching {
            val bakTmp = File(backup.parentFile, "${backup.name}.tmp")
            val existing = source.readBytes()
            FileOutputStream(bakTmp).use { fos ->
                fos.write(existing)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            moveAtomically(bakTmp, backup)
        }
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun serializeScope(s: ScopePolicy): Map<String, Any?> = linkedMapOf(
        "protocolVersion" to s.protocolVersion,
        "capabilityLevel" to s.capabilityLevel.name,
        "allowedHosts" to s.allowedHosts.toList(),
        "allowSubdomains" to s.allowSubdomains,
        "allowedTargets" to s.allowedProcessingTargets.map { it.name },
        "maxSnapshotBytes" to s.maxSnapshotBytes,
        "expiresAtMs" to s.expiresAtMs
    )

    private fun deserializeScope(m: Map<*, *>): ScopePolicy {
        val hosts = (m["allowedHosts"] as? List<*>)?.mapNotNull { it?.toString() }?.toSet().orEmpty()
        val targets = (m["allowedTargets"] as? List<*>)?.mapNotNull {
            runCatching { ProcessingTarget.valueOf(it?.toString().orEmpty()) }.getOrNull()
        }?.toSet().takeUnless { it.isNullOrEmpty() } ?: setOf(ProcessingTarget.ON_DEVICE)
        return ScopePolicy(
            protocolVersion = m["protocolVersion"].asInt(PROTOCOL_VERSION),
            capabilityLevel = runCatching { CapabilityLevel.valueOf(m["capabilityLevel"]?.toString().orEmpty()) }
                .getOrDefault(CapabilityLevel.L1_SCOPED_READ),
            allowedHosts = hosts,
            allowSubdomains = m["allowSubdomains"] as? Boolean ?: true,
            allowedProcessingTargets = targets,
            maxSnapshotBytes = m["maxSnapshotBytes"].asInt(DEFAULT_MAX_SNAPSHOT_BYTES),
            expiresAtMs = m["expiresAtMs"].asLong(Long.MAX_VALUE)
        )
    }

    private fun serializeQuote(q: TextQuoteSelector): Map<String, Any?> = linkedMapOf(
        "quoteId" to q.quoteId,
        "blockAnchor" to q.blockAnchor,
        "exact" to q.exact,
        "prefix" to q.prefix,
        "suffix" to q.suffix,
        "normalizedHash" to q.normalizedHash
    )

    private fun deserializeQuote(m: Map<*, *>): TextQuoteSelector = TextQuoteSelector(
        quoteId = m["quoteId"]?.toString().orEmpty(),
        blockAnchor = m["blockAnchor"]?.toString().orEmpty(),
        exact = m["exact"]?.toString().orEmpty(),
        prefix = m["prefix"]?.toString().orEmpty(),
        suffix = m["suffix"]?.toString().orEmpty(),
        normalizedHash = m["normalizedHash"]?.toString().orEmpty()
    )

    private fun serializeSnapshot(s: LReadSnapshot): Map<String, Any?> = linkedMapOf(
        "snapshotId" to s.snapshotId,
        "canonicalUrl" to s.canonicalUrl,
        "title" to s.title,
        "author" to s.author,
        "publishedTime" to s.publishedTime,
        "capturedAtMs" to s.capturedAtMs,
        "completeness" to s.completeness.name,
        "completenessNote" to s.completenessNote,
        "blocks" to s.blocks.map {
            linkedMapOf("anchorId" to it.anchorId, "tag" to it.tag, "plainText" to it.plainText, "markdown" to it.markdown)
        },
        "tables" to s.tables.map {
            linkedMapOf("anchorId" to it.anchorId, "caption" to it.caption, "headers" to it.headers, "rows" to it.rows, "footnote" to it.footnote,
                "rowHeaderColumns" to it.rowHeaderColumns)
        },
        "links" to s.links.map {
            linkedMapOf("text" to it.text, "href" to it.href, "blockAnchor" to it.blockAnchor)
        }
    )

    private fun deserializeSnapshot(m: Map<*, *>): LReadSnapshot {
        val blocks = (m["blocks"] as? List<*>)?.mapNotNull { raw ->
            val bm = raw as? Map<*, *> ?: return@mapNotNull null
            val pt = bm["plainText"]?.toString().orEmpty()
            PageBlock(
                anchorId = bm["anchorId"]?.toString().orEmpty(),
                tag = bm["tag"]?.toString().orEmpty(),
                plainText = pt,
                markdown = bm["markdown"]?.toString() ?: pt
            )
        }.orEmpty()
        val tables = (m["tables"] as? List<*>)?.mapNotNull { raw ->
            val tm = raw as? Map<*, *> ?: return@mapNotNull null
            val headers = (tm["headers"] as? List<*>)?.map { it?.toString().orEmpty() }.orEmpty()
            val rows = (tm["rows"] as? List<*>)?.map { r ->
                (r as? List<*>)?.map { it?.toString().orEmpty() }.orEmpty()
            }.orEmpty()
            ExtractedTable(
                anchorId = tm["anchorId"]?.toString().orEmpty(),
                caption = tm["caption"]?.toString().orEmpty(),
                headers = headers,
                rows = rows,
                footnote = tm["footnote"]?.toString().orEmpty(),
                rowHeaderColumns = (tm["rowHeaderColumns"] as? List<*>)?.map { cols ->
                    (cols as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }.orEmpty()
                }.orEmpty()
            )
        }.orEmpty()
        val links = (m["links"] as? List<*>)?.mapNotNull { raw ->
            val lm = raw as? Map<*, *> ?: return@mapNotNull null
            ExtractedLink(
                text = lm["text"]?.toString().orEmpty(),
                href = lm["href"]?.toString().orEmpty(),
                blockAnchor = lm["blockAnchor"]?.toString().orEmpty()
            )
        }.orEmpty()
        return LReadSnapshot(
            snapshotId = m["snapshotId"]?.toString().orEmpty(),
            canonicalUrl = m["canonicalUrl"]?.toString().orEmpty(),
            title = m["title"]?.toString().orEmpty(),
            author = m["author"]?.toString().orEmpty(),
            publishedTime = m["publishedTime"]?.toString().orEmpty(),
            capturedAtMs = m["capturedAtMs"].asLong(0L),
            completeness = runCatching { ContentCompleteness.valueOf(m["completeness"]?.toString().orEmpty()) }
                .getOrDefault(ContentCompleteness.FULL),
            completenessNote = m["completenessNote"]?.toString().orEmpty(),
            blocks = blocks,
            tables = tables,
            links = links
        )
    }

    private fun serializePageRecord(r: PageReadRecord): Map<String, Any?> = linkedMapOf(
        "taskId" to r.taskId,
        "pageId" to r.pageId,
        "targetUrl" to r.targetUrl,
        "scopePolicy" to serializeScope(r.scopePolicy),
        "pageVersion" to r.pageVersion,
        "state" to r.state.name,
        "pauseOrErrorReason" to r.pauseOrErrorReason,
        "captureAttemptCount" to r.captureAttemptCount,
        "snapshotId" to r.snapshotId,
        "completeness" to r.completeness?.name,
        "quotes" to r.quotes.values.map { serializeQuote(it) },
        "updatedAtMs" to r.updatedAtMs
    )

    private fun deserializePageRecord(m: Map<*, *>): PageReadRecord? {
        val taskId = m["taskId"]?.toString().orEmpty()
        val pageId = m["pageId"]?.toString().orEmpty()
        if (taskId.isEmpty() || pageId.isEmpty()) return null
        val scopeMap = m["scopePolicy"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val quotes = (m["quotes"] as? List<*>)?.mapNotNull { raw ->
            (raw as? Map<*, *>)?.let(::deserializeQuote)
        }?.associateBy { it.quoteId }.orEmpty()
        return PageReadRecord(
            taskId = taskId,
            pageId = pageId,
            targetUrl = m["targetUrl"]?.toString().orEmpty(),
            scopePolicy = deserializeScope(scopeMap),
            pageVersion = m["pageVersion"].asLong(1L),
            state = runCatching { PageReadState.valueOf(m["state"]?.toString().orEmpty()) }
                .getOrDefault(PageReadState.REGISTERED),
            pauseOrErrorReason = m["pauseOrErrorReason"]?.toString().orEmpty(),
            captureAttemptCount = m["captureAttemptCount"].asInt(0),
            snapshotId = m["snapshotId"]?.toString()?.takeIf { it.isNotEmpty() },
            completeness = m["completeness"]?.toString()?.let {
                runCatching { ContentCompleteness.valueOf(it) }.getOrNull()
            },
            quotes = quotes,
            updatedAtMs = m["updatedAtMs"].asLong(0L)
        )
    }

    private fun serializeAnswer(a: VerifiedAnswer): Map<String, Any?> = linkedMapOf(
        "answerId" to a.answerId,
        "taskId" to a.taskId,
        "markdownSummary" to a.markdownSummary,
        "adoptedSnapshotIds" to a.adoptedSnapshotIds,
        "unverifiedPages" to a.unverifiedPages,
        "processingTargetUsed" to a.processingTargetUsed.name,
        "publishedAtMs" to a.publishedAtMs,
        "claims" to a.claims.map { c ->
            linkedMapOf(
                "statement" to c.statement,
                "judgment" to c.judgment.name,
                "citations" to c.citations.map { cit ->
                    linkedMapOf(
                        "pageId" to cit.pageId,
                        "snapshotId" to cit.snapshotId,
                        "tableRow" to cit.tableRow,
                        "tableColumn" to cit.tableColumn,
                        "selector" to serializeQuote(cit.selector)
                    )
                }
            )
        }
    )

    private fun deserializeAnswer(m: Map<*, *>): VerifiedAnswer {
        val claims = (m["claims"] as? List<*>)?.mapNotNull claimLoop@{ raw ->
            val cm = raw as? Map<*, *> ?: return@claimLoop null
            val cits = (cm["citations"] as? List<*>)?.mapNotNull citLoop@{ cr ->
                val cMap = cr as? Map<*, *> ?: return@citLoop null
                val selMap = cMap["selector"] as? Map<*, *> ?: return@citLoop null
                CitationItem(
                    pageId = cMap["pageId"]?.toString().orEmpty(),
                    snapshotId = cMap["snapshotId"]?.toString().orEmpty(),
                    tableRow = (cMap["tableRow"] as? Number)?.toInt(),
                    tableColumn = (cMap["tableColumn"] as? Number)?.toInt(),
                    selector = deserializeQuote(selMap)
                )
            }.orEmpty()
            ClaimItem(
                statement = cm["statement"]?.toString().orEmpty(),
                judgment = runCatching { ClaimJudgment.valueOf(cm["judgment"]?.toString().orEmpty()) }
                    .getOrDefault(ClaimJudgment.SUPPORTED),
                citations = cits
            )
        }.orEmpty()
        return VerifiedAnswer(
            answerId = m["answerId"]?.toString().orEmpty(),
            taskId = m["taskId"]?.toString().orEmpty(),
            markdownSummary = m["markdownSummary"]?.toString().orEmpty(),
            claims = claims,
            adoptedSnapshotIds = (m["adoptedSnapshotIds"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
            unverifiedPages = (m["unverifiedPages"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
            processingTargetUsed = runCatching { ProcessingTarget.valueOf(m["processingTargetUsed"]?.toString().orEmpty()) }
                .getOrDefault(ProcessingTarget.ON_DEVICE),
            publishedAtMs = m["publishedAtMs"].asLong(0L)
        )
    }

    private fun serializeTaskRecord(t: TaskRecord): Map<String, Any?> = linkedMapOf(
        "taskId" to t.taskId,
        "conversationId" to t.conversationId,
        "scenario" to t.scenario.name,
        "question" to t.question,
        "scopePolicy" to serializeScope(t.scopePolicy),
        "requestedTarget" to t.requestedTarget.name,
        "pageTargets" to t.pageTargets,
        "selectedTabs" to t.selectedTabs.mapValues { (_, tab) -> listOf(tab.tabId, tab.documentId) },
        "taskVersion" to t.taskVersion,
        "state" to t.state.name,
        "pauseOrErrorReason" to t.pauseOrErrorReason,
        "adoptedSnapshots" to t.adoptedSnapshots.map { (pid, s) ->
            linkedMapOf("pageId" to pid, "snapshot" to serializeSnapshot(s))
        },
        "frozenEvidencePageIds" to t.frozenEvidencePageIds?.toList(),
        "unadoptedLatePageIds" to t.unadoptedLatePageIds.toList(),
        "modelInvocationCount" to t.modelInvocationCount,
        "answerPublishCount" to t.answerPublishCount,
        "finalAnswer" to t.finalAnswer?.let(::serializeAnswer),
        "updatedAtMs" to t.updatedAtMs
    )

    private fun deserializeTaskRecord(m: Map<*, *>): TaskRecord? {
        val tid = m["taskId"]?.toString().orEmpty()
        if (tid.isEmpty()) return null
        val pageTargets = LinkedHashMap<String, String>()
        (m["pageTargets"] as? Map<*, *>)?.forEach { (k, v) ->
            if (k != null && v != null) pageTargets[k.toString()] = v.toString()
        }
        val adopted = LinkedHashMap<String, LReadSnapshot>()
        (m["adoptedSnapshots"] as? List<*>)?.forEach { raw ->
            val am = raw as? Map<*, *> ?: return@forEach
            val pid = am["pageId"]?.toString().orEmpty()
            val sm = am["snapshot"] as? Map<*, *> ?: return@forEach
            if (pid.isNotEmpty()) adopted[pid] = deserializeSnapshot(sm)
        }
        val frozen = (m["frozenEvidencePageIds"] as? List<*>)?.mapNotNull { it?.toString() }?.toSet()
        val late = (m["unadoptedLatePageIds"] as? List<*>)?.mapNotNull { it?.toString() }?.toSet().orEmpty()
        return TaskRecord(
            taskId = tid,
            conversationId = m["conversationId"]?.toString().orEmpty(),
            scenario = runCatching { TaskScenario.valueOf(m["scenario"]?.toString().orEmpty()) }
                .getOrDefault(TaskScenario.MULTI_PAGE_VERIFY),
            question = m["question"]?.toString().orEmpty(),
            scopePolicy = deserializeScope(m["scopePolicy"] as? Map<*, *> ?: emptyMap<String, Any?>()),
            requestedTarget = runCatching { ProcessingTarget.valueOf(m["requestedTarget"]?.toString().orEmpty()) }
                .getOrDefault(ProcessingTarget.ON_DEVICE),
            pageTargets = pageTargets,
            selectedTabs = (m["selectedTabs"] as? Map<*, *>)?.entries.orEmpty().mapNotNull { (id, raw) ->
                val pair = raw as? List<*> ?: return@mapNotNull null
                if (id !is String || pair.size != 2) return@mapNotNull null
                id to SelectedTabSource(pair[0].toString(), pair[1].toString())
            }.toMap(),
            taskVersion = m["taskVersion"].asLong(1L),
            state = runCatching { TaskState.valueOf(m["state"]?.toString().orEmpty()) }
                .getOrDefault(TaskState.COLLECTING),
            pauseOrErrorReason = m["pauseOrErrorReason"]?.toString().orEmpty(),
            adoptedSnapshots = adopted,
            frozenEvidencePageIds = frozen,
            unadoptedLatePageIds = late,
            modelInvocationCount = m["modelInvocationCount"].asInt(0),
            answerPublishCount = m["answerPublishCount"].asInt(0),
            finalAnswer = (m["finalAnswer"] as? Map<*, *>)?.let(::deserializeAnswer),
            updatedAtMs = m["updatedAtMs"].asLong(0L)
        )
    }

    private fun Any?.asLong(default: Long): Long = when (this) {
        is Number -> this.toLong()
        is String -> this.toLongOrNull() ?: default
        else -> default
    }

    private fun Any?.asInt(default: Int): Int = when (this) {
        is Number -> this.toInt()
        is String -> this.toIntOrNull() ?: default
        else -> default
    }
}

/**
 * Compact RFC 8259 JSON Codec for pure JVM modules without external dependencies.
 */
object SimpleJsonCodec {
    fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Byte, is Short, is Int, is Long -> value.toString()
        is Float, is Double -> {
            val d = (value as Number).toDouble()
            if (d.isFinite()) d.toString() else "null"
        }
        is String -> quoteString(value)
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) ->
            "${quoteString(k?.toString().orEmpty())}:${stringify(v)}"
        }
        is Iterable<*> -> value.joinToString(",", "[", "]") { stringify(it) }
        else -> quoteString(value.toString())
    }

    private fun quoteString(s: String): String {
        val sb = StringBuilder(s.length + 4)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun parseObject(raw: String): Map<String, Any?> {
        val p = Parser(raw, strict = false)
        val v = p.parseValue()
        @Suppress("UNCHECKED_CAST")
        return (v as? Map<String, Any?>) ?: emptyMap()
    }

    /**
     * Strict JSON object parser for crash-recovery disk files: rejects truncated objects,
     * unterminated strings/arrays, bad tokens, or trailing garbage so callers fall back to `.bak`.
     */
    fun parseObjectStrict(raw: String): Map<String, Any?> {
        val p = Parser(raw, strict = true)
        val v = p.parseValue()
        p.expectEof()
        @Suppress("UNCHECKED_CAST")
        return (v as? Map<String, Any?>) ?: throw IllegalArgumentException("Expected JSON object")
    }

    private class Parser(private val s: String, private val strict: Boolean = false) {
        private var i = 0

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("$msg at index $i")

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun expectEof() {
            skipWs()
            if (i < s.length) fail("Trailing characters")
        }

        fun parseValue(): Any? {
            skipWs()
            if (i >= s.length) {
                if (strict) fail("Unexpected end of JSON")
                return null
            }
            return when (s[i]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                else -> parseNum()
            }
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (strict && !s.startsWith(expected, i)) fail("Expected '$expected'")
            i = (i + expected.length).coerceAtMost(s.length)
            return result
        }

        private fun parseObj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++ // '{'
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return out }
            if (strict && i >= s.length) fail("Unterminated object")
            while (i < s.length) {
                skipWs()
                if (strict && (i >= s.length || s[i] != '"')) fail("Expected object key string")
                val key = parseStr()
                skipWs()
                if (i < s.length && s[i] == ':') {
                    i++
                } else if (strict) {
                    fail("Expected ':' after key")
                }
                val v = parseValue()
                out[key] = v
                skipWs()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == '}') { i++; return out }
                if (strict) fail("Expected ',' or '}' in object")
                break
            }
            if (strict) fail("Unterminated object")
            return out
        }

        private fun parseArr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++ // '['
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return out }
            if (strict && i >= s.length) fail("Unterminated array")
            while (i < s.length) {
                out.add(parseValue())
                skipWs()
                if (i < s.length && s[i] == ',') { i++; continue }
                if (i < s.length && s[i] == ']') { i++; return out }
                if (strict) fail("Expected ',' or ']' in array")
                break
            }
            if (strict) fail("Unterminated array")
            return out
        }

        private fun parseStr(): String {
            if (i < s.length && s[i] == '"') {
                i++
            } else if (strict) {
                fail("Expected '\"'")
            }
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (i >= s.length) {
                        if (strict) fail("Unterminated escape in string")
                        break
                    }
                    when (val esc = s[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (i + 4 <= s.length) {
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        } else if (strict) {
                            fail("Invalid unicode escape")
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            if (strict) fail("Unterminated string")
            return sb.toString()
        }

        private fun parseNum(): Number {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
            val token = s.substring(start, i)
            if (strict && token.isEmpty()) fail("Unexpected token")
            return if ('.' in token || 'e' in token || 'E' in token) {
                token.toDoubleOrNull() ?: if (strict) fail("Invalid number '$token'") else 0.0
            } else {
                token.toLongOrNull() ?: if (strict) fail("Invalid number '$token'") else 0L
            }
        }
    }
}
