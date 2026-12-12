# Changelog

## [1.3.0] - 2026-12-12

- 地址栏在本机匹配已打开标签、书签、常用网站和历史。点「切换标签」回到原页，点箭头只填入网址。无痕页仅匹配本次会话的无痕标签。无痕起始页不展示普通历史，长按标签数继续新建无痕页。
- 普通、无痕和青简协作标签分组搜索。横滑在当前浏览组内切换，批量关闭前确认范围，最近关闭中可找回最多 10 个普通网页。
- 长网页显示阅读进度。下滑超过一屏后可一键回顶，8 秒内可点「回到刚才位置」。
- 下载管理显示进度，普通网页的失败任务可在本次运行中重试。同名文件自动编号，删除前确认文件名。
- 网站权限可分别控制新窗口和文件选择。无痕设置在最后一个无痕页关闭时清除。
- 设置分为浏览、网站权限、AI 与伴读。从伴读和识图直接进入模型设置。

## [1.2.5] - 2026-12-12

- 无痕标签独立保存登录状态和网站存储。从无痕页打开的子标签沿用同一会话，关闭最后一个无痕标签后重新开始。无法建立隔离时会提示更新系统 WebView。
- 清除本站 Cookie 时只操作当前会话，普通页和无痕页可以分别登录同一网站。
- 网页上传支持按文件类型单选或多选。取消追加附件后保留表单和其他已选文件，切换页面后丢弃过期的选择结果。

## [1.2.4] - 2026-12-12

- 分享链接保留中文路径、查询和片段；取消搜索或改输网址后，迟到结果不会覆盖当前页面。
- 撤销关页可恢复阅读位置和返回历史。标签面板直接定位当前页，普通网络错误可一键重新加载。
- 改善延迟图片加载后的段落恢复，优先恢复当前标签，再加载 Agent 历史。

## [1.2.3] - 2026-12-12

- 冷启动恢复阅读时，提前加载 WebView 提供程序，将更新和订阅客户端按需初始化，并为原网页的本地代理认证留出主线程执行机会。同一台 Android 11 模拟器上，启动到网页就绪的中位数从 1040.5 降至 1014.5 毫秒。
- 修复连续添加并重命名书签时，旧标题可能晚于新标题写入数据库的问题。

## [1.2.2] - 2026-12-12

- 冷启动恢复上次阅读的网页时，若 WebView 首次硬件绘制时仍没有内容，则跳过这一次空绘制并立即请求下一帧。已有内容的页面照常绘制。

## [1.2.1] - 2026-12-12

- 重新打开浏览器时，优先恢复上次阅读的网页和滚动位置。书签、历史等资料继续在后台加载。通过外部链接启动时，新打开的网页保持在前台。

## [1.2.0] - 2026-12-12

启动、滚动流畅度、持久化可靠性与 PDF 内存专项优化。

- **消除滚动时的整屏重组**：`OmsBrowserScreen` 对 `activeTabEngaged` 改用 `derivedStateOf`，仅在达到停留互动阈值翻转时触发重组，不再随每次滚动刷新 3300+ 行根界面。
- **冷启动重负载全面离主线程**：`BrowserRuntimeHub.initializeAsync()` 将 SQLite 迁移与全量查询（书签、历史、笔记、待审箱）、订阅规则解析、Agent/协调器状态加载与标签恢复迁出主线程，去掉了待审箱在启动时的重复读取，`voiceController` 改为懒加载，并在合并异步加载结果时保留启动期间新增的数据。
- **标签状态防抖异步落盘与断电备份**：`persistTabsState()` 在调用线程轻量快照后经 450ms 防抖合并到 IO 线程写入；`onPause` 立即后台刷盘，进程回收演练保留同步落盘；写入采用 `fsync` + `.bak` 备份 + 原子移动，主文件损坏时自动回退 `.bak`。
- **Agent 快照定时清理与防抖持久化**：启动与切后台时自动调用 `purgeExpiredSnapshots()` 并清理磁盘上对应的过期 `.md` 快照文件；`DurableProtocolStoreIo` 升级为 `fsync` + `.bak` 原子写入与损坏自动回退；日常协议状态变更经 250ms 防抖在 IO 线程刷盘。
- **PDF 渲染器离主线程打开与按字节限制位图缓存**：`PdfRendererSession` 改为在 IO 线程懒打开，避免首帧阻塞；位图缓存由按张数（6 张）改为按字节预算（堆上限的 1/8，限定 8–48 MiB），缩放时自动清理旧宽度缓存。

## [1.1.1] - 2026-12-11

