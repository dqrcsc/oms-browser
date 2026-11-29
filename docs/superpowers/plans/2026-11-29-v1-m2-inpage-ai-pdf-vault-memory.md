# OmsBrowser v1.0.0 · Milestone M2 (`v0.8.0`) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver Milestone M2 (`v0.8.0`) of the OmsBrowser v1.0.0 dual-repo sprint: immersive block-level bilingual translation with SQLite caching, native proxy-protected PDF reader with `L-Read` extraction, long-press multimodal image analysis, active-engagement ambient capture with YouTube SPA/Bilibili captions, silent IPC Vault deposition with real path receipts, and FTS5 browser memory + Vault related-notes lookup.

**Architecture:** Extends M1's `OmsHostBridgeService` / `OmsHostBridgeClient` and `OmsBrowserDb` (`translation_cache`, `memory_fts`, `ambient_queue` delivery states). Mac `omsd` exposes `mac.vault.deposit` (reusing `browser-vault-depositor.ts` atomic writer) and `mac.vault.search_related` (fast vault frontmatter/heading scorer). On Android, bilingual translation attaches reversible `<oms-tr>` nodes to existing `data-oms-block-id` anchors; PDF viewing uses native `PdfRenderer` + `Inflater` text extraction + optional Gemini multimodal page understanding; image analysis compresses proxy-downloaded images to ≤1280px WebP before calling Gemini/OpenAI vision.

**Tech Stack:** Android SDK 34 (`minSdk = 30`, `android.graphics.pdf.PdfRenderer`, `java.util.zip.Inflater`), Kotlin 1.9.23, Jetpack Compose Material 3, OkHttp 4.12, JUnit 4 + Robolectric 4.14; Bun + TypeScript (`one_more_step/mac-host`).

**Spec:** [`docs/plans/2026-11-29-oms-browser-v1-design.md`](../../plans/2026-11-29-oms-browser-v1-design.md)

## Global Constraints

- Zero new third-party Gradle dependencies; PDF rendering uses Android platform `PdfRenderer` + pure-Kotlin stream extractor.
- All PDF and image downloads MUST flow through `BrowserStrictProxyGateway.executeControlledDownload` obeying `STRICT_PER_HOST` on every redirect hop.
- Vault deposition MUST never overwrite existing files with different content (auto-disambiguate `_2`, `_3`, idempotent on SHA-256 replay) and MUST keep personal thoughts separated in `03_ideas/seeds/`.
- Bilingual translation DOM nodes (`<oms-tr data-oms-tr="1">`) MUST be non-destructive, excluded from `L-Read` snapshot extraction, and 100% removable on toggle-off.

---

### Task 1: Silent IPC Vault Deposition & Vault Related-Notes Search (`one_more_step/mac-host`)

**Files:**
- Modify: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/inbox/browser-vault-depositor.ts`
- Modify: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/daemon/oms-daemon.ts`
- Create: `/Users/dqrcsc/x_project/one_more_step/mac-host/tests/browser-vault-rpc.test.ts`

**Interfaces:**
- Produces:
  - `depositBrowserVaultPayload(payload: BrowserVaultRpcDepositPayload, vaultRootOverride?: string): BrowserVaultDepositResult`
  - `searchRelatedVaultNotes(params: VaultSearchRelatedParams, vaultRootOverride?: string): VaultRelatedNoteHit[]`
  - Phone-to-Mac RPC methods in `oms-daemon.ts`: `"mac.vault.deposit"` and `"mac.vault.search_related"`.

- [ ] **Step 1: Write failing Bun unit tests** (`browser-vault-rpc.test.ts`) covering direct JSON Vault deposition (article/paper/video, `_note.md` `source_path` patching, `03_ideas/seeds/` separation, SHA-256 idempotency, collision `_2` suffix, unapproved rejection) and `searchRelatedVaultNotes` (ranking relevant notes across `01_inputs`, `02_notes`, `03_ideas`, excluding system/template folders).
- [ ] **Step 2: Run `bun test` to verify failure.**
- [ ] **Step 3: Implement `depositBrowserVaultPayload` and `searchRelatedVaultNotes` in `browser-vault-depositor.ts` and register `"mac.vault.deposit"` / `"mac.vault.search_related"` in `oms-daemon.ts`.**
- [ ] **Step 4: Run `bun test` and `bun run build` (`tsc --noEmit`) to verify green.**
- [ ] **Step 5: Commit in `one_more_step`:** `feat(mac-host): add silent mac.vault.deposit and mac.vault.search_related RPCs`.

