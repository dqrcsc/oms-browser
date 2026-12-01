package com.oms.browser.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.oms.browser.BookmarkEntry
import com.oms.browser.HistoryEntry
import com.oms.browser.VaultCuratedNote
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.ExtractedLink
import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.PageBlock
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultReviewStatus
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class MacHandoffQueueItem(
    val requestId: String,
    val url: String,
    val title: String,
    val openInBackground: Boolean,
    val status: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class MemorySearchHit(
    val docId: String,
    val docType: String,
    val url: String,
    val title: String,
    val snippet: String
)

data class SavedSnapshotSummary(
    val snapshotId: String,
    val canonicalUrl: String,
    val title: String,
    val capturedAtMs: Long,
    val blockCount: Int = 0,
    val tableCount: Int = 0
)

/**
 * Local SQLite + FTS5 unified database (`oms_browser_v1.db`) storing bookmarks, history,
 * ambient capture queue & dismissed URLs, curated vault notes, Mac Chrome handoff queue,
 * translation cache, and full-text search index.
 */
class OmsBrowserDb(
    context: Context,
    private val dbName: String? = DEFAULT_DB_NAME
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION) {

    private val writeLock = Any()

    @Volatile
    private var fts5Available: Boolean = false

    companion object {
        const val DEFAULT_DB_NAME = "oms_browser_v1.db"
        const val DB_VERSION = 3
        const val PREF_MIGRATED_SQLITE_V1 = "migrated_sqlite_v1"

        private const val DOC_TYPE_BOOKMARK = "bookmark"
        private const val DOC_TYPE_HISTORY = "history"
        private const val DOC_TYPE_AMBIENT = "ambient"
        private const val DOC_TYPE_VAULT_NOTE = "vault_note"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        if (dbName != null) {
            runCatching { db.enableWriteAheadLogging() }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bookmarks (
                url TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                folder TEXT NOT NULL DEFAULT '',
                added_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS history (
                url TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                visited_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ambient_queue (
                capture_id TEXT PRIMARY KEY,
                source_kind TEXT NOT NULL,
                canonical_url TEXT NOT NULL,
                title TEXT NOT NULL,
                author TEXT NOT NULL DEFAULT '',
                english_slug TEXT NOT NULL DEFAULT '',
                raw_body_md TEXT NOT NULL DEFAULT '',
                takeaways_json TEXT NOT NULL DEFAULT '[]',
                triage TEXT NOT NULL DEFAULT 'process_later',
                personal_thought TEXT NOT NULL DEFAULT '',
                video_duration_sec INTEGER NOT NULL DEFAULT 0,
                video_watched_sec INTEGER NOT NULL DEFAULT 0,
                caption_status TEXT NOT NULL DEFAULT '',
                captured_at_ms INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'PENDING_REVIEW',
                used_ai_digest INTEGER NOT NULL DEFAULT 0,
                delivery_state TEXT NOT NULL DEFAULT '',
                deposited_paths TEXT NOT NULL DEFAULT '[]'
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ambient_dismissed (
                canonical_url TEXT PRIMARY KEY,
                dismissed_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_notes (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                url TEXT NOT NULL,
                summary_md TEXT NOT NULL,
                saved_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mac_handoff_queue (
                request_id TEXT PRIMARY KEY,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                open_in_background INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'QUEUED',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS translation_cache (
                text_hash TEXT NOT NULL,
                target_lang TEXT NOT NULL,
                translated_text TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                PRIMARY KEY (text_hash, target_lang)
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bookmarks_added ON bookmarks(added_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_visited ON history(visited_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ambient_captured ON ambient_queue(captured_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vault_notes_saved ON vault_notes(saved_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mac_handoff_status ON mac_handoff_queue(status, created_at_ms ASC)")
        createSavedSnapshotsSchema(db)

        fts5Available = try {
            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts5(
                    doc_id UNINDEXED,
                    doc_type UNINDEXED,
                    url UNINDEXED,
                    title,
                    body
                )
                """.trimIndent()
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            runCatching { createSavedSnapshotsSchema(db) }
        }
        fts5Available = runCatching {
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'memory_fts' LIMIT 1",
                null
            ).use { it.moveToFirst() }
        }.getOrDefault(false)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createSavedSnapshotsSchema(db)
        } else if (oldVersion == 2) {
            db.execSQL("ALTER TABLE saved_snapshots ADD COLUMN block_count INTEGER")
            db.execSQL("ALTER TABLE saved_snapshots ADD COLUMN table_count INTEGER")
        }
    }

    private fun createSavedSnapshotsSchema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS saved_snapshots (
                snapshot_id TEXT PRIMARY KEY,
                canonical_url TEXT NOT NULL,
                title TEXT NOT NULL,
                captured_at_ms INTEGER NOT NULL,
                snapshot_json TEXT NOT NULL,
                block_count INTEGER,
                table_count INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_saved_snapshots_captured ON saved_snapshots(captured_at_ms DESC)")
    }

    // -------------------------------------------------------------------------
    // Bookmarks
    // -------------------------------------------------------------------------

    fun upsertBookmark(
        url: String,
        title: String,
        folder: String = "",
        addedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val cleanTitle = title.ifBlank { cleanUrl }
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                upsertBookmarkInternal(db, cleanUrl, cleanTitle, folder, addedAtMs)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun upsertBookmarkInternal(
        db: SQLiteDatabase,
        url: String,
        title: String,
        folder: String,
        addedAtMs: Long
    ) {
        val cv = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("folder", folder)
            put("added_at_ms", addedAtMs)
        }
        db.insertWithOnConflict("bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        upsertFtsInternal(db, docId = url, docType = DOC_TYPE_BOOKMARK, url = url, title = title, body = folder)
    }

    fun deleteBookmark(url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("bookmarks", "url = ?", arrayOf(cleanUrl))
                deleteFtsInternal(db, docId = cleanUrl, docType = DOC_TYPE_BOOKMARK)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun listBookmarks(limit: Int = 200): List<BookmarkEntry> {
        val out = ArrayList<BookmarkEntry>()
        readableDatabase.rawQuery(
            "SELECT url, title, added_at_ms FROM bookmarks ORDER BY added_at_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 2000).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    BookmarkEntry(
                        url = c.getString(0),
                        title = c.getString(1),
                        addedAtMs = c.getLong(2)
                    )
                )
            }
        }
        return out
    }

    // -------------------------------------------------------------------------
    // History
    // -------------------------------------------------------------------------

    fun recordHistory(
        url: String,
        title: String,
        visitedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val cleanTitle = title.ifBlank { cleanUrl }
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                recordHistoryInternal(db, cleanUrl, cleanTitle, visitedAtMs)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun recordHistoryInternal(
        db: SQLiteDatabase,
        url: String,
        title: String,
        visitedAtMs: Long
    ) {
        val cv = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("visited_at_ms", visitedAtMs)
        }
        db.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        upsertFtsInternal(db, docId = url, docType = DOC_TYPE_HISTORY, url = url, title = title, body = url)
    }

    fun listHistory(limit: Int = 120): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>()
        readableDatabase.rawQuery(
            "SELECT url, title, visited_at_ms FROM history ORDER BY visited_at_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 2000).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    HistoryEntry(
                        url = c.getString(0),
                        title = c.getString(1),
                        visitedAtMs = c.getLong(2)
                    )
                )
            }
        }
        return out
    }

    fun clearHistory() {
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("history", null, null)
                if (fts5Available) {
                    runCatching {
                        db.delete("memory_fts", "doc_type = ?", arrayOf(DOC_TYPE_HISTORY))
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Ambient Vault Queue & Dismissed URLs
    // -------------------------------------------------------------------------

    fun upsertAmbientItem(item: PendingVaultReviewItem) {
        if (item.captureId.isBlank()) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                upsertAmbientItemInternal(db, item)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun upsertAmbientItemInternal(db: SQLiteDatabase, item: PendingVaultReviewItem) {
        val takeawaysJson = JSONArray().apply { item.takeaways.forEach { put(it) } }.toString()
        val depositedJson = JSONArray().apply { item.depositedPaths.forEach { put(it) } }.toString()
        val cv = ContentValues().apply {
            put("capture_id", item.captureId)
            put("source_kind", item.sourceKind.name)
            put("canonical_url", item.canonicalUrl)
            put("title", item.title)
            put("author", item.authorOrChannel)
            put("english_slug", item.englishSlug)
            put("raw_body_md", item.rawBodyMarkdown)
            put("takeaways_json", takeawaysJson)
            put("triage", item.triage.wireValue)
            put("personal_thought", item.personalThought)
            put("video_duration_sec", item.videoDurationSec)
            put("video_watched_sec", item.videoWatchedSec)
            put("caption_status", item.captionStatus)
            put("captured_at_ms", item.capturedAtMs)
            put("status", item.status.name)
            put("used_ai_digest", if (item.usedAiDigest) 1 else 0)
            put("delivery_state", item.deliveryState)
            put("deposited_paths", depositedJson)
        }
        db.insertWithOnConflict("ambient_queue", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        val ftsBody = buildString {
            if (item.authorOrChannel.isNotBlank()) appendLine(item.authorOrChannel)
            if (item.takeaways.isNotEmpty()) appendLine(item.takeaways.joinToString("\n"))
            if (item.personalThought.isNotBlank()) appendLine(item.personalThought)
            if (item.rawBodyMarkdown.isNotBlank()) append(item.rawBodyMarkdown)
        }
        upsertFtsInternal(
            db = db,
            docId = item.captureId,
            docType = DOC_TYPE_AMBIENT,
            url = item.canonicalUrl,
            title = item.title,
            body = ftsBody
        )
    }

    fun deleteAmbientItem(captureId: String) {
        if (captureId.isBlank()) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("ambient_queue", "capture_id = ?", arrayOf(captureId))
                deleteFtsInternal(db, docId = captureId, docType = DOC_TYPE_AMBIENT)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun listAmbientItems(limit: Int = 200): List<PendingVaultReviewItem> {
        val out = ArrayList<PendingVaultReviewItem>()
        readableDatabase.rawQuery(
            """
            SELECT capture_id, source_kind, canonical_url, title, author, english_slug,
                   raw_body_md, takeaways_json, triage, personal_thought,
                   video_duration_sec, video_watched_sec, caption_status,
                   captured_at_ms, status, used_ai_digest, delivery_state, deposited_paths
            FROM ambient_queue
            ORDER BY captured_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 2000).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PendingVaultReviewItem(
                        captureId = c.getString(0),
                        sourceKind = runCatching { VaultSourceKind.valueOf(c.getString(1)) }
                            .getOrDefault(VaultSourceKind.ARTICLE),
                        canonicalUrl = c.getString(2),
                        title = c.getString(3),
                        authorOrChannel = c.getString(4),
                        englishSlug = c.getString(5),
                        rawBodyMarkdown = c.getString(6),
                        takeaways = parseJsonStringList(c.getString(7)),
                        triage = VaultTriageChoice.fromWire(c.getString(8)),
                        personalThought = c.getString(9),
                        videoDurationSec = c.getInt(10),
                        videoWatchedSec = c.getInt(11),
                        captionStatus = c.getString(12),
                        capturedAtMs = c.getLong(13),
                        status = runCatching { VaultReviewStatus.valueOf(c.getString(14)) }
                            .getOrDefault(VaultReviewStatus.PENDING_REVIEW),
                        usedAiDigest = c.getInt(15) != 0,
                        deliveryState = c.getString(16),
                        depositedPaths = parseJsonStringList(c.getString(17))
                    )
                )
            }
        }
        return out
    }

    fun addDismissedAmbientUrl(
        canonicalUrl: String,
        dismissedAtMs: Long = System.currentTimeMillis()
    ) {
        val clean = canonicalUrl.trim()
        if (clean.isEmpty()) return
        synchronized(writeLock) {
            val cv = ContentValues().apply {
                put("canonical_url", clean)
                put("dismissed_at_ms", dismissedAtMs)
            }
            writableDatabase.insertWithOnConflict("ambient_dismissed", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun listDismissedAmbientUrls(limit: Int = 500): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery(
            "SELECT canonical_url FROM ambient_dismissed ORDER BY dismissed_at_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 5000).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.getString(0))
            }
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Curated Vault Notes
    // -------------------------------------------------------------------------

    fun upsertVaultNote(note: VaultCuratedNote) {
        if (note.id.isBlank()) return
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                upsertVaultNoteInternal(db, note)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun upsertVaultNoteInternal(db: SQLiteDatabase, note: VaultCuratedNote) {
        val cv = ContentValues().apply {
            put("id", note.id)
            put("title", note.title)
            put("url", note.url)
            put("summary_md", note.summaryMarkdown)
            put("saved_at_ms", note.savedAtMs)
        }
        db.insertWithOnConflict("vault_notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        upsertFtsInternal(
            db = db,
            docId = note.id,
            docType = DOC_TYPE_VAULT_NOTE,
            url = note.url,
            title = note.title,
            body = note.summaryMarkdown
        )
    }

    fun listVaultNotes(limit: Int = 200): List<VaultCuratedNote> {
        val out = ArrayList<VaultCuratedNote>()
        readableDatabase.rawQuery(
            "SELECT id, title, url, summary_md, saved_at_ms FROM vault_notes ORDER BY saved_at_ms DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 2000).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    VaultCuratedNote(
                        id = c.getString(0),
                        title = c.getString(1),
                        url = c.getString(2),
                        summaryMarkdown = c.getString(3),
                        savedAtMs = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Mac Chrome Handoff Queue
    // -------------------------------------------------------------------------

    fun enqueueMacHandoff(item: MacHandoffQueueItem) {
        if (item.requestId.isBlank() || item.url.isBlank()) return
        synchronized(writeLock) {
            val cv = ContentValues().apply {
                put("request_id", item.requestId)
                put("url", item.url)
                put("title", item.title)
                put("open_in_background", if (item.openInBackground) 1 else 0)
                put("status", item.status)
                put("created_at_ms", item.createdAtMs)
                put("updated_at_ms", item.updatedAtMs)
            }
            writableDatabase.insertWithOnConflict("mac_handoff_queue", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun listPendingMacHandoffs(limit: Int = 100): List<MacHandoffQueueItem> {
        val out = ArrayList<MacHandoffQueueItem>()
        readableDatabase.rawQuery(
            """
            SELECT request_id, url, title, open_in_background, status, created_at_ms, updated_at_ms
            FROM mac_handoff_queue
            WHERE status = 'QUEUED'
            ORDER BY created_at_ms ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 500).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    MacHandoffQueueItem(
                        requestId = c.getString(0),
                        url = c.getString(1),
                        title = c.getString(2),
                        openInBackground = c.getInt(3) != 0,
                        status = c.getString(4),
                        createdAtMs = c.getLong(5),
                        updatedAtMs = c.getLong(6)
                    )
                )
            }
        }
        return out
    }

    fun markMacHandoffStatus(
        requestId: String,
        status: String,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        if (requestId.isBlank()) return
        synchronized(writeLock) {
            val cv = ContentValues().apply {
                put("status", status)
                put("updated_at_ms", updatedAtMs)
            }
            writableDatabase.update("mac_handoff_queue", cv, "request_id = ?", arrayOf(requestId))
        }
    }

    // -------------------------------------------------------------------------
    // Translation Cache
    // -------------------------------------------------------------------------

    fun getTranslationCache(textHash: String, targetLang: String): String? {
        if (textHash.isBlank() || targetLang.isBlank()) return null
        return readableDatabase.rawQuery(
            "SELECT translated_text FROM translation_cache WHERE text_hash = ? AND target_lang = ? LIMIT 1",
            arrayOf(textHash, targetLang)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun putTranslationCache(
        textHash: String,
        targetLang: String,
        translatedText: String,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        if (textHash.isBlank() || targetLang.isBlank()) return
        synchronized(writeLock) {
            val cv = ContentValues().apply {
                put("text_hash", textHash)
                put("target_lang", targetLang)
                put("translated_text", translatedText)
                put("updated_at_ms", updatedAtMs)
            }
            writableDatabase.insertWithOnConflict("translation_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    // -------------------------------------------------------------------------
    // Saved L-Read Baseline Snapshots (Revisit Diff Monitoring)
    // -------------------------------------------------------------------------

    fun upsertSavedSnapshot(snapshot: LReadSnapshot) {
        val cleanId = snapshot.snapshotId.trim()
        if (cleanId.isEmpty()) return
        val payloadJson = serializeLReadSnapshot(snapshot)
        synchronized(writeLock) {
            val cv = ContentValues().apply {
                put("snapshot_id", cleanId)
                put("canonical_url", snapshot.canonicalUrl.trim())
                put("title", snapshot.title.ifBlank { snapshot.canonicalUrl })
                put("captured_at_ms", snapshot.capturedAtMs)
                put("snapshot_json", payloadJson)
                put("block_count", snapshot.blocks.size)
                put("table_count", snapshot.tables.size)
            }
            writableDatabase.insertWithOnConflict("saved_snapshots", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    // Called on the IO dispatcher. Upgrading the schema at app startup only adds
    // nullable columns; backfill old payloads once, without holding a write transaction.
    fun backfillSnapshotCounts() {
        val db = writableDatabase
        val ids = db.rawQuery("SELECT snapshot_id FROM saved_snapshots WHERE block_count IS NULL", null)
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        db.compileStatement("SELECT snapshot_json FROM saved_snapshots WHERE snapshot_id = ?").use { query ->
            for (id in ids) {
                query.bindString(1, id)
                val json = try {
                    JSONObject(query.simpleQueryForString())
                } catch (_: android.database.sqlite.SQLiteDoneException) {
                    continue // Deleted while backfill was running.
                } catch (_: org.json.JSONException) {
                    JSONObject()
                }
                val counts = ContentValues().apply {
                    put("block_count", json.optInt("blockCount", json.optJSONArray("blocks")?.length() ?: 0))
                    put("table_count", json.optInt("tableCount", json.optJSONArray("tables")?.length() ?: 0))
                }
                db.update("saved_snapshots", counts, "snapshot_id = ? AND block_count IS NULL", arrayOf(id))
            }
        }
    }

    fun listSavedSnapshots(limit: Int = 100): List<SavedSnapshotSummary> {
        val out = ArrayList<SavedSnapshotSummary>()
        readableDatabase.rawQuery(
            """
            SELECT snapshot_id, canonical_url, title, captured_at_ms, block_count, table_count
            FROM saved_snapshots
            ORDER BY captured_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.coerceIn(1, 500).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SavedSnapshotSummary(
                        snapshotId = c.getString(0),
                        canonicalUrl = c.getString(1),
                        title = c.getString(2),
                        capturedAtMs = c.getLong(3),
                        blockCount = c.getInt(4),
                        tableCount = c.getInt(5)
                    )
                )
            }
        }
        return out
    }

    fun getSavedSnapshot(snapshotId: String): LReadSnapshot? {
        val cleanId = snapshotId.trim()
        if (cleanId.isEmpty()) return null
        return readableDatabase.rawQuery(
            "SELECT snapshot_json FROM saved_snapshots WHERE snapshot_id = ? LIMIT 1",
            arrayOf(cleanId)
        ).use { c ->
            if (c.moveToFirst()) deserializeLReadSnapshot(c.getString(0)) else null
        }
    }

    fun deleteSavedSnapshot(snapshotId: String) {
        val cleanId = snapshotId.trim()
        if (cleanId.isEmpty()) return
        synchronized(writeLock) {
            writableDatabase.delete("saved_snapshots", "snapshot_id = ?", arrayOf(cleanId))
        }
    }

    private fun serializeLReadSnapshot(snapshot: LReadSnapshot): String {
        val blocksArr = JSONArray()
        for (b in snapshot.blocks) {
            blocksArr.put(
                JSONObject()
                    .put("anchorId", b.anchorId)
                    .put("tag", b.tag)
                    .put("plainText", b.plainText)
                    .put("markdown", b.markdown)
            )
        }
        val tablesArr = JSONArray()
        for (t in snapshot.tables) {
            val headersArr = JSONArray().apply { t.headers.forEach { put(it) } }
            val rowsArr = JSONArray()
            for (r in t.rows) {
                rowsArr.put(JSONArray().apply { r.forEach { put(it) } })
            }
            val rowHeaderColsArr = JSONArray()
            for (cols in t.rowHeaderColumns) {
                rowHeaderColsArr.put(JSONArray().apply { cols.forEach { put(it) } })
            }
            tablesArr.put(
                JSONObject()
                    .put("anchorId", t.anchorId)
                    .put("caption", t.caption)
                    .put("headers", headersArr)
                    .put("rows", rowsArr)
                    .put("footnote", t.footnote)
                    .put("rowHeaderColumns", rowHeaderColsArr)
            )
        }
        val linksArr = JSONArray()
        for (l in snapshot.links) {
            linksArr.put(
                JSONObject()
                    .put("text", l.text)
                    .put("href", l.href)
                    .put("blockAnchor", l.blockAnchor)
            )
        }
        return JSONObject()
            .put("snapshotId", snapshot.snapshotId)
            .put("canonicalUrl", snapshot.canonicalUrl)
            .put("title", snapshot.title)
            .put("author", snapshot.author)
            .put("publishedTime", snapshot.publishedTime)
            .put("capturedAtMs", snapshot.capturedAtMs)
            .put("completeness", snapshot.completeness.name)
            .put("completenessNote", snapshot.completenessNote)
            .put("blockCount", snapshot.blocks.size)
            .put("tableCount", snapshot.tables.size)
            .put("blocks", blocksArr)
            .put("tables", tablesArr)
            .put("links", linksArr)
            .toString()
    }

    private fun deserializeLReadSnapshot(rawJson: String): LReadSnapshot? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            val blocks = ArrayList<PageBlock>()
            val blocksArr = root.optJSONArray("blocks")
            if (blocksArr != null) {
                for (i in 0 until blocksArr.length()) {
                    val o = blocksArr.getJSONObject(i)
                    val plain = o.optString("plainText")
                    blocks.add(
                        PageBlock(
                            anchorId = o.optString("anchorId"),
                            tag = o.optString("tag", "p"),
                            plainText = plain,
                            markdown = o.optString("markdown", plain)
                        )
                    )
                }
            }
            val tables = ArrayList<ExtractedTable>()
            val tablesArr = root.optJSONArray("tables")
            if (tablesArr != null) {
                for (i in 0 until tablesArr.length()) {
                    val o = tablesArr.getJSONObject(i)
                    val headers = ArrayList<String>()
                    o.optJSONArray("headers")?.let { ha ->
                        for (j in 0 until ha.length()) headers.add(ha.optString(j))
                    }
                    val rows = ArrayList<List<String>>()
                    o.optJSONArray("rows")?.let { ra ->
                        for (r in 0 until ra.length()) {
                            val cells = ArrayList<String>()
                            ra.optJSONArray(r)?.let { ca ->
                                for (c in 0 until ca.length()) cells.add(ca.optString(c))
                            }
                            rows.add(cells)
                        }
                    }
                    val rowHeaderColumns = ArrayList<List<Int>>()
                    o.optJSONArray("rowHeaderColumns")?.let { rhc ->
                        for (r in 0 until rhc.length()) {
                            val cols = ArrayList<Int>()
                            rhc.optJSONArray(r)?.let { ca ->
                                for (c in 0 until ca.length()) cols.add(ca.optInt(c))
                            }
                            rowHeaderColumns.add(cols)
                        }
                    }
                    tables.add(
                        ExtractedTable(
                            anchorId = o.optString("anchorId"),
                            caption = o.optString("caption"),
                            headers = headers,
                            rows = rows,
                            footnote = o.optString("footnote"),
                            rowHeaderColumns = rowHeaderColumns
                        )
                    )
                }
            }
            val links = ArrayList<ExtractedLink>()
            val linksArr = root.optJSONArray("links")
            if (linksArr != null) {
                for (i in 0 until linksArr.length()) {
                    val o = linksArr.getJSONObject(i)
                    links.add(
                        ExtractedLink(
                            text = o.optString("text"),
                            href = o.optString("href"),
                            blockAnchor = o.optString("blockAnchor")
                        )
                    )
                }
            }
            LReadSnapshot(
                snapshotId = root.optString("snapshotId"),
                canonicalUrl = root.optString("canonicalUrl"),
                title = root.optString("title"),
                author = root.optString("author"),
                publishedTime = root.optString("publishedTime"),
                capturedAtMs = root.optLong("capturedAtMs", 0L),
                completeness = runCatching {
                    ContentCompleteness.valueOf(root.optString("completeness", ContentCompleteness.FULL.name))
                }.getOrDefault(ContentCompleteness.FULL),
                completenessNote = root.optString("completenessNote"),
                blocks = blocks,
                tables = tables,
                links = links
            )
        }.getOrNull()
    }

    // -------------------------------------------------------------------------
    // Full-Text Search (FTS5 + safe SQL LIKE fallback)
    // -------------------------------------------------------------------------

    fun searchMemoryFts(query: String, limit: Int = 25): List<MemorySearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val safeLimit = limit.coerceIn(1, 200)
        val db = readableDatabase

        if (fts5Available) {
            val matchQuery = buildFtsMatchQuery(trimmed)
            if (matchQuery.isNotEmpty()) {
                val ftsHits = runCatching {
                    val list = ArrayList<MemorySearchHit>()
                    db.rawQuery(
                        """
                        SELECT doc_id, doc_type, url, title, snippet(memory_fts, 4, '', '', '…', 18)
                        FROM memory_fts
                        WHERE memory_fts MATCH ?
                        ORDER BY bm25(memory_fts)
                        LIMIT ?
                        """.trimIndent(),
                        arrayOf(matchQuery, safeLimit.toString())
                    ).use { c ->
                        while (c.moveToNext()) {
                            list.add(
                                MemorySearchHit(
                                    docId = c.getString(0),
                                    docType = c.getString(1),
                                    url = c.getString(2),
                                    title = c.getString(3),
                                    snippet = c.getString(4).orEmpty()
                                )
                            )
                        }
                    }
                    list
                }.getOrNull()

                if (!ftsHits.isNullOrEmpty()) {
                    return ftsHits
                }
            }
        }

        return searchMemoryViaLike(db, trimmed, safeLimit)
    }

    private fun searchMemoryViaLike(
        db: SQLiteDatabase,
        query: String,
        limit: Int
    ): List<MemorySearchHit> {
        val escaped = query
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        val pattern = "%$escaped%"
        val out = ArrayList<MemorySearchHit>()
        val seen = HashSet<String>()

        fun addHit(hit: MemorySearchHit) {
            if (out.size >= limit) return
            val key = "${hit.docType}|${hit.docId}"
            if (seen.add(key)) out.add(hit)
        }

        db.rawQuery(
            """
            SELECT capture_id, canonical_url, title, raw_body_md, takeaways_json, personal_thought
            FROM ambient_queue
            WHERE title LIKE ? ESCAPE '\'
               OR raw_body_md LIKE ? ESCAPE '\'
               OR takeaways_json LIKE ? ESCAPE '\'
               OR personal_thought LIKE ? ESCAPE '\'
               OR canonical_url LIKE ? ESCAPE '\'
            ORDER BY captured_at_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(pattern, pattern, pattern, pattern, pattern, limit.toString())
        ).use { c ->
            while (c.moveToNext() && out.size < limit) {
                val body = c.getString(3).ifBlank { c.getString(5) }
                addHit(
                    MemorySearchHit(
                        docId = c.getString(0),
                        docType = DOC_TYPE_AMBIENT,
                        url = c.getString(1),
                        title = c.getString(2),
                        snippet = buildExcerpt(body, query)
                    )
                )
            }
        }

        if (out.size < limit) {
            db.rawQuery(
                """
                SELECT id, url, title, summary_md
                FROM vault_notes
                WHERE title LIKE ? ESCAPE '\'
                   OR summary_md LIKE ? ESCAPE '\'
                   OR url LIKE ? ESCAPE '\'
                ORDER BY saved_at_ms DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(pattern, pattern, pattern, limit.toString())
            ).use { c ->
                while (c.moveToNext() && out.size < limit) {
                    addHit(
                        MemorySearchHit(
                            docId = c.getString(0),
                            docType = DOC_TYPE_VAULT_NOTE,
                            url = c.getString(1),
                            title = c.getString(2),
                            snippet = buildExcerpt(c.getString(3), query)
                        )
                    )
                }
            }
        }

        if (out.size < limit) {
            db.rawQuery(
                """
                SELECT url, title, folder
                FROM bookmarks
                WHERE title LIKE ? ESCAPE '\'
                   OR url LIKE ? ESCAPE '\'
                   OR folder LIKE ? ESCAPE '\'
                ORDER BY added_at_ms DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(pattern, pattern, pattern, limit.toString())
            ).use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val u = c.getString(0)
                    addHit(
                        MemorySearchHit(
                            docId = u,
                            docType = DOC_TYPE_BOOKMARK,
                            url = u,
                            title = c.getString(1),
                            snippet = c.getString(2)
                        )
                    )
                }
            }
        }

        if (out.size < limit) {
            db.rawQuery(
                """
                SELECT url, title
                FROM history
                WHERE title LIKE ? ESCAPE '\'
                   OR url LIKE ? ESCAPE '\'
                ORDER BY visited_at_ms DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(pattern, pattern, limit.toString())
            ).use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val u = c.getString(0)
                    addHit(
                        MemorySearchHit(
                            docId = u,
                            docType = DOC_TYPE_HISTORY,
                            url = u,
                            title = c.getString(1),
                            snippet = u
                        )
                    )
                }
            }
        }

        return out
    }

    // -------------------------------------------------------------------------
    // One-Shot Legacy Migration (SharedPreferences + ambient_vault_queue.json)
    // -------------------------------------------------------------------------

    /**
     * Migrates legacy `SharedPreferences` (`bookmarks_json`, `history_json`, `vault_notes_json`)
     * and `ambient_vault_queue.json` into SQLite once when the database is empty and the
     * [PREF_MIGRATED_SQLITE_V1] flag has not yet been set.
     *
     * @return `true` if migration ran on this call, `false` if already migrated or skipped.
     */
    fun migrateLegacyStorageIfNeeded(
        prefs: SharedPreferences,
        ambientQueueFile: File
    ): Boolean {
        if (prefs.getBoolean(PREF_MIGRATED_SQLITE_V1, false)) {
            return false
        }
        synchronized(writeLock) {
            if (prefs.getBoolean(PREF_MIGRATED_SQLITE_V1, false)) {
                return false
            }
            val db = writableDatabase
            if (!isCoreStorageEmpty(db)) {
                prefs.edit().putBoolean(PREF_MIGRATED_SQLITE_V1, true).apply()
                return false
            }

            db.beginTransaction()
            try {
                // 1. Legacy bookmarks
                runCatching {
                    val raw = prefs.getString("bookmarks_json", null)
                    if (!raw.isNullOrBlank()) {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val url = o.optString("url").trim()
                            if (url.isEmpty()) continue
                            val title = o.optString("title").ifBlank { url }
                            val ts = o.optLong("ts", System.currentTimeMillis())
                            upsertBookmarkInternal(db, url, title, "", ts)
                        }
                    }
                }

                // 2. Legacy history
                runCatching {
                    val raw = prefs.getString("history_json", null)
                    if (!raw.isNullOrBlank()) {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val url = o.optString("url").trim()
                            if (url.isEmpty()) continue
                            val title = o.optString("title").ifBlank { url }
                            val ts = o.optLong("ts", System.currentTimeMillis())
                            recordHistoryInternal(db, url, title, ts)
                        }
                    }
                }

                // 3. Legacy curated vault notes
                runCatching {
                    val raw = prefs.getString("vault_notes_json", null)
                    if (!raw.isNullOrBlank()) {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val id = o.optString("id").trim()
                            if (id.isEmpty()) continue
                            val note = VaultCuratedNote(
                                id = id,
                                title = o.optString("title"),
                                url = o.optString("url"),
                                summaryMarkdown = o.optString("md"),
                                savedAtMs = o.optLong("ts", System.currentTimeMillis())
                            )
                            upsertVaultNoteInternal(db, note)
                        }
                    }
                }

                // 4. Legacy ambient_vault_queue.json
                if (ambientQueueFile.exists()) {
                    runCatching {
                        val root = JSONObject(ambientQueueFile.readText(Charsets.UTF_8))
                        val now = System.currentTimeMillis()
                        val dArr = root.optJSONArray("dismissed")
                        if (dArr != null) {
                            for (i in 0 until dArr.length()) {
                                val u = dArr.optString(i).trim()
                                if (u.isNotEmpty()) {
                                    val cv = ContentValues().apply {
                                        put("canonical_url", u)
                                        put("dismissed_at_ms", now)
                                    }
                                    db.insertWithOnConflict("ambient_dismissed", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                                }
                            }
                        }
                        val arr = root.optJSONArray("items")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val capId = o.optString("captureId").trim()
                                if (capId.isEmpty()) continue
                                val bArr = o.optJSONArray("takeaways") ?: JSONArray()
                                val bullets = (0 until bArr.length()).mapNotNull { idx ->
                                    bArr.optString(idx).takeIf { it.isNotBlank() }
                                }
                                val dPathsArr = o.optJSONArray("depositedPaths") ?: JSONArray()
                                val depositedPaths = (0 until dPathsArr.length()).mapNotNull { idx ->
                                    dPathsArr.optString(idx).takeIf { it.isNotBlank() }
                                }
                                val item = PendingVaultReviewItem(
                                    captureId = capId,
                                    sourceKind = runCatching { VaultSourceKind.valueOf(o.optString("sourceKind")) }
                                        .getOrDefault(VaultSourceKind.ARTICLE),
                                    canonicalUrl = o.optString("canonicalUrl"),
                                    title = o.optString("title"),
                                    authorOrChannel = o.optString("author"),
                                    englishSlug = o.optString("englishSlug"),
                                    rawBodyMarkdown = o.optString("rawBodyMarkdown"),
                                    takeaways = bullets,
                                    triage = VaultTriageChoice.fromWire(o.optString("triage")),
                                    personalThought = o.optString("personalThought"),
                                    videoDurationSec = o.optInt("videoDurationSec", 0),
                                    videoWatchedSec = o.optInt("videoWatchedSec", 0),
                                    captionStatus = o.optString("captionStatus"),
                                    capturedAtMs = o.optLong("capturedAtMs", now),
                                    status = runCatching { VaultReviewStatus.valueOf(o.optString("status")) }
                                        .getOrDefault(VaultReviewStatus.PENDING_REVIEW),
                                    usedAiDigest = o.optBoolean("usedAiDigest", false),
                                    deliveryState = o.optString("deliveryState"),
                                    depositedPaths = depositedPaths
                                )
                                upsertAmbientItemInternal(db, item)
                            }
                        }
                    }
                }

                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }

            prefs.edit().putBoolean(PREF_MIGRATED_SQLITE_V1, true).apply()
            return true
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun isCoreStorageEmpty(db: SQLiteDatabase): Boolean {
        val tables = listOf("bookmarks", "history", "ambient_queue", "ambient_dismissed", "vault_notes")
        for (table in tables) {
            val count = db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
            if (count > 0L) return false
        }
        return true
    }

    private fun upsertFtsInternal(
        db: SQLiteDatabase,
        docId: String,
        docType: String,
        url: String,
        title: String,
        body: String
    ) {
        if (!fts5Available) return
        runCatching {
            db.delete("memory_fts", "doc_id = ? AND doc_type = ?", arrayOf(docId, docType))
            val cv = ContentValues().apply {
                put("doc_id", docId)
                put("doc_type", docType)
                put("url", url)
                put("title", title)
                put("body", body)
            }
            db.insert("memory_fts", null, cv)
        }
    }

    private fun deleteFtsInternal(db: SQLiteDatabase, docId: String, docType: String) {
        if (!fts5Available) return
        runCatching {
            db.delete("memory_fts", "doc_id = ? AND doc_type = ?", arrayOf(docId, docType))
        }
    }

    private fun buildFtsMatchQuery(raw: String): String {
        val tokens = raw.split(Regex("""[\s"'()*^:+\-]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { tok ->
            val escaped = tok.replace("\"", "\"\"")
            "\"$escaped\"*"
        }
    }

    private fun buildExcerpt(body: String, query: String): String {
        if (body.isBlank()) return ""
        val idx = body.indexOf(query, ignoreCase = true)
        if (idx < 0) return body.take(120)
        val start = (idx - 40).coerceAtLeast(0)
        val end = (idx + query.length + 80).coerceAtMost(body.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < body.length) "…" else ""
        return prefix + body.substring(start, end).replace('\n', ' ') + suffix
    }

    private fun parseJsonStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }
}
