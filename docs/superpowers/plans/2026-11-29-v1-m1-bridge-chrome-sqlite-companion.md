# OmsBrowser v1.0.0 · Milestone M1 (`v0.6.0`) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver Milestone M1 (`v0.6.0`) of the OmsBrowser v1.0.0 dual-repo sprint: same-signature bidirectional host bridge, Phone → Mac Chrome synchronous/offline-queued link handoff, SQLite + FTS5 storage migration, unified SuJian Multi-Tab Verification workbench, page-engine stability fixes, and streaming multi-turn Companion QA with clickable citations.

**Architecture:** `com.oms.browser` communicates with Mac `omsd` silently via a new signature-protected `OmsHostBridgeService` in `com.oms.client`, reusing `OmsTransportClient`'s encrypted LAN/BLE/WAN channel without stealing foreground. Local browser state moves from main-thread `SharedPreferences`/multi-MB JSON to Android SQLite + FTS5 (`OmsBrowserDb`) on `Dispatchers.IO`. Multi-tab verification and Companion QA are unified under the SuJian design language with per-task concurrency, `CSS.highlights` cell highlighting, and SSE streaming.

**Tech Stack:** Android SDK 34 (`minSdk = 30`), Kotlin 1.9.23, Jetpack Compose Material 3, Android SQLite + FTS5, OkHttp 4.12, JUnit 4 + Robolectric 4.14 (`browser_for_ai` + `one_more_step/android-app`); Bun + TypeScript (`one_more_step/mac-host`).

**Spec:** [`docs/plans/2026-11-29-oms-browser-v1-design.md`](../../plans/2026-11-29-oms-browser-v1-design.md)

## Global Constraints

- Minimum Android API is 30 (`minSdk = 30`, `compileSdk = 34`, JVM 17); zero new third-party Gradle dependencies for SQLite/FTS5 or SSE parsing.
- Same-signature permission `com.oms.permission.BROWSER_AGENT_IPC` must protect both inbound (`BrowserAgentService`) and outbound (`OmsHostBridgeService`) cross-app Messenger services.
- `mac.chrome.open_url` and `mac.chrome.enqueue_offline` MUST strictly reject any non-`http`/`https` URL scheme (e.g., `file://`, `javascript:`, `chrome://`, `smb://`).
- `STRICT_PER_HOST` proxy Fail-Closed invariant must remain intact; `ON_DEVICE` companion QA must make zero cloud HTTP requests.
- Offline queued Mac Chrome links MUST NOT auto-pop Chrome windows on reconnect; they queue on `omsd` and emit a macOS notification for explicit user click.
- Every task follows TDD (failing test → verify fail → minimal implementation → verify pass → atomic commit).

---

## File Structure Map

### Repo 1: `/Users/dqrcsc/x_project/one_more_step`
- **Create:** `mac-host/src/daemon/mac-chrome-handoff.ts` — URL validation, online Chrome open (foreground / background tab / fallback browser), 24h idempotent offline pending queue, macOS notification dispatch.
- **Create:** `mac-host/tests/mac-chrome-handoff.test.ts` — Bun unit tests for scheme rejection, idempotency, online foreground/background command selection, and offline queue + open-pending flow.
- **Modify:** `mac-host/src/daemon/oms-daemon.ts` — Register `mac.chrome.open_url`, `mac.chrome.enqueue_offline`, `mac.chrome.pending`, `mac.chrome.open_pending` in phone RPC handler and local IPC handler.
- **Create:** `android-app/app/src/main/java/com/oms/client/transport/OmsHostBridgeService.kt` — Signature-protected Messenger service bridging `com.oms.browser` RPCs (`host.status`, `mac.chrome.open_url`, `mac.chrome.enqueue_offline`, `mac.vault.deposit`, `mac.vault.search_related`) to `OmsTransportClient.callHostRpc`.
- **Modify:** `android-app/app/src/main/AndroidManifest.xml` — Declare `OmsHostBridgeService` with `android:permission="com.oms.permission.BROWSER_AGENT_IPC"`.
- **Create:** `android-app/app/src/test/java/com/oms/client/transport/OmsHostBridgeServiceTest.kt` — Robolectric/JUnit test verifying method allowlist, URL scheme guard, and offline/unavailable error normalization.

### Repo 2: `/Users/dqrcsc/x_project/browser_for_ai`
- **Create:** `app/src/main/java/com/oms/browser/data/OmsBrowserDb.kt` — SQLite + FTS5 database (`oms_browser_v1.db`) for bookmarks, history, ambient queue, saved snapshots, mac handoff queue, translation cache, and `memory_fts` full-text index + one-shot migration helper.
- **Create:** `app/src/test/java/com/oms/browser/OmsBrowserDbTest.kt` — Robolectric tests for CRUD, FTS5 search, mac handoff queue lifecycle, and legacy migration.
- **Create:** `app/src/main/java/com/oms/browser/ipc/OmsHostBridgeClient.kt` — Same-signature Messenger client binding `com.oms.client/.transport.OmsHostBridgeService` with timeout & graceful degradation.
- **Create:** `app/src/main/java/com/oms/browser/ipc/MacChromeHandoffManager.kt` — Orchestrates immediate send vs. SQLite offline enqueue + automatic flush on bridge availability.
- **Create:** `app/src/test/java/com/oms/browser/MacChromeHandoffTest.kt` — Robolectric tests for scheme validation, online send, offline queue persistence, and reconnect flush.
- **Modify:** `core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt` — Throttle `MutationObserver` cosmetic clean (150ms); switch `buildHighlightTableCellScript` from `window.getSelection()` to `CSS.highlights` + pulsing cell outline.
- **Modify:** `core/page-engine/src/test/kotlin/com/oms/browser/page/PageEngineTest.kt` — Assertions for `MutationObserver` throttle and `CSS.highlights` table highlight script.
- **Modify:** `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt` — Add `doUpdateVisitedHistory` SPA `url`+`documentId` sync; restore persisted desktop/real sanitized UA on WebView creation; add `wakeTabForCapture(tab)`.
- **Modify:** `app/src/main/java/com/oms/browser/tabs/MobileTabComparison.kt` — Per-task concurrency map, history task list, cold-restored tab wake-up, single-page incremental login resume, and Markdown/Vault export formatter.
- **Modify:** `app/src/main/java/com/oms/browser/ui/TabComparisonSheet.kt` — SuJian design system overhaul, semantic judgment badges, mixed open-tabs + pasted-URL source selector, per-page wake/login resume buttons, Markdown copy & Vault deposit actions.
- **Create:** `app/src/main/java/com/oms/browser/ui/MarkdownAndCitationsView.kt` — Lightweight Compose Markdown renderer + clickable `[#b003]` citation pills.
- **Create:** `app/src/main/java/com/oms/browser/ui/CompanionChatPanel.kt` — Extracted streaming multi-turn Companion QA panel with strict `ON_DEVICE` vs `CLOUD_PROVIDER` isolation and citation jump-back.
- **Modify:** `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt` — Add `streamCompanionChatBlocking(...)` SSE streaming for Gemini (`:streamGenerateContent?alt=sse`) and OpenAI (`stream: true`), plus `buildOnDeviceAnswer(...)` deterministic local fallback.
- **Modify:** `app/src/main/java/com/oms/browser/vault/AmbientVaultManager.kt` — Back storage with `OmsBrowserDb` on `Dispatchers.IO` instead of main-thread JSON rewrites.
- **Modify:** `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt` — Wire `OmsBrowserDb`, `OmsHostBridgeClient`, `MacChromeHandoffManager`, and one-shot migration.
- **Modify:** `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt` & `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt` — Replace raw desktop grant `TextButton` with SuJian pill card; add `✦` progress/grant badge; add "发送到 Mac Chrome" actions in Quick Menu, Long-Press Link Sheet, and Tab Grid; unify Companion tabs (remove legacy `stats.gov.cn` dual-page form); fix unused `palette` warning.
- **Create:** `app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt` — Unit tests for SSE chunk parsing, `ON_DEVICE` zero-cloud isolation, multi-task concurrency, and Markdown export.