---

### Task 2: Immersive Block-Level Bilingual Translation (`browser_for_ai`)

**Files:**
- Modify: `core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt`
- Modify: `core/page-engine/src/test/kotlin/com/oms/browser/page/PageEngineTest.kt`
- Modify: `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt`
- Create: `app/src/main/java/com/oms/browser/tabs/BilingualTranslationManager.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Create: `app/src/test/java/com/oms/browser/BilingualTranslationTest.kt`

**Interfaces:**
- Produces:
  - `BrowserDocumentScripts`: `buildCollectTranslatableBlocksScript()`, `buildApplyBlockTranslationsScript(entriesJson)`, `buildClearBlockTranslationsScript()`, plus ensuring `buildExtractLReadSnapshotScript()` ignores `[data-oms-tr="1"]` elements.
  - `BrowserAiClient.translateBlocksBlocking(blocks: List<Pair<String, String>>, targetLang: String = "zh-CN", signal: CancellationSignal? = null): Map<String, String>`
  - `BilingualTranslationManager`: `toggleTranslationForTab(tab: BrowserTabItem, targetLang: String = "zh-CN")`, `clearTranslationForTab(tab: BrowserTabItem)`, `computeTextHash(text: String): String`.

- [ ] **Step 1: Write failing tests** in `PageEngineTest.kt` and `BilingualTranslationTest.kt` verifying `<oms-tr data-oms-tr="1">` exclusion from `L-Read`, SQLite `translation_cache` hits skipping LLM calls, batch splitting (≤12 blocks/batch), and clean toggle-off.
- [ ] **Step 2: Run tests to verify failure.**
- [ ] **Step 3: Implement JS scripts, `BrowserAiClient.translateBlocksBlocking`, `BilingualTranslationManager`, and 1-tap "双语对照" toggle in `QuickMenuAndThemeSheet` + `ReaderModeViewport` + `BrowserTabItem.bilingualActive`.**
- [ ] **Step 4: Run `:core:page-engine:test :app:testDebugUnitTest` to verify green.**
- [ ] **Step 5: Commit:** `feat(translate): add immersive block-level bilingual translation with SQLite cache`.

---

### Task 3: Native Proxy-Protected PDF Reader & `L-Read` Extraction (`browser_for_ai`)

**Files:**
- Create: `app/src/main/java/com/oms/browser/pdf/PdfDocumentEngine.kt`
- Create: `app/src/main/java/com/oms/browser/ui/PdfReaderViewport.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Create: `app/src/test/java/com/oms/browser/PdfDocumentEngineTest.kt`

**Interfaces:**
- Produces:
  - `PdfDocumentEngine.isLikelyPdfUrl(url: String): Boolean`
  - `PdfDocumentEngine.extractPagesTextFromBytes(pdfBytes: ByteArray): List<String>` (handles raw & FlateDecode PDF streams, `Tj`/`TJ` text operators, UTF-16BE / PDFDocEncoding)
  - `PdfDocumentEngine.buildLReadSnapshotFromPdf(url: String, title: String, pagesText: List<String>, snapshotId: String): LReadSnapshot` (anchors `p001..pNNN`)
  - `PdfTabState(file: File, pageCount: Int, pagesText: List<String>, snapshot: LReadSnapshot)` on `BrowserTabItem`
  - `PdfReaderViewport`: crisp `PdfRenderer` bitmap viewer with page navigation, zoom, text-view toggle, 1-tap "✦ 问这篇 PDF" (passes `LReadSnapshot` into `CompanionChatPanel`) & "+ 入待审箱".

- [ ] **Step 1: Write failing unit tests** in `PdfDocumentEngineTest.kt` covering `isLikelyPdfUrl` (`arxiv.org/pdf/2501.00001`, `.pdf`, `.pdf?download=1`, excluding HTML pages), synthetic single/multi-page PDF (including FlateDecode stream) text extraction, and `LReadSnapshot` generation with `p001` anchors.
- [ ] **Step 2: Run test to verify failure.**
- [ ] **Step 3: Implement `PdfDocumentEngine.kt`, `PdfReaderViewport.kt`, wire `.pdf` / `arxiv.org/pdf/*` interception via `executeControlledDownload` in `BrowserTabPoolAndWebView.kt`, and render `PdfReaderViewport` in `OmsBrowserScreen.kt`.**
- [ ] **Step 4: Run `:app:testDebugUnitTest` to verify green.**
- [ ] **Step 5: Commit:** `feat(pdf): add proxy-protected native PDF reader with L-Read page extraction`.

