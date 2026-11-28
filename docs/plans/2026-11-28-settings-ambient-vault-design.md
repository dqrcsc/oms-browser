# 一级设置中心（Gemini 可视化配置与测活）与文章/视频无感采集 → 审核直入个人知识库设计

**日期**：2026-11-28  
**工程**：`OmsBrowser` (`com.oms.browser`, 目标版本 `v0.5.0` / `versionCode = 5`) + `OneMoreStep` (`mac-host` Vault 自动落盘器)  
**关联规范**：`/Users/dqrcsc/entropy/thoughts/AGENTS.md` · `01_inputs/instruction.md` · `03_ideas/instruction.md`

---

## 1. 背景与解决的核心痛点

1. **配置入口深、缺少可视化表单与验活反馈**：`v0.4.0` 中 AI 模型密钥仅能通过剪贴板盲导，缺少独立的一级设置中心、模型切换胶囊、明暗文查看与代理连通性实测。
2. **浏览文章、论文与观看视频缺少“无感采集 → 人工审核 → 自动入库”闭环**：日常在手机上读到好文章、arXiv 论文或看到有启发的 YouTube / Bilibili 视频时，希望 AI 在不打扰阅读/观影的前提下同步获取正文与视频字幕/时间戳，经本人轻量审核（选分诊、补一句个人想法）后，自动通过青简通道按个人知识库规范写入 `/Users/dqrcsc/entropy/thoughts`。

---

## 2. 模块一：一级「⚙️ 浏览器设置中心」与 Mac 一键同步

- **一级触点**：
  - 起始页右上角新增 **⚙️ 设置** 按钮（与昼夜外观按钮并列）；
  - 底部 `⋯` 快捷菜单顶部显著位置新增 **「⚙️ 浏览器设置与 AI 模型」** 入口（并实时显示已配模型名或 `未配模型 · 点此设置` 状态）。
- **四大清晰分区（`BrowserSettingsSheet`）**：
  1. **AI 模型与 Google Gemini 配置**：
     - 服务商切换：`Google Gemini` | `OpenAI 兼容 (DeepSeek / OpenAI / 自定义)` | `离线模式`；
     - API Key 输入框（支持 👁️ 明/暗文切换、📋 一键粘贴剪贴板、顶部显示 Keystore `AES-256-GCM` 掩码指纹如 `AIza...9xQp`）；
     - 模型预设胶囊（Gemini 下提供 `gemini-2.5-flash`、`gemini-2.5-pro`；OpenAI 兼容下提供 `deepseek-chat`、`gpt-4o-mini`）+ 自定义模型名与可选 Base URL；
     - **⚡ 测试模型连通性**：经 `BrowserStrictProxyGateway` 发送最小 JSON 探针，实时展示响应耗时与代理状态（如 `✓ 连通成功 · gemini-2.5-flash · 412ms`）。
  2. **青简跨端一键免输同步**：
     - 支持「📋 从剪贴板导入全量配置包（同时识别 Gemini Key + 代理节点订阅 + OTA 源）」；
     - 新增 Mac 侧辅助脚本 `scripts/push-config-to-phone.sh`：可读取本机 `~/.one_more_step` 或环境变量中的 Gemini Key 与代理订阅，通过 `oms clip set` 一键推送到手机剪贴板。
  3. **无感伴读与知识沉淀策略**：
     - 无感自动采集总开关（默认开启）；
     - 文章/论文阅读停留阈值（`15秒` | `25秒（默认）` | `45秒`）；
     - 视频播放与字幕自动感知开关（默认开启）；
     - 后台自动用 AI 预生成 3 条初筛要点开关（默认开启，仅在已配置模型时生效）。
  4. **常规浏览、默认应用与自动更新**：
     - 集中管理默认浏览器状态、广告拦截总开关、版本信息（`v0.5.0`）、一键检查更新与 GitHub / 局域网 OTA 源配置；原 P1–P4 真机故障注入台折叠在最底部开发者入口。

---

## 3. 模块二：文章 / 论文 / 视频无感采集 → 待审沉淀箱 → 自动入 Vault

### 3.1 网页与视频无感感知层 (`core:page-engine` + `AmbientCaptureManager`)
- **防打扰与精准去噪**：
  - 自动排除：空白页、搜索引擎结果页（`google.com/search`、`bing.com/search`、`arxiv.org/search` 列表页）、登录/注册/支付/验证码页、内网 IP 与正文字数 `< 180` 字的导航页；
  - 按归一化 Canonical URL 去重（已入待审箱、已忽略或已入库的同一 URL 不重复触发）。