- 从其他应用打开或分享网页时，浏览器收起原来的地址输入层，直接显示目标页面。
- 普通网页标签在重启后恢复阅读位置与可用的前后页历史，系统和底栏返回键都能沿原路返回。冷启动打开外部链接时也保留原来的普通标签。
- 最多保留 24 个普通或协作标签，优先保留当前和最近使用的标签。无痕标签不写入会话。旧版仅保存网址的记录会恢复网址和已有滚动位置。

## [1.1.0] - 2026-12-01

- YouTube 普通点播视频新增「✦ 青简伴读 → 双语字幕」。可只看原文，或确认模型服务商后开启简体中文翻译。完整字幕轨不可用时，可跟随播放器当前显示的字幕。
- 字幕随播放位置和全屏状态更新。拖动优先翻译新位置，切集后需重新开启。翻译失败时仍可阅读原文并手动重试。
- 从 v1.0.0 升级也包含下列 1.0.1 与 1.0.2 的查证、无痕浏览及安全修复。

## [1.0.2] - 未单独发布（并入 1.1.0）

安全加固版本，不改变日常使用方式。

- 页面桥 `omsBridge` 只接受当前标签同源顶层页面的消息，广告或嵌入 iframe 无法再伪造待审箱条目、选区或字幕；页面上报的网址仅在与标签同源时采用，字幕与描述有长度上限。
- 无痕标签在支持多 Profile 的 WebView（110+）上使用独立 Cookie 与存储，不再与普通标签共享登录态；最后一个无痕标签关闭时清空无痕数据。
- 快照 Provider 先按快照找到真实属主再比对 taskId，伪造 taskId 不能绕过撤销；运行时未就绪时一律拒绝。
- L3 高亮脚本总是对页面文字做 JS 字符串转义（含 U+2028/U+2029 与控制字符），不再信任"看似已加引号"的标签。
- 桌面发起的 `download_to_mac` 每一跳都拒绝局域网、本机、链路本地与 CGNAT 地址，直连跳还会检查 DNS 解析结果；被拒时返回 `DOWNLOAD_TARGET_DENIED`。
- 连接青简宿主前校验其签名与浏览器一致，否则返回 `HOST_SIGNATURE_MISMATCH`，不发送文件与参数。
- 网页唤起外部应用时强制 `BROWSABLE`，并清除页面指定的组件与 selector。
- Release 默认关闭故障注入开关，验证构建可用 `-Poms.faultLab=true` 开启；使用自定义签名库时必须提供全部口令，回退调试证书时构建会给出警告。
- `release-ota.sh`：发布前默认先跑单元测试（`--skip-tests` 可跳过）；局域网热更源只对外提供 APK 与清单；清单改用 JSON 编码生成；打印签名证书指纹，可用 `OMS_EXPECTED_CERT_SHA256` 校验；已发布版本默认禁止覆盖。

## [1.0.1] - 未单独发布（并入 1.0.2）

- 手机敏感操作确认绑定到当前页面和目标控件。伴读旧引文保留对应快照，PDF 引文使用物理页码。
- 无痕 PDF 支持临时预览与显式保存。快照列表在后台读取摘要，兼容既有快照数据。
- 与新版青简宿主配合，可向 Mac Inbox 传输最高 25 MiB 文件，并经手机确认一次性使用当前页面登录态下载附件。

## [1.0.0] - 2026-11-29

### 里程碑 M3：L2/L3 可执行 Web Agent、快照重访 Diff 与 1.0 主力浏览器闭环
- **真实 WebView L2/L3 执行引擎与单次域名授权控制面 (`BrowserExploreController` + `BrowserAgentService`)**：
  - 升级 `L-Interact` 提取脚本穿透开放 Shadow DOM 与同源 `iframe`，新增 React/Vue 受控组件兼容的 `CLICK` / `FILL` / `SELECT` / `SCROLL` 执行脚本，并新增 CAPTCHA / 登录墙自动检测与暂停护栏（绝不绕过人机校验）；
  - 遵循「按任务单次授权域名范围」（步数上限 ≤ 15、时长 ≤ 15 分钟），桌面或手机发起探索后在后台「✦ 青简协作」离屏标签静默运行；命中 L3 敏感操作时自动暂停，在原页高亮目标字段并弹出底部「本人拍板确认条」；
  - 统一收口 `BrowserSnapshotProvider` 的 `openFile` / `query` 任务与撤回授权校验，杜绝越权读取已撤回快照。