---

### Task 1: Mac Chrome Handoff Controller & `omsd` RPC (`one_more_step/mac-host`)

**Files:**
- Create: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/daemon/mac-chrome-handoff.ts`
- Modify: `/Users/dqrcsc/x_project/one_more_step/mac-host/src/daemon/oms-daemon.ts`
- Test: `/Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts`

**Interfaces:**
- Consumes: `execFileSync` / injected command runner, `omsd` notification callback `(title: string, body: string) => void`, state directory path.
- Produces:
  - `MacChromeHandoffController` class with:
    - `openUrl(params: ChromeOpenUrlParams): ChromeOpenUrlResult`
    - `enqueueOffline(params: ChromeOpenUrlParams): ChromeEnqueueResult`
    - `listPending(): PendingChromeLink[]`
    - `openPending(requestId?: string): ChromeOpenPendingResult`
    - `dismissPending(requestId: string): boolean`
  - Phone-to-Mac RPC methods in `oms-daemon.ts`: `"mac.chrome.open_url"`, `"mac.chrome.enqueue_offline"`, `"mac.chrome.pending"`, `"mac.chrome.open_pending"`.

- [ ] **Step 1: Write the failing Bun unit tests**

Create `/Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts`:

```ts
import { describe, expect, test } from "bun:test";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { MacChromeHandoffController } from "../src/daemon/mac-chrome-handoff";

describe("MacChromeHandoffController", () => {
  test("rejects non-http(s) URLs", () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "oms-chrome-"));
    const calls: Array<{ cmd: string; args: string[] }> = [];
    const ctrl = new MacChromeHandoffController({
      stateDir: dir,
      runCommand: (cmd, args) => { calls.push({ cmd, args }); return { ok: true, stdout: "" }; },
      notify: () => {},
    });

    for (const bad of ["file:///etc/passwd", "javascript:alert(1)", "chrome://settings", "ftp://example.com"]) {
      const res = ctrl.openUrl({ requestId: `bad-${bad}`, url: bad, title: "bad", openInBackground: false });
      expect(res.ok).toBe(false);
      expect(res.code).toBe("INVALID_URL_SCHEME");
    }
    expect(calls.length).toBe(0);
  });

  test("opens foreground and background tabs in Google Chrome and deduplicates requestId", () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "oms-chrome-"));
    const calls: Array<{ cmd: string; args: string[] }> = [];
    const ctrl = new MacChromeHandoffController({
      stateDir: dir,
      runCommand: (cmd, args) => { calls.push({ cmd, args }); return { ok: true, stdout: "true" }; },
      notify: () => {},
    });

    const fg = ctrl.openUrl({ requestId: "req-1", url: "https://arxiv.org/abs/2501.00001", title: "Paper", openInBackground: false });
    expect(fg.ok).toBe(true);
    expect(fg.status).toBe("OPENED_IN_CHROME");
    expect(calls[0]).toEqual({ cmd: "/usr/bin/open", args: ["-a", "Google Chrome", "https://arxiv.org/abs/2501.00001"] });

    // Idempotent replay does not open twice
    const replay = ctrl.openUrl({ requestId: "req-1", url: "https://arxiv.org/abs/2501.00001", title: "Paper", openInBackground: false });
    expect(replay.ok).toBe(true);
    expect(replay.status).toBe("ALREADY_HANDLED");
    expect(calls.length).toBe(1);

    // Background mode passes -g flag or AppleScript background tab
    const bg = ctrl.openUrl({ requestId: "req-2", url: "https://github.com/dqrcsc/oms-browser", title: "Repo", openInBackground: true });
    expect(bg.ok).toBe(true);
    expect(bg.status).toBe("OPENED_IN_CHROME_BACKGROUND");
  });

  test("queues offline links without auto-opening and notifies user", () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "oms-chrome-"));
    const calls: Array<{ cmd: string; args: string[] }> = [];
    const notices: Array<{ title: string; body: string }> = [];
    const ctrl = new MacChromeHandoffController({
      stateDir: dir,
      runCommand: (cmd, args) => { calls.push({ cmd, args }); return { ok: true, stdout: "" }; },
      notify: (title, body) => notices.push({ title, body }),
    });

    const enq = ctrl.enqueueOffline({
      requestId: "off-1",
      url: "https://docs.example.com/v2",
      title: "Docs v2",
      openInBackground: false,
    });
    expect(enq.ok).toBe(true);
    expect(enq.status).toBe("QUEUED_FOR_USER");
    expect(calls.length).toBe(0);
    expect(notices.length).toBe(1);
    expect(ctrl.listPending().length).toBe(1);

    const opened = ctrl.openPending("off-1");
    expect(opened.ok).toBe(true);
    expect(opened.openedCount).toBe(1);
    expect(ctrl.listPending().length).toBe(0);
    expect(calls.length).toBe(1);
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `bun test /Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts`
Expected: FAIL with module `../src/daemon/mac-chrome-handoff` not found.

