# OmsBrowser v0.5.0 (Settings Center, Ambient Article/Video Capture & Auto-Vault Deposition) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver `OmsBrowser v0.5.0` with a first-class Settings Center (visual Google Gemini / OpenAI configuration, live proxy connectivity test, and 1-tap config sync), zero-disruption background capture of articles, academic papers, and videos (with YouTube/HTML5 metadata & captions), an in-browser human review queue (`✦ 待审沉淀箱`), and automatic post-approval deposition into `/Users/dqrcsc/entropy/thoughts` via `com.oms.client` + Mac `omsd`.

**Architecture:** `BrowserSettingsStore` + `BrowserSettingsSheet` provide unified settings and live LLM ping diagnostics over `BrowserStrictProxyGateway`. `BrowserDocumentScripts` adds video/caption perception; `AmbientCaptureManager` tracks active tab dwell/playback, deduplicates canonical URLs, optionally generates 3-bullet AI digests + English underscore slugs, and persists a `PendingVaultReviewItem` queue. Upon user approval in `QingJianCompanionSheet`, `VaultDepositionPackager` builds Vault-compliant Markdown files + `oms_browser_vault_v1.json` and dispatches silently via `com.oms.client/.share.ShareReceiverActivity` (`oms_intent_tag = "pkb_vault"`), where `one_more_step/mac-host`'s new `browser-vault-depositor.ts` atomically deposits files into `01_inputs/{articles/web,papers,video}/` and `03_ideas/seeds/` without overwriting existing notes.

**Tech Stack:** Kotlin 1.9, Jetpack Compose Material3, Android WebView JS bridge, OkHttp 4.12, TypeScript / Bun (`mac-host`), JUnit 4 + Robolectric 4.14 + Bun Test.

**Spec:** `docs/plans/2026-11-28-settings-ambient-vault-design.md`

## Global Constraints

- Bump `OmsBrowser` to `versionCode = 5`, `versionName = "0.5.0"` with identical signing config.
- Enforce `/Users/dqrcsc/entropy/thoughts/AGENTS.md` rules: lowercase underscore filenames (`YYYY_MM_DD_<slug>.md`), never overwrite existing Vault files, keep raw material unmodified in `01_inputs/`, keep AI summaries in `_note.md` with `source_path` / `source_url` / `process_level` / `triage`, and route personal thoughts exclusively to `03_ideas/seeds/`.

---

### Task 1: First-Class Settings Center & Live Gemini Connectivity Test

**Files:**
- Create: `app/src/main/java/com/oms/browser/settings/BrowserSettingsStore.kt`
- Create: `scripts/push-config-to-phone.sh`
- Modify: `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/theme/BrowserIcons.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Test: `app/src/test/java/com/oms/browser/SettingsAndAmbientVaultTest.kt`

- [x] **Step 1: Add `BrowserSettingsStore` (dwell threshold, ambient toggle, video capture toggle, AI pre-digest toggle, adblock toggle, default engine) and `BrowserAiClient.testModelConnectivityBlocking`**
- [x] **Step 2: Build `BrowserSettingsSheet` with Gemini/OpenAI visual editor, show/hide key toggle, model preset chips, and live latency test button; wire `⚙️` button on `StartHomeScreen` and `QuickMenuAndThemeSheet`**

---

### Task 2: Ambient Article / Paper / Video Capture & Review Queue Packaging

**Files:**
- Create: `app/src/main/java/com/oms/browser/vault/AmbientVaultModelsAndStore.kt`
- Modify: `core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt`
- Modify: `app/src/main/res/xml/browser_file_paths.xml`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Test: `app/src/test/java/com/oms/browser/SettingsAndAmbientVaultTest.kt`

- [x] **Step 1: Extend `BrowserDocumentScripts` with YouTube / Bilibili / HTML5 `<video>` metadata + CC caption extractor**
- [x] **Step 2: Implement `AmbientVaultManager` (URL noise filter, `ARTICLE | PAPER | VIDEO` classifier, dwell timer, background AI 3-bullet digest + English slug generator, persistent review queue, and `VaultDepositionPackager` silent `ShareReceiverActivity` handoff)**
- [x] **Step 3: Upgrade `QingJianCompanionSheet` with first-tab `待审沉淀 (N)` cards, triage selector, voice/text personal thought input, and 1-tap/batch approve-to-Vault**

---

### Task 3: Mac `omsd` Verified Auto-Depositor into Personal Knowledge Base & v0.5.0 Release

**Files:**
- Create: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/inbox/browser-vault-depositor.ts`
- Create: `/Users/dqrcsc/x_project/one_more_step/mac-host/test/browser-vault-depositor.test.ts`
- Modify: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/inbox/inbox-manager.ts`
- Modify: `app/build.gradle.kts`
- Modify: `CHANGELOG.md`

- [x] **Step 1: Implement `depositApprovedBrowserVaultPackage` in `mac-host` with path-traversal protection, non-overwriting collision suffixing, and strict `01_inputs/{articles/web,papers,video}` + `03_ideas/seeds` routing**
- [x] **Step 2: Run Bun tests in `mac-host` + restart `omsd`, run Gradle unit tests in `oms-browser`, build & publish `v0.5.0` to GitHub Releases (`dqrcsc/oms-browser`)**
