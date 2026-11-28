# 默认浏览器一键接管、AI 语音/文字直达检索与双源验签 OTA 自更新设计

**日期**：2026-11-28  
**工程**：青简浏览器 `OmsBrowser` (`com.oms.browser`)  
**目标版本**：`v0.4.0` (`versionCode = 4`)  
**关联文档**：[Android-AI-浏览器方案](../Android-AI-浏览器方案.md) · [首版手机交互设计](../首版手机交互设计.md)

---

## 1. 背景与目标

在 `v0.3.0` 完成按站严格分流网关、页面净化提取与跨端任务协议后，围绕日常高频主力浏览体验补齐三项关键能力：

1. **一键设为默认浏览器与全局网页搜索接管**：消除手动翻找 5 层系统设置菜单的摩擦，在 App 内一键唤起 Android 原生 `RoleManager.ROLE_BROWSER` 授权框（含小米 HyperOS 静默拦截自动跳系统默认应用页兜底），并接管系统选字「网页搜索」（`ACTION_WEB_SEARCH`）。
2. **AI 语音 / 自然语言智能检索直达 + 结果页一键速览**：无需手动先打开 Google 或 arXiv 再逐字输入英文检索词。支持语音（Gemini 原生音频理解 + 系统 `SpeechRecognizer` 兜底）与自然语言文字输入，由 AI 自动判别目标检索站（Google / arXiv / Google Scholar / GitHub 等）、改写为高质量英文学术或高级检索式并经内置分流网关直达结果页；到达结果页后提供轻量入口一键提炼前排论文摘要或搜索要点。
3. **GitHub Releases + Mac 局域网双源验签自动更新（OTA）**：彻底告别每次手动从微信或文件管理器找 APK 覆盖安装。默认绑定 `dqrcsc/oms-browser`（支持动态配置与剪贴板一键导入更新源），结合 Mac 局域网开发快车道，复用浏览器内置代理后台预下载，执行「流式 SHA-256 + 包名 + 同签名证书指纹 + 版本防降级」四重强校验后，在应用内一键调起系统安装器完成覆盖升级。

---

## 2. 架构与组件划分

采用 **方案 A（浏览器原生自闭环 + 青简同源安全底座）**：

| 模块 / 文件 | 职责与核心设计 |
|---|---|
| `app/.../system/DefaultBrowserHelper.kt` | 封装 `RoleManager.ROLE_BROWSER` 状态实时检测、请求 `Intent` 构造、`< 300ms` 静默取消判定及跳转 `Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS` 兜底逻辑，记录起始页提示条关闭偏好。 |
| `app/.../ai/AiSearchRouter.kt` | 定义垂直引擎枚举（`AUTO_AI, GOOGLE, ARXIV, SCHOLAR, GITHUB, BING`）、自然语言意图与专业检索式改写（构造带 `abstracts=show&order=-announced_date_first` 的 arXiv 检索 URL、Google 搜索运算符等）、Gemini 原生 `audio/wav` 多模态直译路由，以及无 API Key 时的确定性本地规则解析兜底。 |
| `app/.../ai/VoiceCaptureController.kt` | 轻量 `16kHz 16-bit Mono PCM/WAV` 录音控制器（支持能量静音检测自动收尾与最长 20 秒保护）及 Android `SpeechRecognizer` 降级通道封装。 |
| `app/.../ota/BrowserOtaManager.kt` | 双源更新检测（优先探测已配置的 Mac 局域网 `http://<lan-ip>:<port>/browser-ota/manifest.json`，超时自动切 `https://api.github.com/repos/dqrcsc/oms-browser/releases/latest` 走内置分流网关）、流式 `SHA-256` 校验、APK 归档包名与同签名证书指纹核验、`OtaUiState` 状态机与 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 权限闭环。 |
| `scripts/release-ota.sh` | 本地一键构建 Release APK、计算 `SHA-256` 生成 `ota-manifest.json`，支持 `--serve-lan` 启动 Mac 局域网无线更新服务或 `--publish-github` 通过 `gh release` 发布新版本。 |

---

## 3. 核心数据流与交互细节

### 3.1 默认浏览器与全局搜索接管
- **Manifest 增强**：`MainActivity` 新增 `android.intent.action.WEB_SEARCH` + `CATEGORY_DEFAULT` 过滤器；在 `handleIncomingIntent` 中提取 `SearchManager.QUERY`（及 `EXTRA_TEXT`）交由 `AiSearchRouter` 打开新标签检索。
- **UI 触点**：
  - `StartHomeScreen`：当 `!isDefaultBrowser && !bannerDismissed` 时展示紧凑引导卡片，点击「一键设为默认」调起 `RoleManager`；若小米 HyperOS 拦截弹窗则自动打开系统「默认应用设置」页并提示选择「青简浏览器」。
  - `QuickMenuAndThemeSheet`（底部 `⋯` 菜单）：常驻显示默认浏览器状态徽章（`✓ 已是默认浏览器` 或 `设为默认浏览器 ›`）。