- [ ] **Step 3: Implement `MacChromeHandoffController` and wire into `oms-daemon.ts`**

Create `/Users/dqrcsc/x_project/one_more_step/mac-host/src/daemon/mac-chrome-handoff.ts`:

```ts
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

export interface ChromeOpenUrlParams {
  requestId: string;
  url: string;
  title?: string;
  openInBackground?: boolean;
  createdAtMs?: number;
}

export interface PendingChromeLink {
  requestId: string;
  url: string;
  title: string;
  openInBackground: boolean;
  createdAtMs: number;
  receivedAtMs: number;
}

export interface ChromeOpenUrlResult {
  ok: boolean;
  status?: "OPENED_IN_CHROME" | "OPENED_IN_CHROME_BACKGROUND" | "OPENED_FALLBACK_BROWSER" | "ALREADY_HANDLED";
  code?: string;
  message?: string;
  fallbackBrowser?: boolean;
}

export interface ChromeEnqueueResult {
  ok: boolean;
  status?: "QUEUED_FOR_USER" | "ALREADY_HANDLED";
  code?: string;
  pendingCount?: number;
}

export interface ChromeOpenPendingResult {
  ok: boolean;
  openedCount: number;
  remainingCount: number;
}

type CommandRunner = (cmd: string, args: string[]) => { ok: boolean; stdout: string; stderr?: string };

interface PersistedChromeHandoffState {
  handledIds: Record<string, number>;
  pending: PendingChromeLink[];
}

const DEDUP_TTL_MS = 24 * 60 * 60 * 1000;

function defaultRunCommand(cmd: string, args: string[]): { ok: boolean; stdout: string; stderr?: string } {
  const res = spawnSync(cmd, args, { encoding: "utf8", timeout: 5000 });
  return {
    ok: res.status === 0 && !res.error,
    stdout: String(res.stdout || "").trim(),
    stderr: String(res.stderr || res.error?.message || "").trim(),
  };
}

export function validateHttpUrl(rawUrl: string): string | null {
  const trimmed = String(rawUrl || "").trim();
  if (!trimmed || trimmed.length > 4096) return null;
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") return null;
    if (!parsed.hostname) return null;
    return parsed.toString();
  } catch {
    return null;
  }
}

export class MacChromeHandoffController {
  private readonly storePath: string;
  private readonly runCommand: CommandRunner;
  private readonly notify: (title: string, body: string) => void;
  private readonly nowMs: () => number;
  private state: PersistedChromeHandoffState;

  constructor(opts: {
    stateDir: string;
    runCommand?: CommandRunner;
    notify: (title: string, body: string) => void;
    nowMs?: () => number;
  }) {
    this.storePath = path.join(opts.stateDir, "chrome-handoff-queue.json");
    this.runCommand = opts.runCommand || defaultRunCommand;
    this.notify = opts.notify;
    this.nowMs = opts.nowMs || (() => Date.now());
    this.state = this.loadState();
  }

  openUrl(params: ChromeOpenUrlParams): ChromeOpenUrlResult {
    const url = validateHttpUrl(params.url);
    if (!url) {
      return { ok: false, code: "INVALID_URL_SCHEME", message: "仅允许打开 http:// 或 https:// 链接" };
    }
    const reqId = String(params.requestId || "").trim() || `req_${this.nowMs()}`;
    this.pruneExpired();
    if (this.state.handledIds[reqId]) {
      return { ok: true, status: "ALREADY_HANDLED" };
    }

    const opened = this.launchInChrome(url, Boolean(params.openInBackground));
    if (!opened.ok) {
      return { ok: false, code: "LAUNCH_FAILED", message: opened.message || "无法在 Mac 浏览器打开链接" };
    }
    this.state.handledIds[reqId] = this.nowMs();
    this.saveState();
    return {
      ok: true,
      status: opened.status,
      fallbackBrowser: opened.fallbackBrowser,
    };
  }

  enqueueOffline(params: ChromeOpenUrlParams): ChromeEnqueueResult {
    const url = validateHttpUrl(params.url);
    if (!url) {
      return { ok: false, code: "INVALID_URL_SCHEME" };
    }
    const reqId = String(params.requestId || "").trim() || `off_${this.nowMs()}`;
    this.pruneExpired();
    if (this.state.handledIds[reqId] || this.state.pending.some((p) => p.requestId === reqId)) {
      return { ok: true, status: "ALREADY_HANDLED", pendingCount: this.state.pending.length };
    }
    const item: PendingChromeLink = {
      requestId: reqId,
      url,
      title: String(params.title || url).trim().slice(0, 140),
      openInBackground: Boolean(params.openInBackground),
      createdAtMs: Number(params.createdAtMs) || this.nowMs(),
      receivedAtMs: this.nowMs(),
    };
    this.state.pending.unshift(item);
    if (this.state.pending.length > 50) this.state.pending.length = 50;
    this.saveState();
    this.notify(
      "青简浏览器 · 待打开链接",
      `${item.title}（共 ${this.state.pending.length} 条待在 Chrome 打开）`
    );
    return { ok: true, status: "QUEUED_FOR_USER", pendingCount: this.state.pending.length };
  }

  listPending(): PendingChromeLink[] {
    this.pruneExpired();
    return [...this.state.pending];
  }

  openPending(requestId?: string): ChromeOpenPendingResult {
    this.pruneExpired();
    const targets = requestId
      ? this.state.pending.filter((item) => item.requestId === requestId)
      : [...this.state.pending];
    let openedCount = 0;
    const openedIds = new Set<string>();
    for (const item of targets) {
      const res = this.launchInChrome(item.url, item.openInBackground);
      if (res.ok) {
        openedCount++;
        openedIds.add(item.requestId);
        this.state.handledIds[item.requestId] = this.nowMs();
      }
    }
    if (openedIds.size > 0) {
      this.state.pending = this.state.pending.filter((item) => !openedIds.has(item.requestId));
      this.saveState();
    }
    return { ok: openedCount > 0 || targets.length === 0, openedCount, remainingCount: this.state.pending.length };
  }

  dismissPending(requestId: string): boolean {
    const before = this.state.pending.length;
    this.state.pending = this.state.pending.filter((item) => item.requestId !== requestId);
    if (this.state.pending.length !== before) {
      this.state.handledIds[requestId] = this.nowMs();
      this.saveState();
      return true;
    }
    return false;
  }

  private launchInChrome(url: string, background: boolean): {
    ok: boolean;
    status?: "OPENED_IN_CHROME" | "OPENED_IN_CHROME_BACKGROUND" | "OPENED_FALLBACK_BROWSER";
    fallbackBrowser?: boolean;
    message?: string;
  } {
    if (background) {
      const bgOpen = this.runCommand("/usr/bin/open", ["-g", "-a", "Google Chrome", url]);
      if (bgOpen.ok) {
        return { ok: true, status: "OPENED_IN_CHROME_BACKGROUND", fallbackBrowser: false };
      }
    } else {
      const fgOpen = this.runCommand("/usr/bin/open", ["-a", "Google Chrome", url]);
      if (fgOpen.ok) {
        return { ok: true, status: "OPENED_IN_CHROME", fallbackBrowser: false };
      }
    }
    const fallbackArgs = background ? ["-g", url] : [url];
    const fallback = this.runCommand("/usr/bin/open", fallbackArgs);
    if (fallback.ok) {
      return { ok: true, status: "OPENED_FALLBACK_BROWSER", fallbackBrowser: true };
    }
    return { ok: false, message: fallback.stderr || "open command failed" };
  }

  private pruneExpired(): void {
    const cutoff = this.nowMs() - DEDUP_TTL_MS;
    let changed = false;
    for (const [id, ts] of Object.entries(this.state.handledIds)) {
      if (ts < cutoff) {
        delete this.state.handledIds[id];
        changed = true;
      }
    }
    const nextPending = this.state.pending.filter((item) => item.receivedAtMs >= cutoff);
    if (nextPending.length !== this.state.pending.length) {
      this.state.pending = nextPending;
      changed = true;
    }
    if (changed) this.saveState();
  }

  private loadState(): PersistedChromeHandoffState {
    try {
      if (fs.existsSync(this.storePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.storePath, "utf8"));
        return {
          handledIds: parsed.handledIds && typeof parsed.handledIds === "object" ? parsed.handledIds : {},
          pending: Array.isArray(parsed.pending) ? parsed.pending : [],
        };
      }
    } catch {
      // ignore corrupted file
    }
    return { handledIds: {}, pending: [] };
  }

  private saveState(): void {
    fs.mkdirSync(path.dirname(this.storePath), { recursive: true });
    const tmp = `${this.storePath}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(this.state, null, 2), "utf8");
    fs.renameSync(tmp, this.storePath);
  }
}
```

Wire `chromeHandoff = new MacChromeHandoffController(...)` in `/Users/dqrcsc/x_project/one_more_step/mac-host/src/daemon/oms-daemon.ts` and add phone RPC cases `"mac.chrome.open_url"`, `"mac.chrome.enqueue_offline"`, `"mac.chrome.pending"`, `"mac.chrome.open_pending"`.

- [ ] **Step 4: Run tests to verify pass**

Run: `bun test /Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts`
Expected: PASS (3 tests passing).

- [ ] **Step 5: Commit in `one_more_step`**

```bash
git -C /Users/dqrcsc/x_project/one_more_step add mac-host/src/daemon/mac-chrome-handoff.ts mac-host/src/daemon/oms-daemon.ts mac-host/tests/mac-chrome-handoff.test.ts
git -C /Users/dqrcsc/x_project/one_more_step commit -m "feat(mac-host): add Mac Chrome link handoff controller and offline notification queue"
```

---

### Task 2: Same-Signature `OmsHostBridgeService` (`one_more_step/android-app`)

**Files:**
- Create: `/Users/dqrcsc/x_project/one_more_step/android-app/app/src/main/java/com/oms/client/transport/OmsHostBridgeService.kt`
- Modify: `/Users/dqrcsc/x_project/one_more_step/android-app/app/src/main/AndroidManifest.xml`
- Test: `/Users/dqrcsc/x_project/one_more_step/android-app/app/src/test/java/com/oms/client/transport/OmsHostBridgeServiceTest.kt`

**Interfaces:**
- Consumes: `OmsApplication.instance?.transportClient?.callHostRpc(method, params, timeoutMs)` and `transportClient.activeTierFlow.value`.
- Produces:
  - Exported service `com.oms.client.transport.OmsHostBridgeService` protected by `android:permission="com.oms.permission.BROWSER_AGENT_IPC"`, action `com.oms.client.action.BIND_HOST_BRIDGE`.
  - Messenger protocol: `MSG_HOST_RPC = 301`, `MSG_HOST_REPLY = 400`, Bundle key `"payload"` containing JSON `{ "method": "...", "params": { ... } }`.
  - Allowed methods: `host.status`, `mac.chrome.open_url`, `mac.chrome.enqueue_offline`, `mac.vault.deposit`, `mac.vault.search_related`, `mac.inbox.push_file`.

- [ ] **Step 1: Write the failing unit test**

Create `/Users/dqrcsc/x_project/one_more_step/android-app/app/src/test/java/com/oms/client/transport/OmsHostBridgeServiceTest.kt`:

```kotlin
package com.oms.client.transport

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmsHostBridgeServiceTest {
    @Test
    fun rejectsDisallowedMethodAndInvalidChromeScheme() = runBlocking {
        val denied = OmsHostBridgeRouter.dispatch(
            rawPayload = JSONObject().put("method", "mac.control.execute").put("params", JSONObject()).toString(),
            isMacOnline = { true },
            peerName = { "MyMac" },
            callHostRpc = { _, _, _ -> JSONObject().put("ok", true) }
        )
        assertFalse(denied.optBoolean("ok"))
        assertEquals("METHOD_NOT_ALLOWED", denied.optString("code"))

        val badScheme = OmsHostBridgeRouter.dispatch(
            rawPayload = JSONObject()
                .put("method", "mac.chrome.open_url")
                .put("params", JSONObject().put("url", "file:///etc/hosts"))
                .toString(),
            isMacOnline = { true },
            peerName = { "MyMac" },
            callHostRpc = { _, _, _ -> JSONObject().put("ok", true) }
        )
        assertFalse(badScheme.optBoolean("ok"))
        assertEquals("INVALID_URL_SCHEME", badScheme.optString("code"))
    }

    @Test
    fun reportsOfflineGracefullyAndForwardsAllowedChromeRpcWhenOnline() = runBlocking {
        val offline = OmsHostBridgeRouter.dispatch(
            rawPayload = JSONObject()
                .put("method", "mac.chrome.open_url")
                .put("params", JSONObject().put("requestId", "r1").put("url", "https://example.com"))
                .toString(),
            isMacOnline = { false },
            peerName = { "MyMac" },
            callHostRpc = { _, _, _ -> null }
        )
        assertFalse(offline.optBoolean("ok"))
        assertEquals("MAC_OFFLINE", offline.optString("code"))

        val online = OmsHostBridgeRouter.dispatch(
            rawPayload = JSONObject()
                .put("method", "mac.chrome.open_url")
                .put("params", JSONObject().put("requestId", "r1").put("url", "https://example.com"))
                .toString(),
            isMacOnline = { true },
            peerName = { "MyMac" },
            callHostRpc = { method, params, _ ->
                assertEquals("mac.chrome.open_url", method)
                assertEquals("https://example.com", params.optString("url"))
                JSONObject().put("ok", true).put("status", "OPENED_IN_CHROME")
            }
        )
        assertTrue(online.optBoolean("ok"))
        assertEquals("OPENED_IN_CHROME", online.optString("status"))
        assertEquals("MyMac", online.optString("peerName"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd /Users/dqrcsc/x_project/one_more_step/android-app && ./gradlew :app:testDebugUnitTest --tests "com.oms.client.transport.OmsHostBridgeServiceTest"`
Expected: FAIL with unresolved reference `OmsHostBridgeRouter`.

- [ ] **Step 3: Implement `OmsHostBridgeService.kt` and register in `AndroidManifest.xml`**

Implement `OmsHostBridgeRouter` (pure testable dispatcher) and `OmsHostBridgeService : Service()` using `CoroutineScope(SupervisorJob() + Dispatchers.IO)`, verifying caller package is `com.oms.browser` via `packageManager.getPackagesForUid(msg.sendingUid)`. Register service in `one_more_step/android-app/app/src/main/AndroidManifest.xml` with `android:exported="true"` and `android:permission="com.oms.permission.BROWSER_AGENT_IPC"`.

- [ ] **Step 4: Run test to verify pass**

Run: `cd /Users/dqrcsc/x_project/one_more_step/android-app && ./gradlew :app:testDebugUnitTest --tests "com.oms.client.transport.OmsHostBridgeServiceTest"`
Expected: PASS.

- [ ] **Step 5: Commit in `one_more_step`**

```bash
git -C /Users/dqrcsc/x_project/one_more_step add android-app/app/src/main/java/com/oms/client/transport/OmsHostBridgeService.kt android-app/app/src/main/AndroidManifest.xml android-app/app/src/test/java/com/oms/client/transport/OmsHostBridgeServiceTest.kt
git -C /Users/dqrcsc/x_project/one_more_step commit -m "feat(android): add signature-protected OmsHostBridgeService for OmsBrowser"
```

---

### Task 3: Local SQLite + FTS5 Unified Database (`OmsBrowserDb`)

**Files:**
- Create: `app/src/main/java/com/oms/browser/data/OmsBrowserDb.kt`
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt`
- Modify: `app/src/main/java/com/oms/browser/vault/AmbientVaultManager.kt`
- Test: `app/src/test/java/com/oms/browser/OmsBrowserDbTest.kt`

**Interfaces:**
- Consumes: `Context`, existing `BookmarkEntry`, `HistoryEntry`, `VaultCuratedNote`, `PendingVaultReviewItem`.
- Produces:
  - `OmsBrowserDb(context: Context)` (`SQLiteOpenHelper`, db `"oms_browser_v1.db"`, version 1) with tables:
    - `bookmarks(url TEXT PRIMARY KEY, title TEXT, folder TEXT, added_at_ms INTEGER)`
    - `history(url TEXT PRIMARY KEY, title TEXT, visited_at_ms INTEGER)`
    - `ambient_queue(capture_id TEXT PRIMARY KEY, source_kind TEXT, canonical_url TEXT, title TEXT, author TEXT, english_slug TEXT, raw_body_md TEXT, takeaways_json TEXT, triage TEXT, personal_thought TEXT, video_duration_sec INTEGER, video_watched_sec INTEGER, caption_status TEXT, captured_at_ms INTEGER, status TEXT, used_ai_digest INTEGER, delivery_state TEXT, deposited_paths TEXT)`
    - `ambient_dismissed(canonical_url TEXT PRIMARY KEY, dismissed_at_ms INTEGER)`
    - `vault_notes(id TEXT PRIMARY KEY, title TEXT, url TEXT, summary_md TEXT, saved_at_ms INTEGER)`
    - `mac_handoff_queue(request_id TEXT PRIMARY KEY, url TEXT, title TEXT, open_in_background INTEGER, status TEXT, created_at_ms INTEGER, updated_at_ms INTEGER)`
    - `translation_cache(text_hash TEXT PRIMARY KEY, target_lang TEXT, translated_text TEXT, updated_at_ms INTEGER)`
    - `memory_fts USING fts5(doc_id UNINDEXED, doc_type UNINDEXED, url UNINDEXED, title, body)`
  - Methods: `upsertBookmark`, `deleteBookmark`, `listBookmarks`, `recordHistory`, `listHistory`, `upsertAmbientItem`, `deleteAmbientItem`, `listAmbientItems`, `addDismissedAmbientUrl`, `listDismissedAmbientUrls`, `enqueueMacHandoff`, `listPendingMacHandoffs`, `markMacHandoffStatus`, `searchMemoryFts(query: String, limit: Int = 25): List<MemorySearchHit>`, `getTranslationCache(hash, lang)`, `putTranslationCache(hash, lang, translated)`.

- [ ] **Step 1: Write the failing Robolectric test**

Create `app/src/test/java/com/oms/browser/OmsBrowserDbTest.kt`:

```kotlin
package com.oms.browser

import com.oms.browser.data.MacHandoffQueueItem
import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.vault.PendingVaultReviewItem
import com.oms.browser.vault.VaultSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class OmsBrowserDbTest {
    @Test
    fun storesBookmarksHistoryAmbientItemsAndSearchesViaFts5() {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "test_m1_${System.nanoTime()}.db")
        db.upsertBookmark("https://arxiv.org/abs/2501.12345", "KV Cache Compression Survey")
        db.recordHistory("https://github.com/dqrcsc/oms-browser", "OmsBrowser Repository")
        db.upsertAmbientItem(
            PendingVaultReviewItem(
                captureId = "cap_1",
                sourceKind = VaultSourceKind.PAPER,
                canonicalUrl = "https://arxiv.org/abs/2501.12345",
                title = "KV Cache Compression Survey",
                authorOrChannel = "Alice",
                englishSlug = "kv_cache_compression_survey",
                rawBodyMarkdown = "Token pruning reduces KV cache memory by 60 percent.",
                takeaways = listOf("Reduces memory by 60%")
            )
        )
        assertEquals(1, db.listBookmarks().size)
        assertEquals(1, db.listHistory().size)
        assertEquals(1, db.listAmbientItems().size)

        val hits = db.searchMemoryFts("compression")
        assertTrue(hits.any { it.url.contains("2501.12345") })

        db.enqueueMacHandoff(MacHandoffQueueItem("req_1", "https://example.com/a", "Example A", false, "QUEUED", 1000L, 1000L))
        assertEquals(1, db.listPendingMacHandoffs().size)
        db.markMacHandoffStatus("req_1", "DELIVERED")
        assertEquals(0, db.listPendingMacHandoffs().size)
        db.close()
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.OmsBrowserDbTest" --no-daemon`
Expected: FAIL with unresolved `OmsBrowserDb`.

- [ ] **Step 3: Implement `OmsBrowserDb.kt` and migrate `AmbientVaultManager` + `BrowserRuntimeHub` IO off main thread**

Implement `OmsBrowserDb.kt` with WAL mode, prepared statements, FTS5 indexing on upsert (with clean `LIKE` fallback if device SQLite lacks FTS5), and one-shot legacy migration in `BrowserRuntimeHub.loadPersistedState()`. Update `AmbientVaultManager.updateDraftReviewFields()` to debounce/write on `Dispatchers.IO` via `OmsBrowserDb`.

- [ ] **Step 4: Run tests to verify pass**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.OmsBrowserDbTest" --tests "com.oms.browser.SettingsAndAmbientVaultTest" --no-daemon`
Expected: PASS.

- [ ] **Step 5: Commit in `browser_for_ai`**

```bash
git add app/src/main/java/com/oms/browser/data/OmsBrowserDb.kt app/src/main/java/com/oms/browser/OmsBrowserApplication.kt app/src/main/java/com/oms/browser/vault/AmbientVaultManager.kt app/src/test/java/com/oms/browser/OmsBrowserDbTest.kt
git commit -m "feat(storage): add SQLite FTS5 OmsBrowserDb and move ambient/bookmark persistence off main thread"
```

---

### Task 4: Phone → Mac Chrome Handoff Client, Offline Queue & UI Entry Points

**Files:**
- Create: `app/src/main/java/com/oms/browser/ipc/OmsHostBridgeClient.kt`
- Create: `app/src/main/java/com/oms/browser/ipc/MacChromeHandoffManager.kt`
- Modify: `app/src/main/java/com/oms/browser/OmsBrowserApplication.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Test: `app/src/test/java/com/oms/browser/MacChromeHandoffTest.kt`

**Interfaces:**
- Consumes: `OmsBrowserDb`, `OmsHostBridgeService` (`com.oms.client.transport.OmsHostBridgeService`).
- Produces:
  - `OmsHostBridgeClient.call(method: String, params: JSONObject, timeoutMs: Long = 5000L): JSONObject`
  - `MacChromeHandoffManager.sendUrlToMacChrome(url: String, title: String, openInBackground: Boolean): MacHandoffOutcome`
  - `MacChromeHandoffManager.sendBatchToMacChrome(items: List<Pair<String, String>>, openInBackground: Boolean): Int`
  - `MacChromeHandoffManager.flushOfflineQueue(): Int`

- [ ] **Step 1: Write the failing Robolectric test**

Create `app/src/test/java/com/oms/browser/MacChromeHandoffTest.kt`:

```kotlin
package com.oms.browser

import com.oms.browser.data.OmsBrowserDb
import com.oms.browser.ipc.MacChromeHandoffManager
import com.oms.browser.ipc.MacHandoffStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OmsBrowserApplication::class)
class MacChromeHandoffTest {
    @Test
    fun sendsOnlineQueuesOfflineAndFlushesWhenMacReconnects() = runBlocking {
        val db = OmsBrowserDb(RuntimeEnvironment.getApplication(), dbName = "handoff_${System.nanoTime()}.db")
        var macOnline = false
        val methodsCalled = mutableListOf<String>()
        val mgr = MacChromeHandoffManager(
            db = db,
            bridgeCall = { method, _ ->
                methodsCalled.add(method)
                if (!macOnline) JSONObject().put("ok", false).put("code", "MAC_OFFLINE")
                else if (method == "mac.chrome.enqueue_offline") JSONObject().put("ok", true).put("status", "QUEUED_FOR_USER")
                else JSONObject().put("ok", true).put("status", "OPENED_IN_CHROME").put("peerName", "StudioMac")
            }
        )

        val invalid = mgr.sendUrlToMacChrome("javascript:alert(1)", "bad", false)
        assertEquals(MacHandoffStatus.REJECTED_INVALID_URL, invalid.status)

        val queued = mgr.sendUrlToMacChrome("https://arxiv.org/abs/2501.00001", "Paper", false)
        assertEquals(MacHandoffStatus.QUEUED_OFFLINE, queued.status)
        assertEquals(1, db.listPendingMacHandoffs().size)

        macOnline = true
        val flushed = mgr.flushOfflineQueue()
        assertEquals(1, flushed)
        assertEquals(0, db.listPendingMacHandoffs().size)
        assertEquals("mac.chrome.enqueue_offline", methodsCalled.last())

        val direct = mgr.sendUrlToMacChrome("https://github.com/dqrcsc/oms-browser", "Repo", true)
        assertEquals(MacHandoffStatus.OPENED_ON_MAC, direct.status)
        db.close()
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.MacChromeHandoffTest" --no-daemon`
Expected: FAIL with unresolved `MacChromeHandoffManager`.

- [ ] **Step 3: Implement `OmsHostBridgeClient`, `MacChromeHandoffManager`, and wire UI buttons**

Add `OmsHostBridgeClient` binding `com.oms.client/.transport.OmsHostBridgeService` (`MSG_HOST_RPC = 301`), `MacChromeHandoffManager` (persisting offline queue in `OmsBrowserDb` and flushing via `mac.chrome.enqueue_offline` on app resume/reconnect), and wire UI entries:
- `QuickMenuAndThemeSheet`: primary row "发送到 Mac Chrome" + toggle pill "置前 / 后台标签";
- `OmsBrowserScreen` long-press link context sheet: "发给 Mac Chrome 打开";
- `DualPlaneTabGridSheet`: per-tab Mac Chrome handoff icon & "全部当前页发 Mac Chrome" option.

- [ ] **Step 4: Run test to verify pass**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.MacChromeHandoffTest" --no-daemon`
Expected: PASS.

- [ ] **Step 5: Commit in `browser_for_ai`**

```bash
git add app/src/main/java/com/oms/browser/ipc/OmsHostBridgeClient.kt app/src/main/java/com/oms/browser/ipc/MacChromeHandoffManager.kt app/src/main/java/com/oms/browser/OmsBrowserApplication.kt app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt app/src/test/java/com/oms/browser/MacChromeHandoffTest.kt
git commit -m "feat(handoff): add Phone-to-Mac Chrome sync open with offline queue and UI triggers"
```

---

### Task 5: Page-Engine & WebView Stability Fixes (`CSS.highlights`, Throttle, SPA `documentId`, UA)

**Files:**
- Modify: `core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt`
- Modify: `core/page-engine/src/test/kotlin/com/oms/browser/page/PageEngineTest.kt`
- Modify: `app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`

**Interfaces:**
- Produces:
  - `BrowserDocumentScripts.buildHighlightTableCellScript`: highlights cell via `CSS.highlights` + 3s temporary outline (`data-oms-cell-hl="1"`), never mutating `window.getSelection()`.
  - `BrowserDocumentScripts.buildDocumentStartBootstrapScript`: throttles `MutationObserver` cosmetic clean with 150ms timer.
  - `BrowserTabPool.applyUserAgentMode(tab: BrowserTabItem)` using real sanitized system UA for mobile mode and modern desktop UA for desktop mode.
  - `BrowserTabPool.wakeTabForCapture(tab: BrowserTabItem): Boolean` instantiating & loading cold-restored tabs on demand.

- [ ] **Step 1: Add failing assertions in `PageEngineTest.kt`**

Add test asserting `buildDocumentStartBootstrapScript()` contains debounced/throttled `cleanTimer` (`150`) and `buildHighlightTableCellScript("{}")` uses `CSS.highlights` and does NOT call `window.getSelection()` / `addRange`.

- [ ] **Step 2: Run test to verify it fails**

Run: `./scripts/run-gradle.sh :core:page-engine:test --no-daemon`
Expected: FAIL because current script uses `window.getSelection()` and unthrottled `MutationObserver`.

- [ ] **Step 3: Implement fixes in `BrowserDocumentScripts.kt`, `BrowserTabPoolAndWebView.kt`, and `BrowserSheetsAndDrawers.kt`**

Update `BrowserDocumentScripts.kt`; add `doUpdateVisitedHistory` in `BrowserTabPoolAndWebView.kt` to refresh `tab.url` and `tab.documentId` on SPA `history.pushState` (without resetting on pure `#hash` fragment change); persist/apply desktop vs real sanitized mobile UA via `applyUserAgentMode`; add `wakeTabForCapture(tab)`.

- [ ] **Step 4: Run tests to verify pass**

Run: `./scripts/run-gradle.sh :core:page-engine:test :app:testDebugUnitTest --no-daemon`
Expected: PASS.

- [ ] **Step 5: Commit in `browser_for_ai`**

```bash
git add core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt core/page-engine/src/test/kotlin/com/oms/browser/page/PageEngineTest.kt app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt
git commit -m "fix(page-engine): throttle cosmetic observer, use CSS.highlights for cells, and sync SPA documentId"
```

---

### Task 6: Unified SuJian Multi-Tab Verification Workbench & Concurrent Task Engine

**Files:**
- Modify: `app/src/main/java/com/oms/browser/tabs/MobileTabComparison.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/TabComparisonSheet.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Test: `app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt`

**Interfaces:**
- Produces:
  - `MobileTabComparison`:
    - `activeTaskIds: Set<String>` (replaces global `busy` lock; `isTaskBusy(id)` and `busy` derived for active displayed task)
    - `historyTasks: List<TaskRecord>`
    - `resumeSinglePage(taskId: String, pageId: String, cloud: AiEndpointConfig?)`
    - `exportTaskAsMarkdown(record: TaskRecord): String`
    - `progressSummary: String?` (e.g., `"1/2"` for bottom `✦` badge)

- [ ] **Step 1: Write failing unit tests for per-task concurrency, single-page resume, and Markdown export**

Create `app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt` testing `MobileTabComparison.exportTaskAsMarkdown` (renders Markdown comparison table with judgment labels and source URLs) and per-task non-blocking tracking.

- [ ] **Step 2: Run test to verify it fails**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.StreamingAndComparisonM1Test" --no-daemon`
Expected: FAIL.

- [ ] **Step 3: Refactor `MobileTabComparison.kt` and rebuild `TabComparisonSheet.kt` + `OmsBrowserScreen.kt` with SuJian UI**

- Replace single `activeJob` / `activeSignal` / `busy` with `ConcurrentHashMap<String, Job>` & `ConcurrentHashMap<String, CancellationSignal>` so phone & desktop tasks never block each other.
- Support waking cold-restored tabs (`pool.wakeTabForCapture`) and single-page login resume (`resumeSinglePage`) without discarding already-adopted snapshots.
- Redesign `TabComparisonSheet.kt` with `BrowserSurfaceCard`, semantic status pills (`一致` green / `冲突` red / `条件不同` amber / `待核实` gray), history switcher chips, "去打开 / 去登录" buttons on missing pages, and "复制 Markdown" + "存入 Vault" actions on completed results.
- Replace raw `TextButton("桌面查证 · 管理授权")` in `OmsBrowserScreen.kt` with a SuJian floating card capsule; show active comparison progress/grant dot on bottom `✦`; remove legacy `stats.gov.cn` dual-page tab from `QingJianCompanionSheet` and unify under the 4-tab layout (`待审` / `伴读对话` / `多标签查证` / `记忆与已存`).

- [ ] **Step 4: Run full test suite to verify pass**

Run: `./scripts/run-gradle.sh :core:agent-protocol:test :app:testDebugUnitTest --no-daemon`
Expected: PASS.

- [ ] **Step 5: Commit in `browser_for_ai`**

```bash
git add app/src/main/java/com/oms/browser/tabs/MobileTabComparison.kt app/src/main/java/com/oms/browser/ui/TabComparisonSheet.kt app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt
git commit -m "feat(verify): unify SuJian multi-tab comparison workbench with per-task concurrency and Markdown export"
```

---

### Task 7: Streaming Multi-Turn Companion Chat, Markdown/Citations View & M1 Release Gate (`v0.6.0`)

**Files:**
- Modify: `app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt`
- Create: `app/src/main/java/com/oms/browser/ui/MarkdownAndCitationsView.kt`
- Create: `app/src/main/java/com/oms/browser/ui/CompanionChatPanel.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt`
- Modify: `app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt` (fix unused `palette` warning at line 2019)
- Modify: `app/build.gradle.kts` (bump `versionCode = 7`, `versionName = "0.6.0"`)
- Test: `app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt`

**Interfaces:**
- Produces:
  - `CompanionChatMessage(role: String, content: String, citations: List<InlineBlockCitation>)`
  - `BrowserAiClient.streamCompanionChatBlocking(snapshot: LReadSnapshot, history: List<CompanionChatMessage>, question: String, target: ProcessingTarget, onDelta: (String) -> Unit, signal: CancellationSignal? = null): String`
  - `BrowserAiClient.parseSseGeminiDelta(dataLine: String): String`
  - `BrowserAiClient.parseSseOpenAiDelta(dataLine: String): String`
  - `MarkdownAndCitationsView(markdown: String, onClickBlockAnchor: (String) -> Unit)`

- [ ] **Step 1: Add failing SSE parser & `ON_DEVICE` isolation tests to `StreamingAndComparisonM1Test.kt`**

Test `parseSseGeminiDelta` skips `thought: true` parts and returns text delta; `parseSseOpenAiDelta` parses both Chat Completions (`choices[0].delta.content`) and Responses API (`response.output_text.delta`); `streamCompanionChatBlocking` with `ProcessingTarget.ON_DEVICE` produces local keyword-matched anchored excerpt with zero HTTP calls even when a live cloud key is configured.

- [ ] **Step 2: Run test to verify it fails**

Run: `./scripts/run-gradle.sh :app:testDebugUnitTest --tests "com.oms.browser.StreamingAndComparisonM1Test" --no-daemon`
Expected: FAIL.

- [ ] **Step 3: Implement streaming SSE client, `MarkdownAndCitationsView`, and `CompanionChatPanel`**

- Implement SSE streaming in `BrowserAiClient.kt` for Gemini (`:streamGenerateContent?alt=sse`) and OpenAI (`stream: true`), respecting `CancellationSignal` and strict `ON_DEVICE` local-only keyword search/excerpt fallback.
- Build `MarkdownAndCitationsView.kt` rendering headings, bold, bullet lists, fenced code blocks, and parsing `[#b003]` tokens into clickable SuJian citation pills that call `pool.highlightQuoteInTab` / scroll to block anchor and dismiss the sheet.
- Build `CompanionChatPanel.kt` maintaining per-tab multi-turn conversation history, streaming live tokens, showing target indicator ("仅本机检索" vs "云端模型 · host"), and supporting 1-tap Vault save.
- Remove unused `val palette` in `OmsBrowserScreen.kt:2019` and bump `v0.6.0` (`versionCode = 7`).

- [ ] **Step 4: Run full dual-repo M1 verification gate**

Run:
```bash
./scripts/run-gradle.sh :core:page-engine:test :core:agent-protocol:test :core:browser-proxy:test :app:testDebugUnitTest :app:assembleDebug --no-daemon
bun test /Users/dqrcsc/x_project/one_more_step/mac-host/tests/mac-chrome-handoff.test.ts
cd /Users/dqrcsc/x_project/one_more_step/android-app && ./gradlew :app:testDebugUnitTest --no-daemon
```
Expected: All unit tests PASS, `assembleDebug` SUCCEEDS, zero new compiler warnings.

- [ ] **Step 5: Commit M1 completion**

```bash
git add app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt app/src/main/java/com/oms/browser/ui/MarkdownAndCitationsView.kt app/src/main/java/com/oms/browser/ui/CompanionChatPanel.kt app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt app/build.gradle.kts app/src/test/java/com/oms/browser/StreamingAndComparisonM1Test.kt
git commit -m "feat(companion): add streaming multi-turn chat, Markdown citations, and complete M1 (v0.6.0)"
```

---

## Upcoming Milestone Plans (Created sequentially after M1 & M2 gates)

- **Milestone M2 (`v0.8.0`)**: `docs/superpowers/plans/2026-11-29-v1-m2-inpage-ai-pdf-vault-memory.md` — Immersive block-level bilingual translation (`translation_cache`), offline `PDF.js` reader + `L-Read` extraction, long-press multimodal image analysis, active-engagement ambient capture + YouTube SPA / Bilibili captions, silent IPC Vault deposition with real path receipts (`mac.vault.deposit`), and FTS5 Browser Memory + Vault related-notes lookup (`mac.vault.search_related`).
- **Milestone M3 (`v1.0.0`)**: `docs/superpowers/plans/2026-11-29-v1-m3-l2-l3-agent-and-1.0-browser.md` — Real WebView L2/L3 execution (`observePage 106` with Shadow DOM / iframe / SoM + `actOnPage 107` real DOM actions + L3 pre-fill confirm bar + `BrowserSnapshotProvider` auth hardening), desktop MCP tool suite (`phone_browser_explore`, `phone_browser_handoff`, `phone_browser_download_to_mac`), Snapshot Revisit Diff, and 1.0 daily browser completeness (Incognito tabs, Download Manager + Push to Mac, customizable quick sites, bookmark search/edit, undo close tab, swipe tab switch, per-site data clear).
