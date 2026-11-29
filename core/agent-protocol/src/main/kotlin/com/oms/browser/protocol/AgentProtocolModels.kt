package com.oms.browser.protocol

import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.QuoteLocateOutcome
import com.oms.browser.page.TextQuoteSelector
import java.net.URI

const val PROTOCOL_VERSION = 2
const val DEFAULT_MAX_SNAPSHOT_BYTES = 256 * 1024
const val DEFAULT_ACTIVE_SNAPSHOT_TTL_MS = 7L * 24 * 3600 * 1000L
const val DEFAULT_TOMBSTONE_TTL_MS = 30L * 24 * 3600 * 1000L

enum class CapabilityLevel {
    L0_COMPANION,
    L1_SCOPED_READ,
    L2_SCOPED_NAV,
    L3_GUARDED_ACT
}

enum class ProcessingTarget {
    ON_DEVICE,
    MAC_OMSD,
    CLOUD_PROVIDER
}

data class ScopePolicy(
    val protocolVersion: Int = PROTOCOL_VERSION,
    val capabilityLevel: CapabilityLevel = CapabilityLevel.L1_SCOPED_READ,
    val allowedHosts: Set<String>,
    val allowSubdomains: Boolean = true,
    val allowedProcessingTargets: Set<ProcessingTarget> = setOf(ProcessingTarget.ON_DEVICE, ProcessingTarget.MAC_OMSD),
    val maxSnapshotBytes: Int = DEFAULT_MAX_SNAPSHOT_BYTES,
    val expiresAtMs: Long = Long.MAX_VALUE
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs > expiresAtMs

    fun isUrlAllowed(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase().orEmpty()
        if (host.isEmpty()) return false
        return allowedHosts.any { allowedRaw ->
            val allowed = allowedRaw.trim().removePrefix("*.").trimEnd('.').lowercase()
            host == allowed || (allowSubdomains && host.length > allowed.length + 1 && host.endsWith(".$allowed"))
        }
    }

    fun isProcessingTargetAllowed(target: ProcessingTarget): Boolean = target in allowedProcessingTargets
}

enum class TaskScenario {
    SELECTION_QA,
    PAGE_QA,
    MULTI_PAGE_VERIFY,
    SCOPED_EXPLORE
}

enum class TaskState {
    ACCEPTED,
    COLLECTING,
    WAITING_USER,
    GENERATING,
    COMPLETED,
    CANCELLED,
    FAILED
}

enum class PageReadState {
    REGISTERED,
    LOADING,
    WAITING_USER_LOGIN,
    WAITING_USER_CONFIRM,
    RETRYABLE_ERROR,
    READY,
    STOPPED,
    FAILED
}

enum class ClaimJudgment {
    SUPPORTED,
    RESTRICTED,
    CONFLICT,
    UNVERIFIED
}

data class CitationItem(
    val pageId: String,
    val snapshotId: String,
    val selector: TextQuoteSelector,
    val tableRow: Int? = null,
    val tableColumn: Int? = null
)

data class ClaimItem(
    val statement: String,
    val judgment: ClaimJudgment,
    val citations: List<CitationItem> = emptyList()
)

data class VerifiedAnswer(
    val answerId: String,
    val taskId: String,
    val markdownSummary: String,
    val claims: List<ClaimItem>,
    val adoptedSnapshotIds: List<String>,
    val unverifiedPages: List<String> = emptyList(),
    val processingTargetUsed: ProcessingTarget,
    val publishedAtMs: Long = System.currentTimeMillis()
)