- **三类素材识别与提取**：
  - **`PAPER`（学术论文）**：匹配 `arxiv.org/abs/*`、`arxiv.org/html/*`、`openreview.net/forum*`、`aclweb.org` 等，提取论文标题、作者、摘要与正文块，自动推导 PDF 链接；
  - **`VIDEO`（在线视频）**：在 `BrowserDocumentScripts` 中扩展 `extractMediaAndCaptionsJson()`：
    - 支持 YouTube（`m.youtube.com/watch`、`youtube.com/watch`、`shorts`）、Bilibili（`bilibili.com/video/*`）及标准 `<video>` 页面；
    - 提取视频标题、频道/UP主、总时长、当前观看进度时间戳（`currentTimeSec` -> `mm:ss`）、简介，并尝试从页面 `ytInitialPlayerResponse.captions.playerCaptionsTracklistRenderer.captionTracks` 同源拉取内嵌 CC 字幕轨纯文本（优先中文/英文字幕，若无网页内嵌字幕则诚实标记 `captionStatus = "unavailable"`）；
    - 当视频处于播放态或观看进度 `>= 15s`（或页面停留达阈值）时自动静默捕获。
  - **`ARTICLE`（深度文章）**：普通网页在前景标签活跃停留满配置阈值（默认 `25s`）且正文块充足时，后台静默提取 `L-Read` 快照。
- **后台轻量 AI 预初筛（`BrowserAiClient.generateAmbientDigestBlocking`）**：
  - 若已配置实时模型且开启预提炼，后台异步请求模型输出结构化 JSON：
    `{ englishSlug, coreTakeaways: [3条干货], suggestedTriage: "reference|process_later", keyEntities: [...] }`；
  - 未配模型时使用确定性标题转写/哈希生成安全小写下划线 `slug`，提取前 3 段核心摘要，零阻塞放入持久化的 **「📥 待审沉淀箱」**，底部栏 `✦` 按钮展示待审数量微标。

### 3.2 手机端待审箱审核交互（`QingJianCompanionSheet` 首屏新增「待审沉淀」）
- 打开底部 `✦` 抽屉：
  - 若有待审条目（或用户点击当前页「立即加入待审/入库」），直观展示卡片：类型徽章（`📄 文章` / `🎓 论文` / `🎬 视频 · 03:42`）、标题、来源域名、字数/字幕状态与 AI 提炼的 3 条核心干货；
  - **可调分诊（`triage`）**：`keep_raw`（仅存原文） | `reference`（资料备查） | `process_later`（待深读，默认） | `process_now`（立即深读）；
  - **个人想法输入（支持打字或 🎙️ 语音输入）**：输入框明确提示「写下你的个人判断或问题（将独立存入 `03_ideas/seeds/` 并关联本文，不污染原文证据）」；
  - 操作按钮：**`[✓ 审核通过 · 入知识库]`**、**`[✕ 忽略]`**，以及顶部 **`[一键全部过审入库]`**。

### 3.3 跨端加密传输与 Mac `omsd` 自动按规范落盘 Vault
1. **手机端静默免弹窗投递**：
   - 审核通过后，`VaultDepositionPackager` 在应用缓存目录生成标准文件包 + 清单 JSON (`oms_browser_vault_v1.json`)，通过 `FileProvider` 构造 `ACTION_SEND_MULTIPLE` Intent 直发同签名 `com.oms.client/.share.ShareReceiverActivity`（携带 `oms_intent_tag = "pkb_vault"`）；
   - `ShareReceiverActivity` 命中 `explicitTagExtra` 走 `submitSharedPayloadImmediately` 静默入队并立即 `finish()`（不弹二次确认框），经青简加密通道自动传至 Mac `omsd`；若当前手机未装青简，自动降级弹出系统分享菜单或保存在本机已归档列表。
2. **Mac `omsd` 自动安全落盘器（`one_more_step/mac-host/src/inbox/browser-vault-depositor.ts`）**：
   - 在 `InboxManager.commitVerifiedInboundItem` 落盘收件箱索引后，检测附件中是否包含 `oms_browser_vault_v1.json` 且 `approvedByUser === true`；
   - 严格遵循 `/Users/dqrcsc/entropy/thoughts` 规则落盘（文件名全小写英文加下划线 `YYYY_MM_DD_<slug>.md`，**若目标路径已存在同名不同内容文件则自动加 `_2` 后缀，绝不覆盖任何已有笔记**）：
     - `ARTICLE` → 原文写入 `01_inputs/articles/web/YYYY_MM_DD_<slug>.md`；当 `triage != "keep_raw"` 且存在 AI 导读时，同目录写入 `YYYY_MM_DD_<slug>_note.md`（frontmatter 含 `source_path`、`source_url`、`process_level: light`、`triage`）；
     - `PAPER` → 原文/摘要写入 `01_inputs/papers/YYYY_MM_DD_<slug>.md`；AI 导读写入 `01_inputs/papers/ai_readings/YYYY_MM_DD_<slug>_note.md`；
     - `VIDEO` → 视频元数据与原文字幕写入 `01_inputs/video/YYYY_MM_DD_<slug>.md`；AI 导读写入 `01_inputs/video/YYYY_MM_DD_<slug>_note.md`；
     - **个人想法分离**：若用户在审核时填写了 `personalThought`，在 `03_ideas/seeds/YYYY_MM_DD_<slug>_seed.md` 创建 `status: seed` 笔记，双向链接回上述 `source_path`！
   - 落盘成功后将该收件箱条目自动标记 `processed: true` 并记录 `depositedVaultPaths`。
