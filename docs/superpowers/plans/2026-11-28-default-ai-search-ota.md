# OmsBrowser v0.4.0 (Default Browser, AI Voice/Text Search & Verified OTA) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Upgrade `OmsBrowser` (`com.oms.browser`) to `v0.4.0` with one-tap Default Browser role acquisition + system `WEB_SEARCH` handling, AI-powered voice/text direct search routing (Google, arXiv, Scholar, GitHub) with 1-tap result digest, and dual-source (`dqrcsc/oms-browser` GitHub Releases + Mac LAN) SHA-256 & same-signature verified in-app OTA updates.

**Architecture:** Three focused subsystems live inside `:app`: `system/DefaultBrowserHelper` wraps Android `RoleManager.ROLE_BROWSER` with Xiaomi HyperOS silent-cancel detection and fallback to Default Apps settings; `ai/AiSearchRouter` + `ai/VoiceCaptureController` pair `16kHz` WAV / `SpeechRecognizer` input with `BrowserAiClient` (Gemini native audio/text + OpenAI-compat + offline deterministic rules) over `BrowserStrictProxyGateway`; `ota/BrowserOtaPolicy` + `ota/BrowserOtaManager` check Mac LAN and GitHub Releases via built-in proxy, verify SHA-256 + package identity + signing certificates, and launch `FileProvider` package installation with `REQUEST_INSTALL_PACKAGES` resume support.

**Tech Stack:** Kotlin 1.9, Jetpack Compose Material3, Android SDK 30–34 (`RoleManager`, `AudioRecord`, `SpeechRecognizer`, `PackageInstaller`/`FileProvider`), OkHttp 4.12 (`BrowserStrictProxyGateway`), JUnit 4 + Robolectric 4.14.

**Spec:** `docs/plans/2026-11-28-default-ai-search-ota-design.md`

## Global Constraints

- `applicationId = "com.oms.browser"`, `minSdk = 30`, `targetSdk = 34`, bump `versionCode = 4`, `versionName = "0.4.0"`.
- Preserve identical signing resolution with `com.oms.client` so `com.oms.permission.BROWSER_AGENT_IPC` (`protectionLevel="signature"`) remains intact across OTA upgrades.
- Route all external Google / Gemini / GitHub API and asset downloads through `BrowserStrictProxyGateway` when proxy nodes are configured; ensure `githubusercontent.com` is migrated into `STRICT_PROXY` rules.
- Default GitHub OTA repository: `dqrcsc/oms-browser` (user-configurable via UI or smart clipboard import).

---

### Task 1: One-Tap Default Browser & Global `ACTION_WEB_SEARCH` Handling

**Files:**
- Create: `app/src/main/java/com/oms/browser/system/DefaultBrowserHelper.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/java/com/oms/browser/MainActivity.kt`
- Test: `app/src/test/java/com/oms/browser/DefaultBrowserAndSearchTest.kt`

**Interfaces:**
- Produces: `DefaultBrowserHelper.isDefaultBrowser(Context): Boolean`, `DefaultBrowserHelper.createRoleRequestIntent(Context): Intent?`, `DefaultBrowserHelper.shouldFallbackToSystemDefaultSettings(elapsedMs: Long, isNowDefault: Boolean): Boolean`, `DefaultBrowserHelper.extractIncomingSearchOrUrl(Intent?): String?`

- [x] **Step 1: Implement `DefaultBrowserHelper` and Manifest `ACTION_WEB_SEARCH` filter**
- [x] **Step 2: Wire `ActivityResultContracts.StartActivityForResult` role launcher with `< 320ms` HyperOS fallback in `MainActivity` & `OmsBrowserScreen`**
- [x] **Step 3: Verify Robolectric unit tests for `ACTION_WEB_SEARCH` query extraction and fallback timing**

---

### Task 2: AI Voice & Natural Language Direct Search Router + Result Digest

**Files:**
- Create: `app/src/main/java/com/oms/browser/ai/AiSearchRouter.kt`
- Create: `app/src/main/java/com/oms/browser/ai/VoiceCaptureController.kt`
- Modify: `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/theme/BrowserIcons.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Test: `app/src/test/java/com/oms/browser/AiSearchRouterTest.kt`

**Interfaces:**
- Produces: `SearchEngineTarget`, `ResolvedSearchPlan`, `AiSearchRouter.resolveSmartTextBlocking(...)`, `AiSearchRouter.resolveVoiceWavBlocking(...)`, `AiSearchRouter.resolveDeterministically(...)`, `WavAudioCodec.encodePcm16MonoToWav(...)`

- [x] **Step 1: Implement `AiSearchRouter`, `VoiceCaptureController`, and `BrowserAiClient` audio/text search intent methods**
- [x] **Step 2: Add voice mic trigger, engine selector chips in `FocusedOmnibarOverlay`, and 1-tap `✦ 提炼本页前排结果 / 论文摘要` bar on search result tabs**
- [x] **Step 3: Verify `AiSearchRouterTest` covering arXiv/Google/Scholar/GitHub URL building, LLM JSON parsing, WAV header encoding, and offline fallback**

---

### Task 3: Dual-Source Verified In-App OTA Updater & Release Tooling

**Files:**
- Create: `app/src/main/java/com/oms/browser/ota/BrowserOtaPolicy.kt`
- Create: `app/src/main/java/com/oms/browser/ota/BrowserOtaManager.kt`
- Create: `scripts/release-ota.sh`
- Modify: `app/src/main/res/xml/browser_file_paths.xml`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Test: `app/src/test/java/com/oms/browser/BrowserOtaPolicyTest.kt`

**Interfaces:**
- Produces: `BrowserOtaPolicy`, `OtaReleaseMetadata`, `BrowserOtaUiState`, `BrowserOtaManager`

- [x] **Step 1: Implement `BrowserOtaPolicy` (GitHub Release + LAN manifest parsers, SHA-256 streaming verifier, signer & version checks) and `BrowserOtaManager`**
- [x] **Step 2: Wire OTA banner on `StartHomeScreen`, manual check & source config in `QuickMenuAndThemeSheet` / `DiagnosticsAndFaultLabSheet`, and `scripts/release-ota.sh`**
- [x] **Step 3: Run `./scripts/run-gradle.sh test assembleDebug assembleRelease --no-daemon` and generate `OmsBrowser-v0.4.0.apk` + `ota-manifest.json`**
