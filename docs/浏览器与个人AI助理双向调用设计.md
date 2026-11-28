# 浏览器与青简（OneMoreStep）双向调用与操控协议设计

2026-11-27（修订版 v2） · 跨应用与跨端协议规范 · 关联文档：[总体方案](Android-AI-浏览器方案.md) · [手机交互设计](首版手机交互设计.md)

本文定义青简浏览器（`com.oms.browser`）与青简双脑体系——手机端「咫尺 / 尺素」座舱（`com.oms.client`）及桌面端守护进程（Mac `omsd` / MCP Server）——之间的双向协作契约。协议用同一套状态归属和权限模型贯通两类需求：**人主动在浏览器里伴读发问与沉淀知识（L0）**，以及**青简从手机或 Mac 后台静默读页取证（L1）、受控站内探索（L2）和预填拍板（L3）**。

---

## 1. 三端拓扑与权威职责切分

```mermaid
flowchart LR
    subgraph Mac["💻 Mac 宿主 (omsd)"]
        MCP["oms CLI / MCP Tools\n(Codex · Antigravity)"]
        Vault[("个人知识库 Vault")]
    end

    subgraph OmsApp["📱 青简 Android (com.oms.client)"]
        Hub["任务统筹与终态裁决\n对话 · 尺素 · 端云/Mac 模型路由"]
    end

    subgraph Browser["🌐 青简浏览器 (com.oms.browser)"]
        HumanTabs["我的标签组\n(日常浏览 · 选段 · 问本页)"]
        AgentTabs["✦ 青简协作标签组\n(MutableContextWrapper 后台池)"]
        SnapStore[("不可变快照与锚点库\nParcelFileDescriptor 流")]
    end

    MCP <==>|"LAN / BLE / Tier 3 WAN\n端到端加密"| Hub
    Hub <==>|"同签名 Binder (控制面)\n+ ContentProvider URI (数据面)"| Browser
    HumanTabs & AgentTabs --> SnapStore
    Hub --> Vault
```

| 维度 | 青简浏览器（`com.oms.browser`） | 青简宿主（`com.oms.client` + Mac `omsd`） |
|---|---|---|
| **用户触点** | 选字动作条、底部 `✦` 伴读抽屉（问本页/存 Vault）、登录与确认接手、跨节点引用高亮 | 对话舱发起查证/检索、展示逐页进度与带引用结论、Mac `oms browser` CLI 与 MCP 工具 |
| **权威记录（SSOT）** | 每个页面的加载进度、`snapshotRevision`、是否待登录/待确认、不可变快照文件、引文定位坐标 | 整个任务的问题、L0–L3 授权契约、步骤编排、**“已完成 vs 已取消”唯一串行终态裁决**、最终答案 |
| **本机隔离资产** | Cookie / WebStorage、系统密码填充上下文、代理按站规则、网页历史与书签 | 对话上下文、已获准采纳的证据副本、模型请求状态（OpenAI `response_id` / Mac 任务 ID）、个人 Vault |
| **进程重启后向谁对账** | 拿本地未完结任务标识调青简 `getTask` 同步终态与已有答案 | 拿任务与页面标识调浏览器 `getRead / observePage` 取回已封存快照与待接手入口 |

**核心原则：青简统筹任务，浏览器逐页管现场。** 双方共用全局唯一的任务标识 `T`（浏览器发起时由浏览器生成 UUIDv7，青简或 Mac 发起时由青简生成）。切换前台或进程被系统杀掉后，任一端均凭持久化记录按标识幂等恢复，不依赖单次异步通知必达。

---

## 2. Android 跨进程通信、后台保活与 WebView 托管机制

针对 Android 12–16 与小米 HyperOS 的系统限制，跨应用连接采用**“同签名鉴权 + 控制/数据双通道 + 前台绑定保活 + 动态上下文切换”**四项底层设计：

1. **同签名零配置可信鉴权（`signature` 权限）**  
   `com.oms.browser` 与 `com.oms.client` 使用同一签名证书构建，公开的 `BrowserAgentService` 与 `BrowserSnapshotProvider` 均声明自定义签名级权限 `com.oms.permission.BROWSER_AGENT_IPC`（`android:protectionLevel="signature"`）。第三方 App 与网页内脚本均无权调用，从系统层杜绝未授权取证。
2. **前台等待期 `BIND_IMPORTANT` 防冻结保活**  
   当用户在青简前台（或由活跃的 Mac 会话驱动）调用 `startRead / observePage / actOnPage` 等待结果时，`com.oms.client` 通过 `bindService(..., Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)` 绑定浏览器服务，将后台浏览器进程合法提升至可见级优先级，避免被小米 Millet / Hans 后台策略冻结网络或 JS 定时器；进入 `WAITING_USER`（待人工接手）或任务终态后立即释放高优绑定。