- **双仓桌面 MCP 工具族扩展 (`one_more_step`)**：保留 `--browser-verify-only` 严格隔离 `phone_browser_verify`，完整模式下新增 `phone_browser_explore`、`phone_browser_handoff`（Mac 推送链接到手机打开）与 `phone_browser_download_to_mac`（手机按站代理下载直推 Mac Inbox），配套新增 `mac.inbox.push_file` 安全接收器。
- **结构化快照重访 Diff (`SnapshotDiffEngine` + `SnapshotMonitorManager`)**：支持在 SQLite (`saved_snapshots`) 保存页面 `L-Read` 基线快照，随时重访对比正文增删与表格行列数值变动，高亮展示并一键存入 Vault。
- **1.0 日常主力浏览器完整拼图**：新增**无痕/隐私标签组**（不落历史/状态/无感采集）、**下载管理器**（本地打开 PDF / 分享 / 一键推往 Mac Inbox）、首页快捷站点自由增删、书签搜索/重命名/删除与历史清空、关闭标签 5 秒撤销条、底栏地址胶囊左右横滑快切标签，以及按域名精准清除 Cookie 与站点存储。

## [0.8.0] - 2026-11-29

### 里程碑 M2：页内原生 AI 阅读、多模态感知与静默 Vault 双向记忆
- **沉浸式块级双语对照翻译 (`BilingualTranslationManager`)**：复用 `data-oms-block-id` 预打块与 SQLite `translation_cache`，视口优先分批流式回填 `<oms-tr>` 译文，支持原页与阅读模式一键切换，且严格不污染 `L-Read` 快照。
- **受按站代理保护的原生 PDF 阅读器 (`PdfDocumentEngine` + `PdfReaderViewport`)**：拦截 `.pdf` 与 `arxiv.org/pdf/*` 链接经 `STRICT_PER_HOST` 网关拉取，结合平台 `PdfRenderer` 高清缩放渲染与纯 Kotlin 流/`FlateDecode` 文本提取（`p001..pNNN` 锚点），无缝打通伴读对话、多标签查证与入库 Vault。
- **长按网页图片多模态识图 / 提表**：按站代理下载并压缩至 ≤ 1280px WebP，调用 Gemini 4 / OpenAI Vision 输出结构化图表解读与 Markdown 数据表，支持追问、复制与存入知识库。
- **无感沉淀 v2 + 静默 IPC 入库回执 + FTS5 浏览器记忆与 Vault 双向感知**：升级停留采集为「前台活跃 + 滚动/视频互动」双门禁，修复 YouTube SPA 切集字幕并补齐 B 站元数据/字幕；过审优先经 `OmsHostBridgeClient → mac.vault.deposit` 静默落盘并显示真实 Vault 路径回执（离线排队重连静默补传）；`✦` 记忆页开放 SQLite FTS5 全文搜索与被动「Vault 相关记忆」（`mac.vault.search_related`）浮现。

## [0.6.0] - 2026-11-29

### 里程碑 M1：双仓宿主桥、Mac Chrome 同步打开、SQLite 底座与流式多轮伴读
- **手机链接投递至 Mac Chrome 同步打开 (`OmsHostBridgeService` + `MacChromeHandoffManager` + `MacChromeHandoffController`)**：通过同签名后台 `Messenger` 零抢屏连通 Mac `omsd`，支持在线立即在 Mac Chrome 新标签打开（置前 / 后台静默标签切换），Mac 离线或休眠时自动写入 SQLite 队列并在重连后触发 macOS 通知由用户一键打开；覆盖 `⋯` 菜单、长按链接与标签网格单页/批量投递。
- **本地 SQLite + FTS5 统一数据库 (`OmsBrowserDb`)**：替代主线程 `SharedPreferences` 与 MB 级单文件 JSON，无损迁移存量数据，全面离主线程异步读写。
- **统一「素笺」多标签查证工作台与页面引擎修复**：合并旧双页查证与新多标签查证，解除全局单任务 `busy` 锁实现多任务并发与历史回看，补齐冷启动标签唤醒、缺页登录增量续读与 Markdown/Vault 一键导出；表格回跳改用 `CSS.highlights` + 轮廓脉冲杜绝误触底部选字条；`MutationObserver` 增加 150ms 节流；新增 `doUpdateVisitedHistory` 同步 SPA `documentId` 与真实系统/桌面 UA 持久化。
- **流式多轮伴读对话 (`CompanionChatPanel` + `MarkdownAndCitationsView`)**：接入 Gemini / OpenAI SSE 实时流式输出与可点击 `[#b003]` 原文引文胶囊回跳，严格落实 `ON_DEVICE` 零云端外发隔离。

## [0.5.1] - 2026-11-28

