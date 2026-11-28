# Changelog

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
