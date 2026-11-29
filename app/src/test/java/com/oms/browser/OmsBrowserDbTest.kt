package com.oms.browser

import android.content.Context
import com.oms.browser.data.MacHandoffQueueItem
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultReviewStatus
import com.oms.browser.vault.VaultSourceKind
import com.oms.browser.vault.VaultTriageChoice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class OmsBrowserDbTest {

    @Test
    fun storesBookmarksHistoryAmbientItemsAndSearchesViaFts5() {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "test_m1_${System.nanoTime()}.db")
        try {
            // Bookmarks CRUD
            db.upsertBookmark("https://arxiv.org/abs/2501.12345", "KV Cache Compression Survey", addedAtMs = 2000L)
            db.upsertBookmark("https://example.org/temp", "Temporary Bookmark", addedAtMs = 1000L)
            val bookmarks = db.listBookmarks()
            assertEquals(2, bookmarks.size)
            assertEquals("https://arxiv.org/abs/2501.12345", bookmarks[0].url)

            // Update existing bookmark title
            db.upsertBookmark("https://arxiv.org/abs/2501.12345", "KV Cache Compression Survey (Updated)", addedAtMs = 3000L)
            assertEquals(2, db.listBookmarks().size)
            assertEquals("KV Cache Compression Survey (Updated)", db.listBookmarks().first().title)

            db.deleteBookmark("https://example.org/temp")
            assertEquals(1, db.listBookmarks().size)

            // History recording & listing
            db.recordHistory("https://github.com/dqrcsc/oms-browser", "OmsBrowser Repository", visitedAtMs = 4000L)
            db.recordHistory("https://developer.android.com/sqlite", "Android SQLite Guide", visitedAtMs = 5000L)
            val history = db.listHistory()
            assertEquals(2, history.size)
            assertEquals("https://developer.android.com/sqlite", history[0].url)

            // Ambient Vault items & dismissed URLs
            val ambientItem = PendingVaultReviewItem(
                captureId = "cap_1",
                sourceKind = VaultSourceKind.PAPER,
                canonicalUrl = "https://arxiv.org/abs/2501.12345",
                title = "KV Cache Compression Survey",
                authorOrChannel = "Alice",
                englishSlug = "kv_cache_compression_survey",
                rawBodyMarkdown = "Token pruning reduces KV cache memory by 60 percent.",
                takeaways = listOf("Reduces memory by 60%", "Zero accuracy drop"),
                triage = VaultTriageChoice.PROCESS_NOW,
                personalThought = "Apply to L-Read cache",
                videoDurationSec = 0,
                videoWatchedSec = 0,
                captionStatus = "",
                capturedAtMs = 6000L,
                status = VaultReviewStatus.PENDING_REVIEW,
                usedAiDigest = true,
                deliveryState = "QUEUED",
                depositedPaths = listOf("/vault/sources/2026_11_29_kv_cache.md")
            )
            db.upsertAmbientItem(ambientItem)
            val loadedAmbient = db.listAmbientItems()
            assertEquals(1, loadedAmbient.size)
            assertEquals("cap_1", loadedAmbient[0].captureId)
            assertEquals("QUEUED", loadedAmbient[0].deliveryState)
            assertEquals(listOf("/vault/sources/2026_11_29_kv_cache.md"), loadedAmbient[0].depositedPaths)
            assertEquals(listOf("Reduces memory by 60%", "Zero accuracy drop"), loadedAmbient[0].takeaways)

            db.addDismissedAmbientUrl("https://news.ycombinator.com/item?id=123", dismissedAtMs = 7000L)
            val dismissed = db.listDismissedAmbientUrls()
            assertTrue(dismissed.contains("https://news.ycombinator.com/item?id=123"))

            // Curated Vault notes
            db.upsertVaultNote(
                VaultCuratedNote(
                    id = "note_1",
                    title = "Distributed Consensus Notes",
                    url = "https://raft.github.io/",
                    summaryMarkdown = "Raft separates leader election and log replication.",
                    savedAtMs = 8000L
                )
            )
            val notes = db.listVaultNotes()
            assertEquals(1, notes.size)
            assertEquals("note_1", notes[0].id)
            assertTrue(notes[0].summaryMarkdown.contains("leader election"))

            // Full-text search across title & body (bookmarks, history, ambient, vault notes)
            val compressionHits = db.searchMemoryFts("compression", limit = 10)
            assertTrue(compressionHits.any { it.url.contains("2501.12345") })

            val bodyHits = db.searchMemoryFts("pruning", limit = 10)
            assertTrue(bodyHits.any { it.docType == "ambient" && it.docId == "cap_1" })

            val noteHits = db.searchMemoryFts("replication", limit = 10)
            assertTrue(noteHits.any { it.docType == "vault_note" && it.docId == "note_1" })

            val historyHits = db.searchMemoryFts("OmsBrowser", limit = 10)
            assertTrue(historyHits.any { it.docType == "history" && it.url.contains("oms-browser") })

            // Delete ambient item removes it from list and FTS
            db.deleteAmbientItem("cap_1")
            assertEquals(0, db.listAmbientItems().size)
            assertFalse(db.searchMemoryFts("pruning", limit = 10).any { it.docId == "cap_1" })
        } finally {
            db.close()
        }
    }

    @Test
    fun managesMacHandoffQueueAndTranslationCache() {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "test_handoff_cache_${System.nanoTime()}.db")
        try {
            db.enqueueMacHandoff(
                MacHandoffQueueItem(
                    requestId = "req_1",
                    url = "https://example.com/a",
                    title = "Example A",
                    openInBackground = false,
                    status = "QUEUED",
                    createdAtMs = 1000L,
                    updatedAtMs = 1000L
                )
            )
            db.enqueueMacHandoff(
                MacHandoffQueueItem(
                    requestId = "req_2",
                    url = "https://example.com/b",
                    title = "Example B",
                    openInBackground = true,
                    status = "QUEUED",
                    createdAtMs = 2000L,
                    updatedAtMs = 2000L
                )
            )
            val pending = db.listPendingMacHandoffs()
            assertEquals(2, pending.size)
            assertEquals("req_1", pending[0].requestId)
            assertFalse(pending[0].openInBackground)
            assertEquals("req_2", pending[1].requestId)
            assertTrue(pending[1].openInBackground)

            db.markMacHandoffStatus("req_1", "DELIVERED", updatedAtMs = 3000L)
            val remaining = db.listPendingMacHandoffs()
            assertEquals(1, remaining.size)
            assertEquals("req_2", remaining[0].requestId)

            // Translation cache
            assertNull(db.getTranslationCache("hash_abc", "zh-CN"))
            db.putTranslationCache("hash_abc", "zh-CN", "你好，世界", updatedAtMs = 4000L)
            assertEquals("你好，世界", db.getTranslationCache("hash_abc", "zh-CN"))
            assertNull(db.getTranslationCache("hash_abc", "ja"))

            // Overwrite cached translation
            db.putTranslationCache("hash_abc", "zh-CN", "世界你好", updatedAtMs = 5000L)
            assertEquals("世界你好", db.getTranslationCache("hash_abc", "zh-CN"))
        } finally {
            db.close()
        }
    }

    @Test
    fun migratesLegacySharedPrefsAndAmbientJsonOnceIntoSqlite() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("legacy_migration_prefs_${System.nanoTime()}", Context.MODE_PRIVATE)
        val legacyAmbientFile = File(app.cacheDir, "legacy_ambient_${System.nanoTime()}.json")

        val bookmarksJson = JSONArray()
            .put(JSONObject().put("url", "https://kotlinlang.org/").put("title", "Kotlin Docs").put("ts", 101L))
            .toString()
        val historyJson = JSONArray()
            .put(JSONObject().put("url", "https://sqlite.org/fts5.html").put("title", "SQLite FTS5 Extension").put("ts", 202L))
            .toString()
        val vaultNotesJson = JSONArray()
            .put(
                JSONObject()
                    .put("id", "vault_99")
                    .put("title", "FTS5 Design Note")
                    .put("url", "https://sqlite.org/fts5.html")
                    .put("md", "FTS5 provides fast full-text indexing.")
                    .put("ts", 303L)
            )
            .toString()
        prefs.edit()
            .putString("bookmarks_json", bookmarksJson)
            .putString("history_json", historyJson)
            .putString("vault_notes_json", vaultNotesJson)
            .commit()

        val ambientRoot = JSONObject()
            .put(
                "items",
                JSONArray().put(
                    JSONObject()
                        .put("captureId", "cap_legacy_1")
                        .put("sourceKind", "ARTICLE")
                        .put("canonicalUrl", "https://simonwillison.net/2026/sqlite")
                        .put("title", "SQLite Everywhere")
                        .put("author", "Simon")
                        .put("englishSlug", "sqlite_everywhere")
                        .put("rawBodyMarkdown", "SQLite with WAL mode enables concurrent reads.")
                        .put("takeaways", JSONArray().put("WAL mode is great"))
                        .put("triage", "reference")
                        .put("personalThought", "Migrate OMS browser storage")
                        .put("capturedAtMs", 404L)
                        .put("status", "PENDING_REVIEW")
                        .put("usedAiDigest", false)
                )
            )
            .put("dismissed", JSONArray().put("https://ads.example.com/promo"))
        legacyAmbientFile.writeText(ambientRoot.toString(), Charsets.UTF_8)

        val db = OmsBrowserDb(app, dbName = "test_migration_${System.nanoTime()}.db")
        try {
            val migrated = db.migrateLegacyStorageIfNeeded(prefs, legacyAmbientFile)
            assertTrue(migrated)
            assertTrue(prefs.getBoolean(OmsBrowserDb.PREF_MIGRATED_SQLITE_V1, false))

            assertEquals(1, db.listBookmarks().size)
            assertEquals("https://kotlinlang.org/", db.listBookmarks()[0].url)
            assertEquals(1, db.listHistory().size)
            assertEquals("https://sqlite.org/fts5.html", db.listHistory()[0].url)
            assertEquals(1, db.listVaultNotes().size)
            assertEquals("vault_99", db.listVaultNotes()[0].id)
            assertEquals(1, db.listAmbientItems().size)
            assertEquals("cap_legacy_1", db.listAmbientItems()[0].captureId)
            assertEquals(listOf("https://ads.example.com/promo"), db.listDismissedAmbientUrls())

            // Searchable right after migration
            assertTrue(db.searchMemoryFts("concurrent").any { it.docId == "cap_legacy_1" })

            // One-shot guarantee: deleting migrated bookmark and re-running migration does not restore it
            db.deleteBookmark("https://kotlinlang.org/")
            val migratedAgain = db.migrateLegacyStorageIfNeeded(prefs, legacyAmbientFile)
            assertFalse(migratedAgain)
            assertEquals(0, db.listBookmarks().size)
        } finally {
            db.close()
            legacyAmbientFile.delete()
        }
    }
}
