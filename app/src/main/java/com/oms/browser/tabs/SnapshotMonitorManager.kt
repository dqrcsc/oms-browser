package com.oms.browser.tabs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.data.SavedSnapshotSummary
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.SnapshotDiffEngine
import com.oms.browser.page.SnapshotDiffReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manages saved `L-Read` baseline snapshots in SQLite and runs structural revisit diffs
 * (prose block additions/removals + table cell value changes) against live tabs.
 */
class SnapshotMonitorManager(
    private val scope: CoroutineScope,
    private val db: OmsBrowserDb,
    private val tabPool: BrowserTabPool? = null
) {
    val baselines = mutableStateListOf<SavedSnapshotSummary>()
    var latestDiff by mutableStateOf<SnapshotDiffReport?>(null)
        private set
    var latestBaselineId by mutableStateOf<String?>(null)
        private set
    var isWorking by mutableStateOf(false)
        private set

    private var listRevision = 0L

    fun reloadFromDbAsync() {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { db.backfillSnapshotCounts() }
                // A save or delete can finish before this background query returns.
                do {
                    val before = listRevision
                    val loaded = withContext(Dispatchers.IO) { db.listSavedSnapshots() }
                    if (before == listRevision) {
                        baselines.clear()
                        baselines.addAll(loaded)
                        break
                    }
                } while (true)
            } catch (error: android.database.sqlite.SQLiteException) {
                android.util.Log.w("SnapshotMonitor", "Unable to load saved snapshot summaries", error)
            }
        }
    }

    fun listSavedBaselines(): List<SavedSnapshotSummary> = baselines.toList()

    fun saveBaselineSnapshot(snapshot: LReadSnapshot): SavedSnapshotSummary {
        val normalized = if (snapshot.snapshotId.isBlank()) {
            snapshot.copy(snapshotId = "base_${System.currentTimeMillis()}")
        } else {
            snapshot
        }
        db.upsertSavedSnapshot(normalized)
        val summary = SavedSnapshotSummary(
            snapshotId = normalized.snapshotId,
            canonicalUrl = normalized.canonicalUrl.trim(),
            title = normalized.title.ifBlank { normalized.canonicalUrl },
            capturedAtMs = normalized.capturedAtMs,
            blockCount = normalized.blocks.size,
            tableCount = normalized.tables.size
        )
        listRevision++
        baselines.removeAll { it.snapshotId == summary.snapshotId }
        baselines.add(0, summary)
        return summary
    }

    fun diffAgainstSnapshot(baselineId: String, current: LReadSnapshot): SnapshotDiffReport? {
        val baseline = db.getSavedSnapshot(baselineId) ?: return null
        val report = SnapshotDiffEngine.diff(baseline, current)
        latestBaselineId = baselineId
        latestDiff = report
        return report
    }

    suspend fun captureAndSaveCurrentTab(tab: BrowserTabItem): SavedSnapshotSummary? {
        val pool = tabPool ?: return null
        if (!isCapturableTab(tab)) return null
        isWorking = true
        return try {
            val snapshot = pool.captureLReadSnapshotFromTab(
                tab = tab,
                snapshotId = "base_${System.currentTimeMillis()}"
            ) ?: return null
            withContext(Dispatchers.IO) {
                db.upsertSavedSnapshot(snapshot)
            }
            val summary = SavedSnapshotSummary(
                snapshotId = snapshot.snapshotId,
                canonicalUrl = snapshot.canonicalUrl.trim(),
                title = snapshot.title.ifBlank { snapshot.canonicalUrl },
                capturedAtMs = snapshot.capturedAtMs,
                blockCount = snapshot.blocks.size,
                tableCount = snapshot.tables.size
            )
            listRevision++
            baselines.removeAll { it.snapshotId == summary.snapshotId }
            baselines.add(0, summary)
            summary
        } finally {
            isWorking = false
        }
    }

    suspend fun diffBaselineAgainstTab(baselineId: String, tab: BrowserTabItem): SnapshotDiffReport? {
        val pool = tabPool ?: return null
        if (!isCapturableTab(tab)) return null
        isWorking = true
        return try {
            val baseline = withContext(Dispatchers.IO) {
                db.getSavedSnapshot(baselineId)
            } ?: return null
            val current = pool.captureLReadSnapshotFromTab(
                tab = tab,
                snapshotId = "revisit_${System.currentTimeMillis()}"
            ) ?: return null
            val report = withContext(Dispatchers.Default) {
                SnapshotDiffEngine.diff(baseline, current)
            }
            latestBaselineId = baselineId
            latestDiff = report
            report
        } finally {
            isWorking = false
        }
    }

    fun deleteBaseline(baselineId: String) {
        if (baselineId.isBlank()) return
        db.deleteSavedSnapshot(baselineId)
        listRevision++
        baselines.removeAll { it.snapshotId == baselineId }
        if (latestBaselineId == baselineId) {
            latestBaselineId = null
            latestDiff = null
        }
    }

    fun clearLatestDiff() {
        latestBaselineId = null
        latestDiff = null
    }

    private fun isCapturableTab(tab: BrowserTabItem): Boolean =
        tab.pdfState != null ||
            tab.url.startsWith("http://") ||
            tab.url.startsWith("https://")
}