---

### Task 4: Long-Press Multimodal Image Understanding (`browser_for_ai`)

**Files:**
- Modify: `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Create: `app/src/test/java/com/oms/browser/MultimodalImageAnalysisTest.kt`

**Interfaces:**
- Produces:
  - `BrowserAiClient.buildGeminiImagePayload(base64Image: String, mimeType: String, prompt: String, modelId: String): JSONObject`
  - `BrowserAiClient.buildOpenAiImagePayload(base64Image: String, mimeType: String, prompt: String, modelId: String, useResponsesApi: Boolean): JSONObject`
  - `BrowserAiClient.analyzeImageBlocking(imageBytes: ByteArray, mimeType: String, prompt: String, pageTitle: String, pageUrl: String, signal: CancellationSignal? = null): String`
  - `BrowserTabPool.fetchAndCompressImageForVision(imageUrl: String): Pair<ByteArray, String>` (uses `executeControlledDownload`, scales down to ≤1280px WebP/JPEG).

- [ ] **Step 1: Write failing unit tests** in `MultimodalImageAnalysisTest.kt` verifying Gemini `inlineData` payload, OpenAI Chat/Responses `image_url` payload, and offline/unconfigured error messaging.
- [ ] **Step 2: Run test to verify failure.**
- [ ] **Step 3: Implement payload builders, `analyzeImageBlocking`, `fetchAndCompressImageForVision`, and add "✦ 青简解图 / 提数据" action + SuJian result modal (with Markdown render, copy, and Vault save) in `OmsBrowserScreen.kt`.**
- [ ] **Step 4: Run `:app:testDebugUnitTest` to verify green.**
- [ ] **Step 5: Commit:** `feat(vision): add proxy-controlled long-press image analysis and chart extraction`.

---

### Task 5: Ambient Capture v2, Silent IPC Vault Receipts, FTS5 Browser Memory & Vault Related Notes (`v0.8.0` Gate)

**Files:**
- Modify: `core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt` (YouTube `yt-navigate-finish` SPA caption refresh + Bilibili metadata/caption hooks + scroll engagement counter)
- Modify: `app/src/main/java/com/oms/browser/vault/AmbientVaultManager.kt` (silent IPC `mac.vault.deposit` with delivery receipts & offline queue flush, fallback to ShareReceiverActivity only when host bridge unavailable)
- Create: `app/src/main/java/com/oms/browser/vault/VaultRelatedLookupManager.kt` (calls `mac.vault.search_related` silently on article/paper tabs with per-URL cache)
- Create: `app/src/main/java/com/oms/browser/ui/MemoryAndVaultPanel.kt` (extracted Tab 3: FTS5 search bar over browser history/bookmarks/ambient/notes + passive Vault related-notes cards)
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt` & `app/src/main/java/com/oms/browser/MainActivity.kt` (auto-flush queued silent Vault deposits on resume; foreground active-engagement dwell guard)
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt` & `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Modify: `app/build.gradle.kts` (bump `versionCode = 8`, `versionName = "0.8.0"`)
- Create: `app/src/test/java/com/oms/browser/AmbientSilentVaultAndMemoryTest.kt`

- [ ] **Step 1: Write failing tests** in `AmbientSilentVaultAndMemoryTest.kt` covering silent `mac.vault.deposit` receipt recording (`DEPOSITED` + real `depositedPaths`), offline `QUEUED_FOR_MAC` + reconnect flush, `VaultRelatedLookupManager` parsing & caching, and active-engagement dwell check.
- [ ] **Step 2: Run test to verify failure.**
- [ ] **Step 3: Implement Ambient v2 scripts, silent Vault IPC + receipt UI badges in待审箱, `VaultRelatedLookupManager`, `MemoryAndVaultPanel` (FTS5 + Vault related notes), and bump `v0.8.0`.**
- [ ] **Step 4: Run full dual-repo M2 verification gate:**
  - `./scripts/run-gradle.sh :core:page-engine:test :core:agent-protocol:test :core:browser-proxy:test :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:assembleDebug --no-daemon`
  - `bun test /Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts /Users/dqrcsc/x_project/one_more_step/mac-host/tests/browser-vault-rpc.test.ts`
  - `cd /Users/dqrcsc/x_project/one_more_step/mac-host && bun run build`
- [ ] **Step 5: Commit:** `feat(vault-memory): add silent IPC Vault receipts, YouTube/Bilibili ambient v2, FTS5 memory and complete M2 (v0.8.0)`.
