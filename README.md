# 青简浏览器 · OmsBrowser (`com.oms.browser`)

面向 **青简（`OneMoreStep` · 咫尺 + 尺素 + Mac `omsd`）** 双脑体系、同时完整满足日常主力手机浏览刚需的个人 Android 浏览器工程。

## 模块矩阵

| 模块 | 职责说明 |
|---|---|
| `:core:net-proxy`（共享自 `../one_more_step/android-app/core/net-proxy`） | 纯 Kotlin 免 TUN 协议栈（SS-2022 `SIP022/SIP023`、SS-AEAD、Trojan、`simple-obfs`）、防污染 DNS 与地区梯队测速 |
| `:core:browser-proxy` | 浏览器专用 **`STRICT_PER_HOST` 按站分流规则引擎**、`407` 进程内随机凭证回环网关隔离、强制关闭 `skipCertVerify`、按目标主机精准切断旧直连/代理连接池，以及 `ConnectionDiagnosticRing` 阶段诊断环（覆盖 P1） |
| `:core:page-engine` | 保守可解释广告拦截、**外部 App 自定义 Scheme / `intent://` 唤起劫持门禁**、标准 Chrome UA 净化、WebRTC UDP 冻结脚本、预打块锚点 `L-Read` / `L-Search` / `L-Interact` 提取，以及跨 `<code>/<a>` 节点的 `TextQuoteSelector` 定位算法（覆盖 P2 & P3 定位） |
| `:core:agent-protocol` | `com.oms.browser ⇄ com.oms.client ⇄ Mac omsd` L0–L3 统一权限护栏、双端持久化状态机、幂等防重、取消与完成单事务裁决、部分材料作答冻结，以及内置故障注入控制器（100% 确定性覆盖 G0 / P4 竞态测试） |
| `:app` (`com.oms.browser`) | 与 `com.oms.client` 同签名构建的 Jetpack Compose AI 原生主力浏览器（`v1.2.0`）：**手机→Mac Chrome 同步打开（在线置前/后台 + 离线通知队列）**、**SQLite + FTS5 本地全文记忆与 Vault 双向感知**、**YouTube 点播双语字幕（✦ 青简伴读 → 双语字幕）**、**沉浸式块级双语对照翻译**、**按站代理保护的原生 PDF 阅读与提取**、**长按多模态识图提表**、**流式多轮伴读与统一「素笺」多标签查证工作台**、**L2/L3 真实 WebView 执行与单次域名授权 / 敏感拍板确认条**、**网页快照重访 Diff**、**无痕标签 / 下载管理器（可推 Mac Inbox）/ 自定义快捷站 / 横滑切标签**、默认浏览器接管、AI 语音直搜与双源验签 OTA |

## 免 USB 安装与应用内自动更新工作流

1. **首次无线安装与后续应用内自更新（OTA）**：
   - 首装使用 `./scripts/release-ota.sh` 生成的最新 `OmsBrowser-v<版本>.apk`（或防微信改名包 `OmsBrowser-v<版本>.zip`）；
   - **后续免手动找包升级**：执行 `./scripts/release-ota.sh --publish-github` 发布至 `dqrcsc/oms-browser` Releases（或执行 `./scripts/release-ota.sh --serve-lan` 开启 Mac 局域网热更源），浏览器启动后自动通过内置代理检查并预下载新包，完成 SHA-256 与同签名证书核验后，点击起始页横幅 **「一键升级」** 即可直接调起系统覆盖安装。
2. **零手打导入订阅与 API Key**：在 Mac 端通过 `oms clip set '<JSON 或订阅 URL 或 API Key>'` 同步至手机剪贴板，在浏览器「P1–P4 真机验证台」点击 **「📋 从剪贴板智能导入配置」** 即可自动识别写入。
3. **免 ADB 跑完 P4 回收恢复与导出报告**：在「P1–P4 真机验证台」点击 **「💥 落盘并模拟后台进程被系统回收」** 触发真实进程终止，重开 App 自动核验 `Old PID -> New PID` 历史退出记录与任务/标签恢复，随后一键 **「🚀 直发青简收纳」** 或通过微信回传脱敏 Markdown 验收报告。

## 设计与验收文档

完整架构设计与 P1–P4 真机验证清单位于 [`docs/README.md`](docs/README.md)。

## 构建与测试

```bash
chmod +x scripts/run-gradle.sh

# 运行全量确定性单测与协议竞态测试（P1 / P2 / P3 / G0-P4）
./scripts/run-gradle.sh test --no-daemon

# 构建与青简同签名兼容安装的 Debug / Release APK
./scripts/run-gradle.sh assembleDebug assembleRelease --no-daemon

# 需要真机演练 P4 故障注入开关时，构建带 Fault Lab 的验证版 Release
./scripts/run-gradle.sh assembleRelease -Poms.faultLab=true --no-daemon
```

构建前提：
- 需要 JDK 17+（`run-gradle.sh` 会自动查找 Android Studio 自带的 JBR）。
- `:core:net-proxy` 来自同级目录 `../one_more_step/android-app/core/net-proxy`，需先检出青简仓库（[dqrcsc/one-more-step](https://github.com/dqrcsc/one-more-step)）。
- CI（`.github/workflows/ci.yml`）在每个 PR 和 `main` 推送时运行 JVM 单测并构建 Debug/Release APK。CI 按 [`.github/net-proxy.ref`](.github/net-proxy.ref) 中固定的青简提交检出 `net-proxy`；浏览器需要新版 `net-proxy` 时，在同一个 PR 里更新这个提交号。
- Release 签名：设置 `OMS_KEYSTORE_FILE`、`OMS_KEYSTORE_PASSWORD`、`OMS_KEY_ALIAS`、`OMS_KEY_PASSWORD` 使用专用密钥；未设置时回退到本机 `~/.android/debug.keystore`，并在构建时警告。OTA 升级与同签名 IPC 都依赖签名证书保持不变，切换密钥前需同时规划青简宿主的迁移。
