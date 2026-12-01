package com.oms.browser

import android.database.sqlite.SQLiteDatabase
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.ExtractedLink
import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.tabs.SnapshotMonitorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class SnapshotMonitorTest {

    private fun sampleSnapshot(
        id: String = "snap_base_1",
        price: String = "$5.00",
        extraParagraph: String? = null,
        capturedAtMs: Long = 10_000L
    ): LReadSnapshot {
        val blocks = mutableListOf(
            PageBlock("b001", "h1", "Model Pricing", "# Model Pricing"),
            PageBlock("b002", "p", "Updated monthly.", "Updated monthly.")
        )
        if (extraParagraph != null) {
            blocks.add(PageBlock("b003", "p", extraParagraph, extraParagraph))
        }
        return LReadSnapshot(
            snapshotId = id,
            canonicalUrl = "https://api.example.com/pricing",
            title = "Model Pricing",
            author = "Platform Team",
            publishedTime = "2026-11-29",
            capturedAtMs = capturedAtMs,
            completeness = ContentCompleteness.FULL,
            completenessNote = "",
            blocks = blocks,
            tables = listOf(
                ExtractedTable(
                    anchorId = "t001",
                    caption = "API Rates",
                    headers = listOf("Tier", "Model", "Input / 1M"),
                    rows = listOf(listOf("Standard", "Pro", price)),
                    footnote = "USD",
                    rowHeaderColumns = listOf(listOf(0, 1))
                )
            ),
            links = listOf(
                ExtractedLink(text = "Docs", href = "https://api.example.com/docs", blockAnchor = "b002")
            )
        )
    }

    @Test
    fun savedSnapshotsCrudRoundTripsBlocksTablesRowHeaderColumnsAndLinks() {
        val app = RuntimeEnvironment.getApplication()
        val db = OmsBrowserDb(app, dbName = "test_saved_snaps_${System.nanoTime()}.db")
        try {
            val s1 = sampleSnapshot(id = "snap_1", price = "$5.00", capturedAtMs = 1000L)
            val s2 = sampleSnapshot(id = "snap_2", price = "$3.00", capturedAtMs = 2000L)
                .copy(title = "Updated Pricing")

            db.upsertSavedSnapshot(s1)
            db.upsertSavedSnapshot(s2)

            val summaries = db.listSavedSnapshots()
            assertEquals(2, summaries.size)
            assertEquals("snap_2", summaries[0].snapshotId)
            assertEquals("Updated Pricing", summaries[0].title)
            assertEquals("snap_1", summaries[1].snapshotId)

            val loaded = db.getSavedSnapshot("snap_1")
            assertNotNull(loaded)
            assertEquals(s1.snapshotId, loaded!!.snapshotId)
            assertEquals(s1.canonicalUrl, loaded.canonicalUrl)
            assertEquals(s1.title, loaded.title)
            assertEquals(s1.author, loaded.author)
            assertEquals(s1.publishedTime, loaded.publishedTime)
            assertEquals(s1.capturedAtMs, loaded.capturedAtMs)
            assertEquals(s1.blocks, loaded.blocks)
            assertEquals(s1.tables, loaded.tables)
            assertEquals(listOf(listOf(0, 1)), loaded.tables.first().rowHeaderColumns)
            assertEquals(s1.links, loaded.links)

            db.deleteSavedSnapshot("snap_1")
            assertNull(db.getSavedSnapshot("snap_1"))
            assertEquals(1, db.listSavedSnapshots().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun versionTwoBackfillPreservesCountsAndListReadsOnlyMetadata() {
        val app = RuntimeEnvironment.getApplication()
        val name = "snapshot_v2_${System.nanoTime()}.db"
        val file = app.getDatabasePath(name)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
            legacy.execSQL("CREATE TABLE saved_snapshots(snapshot_id TEXT PRIMARY KEY, canonical_url TEXT, title TEXT, captured_at_ms INTEGER, snapshot_json TEXT)")
            legacy.execSQL("INSERT INTO saved_snapshots VALUES('old','https://example.test','saved',1,?)",
                arrayOf("""{"blocks":[{},{}],"tables":[{}]}"""))
            legacy.version = 2
        }
        OmsBrowserDb(app, dbName = name).use { db ->
            db.backfillSnapshotCounts()
            val old = db.listSavedSnapshots().single()
            assertEquals(2, old.blockCount)
            assertEquals(1, old.tableCount)
            // A metadata-only list works even when the payload exceeds a CursorWindow.
            db.writableDatabase.execSQL("UPDATE saved_snapshots SET snapshot_json = zeroblob(3000000)")
            db.backfillSnapshotCounts()
            assertEquals(old, db.listSavedSnapshots().single())
        }
    }

    @Test
    fun upgradesExistingV1DatabaseWithoutLosingBookmarks() {
        val app = RuntimeEnvironment.getApplication()
        val dbName = "test_v1_upgrade_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a raw v1 database containing only legacy v1 tables and a bookmark row
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            raw.execSQL(
                """
                CREATE TABLE bookmarks (
                    url TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    folder TEXT NOT NULL DEFAULT '',
                    added_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            raw.execSQL(
                "INSERT INTO bookmarks(url, title, folder, added_at_ms) VALUES ('https://keep.example.com', 'Keep Me', '', 12345)"
            )
            raw.version = 1
        } finally {
            raw.close()
        }

        val upgraded = OmsBrowserDb(app, dbName = dbName)
        try {
            // Existing v1 bookmark is preserved intact
            val bookmarks = upgraded.listBookmarks()
            assertEquals(1, bookmarks.size)
            assertEquals("https://keep.example.com", bookmarks[0].url)

            // New saved_snapshots table is available immediately
            val snap = sampleSnapshot(id = "after_upgrade_1")
            upgraded.upsertSavedSnapshot(snap)
            val restored = upgraded.getSavedSnapshot("after_upgrade_1")
            assertNotNull(restored)
            assertEquals("Model Pricing", restored!!.title)
        } finally {
            upgraded.close()
        }
    }

    @Test
    fun snapshotMonitorManagerSavesDiffsAndDeletesBaselines() {
        val app = RuntimeEnvironment.getApplication()
        val db = OmsBrowserDb(app, dbName = "test_monitor_mgr_${System.nanoTime()}.db")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val manager = SnapshotMonitorManager(scope = scope, db = db, tabPool = null)
            assertTrue(manager.baselines.isEmpty())
            assertNull(manager.latestDiff)

            val baseline = sampleSnapshot(id = "base_pricing", price = "$5.00", capturedAtMs = 5000L)
            val savedSummary = manager.saveBaselineSnapshot(baseline)
            assertEquals("base_pricing", savedSummary.snapshotId)
            assertEquals(1, manager.baselines.size)
            assertEquals("base_pricing", manager.baselines.first().snapshotId)

            val updated = sampleSnapshot(
                id = "revisit_pricing",
                price = "$2.50",
                extraParagraph = "Free tier now includes 1M tokens.",
                capturedAtMs = 9000L
            )
            val diff = manager.diffAgainstSnapshot("base_pricing", updated)
            assertNotNull(diff)
            assertTrue(diff!!.hasChanges)
            assertEquals(listOf("Free tier now includes 1M tokens."), diff.addedBlocks)
            assertEquals(1, diff.changedTableCells.size)
            assertEquals("Standard / Pro", diff.changedTableCells.first().rowLabel)
            assertEquals("Input / 1M", diff.changedTableCells.first().columnHeader)
            assertEquals("$5.00", diff.changedTableCells.first().beforeValue)
            assertEquals("$2.50", diff.changedTableCells.first().afterValue)
            assertEquals(diff, manager.latestDiff)

            manager.deleteBaseline("base_pricing")
            assertTrue(manager.baselines.isEmpty())
            assertNull(manager.latestDiff)
            assertNull(manager.diffAgainstSnapshot("base_pricing", updated))
            assertFalse(db.listSavedSnapshots().any { it.snapshotId == "base_pricing" })
        } finally {
            db.close()
        }
    }
}