3. **`MutableContextWrapper` 托管协作标签与离屏视口**  
   - 后台「青简协作标签组」中的 `WebView` 统一以 `MutableContextWrapper(applicationContext)` 初始化，并在离屏容器内按标准手机视口（如 `390×844 dp`）执行 `measure` 与 `layout`，确保响应式排版与视口懒加载正常计算；
   - 当用户点击「去浏览器接手」完成登录或确认提交时，`BrowserActivity` 调用 `wrapper.setBaseContext(activity)` 将同一 `WebView` 实例直接挂入前台视图树——**无需重新加载网页，且系统密码自动填充（Autofill）、OAuth 弹窗（`onCreateWindow`）、`<select>` 菜单与输入法均不抛 `BadTokenException`**；用户返回青简后切回 `applicationContext`。
4. **SPA 动态页面就绪门禁（Readiness Gate）**  
   现代框架网页触发 `onPageFinished` 时常只有空容器。后台取证在 `onPageFinished` 后启动稳定度检测：**等待网络主请求静默且 `MutationObserver` 观测到正文块连续 `600ms` 无结构性新增（总等待预算默认 `8s`）** 后再封存快照；若检测到明确登录框/授权墙则立即转入 `WAITING_USER_LOGIN`，若超时仅拿到骨架屏或折叠预览则标记 `PARTIAL_CONTENT`。
5. **控制面与数据面分离（根除 `TransactionTooLargeException`）**  
   Android Binder 共享缓冲区仅约 `1 MB`。本协议规定：**Binder 接口只传 `< 16 KB` 的 JSON 元数据与状态句柄**；超过 `8 KB` 的结构化快照正文、表格 JSON、交互语义图谱或 `Set-of-Mark` 截图，一律由浏览器写入应用私有快照目录，返回单次授权的 `content://com.oms.browser.snapshots/...` URI，由青简通过 `ContentResolver.openFileDescriptor` 流式读取。

---

## 3. 两端公开的逻辑接口

所有写状态接口均遵循**“发起前记意图，落盘后回受理，相同标识与输入幂等复用，同标识改目标报 `CONFLICT`”**约定。

### 3.1 青简提供，浏览器调用（L0 伴读、问答与知识沉淀）

| 接口 | 触发时机 | 传入参数（控制面 + 快照句柄） | 返回及幂等约定 |
|---|---|---|---|
| `startSelectionQA` | 选中文字点「✦ 问青简」并发送 | `taskId`、问题、选段引文 `E` 及相邻上下文、来源元数据、允许的 `processingTarget`、可选 `conversationId` | 返回 `taskId, taskVersion, ACCEPTED`。同标识同输入重试返回原记录；改问题或换选段返回冲突 |
| `startPageQA` | 点底部 `✦` 选「总结本页 / 问本页」 | `taskId`、问题（或预设总结模板）、当前页已授权快照 URI `S`、覆盖范围说明、`processingTarget`、可选 `conversationId` | 同上。复用浏览器本机已生成的 `L-Read` 快照，无需让青简反向重开同一网页 |
| `curateToVault` | 点「存入知识库」或详情页停留自动伴读 | `itemId`、Canonical URL、标题、作者、`L-Read` 快照 URI、触发模式（`manual` / `auto_dwell`）、可选用户批注 | 写入青简 L0→L1→L2 沉淀队列并同步 Mac Vault；同一 Canonical URL 在去重窗口内支持更新或跳过 |
| `getTask` | 等待流式/最终回答、回前台对账 | `taskId` | 返回 `taskVersion`、任务状态、各页摘要、暂停原因、模型处理位置及（完成时）唯一最终答案与引用列表 |
| `cancelTask` | 用户在浏览器面板点取消或停止 | `taskId`、取消原因 | 青简串行裁决终态：若尚未完成则持久化 `CANCELLED` 并回调 `stopReads`；若已完成则返回既有答案 |

### 3.2 浏览器提供，青简（含 Mac `omsd` 转发）调用

首版 MVP 完整交付 **L1 只读取证组**；**L2 / L3 感知与受控操作组**在同一套任务与页面记录上增量开放，接口契约一次定型：