### 模型升级与改进 (Enhancements)
- **全面切换至 Google Gemini 4 最新主力模型矩阵**：全面移除即将于 2026-12-01 停服重定向的 `gemini-2.5-*` 旧版预设，升级默认与快捷预设为官方最新 `gemini-4-hydrogen`（高速均衡全能主力，默认推荐）、`gemini-4-neon`（高智速通）、`gemini-4-argon`（1M 多模态推理）、`gemini-4-carbon`（最强前沿深度推理）、`gemini-3.8-flash` 与 `gemini-3.5-flash-lite`；同时升级 OpenAI 预设至 `gpt-6.2-sol` / `gpt-6.2-astra` / `gpt-6-luna`（原生适配 `/v1/responses` 接口）与 `deepseek-chat` / `deepseek-reasoner`。
- **存量旧模型配置无感自动迁移**：升级安装 `v0.5.1` 后，已保存的 `gemini-2.5-flash` / `gemini-2.5-pro` / `gemini-2.5-flash-lite` 等旧模型配置会在启动时自动平滑迁移至对应的 `gemini-4-hydrogen` / `gemini-4-argon` / `gemini-3.5-flash-lite`，无需重新输入 API Key。
- **适配 Gemini 4 原生 `thinkingLevel` 与思维链分块解析**：按场景动态调度 `thinkingLevel`（检索路由/连通性测试/无感初筛使用 `low` 实现 ~2 秒级低延迟响应，多页引文核验使用 `medium`），并在解析 `candidates[].content.parts` 时自动跳过 `thought: true` 思维链块。
- **支持一键「🔄 在线拉取最新模型」**：设置中心新增实时查询 `/v1beta/models` 与 `/v1/models` 按钮，自动过滤已废弃/预览/非对话模型，未来谷歌发布新模型时无需发版即可一键点选。

## [0.5.0] - 2026-11-28

### 新功能 (Features)
- **一级浏览器设置与 AI 中心 (`BrowserSettingsSheet`)**：新增独立 `⚙️ 设置` 入口（起始页顶栏与 `⋯` 菜单置顶），支持 Google Gemini / OpenAI 兼容服务商可视化配置、密钥明暗文查看与一键粘贴、模型快速切换（`gemini-2.5-flash` / `gemini-2.5-pro` 等）、经内置分流网关的 **实时连通性与延迟测试**，以及 `scripts/push-config-to-phone.sh` Mac 一键同步脚本。
- **文章 / 论文 / 视频无感同步采集 (`AmbientVaultManager`)**：有效阅读停留达标（支持 15s/25s/45s 切换）或观看 YouTube / Bilibili / HTML5 视频时，后台静默提取 `L-Read` 正文、视频观看进度时间戳与 YouTube 页面内嵌 CC 字幕轨，并由 AI 预提炼 3 条核心要点与英文 `slug` 收入「✦ 待审沉淀箱」，阅读与观影全程零弹窗打断。
- **手机端审核直通个人知识库 Vault 闭环**：在 `✦` 抽屉首屏支持调整 `triage` 分诊与补充个人想法（严格分离至 `03_ideas/seeds/`），点击「审核通过」即经同签名青简免弹窗通道加密同步至 Mac `omsd`，自动按个人知识库规范安全落盘至 `/Users/dqrcsc/entropy/thoughts/01_inputs/{articles/web,papers,video}/` 与 `03_ideas/seeds/`。

## [0.4.0] - 2026-11-28

### 新功能 (Features)
- **默认浏览器一键接管**：接入 Android `RoleManager.ROLE_BROWSER` 原生授权框与小米 HyperOS 默认应用设置页自动兜底，新增 `ACTION_WEB_SEARCH` 系统全局网页搜索接收。
- **AI 语音与自然语言直达检索**：支持 Gemini `16kHz` WAV 原生多模态音频理解、OpenAI Whisper 与系统语音识别，自动判别目标引擎（Google / arXiv / Google Scholar / GitHub / Bing）并改写专业检索式直达结果页；新增结果页一键提炼前排论文摘要与要点。
- **双源验签应用内自动更新 (OTA)**：默认绑定 `dqrcsc/oms-browser` GitHub Releases（复用内置按站代理后台预下载）并支持 Mac 局域网开发源，强制执行流式 `SHA-256`、包名、同签名证书指纹与防降级四重核验，附带 `scripts/release-ota.sh` 一键发版脚本。

## [0.3.0] - 2026-11-27

### 新功能 (Features)
- 完成青简浏览器首版双平面架构（「我的标签」与「✦ 青简协作」后台离屏标签池）、`STRICT_PER_HOST` 免系统 VPN 按站分流网关、页面广告净化与防第三方 App 劫持、`TextQuoteSelector` 跨节点引用定位，以及 P1–P4 确定性竞态单测与免 USB 取证验收台。
