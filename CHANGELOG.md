# Changelog

## [0.4.0] - 2026-11-28

### 新功能 (Features)
- **默认浏览器一键接管**：接入 Android `RoleManager.ROLE_BROWSER` 原生授权框与小米 HyperOS 默认应用设置页自动兜底，新增 `ACTION_WEB_SEARCH` 系统全局网页搜索接收。
- **AI 语音与自然语言直达检索**：支持 Gemini `16kHz` WAV 原生多模态音频理解、OpenAI Whisper 与系统语音识别，自动判别目标引擎（Google / arXiv / Google Scholar / GitHub / Bing）并改写专业检索式直达结果页；新增结果页一键提炼前排论文摘要与要点。
- **双源验签应用内自动更新 (OTA)**：默认绑定 `dqrcsc/oms-browser` GitHub Releases（复用内置按站代理后台预下载）并支持 Mac 局域网开发源，强制执行流式 `SHA-256`、包名、同签名证书指纹与防降级四重核验，附带 `scripts/release-ota.sh` 一键发版脚本。

## [0.3.0] - 2026-11-27

### 新功能 (Features)
- 完成青简浏览器首版双平面架构（「我的标签」与「✦ 青简协作」后台离屏标签池）、`STRICT_PER_HOST` 免系统 VPN 按站分流网关、页面广告净化与防第三方 App 劫持、`TextQuoteSelector` 跨节点引用定位，以及 P1–P4 确定性竞态单测与免 USB 取证验收台。
