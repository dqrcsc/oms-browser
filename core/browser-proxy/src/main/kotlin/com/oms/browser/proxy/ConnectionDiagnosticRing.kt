package com.oms.browser.proxy

import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

enum class ConnectionStage {
    RULE_DECIDED,
    BLOCKED_BY_POLICY,
    AUTH_REJECTED_407,
    NO_AVAILABLE_NODES,
    UPSTREAM_HANDSHAKE_FAILED,
    TARGET_RESPONDED,
    DIRECT_CONNECTED,
    DIRECT_FAILED,
    STREAM_CLOSED
}

/**
 * Redacted connection diagnostic entry.
 * NEVER stores query parameters, URL paths, cookies, credentials, or raw proxy server IPs.
 */
data class ConnectionAttemptRecord(
    val attemptId: Long,
    val timestampMs: Long,
    val targetHost: String,
    val targetPort: Int,
    val action: RouteAction,
    val matchedRule: String,
    val selectedNodeAlias: String?,
    val candidatesTried: Int,
    val stage: ConnectionStage,
    val errorSummary: String = "",
    val durationMs: Long = 0L
)

data class HostConnectionObservation(
    val host: String,
    val lastAction: RouteAction,
    val matchedRule: String,
    val lastNodeAlias: String?,
    val lastStage: ConnectionStage,
    val lastErrorSummary: String,
    val totalAttempts: Int,
    val failedAttempts: Int,
    val lastTimestampMs: Long
)

data class SiteRouteObservationReport(
    val mainHost: String,
    val configuredMainDecision: RouteDecision,
    val observedMainHost: HostConnectionObservation?,
    val associatedHosts: List<HostConnectionObservation>,
    val failedDirectSubresourceHosts: List<String>
)

/**
 * Bounded thread-safe ring buffer solving the `HTTPS CONNECT 200` error-stage masking problem.
 * Records exact gateway routing and upstream handshake stages per target host.
 */
class ConnectionDiagnosticRing(private val maxEntries: Int = 256) {
    private val seq = AtomicLong(0L)
    private val lock = Any()
    private val deque = ArrayDeque<ConnectionAttemptRecord>(maxEntries)

    fun record(
        targetHost: String,
        targetPort: Int,
        action: RouteAction,
        matchedRule: String,
        selectedNodeAlias: String? = null,
        candidatesTried: Int = 0,
        stage: ConnectionStage,
        errorSummary: String = "",
        durationMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): ConnectionAttemptRecord {
        val cleanHost = StrictHostRuleEngine.normalizeHost(targetHost).ifEmpty { targetHost.trim().lowercase() }
        val entry = ConnectionAttemptRecord(
            attemptId = seq.incrementAndGet(),
            timestampMs = nowMs,
            targetHost = cleanHost,
            targetPort = targetPort,
            action = action,
            matchedRule = matchedRule,
            selectedNodeAlias = selectedNodeAlias,
            candidatesTried = candidatesTried,
            stage = stage,
            errorSummary = redactError(errorSummary),
            durationMs = durationMs
        )
        synchronized(lock) {
            if (deque.size >= maxEntries) {
                deque.removeFirst()
            }
            deque.addLast(entry)
        }
        return entry
    }

    fun recentSnapshot(limit: Int = maxEntries): List<ConnectionAttemptRecord> = synchronized(lock) {
        deque.toList().takeLast(limit.coerceAtLeast(1))
    }

    fun latestForHost(host: String, sinceMs: Long = 0L): ConnectionAttemptRecord? {
        val norm = StrictHostRuleEngine.normalizeHost(host)
        return synchronized(lock) {
            deque.descendingIterator().asSequence().firstOrNull {
                it.targetHost == norm && it.timestampMs >= sinceMs
            }
        }
    }

    fun buildSiteReport(
        mainHostRaw: String,
        ruleEngine: StrictHostRuleEngine,
        observedHostsOnPage: Set<String> = emptySet(),
        sinceMs: Long = 0L
    ): SiteRouteObservationReport {
        val mainHost = StrictHostRuleEngine.normalizeHost(mainHostRaw)
        val configuredMain = ruleEngine.decide(mainHost)
        val records = synchronized(lock) {
            deque.filter { it.timestampMs >= sinceMs }
        }
        val grouped = records.groupBy { it.targetHost }.mapValues { (h, list) ->
            val latest = list.last()
            val fails = list.count {
                it.stage in setOf(
                    ConnectionStage.NO_AVAILABLE_NODES,
                    ConnectionStage.UPSTREAM_HANDSHAKE_FAILED,
                    ConnectionStage.DIRECT_FAILED,
                    ConnectionStage.BLOCKED_BY_POLICY
                )
            }
            HostConnectionObservation(
                host = h,
                lastAction = latest.action,
                matchedRule = latest.matchedRule,
                lastNodeAlias = latest.selectedNodeAlias,
                lastStage = latest.stage,
                lastErrorSummary = latest.errorSummary,
                totalAttempts = list.size,
                failedAttempts = fails,
                lastTimestampMs = latest.timestampMs
            )
        }

        val normPageHosts = observedHostsOnPage.map { StrictHostRuleEngine.normalizeHost(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val candidateAssociated = if (normPageHosts.isNotEmpty()) {
            grouped.filterKeys { it != mainHost && it in normPageHosts }.values.toList()
        } else {
            grouped.filterKeys { it != mainHost }.values.toList()
        }.sortedByDescending { it.lastTimestampMs }

        val failedDirectSubs = candidateAssociated
            .filter { it.lastAction == RouteAction.DIRECT && it.lastStage == ConnectionStage.DIRECT_FAILED }
            .map { it.host }

        return SiteRouteObservationReport(
            mainHost = mainHost,
            configuredMainDecision = configuredMain,
            observedMainHost = grouped[mainHost],
            associatedHosts = candidateAssociated,
            failedDirectSubresourceHosts = failedDirectSubs
        )
    }

    fun clear() = synchronized(lock) {
        deque.clear()
    }

    private fun redactError(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(Regex("""https?://[^\s'"]+""", RegexOption.IGNORE_CASE), "<REDACTED_URL>")
            .take(180)
    }
}