data class PageReadRecord(
    val taskId: String,
    val pageId: String,
    val targetUrl: String,
    val scopePolicy: ScopePolicy,
    val pageVersion: Long,
    val state: PageReadState,
    val pauseOrErrorReason: String = "",
    val captureAttemptCount: Int = 0,
    val snapshotId: String? = null,
    val completeness: ContentCompleteness? = null,
    val quotes: Map<String, TextQuoteSelector> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class SelectedTabSource(val tabId: String, val documentId: String)

data class TaskRecord(
    val taskId: String,
    val conversationId: String = "",
    val scenario: TaskScenario,
    val question: String,
    val scopePolicy: ScopePolicy,
    val requestedTarget: ProcessingTarget,
    val pageTargets: LinkedHashMap<String, String>, // pageId -> targetUrl
    val taskVersion: Long,
    val state: TaskState,
    val pauseOrErrorReason: String = "",
    val adoptedSnapshots: LinkedHashMap<String, LReadSnapshot> = LinkedHashMap(),
    val frozenEvidencePageIds: Set<String>? = null,
    val unadoptedLatePageIds: Set<String> = emptySet(),
    val modelInvocationCount: Int = 0,
    val answerPublishCount: Int = 0,
    val finalAnswer: VerifiedAnswer? = null,
    val selectedTabs: Map<String, SelectedTabSource> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

sealed class ProtocolCallResult<out T> {
    data class Ok<T>(val value: T) : ProtocolCallResult<T>()
    data class Conflict(val message: String) : ProtocolCallResult<Nothing>()
    data class UnauthorizedScope(val message: String) : ProtocolCallResult<Nothing>()
    data class ReceiptHeldTimeout(val message: String) : ProtocolCallResult<Nothing>()
    data class OfflinePendingSync(val localNote: String) : ProtocolCallResult<Nothing>()
}

enum class PageActionType {
    CLICK,
    FILL,
    SELECT,
    SCROLL
}

data class PageActionCommand(
    val actionType: PageActionType,
    val elementId: String = "",
    val inputValue: String = "",
    val resultingUrlHint: String? = null
)

sealed class ActOnPageVerdict {
    data class Executed(val newRevision: Long) : ActOnPageVerdict()
    data class StaleSnapshot(val expectedRevision: Long, val actualRevision: Long) : ActOnPageVerdict()
    data class SuspendedOutOfScopeHost(val blockedUrl: String) : ActOnPageVerdict()
    data class SuspendedL3ConfirmRequired(val elementId: String, val elementLabel: String) : ActOnPageVerdict()
    data class RejectedStoppedOrInvalid(val reason: String) : ActOnPageVerdict()
}

sealed class ShowSourceResult {
    data class HighlightedInPage(val pageId: String, val locate: QuoteLocateOutcome.LocatedUnique) : ShowSourceResult()
    data class HistoricalFallbackShown(val pageId: String, val fallback: QuoteLocateOutcome.FallbackHistoricalQuote) : ShowSourceResult()
    data class SourcePurged(val pageId: String, val message: String) : ShowSourceResult()
}

/**
 * Shared Fault-Injection Controller powering BOTH deterministic JVM P4 tests AND the Android Debug Fault Lab.
 */
class FaultInjectionController {
    @Volatile var holdStartReadReceipt: Boolean = false
    @Volatile var holdModelAnswerCommit: Boolean = false
    @Volatile var ipcChannelOffline: Boolean = false

    private val heldPageIds = HashSet<String>()
    private val pendingEvidenceDeliveries = ArrayList<() -> Unit>()
    private val pendingModelCommits = ArrayList<() -> Unit>()
    @Volatile var lastStartReadReplayAction: (() -> ProtocolCallResult<PageReadRecord>)? = null

    @Synchronized
    fun holdEvidenceForPage(pageId: String, enabled: Boolean = true) {
        if (enabled) heldPageIds.add(pageId) else heldPageIds.remove(pageId)
    }

    @Synchronized
    fun shouldHoldEvidence(pageId: String): Boolean = pageId in heldPageIds

    @Synchronized
    fun enqueueHeldEvidence(delivery: () -> Unit) {
        pendingEvidenceDeliveries.add(delivery)
    }

    @Synchronized
    fun releaseAllHeldEvidence(): Int {
        heldPageIds.clear()
        val copy = pendingEvidenceDeliveries.toList()
        pendingEvidenceDeliveries.clear()
        copy.forEach { it.invoke() }
        return copy.size
    }

    @Synchronized
    fun enqueueHeldModelCommit(commit: () -> Unit) {
        pendingModelCommits.add(commit)
    }

    @Synchronized
    fun releaseAllHeldModelCommits(): Int {
        holdModelAnswerCommit = false
        val copy = pendingModelCommits.toList()
        pendingModelCommits.clear()
        copy.forEach { it.invoke() }
        return copy.size
    }

    fun resetAll() {
        holdStartReadReceipt = false
        holdModelAnswerCommit = false
        ipcChannelOffline = false
        synchronized(this) {
            heldPageIds.clear()
            pendingEvidenceDeliveries.clear()
            pendingModelCommits.clear()
        }
        lastStartReadReplayAction = null
    }
}