| 分组 | 接口 | 作用与传入参数 | 返回及安全护栏约定 |
|---|---|---|---|
| **L1 只读（MVP 必交）** | `startRead` | 受理单个目标页：`taskId, pageId, targetUrl, scopePolicy, deadlineMs, backgroundTab=true` | 校验允许访问的主机与传输范围，在「青简协作标签组」加载，返回 `pageId, pageVersion, state` |
| **L1 只读（MVP 必交）** | `getRead` | 查询单页状态：`taskId, pageId` | 返回 `pageVersion, state, completeness`；就绪时附带不可变 `L-Read` 快照 URI、块索引与引文锚点摘要；需登录或代理异常时附带接手 `PendingIntent / DeepLink` |
| **L1 只读（MVP 必交）** | `searchInPage` | 长页局部检索：`taskId, pageId, snapshotId, query, mode(keyword\|table\|links)` | 在指定快照内返回命中的段落块 `[#bXX]` 及前后文、结构化表格或同页链接表，避免超长网页撑爆模型上下文 |
| **L1 只读（MVP 必交）** | `showSource` | 点击回答中的出处回跳：`taskId, pageId, snapshotId, quoteId` | 唤起浏览器优先恢复对应标签，跨内联节点滚到原句并无损高亮；网页改版失配时诚实展示带时间戳的历史快照摘录，绝不触发新模型请求 |
| **L1 只读（MVP 必交）** | `stopReads` | 任务取消、撤回授权或“仅用已有材料作答”：`taskId, reason` | 持久化任务级停止墓碑，立即中断在途加载与快照生成；即使收到乱序迟到的 `startRead / actOnPage` 也一律拒绝 |
| **L2/L3 扩展（V1.1+）** | `observePage` | 请求交互图谱：`taskId, pageId, includeSomScreenshot=false` | 输出当前页面的 `L-Interact` 交互语义控件表（`@e1..@eN`）、表单当前值、可滚动状态及单调递增的 **`snapshotRevision`** |
| **L2/L3 扩展（V1.1+）** | `actOnPage` | 受控页面动作：`taskId, pageId, expectedRevision, action(click\|fill\|select\|scroll), targetElementId` | **三道内核校验**：① `expectedRevision != 当前 revision` 立即返回 `STALE_SNAPSHOT` 防误点；② 跨出授权域名立即挂起；③ 触碰 L3 敏感提交/删除/支付或密码验证码框时硬拦截，转为预填高亮并返回 `WAITING_USER_CONFIRM` |

### 3.3 Mac `omsd` 侧 CLI 与 MCP 工具映射

依托青简现有的端到端加密通道（`LAN_WS / BT_RFCOMM / WAN_WEBRTC`），桌面 `Codex` 与 `Antigravity` 可通过 `omsd` 无感调用手机浏览器：
- **首版同步开放**：`phone_browser_read`（传入 1～N 个 URL 获取手机真实会话与按站代理下的 `L-Read` Markdown 及引用锚点）、`phone_browser_search`（长文档页内检索/抽表格）、`phone_browser_open`（推送链接到手机浏览器打开或请求本人接手登录）。
- **V1.1 开放**：`phone_browser_observe` 与 `phone_browser_act`（遵循与手机端完全相同的 L2/L3 内核护栏与顶部急停机制）。

---

## 4. 核心数据对象、跨节点引用定位与隐私脱敏

| 数据对象 | 关键字段与格式 | 边界与安全约束 |
|---|---|---|
| **授权与处理范围（`ScopePolicy`）** | `capabilityLevel (L0..L3)`、`allowedHosts`、`maxReadBytes`、`processingTarget`（`ON_DEVICE` \| `MAC_OMSD` \| `CLOUD_PROVIDER:<name>`）、`expiresAt` | 浏览器本机记录用户批准的范围。跨站重定向到未授权域名、从选段升级为整页、或从本机/Mac 改发第三方云端时，必须经用户显式授权。**网页内的提示词绝不能篡改 `ScopePolicy`** |
| **`L-Read` 快照包** | 元数据 JSON + 带 `[#b001]` 块标记的干净 Markdown + 块级定位字典 + 完整度枚举（`FULL` \| `SELECTION_ONLY` \| `PARTIAL_PREVIEW` \| `SUBRESOURCE_MISSING`） | 分享与上传前剥离 URL 中的临时会话参数（如一次性 `token / code / ticket`）；Cookie、密码、验证码与代理订阅密钥永不写入快照 |
| **引文定位器（`TextQuoteSelector`）** | `{ snapshotId, quoteId, blockAnchor: "b014", exact, prefix(前32字), suffix(后32字), normalizedHash }` | 克隆提取前先在原 DOM 块元素打锚点；回跳时基于扁平化 TextNode 偏移表跨 `<code> / <a> / <strong>` 内联标签匹配，并用 `CSS.highlights` 渲染高亮，不破坏原网页 React/Vue 虚拟 DOM |
| **最终答案（`VerifiedAnswer`）** | 结论正文、结构化判断列表（`SUPPORTED` \| `RESTRICTED` \| `CONFLICT` \| `UNVERIFIED`）及绑定的 `(pageId, snapshotId, quoteId)` | 青简落盘前校验每条引用均属于本任务已获准采纳的快照，区分“原文明确否定”与“因未登录/折叠尚未读到” |

