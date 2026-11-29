# 青简浏览器 OmsBrowser v1.0.0 双仓大版本设计方案

**日期**：2026-11-29  
**基线版本**：`OmsBrowser` (`browser_for_ai` @ `b36d9a4`, `v0.5.1` + PR #1) · `OneMoreStep` (`one_more_step` @ `c9e2f0b`, `v3.7.1+`)  
**目标版本**：`v1.0.0`（分 **M1 `v0.6.0` → M2 `v0.8.0` → M3 `v1.0.0`** 三个可独立构建、单测、OTA 发版的里程碑连续冲刺）  
**协同范围**：双仓同步演进（`~/x_project/browser_for_ai` + `~/x_project/one_more_step`）

---

## 1. 版本愿景与总体架构

青简浏览器（`com.oms.browser`）的独特定位是**「日常主力手机浏览器（Human Plane）× 青简双脑原生 Web 器官（Agent Plane）」**。`v0.5.1` 与 PR #1 已打牢按站免 VPN 代理、去广告防劫持、语音直搜、无感沉淀与 L1 多标签查证闭环；`v1.0.0` 将完成从“只读查证原型”到“完整 AI 原生双脑主力浏览器”的代际跨越。

### 1.1 双仓通信底座：同签名双向宿主桥 + 本地 SQLite FTS5

```text
OmsBrowser (com.oms.browser)
  ├── Local SQLite + FTS5 (OmsBrowserDb)
  │     bookmarks / history / ambient_queue / saved_snapshots /
  │     comparison_tasks / mac_handoff_queue / translation_cache / memory_fts
  │
  ├── [Inbound IPC]  BrowserAgentService (com.oms.permission.BROWSER_AGENT_IPC)
  │     101..109 (L1/L2/L3 读页、观察、执行、配置同步)
  │     110..113 (多标签查证 & 授权控制面)
  │     BrowserSnapshotProvider (统一任务与授权边界校验的零拷贝文件流)
  │
  └── [Outbound IPC] OmsHostBridgeClient ──(同签名 Messenger)──▶
        com.oms.client/.transport.OmsHostBridgeService
          └── OmsTransportClient (LAN_WS / BLE / WAN_WEBRTC 加密隧道) ──▶
                Mac omsd (mac-host)
                  ├── mac.chrome.open_url       (Mac Chrome 置前/后台同步打开 + 离线待开通知队列)
                  ├── mac.vault.deposit         (静默无闪入库 Vault + 落盘路径回执)
                  ├── mac.vault.search_related  (个人知识库相关笔记/想法检索)
                  ├── mac.inbox.push_file       (手机受控下载文件直推 Mac Inbox)
                  └── MCP Tools: phone_browser_verify / phone_browser_explore /
                                 phone_browser_handoff / phone_browser_download_to_mac
```

**关键架构边界**：
- **零抢前台**：浏览器主动发往 Mac 的所有操作（推 Chrome 链接、静默入库 Vault、查相关笔记、推下载文件）均走 `OmsHostBridgeService` 同签名后台 `Messenger`，不再通过 `startActivity(ShareReceiverActivity)` 抢占前台屏幕。
- **降级韧性**：手机未装 `com.oms.client`、宿主版本过旧或 Mac 离线时，所有本地浏览与离线队列功能正常工作，待链路恢复自动补传。
- **存储异步化**：所有本地持久化迁入 Android 原生 `SQLiteOpenHelper` + FTS5（零新增第三方 ORM 依赖），杜绝主线程序列化 MB 级 JSON 的卡顿。

---

## 2. 跨端核心新特性：手机链接投递至 Mac Chrome 同步打开

### 2.1 用户交互触点（手机端）
1. **底部 `⋯` 快捷菜单首行**：提供「发送到 Mac Chrome」主入口，支持切换默认行为「置前打开 / 后台静默开标签」；
2. **长按网页任意链接菜单**：新增「发给 Mac Chrome 打开」；
3. **多标签卡片网格**：支持单标签投递或批量将选中的 2–4 个标签一键发往 Mac Chrome；
4. **系统分享接收**：接收外部链接时支持一键转投 Mac Chrome。

### 2.2 协议与在线/离线行为
- **RPC 方法**：`mac.chrome.open_url`
- **请求体**：
  ```json
  {
    "requestId": "handoff_<uuid>",
    "url": "https://example.com/article",
    "title": "文章标题",
    "openInBackground": false,
    "createdAtMs": 1764400000000
  }
  ```
- **安全校验**：Mac 端与手机端双重校验，仅允许 `http://` 与 `https://` scheme，拒绝 `file://`、`javascript:`、`chrome://` 等危险协议；`requestId` 24 小时幂等去重。
- **在线即时打开**：
  - `openInBackground = false`（默认）：调用 `open -a "Google Chrome" <url>` 激活 Chrome 并在新标签页打开；未装 Chrome 时回退系统默认浏览器并返回 `fallbackBrowser: true`；
  - `openInBackground = true`：Chrome 已运行时通过 `osascript` 在前台窗口追加后台 Tab 且不切焦点，未运行时以 `open -g -a "Google Chrome" <url>` 启动打开。
- **离线 / 休眠队列行为**：
  - Mac 离线时，手机端将条目持久化至 SQLite `mac_handoff_queue`（状态 `QUEUED`），提示「Mac 暂离线，已入队，重连后提醒打开」；
  - 链路恢复后由 `OmsHostBridgeService` 静默上报至 `omsd` 的待开队列（不自动弹窗抢屏），`omsd` 发出 macOS 系统通知（附「在 Chrome 打开」按钮）并在 `oms` CLI / Web Dashboard 中列出，由用户一键打开。

---

## 3. 分里程碑详细设计

### 3.1 里程碑 M1（`v0.6.0`）：双仓桥梁、Mac Chrome 同步、查证统一与流式伴读

1. **双仓通信桥 + Mac Chrome 同步打开**
   - `one_more_step/android-app`：新增 `OmsHostBridgeService`（`permission="com.oms.permission.BROWSER_AGENT_IPC"`），复用 `OmsTransportClient` 向 Mac 透传 `mac.chrome.open_url` 与在线状态查询；
   - `one_more_step/mac-host`：在 `oms-daemon.ts` 与 `mac-os-controller.ts` 实现 `mac.chrome.open_url`（置前/后台/未装 Chrome 回退）、离线队列接收（`mac.chrome.enqueue_offline`）与 macOS 通知触发；
   - `browser_for_ai`：新增 `OmsHostBridgeClient` 与离线投递队列，在 `⋯` 菜单、长按链接菜单、标签网格接入「发给 Mac Chrome」。
2. **本地 SQLite + FTS5 统一底座 (`OmsBrowserDb`)**
   - 建立 `oms_browser_v1.db`（Schema v1），包含 `bookmarks`、`history`、`ambient_queue`、`saved_snapshots`、`comparison_tasks`、`mac_handoff_queue`、`translation_cache` 与 `memory_fts`（FTS5 虚拟表）；
   - 启动时一次性无损迁移旧 `SharedPreferences`（书签/历史/Vault 笔记）与 `ambient_vault_queue.json`，后续全部读写走 `Dispatchers.IO`；彻底消除待审箱输入想法时的主线程写大文件卡顿。
3. **统一「多标签查证工作台」与素笺 UI 重构**
   - 合并 `QingJianCompanionSheet` 中的旧「双页查证」与新 `TabComparisonSheet`，移除硬编码 `stats.gov.cn` 默认链接；支持混合勾选「已打开人工标签」与「粘贴外部 URL」；
   - 全部改用素笺设计体系组件与语义徽章（`SUPPORTED`=绿 / `CONFLICT`=红 / `RESTRICTED`=琥珀 / `UNVERIFIED`=灰）；顶部桌面授权条升级为素笺卡片胶囊；底部 `✦` 按钮增加查证进度与桌面待授权呼吸角标；
   - `MobileTabComparison` 解除单任务 `busy` 全局锁，支持多任务并发 Map、历史查证切换、冷启动未加载标签一键唤醒、缺页「去登录并单页增量续读」、以及对比矩阵一键复制 Markdown / 存入 Vault；
   - 表格单元格回跳改用 `CSS.highlights` + 3 秒轮廓脉冲（避免污染 `window.getSelection()` 误触发底部选字条）；`WebViewClient` 补齐 `doUpdateVisitedHistory` 同步 SPA `url` 与 `documentId`；`MutationObserver` 的 `applyCosmeticClean` 加 `150ms` 节流；拆分 `OmsBrowserScreen.kt` / `BrowserSheetsAndDrawers.kt`。
4. **流式多轮「伴读对话」**
   - `BrowserAiClient` 接入 Gemini (`:streamGenerateContent?alt=sse`) 与 OpenAI (`stream: true`) 流式文本输出，支持多轮上下文追问（绑定当前页 `L-Read` 快照或选段）；
   - 新增轻量 Compose Markdown 渲染组件与**可点击 `[#b003]` 原文引文胶囊**（点击滚回原页高亮）；
   - 严格区分处理端路由：选择 `ON_DEVICE` 时零云端网络请求，仅输出本机关键词检索与结构化摘录。

---

### 3.2 里程碑 M2（`v0.8.0`）：页内原生 AI 阅读、多模态感知与 Vault 双向闭环

1. **沉浸式双语对照翻译**
   - 基于 `data-oms-block-id` 预打块结构，在原页与阅读模式提供一键「双语对照」开关；
   - 优先翻译当前视口附近正文块（跳过代码、导航与短按钮），每批 ~12 块并发调用模型，通过旁挂 `<oms-tr data-oms-tr="1">` 渲染柔和译文，不破坏原页交互，关闭即一键清除；
   - 按 `sha256(blockText)` 写入 SQLite `translation_cache`，刷新或回访秒出。
2. **arXiv / 网页 PDF 离线直读与问答**
   - 打包精简离线 `PDF.js` 至 `app/src/main/assets/pdfjs/`；
   - 点击 `.pdf` 或 `arxiv.org/pdf/*` 链接时，先经 `BrowserStrictProxyGateway.executeControlledDownload` 按站代理规则拉取至私有缓存，再在受控本地沙箱页加载渲染；
   - 暴露统一 `L-Read` 按页文本锚点（`p001..pNNN`），天然打通选字问青简、全文总结、双语翻译与一键入库 Vault。
3. **长按网页图片多模态识图 / 提表**
   - 长按图片菜单新增「✦ 青简解图 / 提数据」，按站代理下载并压缩至 ≤1280px WebP，调用 Gemini 4 / OpenAI Vision 输出结构化图表解读与 Markdown 数据表。
4. **无感沉淀 v2 + 静默 IPC 入库回执 + Vault 双向记忆**
   - 无感触发升级为「前台活跃停留 + 滚动/播放互动信号」双条件；修复 YouTube SPA 切集（监听 `yt-navigate-finish` 拉取当集真实播放器响应与字幕），补充 Bilibili 公开字幕提取；
   - `AmbientVaultManager.approveAndDeposit` 优先走 `OmsHostBridgeClient → omsd (mac.vault.deposit)` 静默传输，返回真实 Vault 落盘路径（`QUEUED → DELIVERED_TO_HOST → DEPOSITED(paths)`），不再抢前台切 `ShareReceiverActivity`；
   - `mac-host` 新增 `mac.vault.search_related`（检索 `/Users/dqrcsc/entropy/thoughts` 索引并返回 Top 3 相关笔记/想法），浏览器打开深度文章或论文时在 `✦` 抽屉低打扰呈现相关记忆，并在「记忆与已存」页开放本地 SQLite FTS5 全局全文回搜。

---

### 3.3 里程碑 M3（`v1.0.0`）：L2/L3 可执行 Web Agent、MCP 工具族与 1.0 主力浏览器

1. **L2 授权域内自主探索 & L3 敏感动作拍板**
   - 沿用「**按任务单次授权域名范围**」机制：桌面或手机 Agent 发起任务时声明 `capabilityLevel`、`allowedHosts`、最大步数（默认 15）与有效期（默认 15 分钟），手机端通知/顶栏单次确认后在后台「✦ 青简协作」标签静默运行；
   - `BrowserAgentService` 补齐 `MSG_OBSERVE_PAGE (106)` 与 `MSG_ACT_ON_PAGE (107)` 真实执行：
     - `106`：`L-Interact` 升级支持开放 Shadow DOM 与同源 iframe，输出 `@e1..@e80` 控件与 `snapshotRevision`，可选附带绘制了 `@e1..@eN` 角标的 WebP 视口截图（通过受控快照流读取）；
     - `107`：先在 `BrowserAgentEngine` 校验 `snapshotRevision`、域名白名单和 L3 敏感规则，再注入真实 DOM 执行脚本（`CLICK`、`FILL` 兼容 React/Vue 受控输入框、`SELECT`、`SCROLL`），等待 SPA 稳定窗口（600ms）后返回新 `snapshotRevision`；
   - **L3 敏感动作与验证码硬护栏**：命中敏感提交/支付/删除/外发动作时自动暂停，切到原页高亮已填字段并弹出底部「本人拍板确认条」；遇登录墙或 CAPTCHA 严格暂停请本人接手，绝不自动绕过；
   - **`BrowserSnapshotProvider` 鉴权收口**：`query()` 与 `openFile()` 统一校验 `taskId`、调用方身份与未撤回授权状态。
2. **桌面 `one_more_step` MCP & CLI 工具族**
   - 保留 `phone_browser_verify` 完全兼容，新增：
     - `phone_browser_explore`（L2 授权域内 `request → observe → act → read/search → cancel`）；
     - `phone_browser_handoff`（Mac 推送链接给手机青简浏览器打开）；
     - `phone_browser_download_to_mac`（复用手机登录态与按站代理下载文件直传 Mac Inbox）。
3. **网页快照重访 Diff**
   - 对已保存的 `L-Read` 快照一键重访并按块/表格行做结构化 Diff，高亮新增/删除/数值变动并支持沉淀入 Vault。
4. **日常主力浏览器 1.0 完整拼图**
   - **隐私 / 无痕标签组**（不落历史、不触发无感采集、关闭即清理临时态）；
   - **下载管理器**（查看按站代理下载文件、本机打开/分享/一键推 Mac Inbox）；
   - **日常高频细节**：首页快捷站点自定义增删、书签搜索/编辑/删除、关闭标签 5 秒撤销、底部地址栏左右滑动快切标签、按域名清理 Cookie/站点数据、桌面视图 UA 持久化与系统真实 UA 还原。

---

## 4. 全局工程约束与验收门禁

1. **最低运行环境**：Android 11+ (`minSdk = 30`, `compileSdk = 34`, Kotlin `1.9.23`, JVM 17)；`one_more_step/mac-host` 使用 Bun + TypeScript。
2. **安全铁律不变**：
   - `STRICT_PER_HOST` 代理永不静默回退直连，下载与 PDF/图片拉取每跳重判代理规则；
   - 同签名 `com.oms.permission.BROWSER_AGENT_IPC` 双向保护；
   - 任何网页正文不得提升任务权限；绝不自动求解或绕过 CAPTCHA；
   - `mac.chrome.open_url` 仅放行 `http/https`。
3. **测试与发版门禁**：
   - 每个任务严格遵循 TDD（先写失败断言 → 最小实现 → 全量单测通过 → 原子提交）；
   - 每个里程碑结束运行双仓全量测试（`browser_for_ai`: `./scripts/run-gradle.sh test :app:testDebugUnitTest :app:assembleDebug`；`one_more_step`: `bun test` + TypeScript 类型检查 + Android `:app:testDebugUnitTest`）；
   - 三个里程碑分别打标 `v0.6.0`、`v0.8.0`、`v1.0.0`，其中 `v1.0.0` 完整同步更新 `CHANGELOG.md`、`README.md` 与双源 OTA 资产。