### 3.2 AI 语音/文字直达检索与论文速览
1. **输入层**：
   - 起始页搜索胶囊与底部胶囊栏右侧提供 **🎙️ 语音直搜按钮**（点击弹出灵动语音波形抽屉，说完自动停止或再点立即发送）；
   - 搜索浮层 `FocusedOmnibarOverlay` 顶部提供模式切换：`✦ AI 智能直达`（默认） | `Google` | `arXiv` | `Scholar` | `GitHub`，输入自然语言（如 *“最近半年 KV cache 压缩的高引论文”* 或 *“搜一下 Android 16 RoleManager 文档”*）按回车即可触发。
2. **AI 路由与改写层**：
   - **语音 + Gemini 已配 Key**：将 `16kHz` 单声道 WAV Base64 随结构化 JSON Schema 发往 `gemini-2.5-flash`（经内置按站代理，无需系统 VPN），单次往返输出 `{ transcript, engine, rewrittenQuery, targetUrl, intentSummary }`，精准识别 `arXiv / KV Cache / FlashAttention / LoRA` 等中英混杂术语；
   - **纯文字或 OpenAI 兼容模型**：系统语音转文字（若为语音输入）后调用 `BrowserAiClient.routeSearchIntentBlocking` 输出相同 JSON；
   - **离线 / 未配 Key 兜底**：本地确定性规则识别前缀与意图词（如包含 `arxiv / 论文 / paper` 自动提取核心词跳转 `arxiv.org/search/?query=...&abstracts=show`，包含 `github / 仓库` 跳转 GitHub 搜索，否则走 Google/Bing）。
3. **结果页可选 AI 速览**：
   - 由智能检索打开或当前处于 `arxiv.org/search`、`scholar.google.com`、`www.google.com/search` 时，标签记录 `aiSearchSummaryHint`；底部工具栏上方显示可收起轻胶囊 **「✦ 提炼本页检索结果 / 论文摘要」**；
   - 点击后直接复用当前已加载页面的 `L-Read` 快照块，打开青简伴读抽屉生成中文结构化论文/结果速览，支持一键定位原条目或存入知识库。

### 3.3 双源验签自动更新（OTA）
1. **代理规则预置**：默认代理域名列表补充 `githubusercontent.com`（已有 `github.com` 覆盖 `api.github.com` 与 `github.com`），确保浏览器在无系统 VPN 环境下依靠内置代理节点即可秒级查询 GitHub Release 并满速下载 APK。
2. **元数据解析**：
   - 支持从 Release Asset 中的 `ota-manifest.json`、GitHub Release API 的 `digest ("sha256:...")` 字段或 Release 正文中的 `sha256: <64hex>` 提取可信摘要；
   - Mac 局域网源格式统一为 `ota-manifest.json`（可通过智能剪贴板导入 `{"otaLanUrl": "http://192.168.x.x:18680/ota-manifest.json", "otaGithubRepo": "dqrcsc/oms-browser"}` 一键配置）。
3. **四重安全门禁**：
   - 下载流实时计算 `SHA-256` 并限制最大体积（`<= 128 MiB`），不匹配立即删除临时文件；
   - 调用 `PackageManager.getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)` 校验：① `packageName == com.oms.browser`；② `signingInfo` 签名证书指纹集合与当前已安装应用完全一致；③ `versionCode` 大于当前已装版本（开发局域网源支持同 `versionCode` 时间戳热更开关，默认防降级）。
4. **安装体验**：
   - App 启动后延迟 3 秒静默检查更新；发现新版本后在 Wi-Fi 下自动预下载并验签至 `cacheDir/verified_ota/`；
   - 起始页与 `⋯` 菜单展示进度与就绪横幅 **「🚀 新版本 vX.Y.Z 已验签就绪 · 一键升级」**；若尚未授予 `REQUEST_INSTALL_PACKAGES`，点击自动拉起系统「允许安装未知应用」授权页，授权返回 `onResume` 后自动衔接拉起系统安装确认框。

---

## 4. 异常兜底与测试策略

- **异常兜底**：
  - 麦克风权限拒绝：友好提示并自动聚焦文字搜索框；
  - AI 路由超时（`> 4.5s`）或网络异常：不阻塞用户，立即自动降级本地确定性引擎解析直达目标搜索页；
  - GitHub Release 尚未创建（404）或无网络：静默保持 `Idle`，手动点击检查更新时清晰提示「当前已是最新版本或暂未发布远端 Release」。
- **自动化单测覆盖（Robolectric + JUnit）**：
  1. `AiSearchRouterTest`：验证中英口语意图识别、arXiv/Google/Scholar/GitHub URL 编码与参数构造、LLM JSON 解析及超时/离线回退；
  2. `BrowserOtaPolicyTest`：验证 GitHub Release JSON / `ota-manifest.json` 解析、流式 `SHA-256` 篡改拦截、签名不匹配拒绝、版本防降级比较；
  3. `DefaultBrowserHelperTest` & `BrowserAppSmokeTest`：验证 `ACTION_WEB_SEARCH` 意图分发与默认浏览器状态判定。