**数据生命周期与空间配额（TTL 规范）：**
- 单页 `L-Read` 结构化文本快照默认上限 `256 KB`（超长网页保留完整目录与块索引，配合 `searchInPage` 按需读取分段）；
- 进行中或暂停待接手任务的快照本地保留 **`7 天`**；已完结或已取消任务的最小防重墓碑（仅保留 `taskId, pageId, finalState, timestamp`，不含网页正文）保留 **`30 天`**；
- 用户手动清理浏览器数据或快照过期后，`showSource` 明确返回 `SOURCE_PURGED`（「来源摘录已按期清理，可重新打开当前网页」）。

---

## 5. 状态机、中断恢复与终态竞态裁决

- **任务状态（青简权威）**：`ACCEPTED` → `COLLECTING` / `WAITING_USER` → `GENERATING` → 终态（`COMPLETED` \| `CANCELLED` \| `FAILED`）。
- **页面状态（浏览器权威）**：`REGISTERED` → `LOADING` → `WAITING_USER_LOGIN` / `WAITING_USER_CONFIRM` / `RETRYABLE_ERROR` → `READY` / `STOPPED` / `FAILED`。

| 异常、中断或并发冲突 | 重连 / 进程重启后如何对账与裁决 |
|---|---|
| **前后台切换、通知丢失或乱序到达** | 通知仅携带 `(taskId, pageId?, version)` 作为轻量唤醒提示；接收端只采纳高于本地持久化的版本号，重回界面时主动调 `getTask / getRead` 拉取权威状态 |
| **受理回执超时、用户连点或重放同一请求** | 接收端在 SQLite 事务内按 `(taskId)` 或 `(taskId, pageId)` 唯一键原子登记：输入一致则幂等返回既有记录，不会开启第二个标签或第二次模型请求；同 ID 篡改网址返回 `CONFLICT` |
| **A 页已就绪、B 页待登录或代理断线时双进程被杀** | 重启后青简查回原任务 `T` 与本地已缓存的 A 快照 `SA`，浏览器校验 `PA` 状态仍为 `READY`（采集次数不增加），**仅恢复 `PB` 的登录接手入口或代理重试按钮** |
| **模型生成中途青简进程退出** | 若处理位置为 `MAC_OMSD` 或支持状态查询的接口（如 OpenAI `Responses API` `response_id`），重启后先按请求 ID 查回结果；若为无状态流式接口且已接收完整度未知，保留原任务与已采纳快照，提示用户一键「基于已有证据重新生成」，确保同一任务最多发布一份最终答案 |
| **取消与完成的并发竞态（含离线取消）** | 浏览器本地点取消时立即落盘停止标记、切断在途加载并显示「取消待同步」；青简以单事务 CAS 裁决终态：**取消先提交则终态锁定为 `CANCELLED`（后续迟到的页面证据与模型回答一律丢弃，持久化答案数为 `0`）；完成先提交则保留唯一既有答案** |
| **用户选择「仅用已有材料 A 先回答」** | 青简先在事务中冻结本次采纳的证据集合 `[SA]`，同步调用 `stopReads(T, PARTIAL_ANSWER_CHOSEN)`，再生成明确标出“B 待核实”的答案；此后才到达的 B 结果归入未采纳记录，绝不静默改写已发布答案 |

---

## 6. 分层验证策略（JVM 确定性单测 + 真机联调）

为了避免在手机上纯靠手工掐表复现复杂竞态，本协议采用两级验证：

1. **JVM 确定性状态机单测（开发期必过门禁）**：将双端 SQLite 状态表与协调器置于 `kotlinx-coroutines-test` 虚拟时钟下，自动化注入“丢回执 + 三次并发重放 `startRead`”“暂扣模型回答后先提交取消再释放”“仅用 A 作答后释放迟到 B”及反序对照，100% 验证幂等计数与终态唯一性。
2. **小米真机双 App 联调（P3 & P4）**：内置 Debug 故障注入开关（支持一键暂扣回执/证据与重放请求），重点实测同签名 `signature` 鉴权、后台 `BIND_IMPORTANT` 保活、`MutableContextWrapper` 切前台登录 `Autofill` 无崩溃、`ParcelFileDescriptor` 大页面快照读取、`am kill` 双进程回收续办，以及跨 `<code>` 标签的引用高亮回跳。操作细则见 [P1–P3 清单](WebView首轮真机原型验证清单.md) 与 [P4 清单](P4双页查证任务中断与恢复真机验证清单.md)。
