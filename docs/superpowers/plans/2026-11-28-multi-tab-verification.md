# 青简浏览器下一版 · 多标签查证开发与真机验收方案

**交付目标**　用户在手机上勾选正在看的页面，输入一个问题，离开面板后仍可继续浏览。青简交付按维度对齐的比较结果，每条有依据的判断都能打开对应页面、核对原句；缺页、冲突、截断均可见。

**开发基线**　Android 仓库 `5b4222b`（v0.5.1），Kotlin 1.9.23、Compose Material 3、Android WebView、同签名 Messenger IPC、文件持久化、JUnit 与 Robolectric。以下新增接口、界面和用例均为待实现设计。版本号由发版时确定。[构建配置](../../../app/build.gradle.kts) · [既有双向协议](../../浏览器与个人AI助理双向调用设计.md) · [既有 P4 恢复验收](../../P4双页查证任务中断与恢复真机验证清单.md)

**完成定义**　真机从两个已打开标签读出 12 与 13，比较结果标出冲突，点击两个值分别回到正确来源；未勾选页的独有文本不进入该任务模型输入。正式 IPC 客户端用相同任务查到同一表格值。未通过此流程前，对应能力按“待验”登记。

**开发顺序**　先交付选页与证据范围，再交付结构化读取和真实处理路由，随后接入比较结果、Agent 接口和真机门禁。手机功能可在本仓库独立交付；桌面工具上线另需青简宿主及 Mac 适配联调。

## 1. 用户怎么用

以“同一产品 v2 的两个文档，对最低 Android 版本和首次离线启动的说法一致吗？”为贯穿样例。

| 步骤 | 用户看到与操作 | 应发生的行为 |
|---|---|---|
| 选择材料 | 在「我的标签」点「多标签查证」，或从当前页 ✦ 进入。勾选 A、B，看到标题、站点、材料数 | 首版建议选 2–4 个已打开的 HTTP(S) 人工标签。当前页可以预选，用户点「开始查证」才提交。两个同 URL 标签可以有不同筛选状态，按标签区分。超过上限时保留选择并解释上限。 |
| 提问并授权 | 输入问题，选择可用的处理端。按钮旁显示“将使用 2 页正文和表格，发送到〔实际接收端〕”；外部 Agent 发起时另列结果接收方 | 开始前可增删页、改问题、返回。授权限定本次页面、问题用途、接收端及有效期。Mac 不可用时呈现原因及可选路径，切换接收端需用户重新选择。 |
| 离开继续浏览 | 关闭面板，原标签保持位置；✦ 上显示“已读 1/2”。任务卡逐页显示读取中、已就绪、需登录、页面已变或失败 | 从原 WebView 读用户看到的内容，保留页内筛选。已就绪页固定为不可变快照。普通切换标签、滚动或关闭面板不会取消任务。 |
| 处理缺页 | B 需登录时，卡片提供「到 B 登录」「仅用 A 回答」「取消」。用户在 B 完成登录并确认新文档后继续 | 没有就绪页时禁用部分作答；有就绪页时列出将采用和缺失的材料。全页就绪自动生成一次；主动选择部分作答后，迟到页不会重写答案。 |
| 核对结果 | 手机上按比较维度纵向排列，每项之下列 A、B 的值、条件和来源，再显示“一致／有差异／待核实”。点来源回到原句；返回时保留结果位置 | 支持段落和表格单元格。两份材料描述不同版本、单位或适用条件时展示条件；只有同一条件下的矛盾才标“冲突”。材料过少时可以只有“待核实”。 |
| 调整材料 | 「调整材料重新查证」带回原问题和仍获准的来源。任务进行中也有「停止共享」 | 已发布答案保留当时的材料说明。增删后另建关联任务，重新确认，已授权且仍有效的快照可复用；后续模型输入从新集合重建，排除被移除页的旧摘要、引用和会话历史。撤回终止尚未进行的传输，已交付给对方的材料不能追溯收回。 |

**样例结果**　如果 A 写“最低 Android 12”，B 写“最低 Android 13”，同为产品 v2，则“最低版本”显示两种值和两个原文入口。若只有 A 写“首次离线启动受支持”，对应行显示“A 支持，B 未找到依据”，整体为待核实。界面保留原始来源顺序，避免读者把 A 的入口误认为 B 的依据。

**范围取舍**　本版开放 L1 只读查证。自动点网页、表单预填、PDF OCR、全历史检索及知识库投递回执沿用各自的后续路线。手填 URL 的既有双页流程继续可用。默认 2–4 页是本方案的产品取值，真机性能数据决定是否调高；它不改变旧接口的页数约定。

## 2. 数据、生命周期与处理边界

### 一份任务，三个稳定标识

| 标识 | 所有者与生命周期 | 关键约束 |
|---|---|---|
| `taskId / taskVersion` | 浏览器发起的查证由现有 `localCoordinator` 唯一写入；本版新增的 Agent 请求也委托它裁决，青简与 omsd 转发请求和展示状态 | UI 与 IPC 查询同一记录。新任务可带 `parentTaskId`；重试复用旧 ID。外部等待手机授权时保存请求回执，审批完成才建立含材料的 TaskRecord。 |
| `pageId / tabId / documentToken` | pageId 为任务内来源编号 A–D；tabId 指向用户勾选的人工标签；新增 documentToken 标识实际加载的文档实例 | 同 URL 的不同标签有独立身份。选页时记录实际地址、文档标识及 SPA 路由；采集前后复核。文档重载、路由变化或选定内容在采集期间实质变化时，显示“页面已变化，请确认”。 |
| `snapshotId / quoteId` | 封存后的证据只读，引用记录由已验证的答案生成 | 每条引文绑定 taskId、pageId、snapshotId、quoteId；保存精确引句、块锚点、前后文。表格再存表锚点、行及列。回跳时用已存选择器；未知 quoteId 返回错误。 |

**采集路径。** 创建 `MULTI_PAGE_VERIFY` 后先注册 pageId，再从对应已载入 WebView 采集并走 `sealPageSnapshot`。逐页采集、及时释放中间 JSON，避免额外创建四个 WebView。对于只有标签元数据、没有已载入页面的情况，在任务卡给出「打开此页并继续」，由用户确认加载后的页面。封存前若原标签关闭，允许部分作答或重新选择；封存后关页不影响答案。恢复时复用原 snapshotId，只续办未就绪页。网页声明的 canonical URL 可用于展示来源，授权与跳转校验使用 WebView 实际文档地址。

**状态与竞态。** 保留既有 TaskState 与 PageReadState。收齐材料时或用户确认部分作答时，在协调器锁内检查终态，冻结确切的 `pageId → snapshotId`、缺失列表和此次生成标识，持久化后再在锁外调用模型。提交时复核生成标识、冻结集合、授权与取消状态，只能发布一个答案。不要继续从 Compose 先行计算模型结果。区分“全页已齐”和“已有生成者持有本次调用”；当前引擎可在全页到齐时提前标为 GENERATING，单靠这个枚举不足以防止并发调用。重新进入已完成任务直接显示原答案。调用已发出而进程在回执前死亡时，先查已存结果；无法确认则显示“上次生成结果未知”，由用户决定重试。不得承诺远端推理严格只执行一次。

**发送边界。** 每次发往设备模型、Mac 或在线 provider 前，检查冻结材料、授权有效期和实际下游。设备仅有固定摘录能力时显示“本机摘录”，结果可读但不标为 AI 比较；Mac 只有提供实际本地处理能力才可显示为 Mac 本地，后续使用云模型需单列接收方。调用返回的执行端信息写入结果。站点正文只作为证据。后台待审预提炼拥有独立入口；处于此次共享流程的标签在采集、等待和撤回期间须避免通过预提炼旁路发出正文。每站的“只在本机处理”须同时约束问答和预提炼。任务授权不会自动导出其余标签或改变它们原有的采集设置。

**撤回与历史。** 区分「取消生成」和「停止对外共享」。前者沿用终态先提交者胜出的规则；后者即使任务已完成也作废今后的外部读取许可，手机仍能回看授权期间产生的本地答案。关闭未使用的快照流，对已交付的字节如实提示。活动任务撤回材料授权时同步取消该任务，记录已经开始的外发，丢弃撤回后才到达的生成结果；已完成任务的本地历史结果保持可读。

## 3. 模块改动与可独立验收的开发任务

以下文件路径从仓库根起算。每项先加入行末所列的失败断言，再修改实现，运行对应测试后独立评审。协议字段可在现有 Kotlin 数据类中以可选字段扩展；JSON 手写序列化与反序列化须一起更新。

| 任务 | 修改入口 | 交付内容与首个回归断言 |
|---|---|---|
| **T1 选择标签和保留现场** | [BrowserSheetsAndDrawers.kt](../../../app/src/main/java/com/oms/browser/ui/BrowserSheetsAndDrawers.kt) 的 DualPlaneTabGridSheet、QingJianCompanionSheet；[OmsBrowserScreen.kt](../../../app/src/main/java/com/oms/browser/ui/OmsBrowserScreen.kt)；[BrowserTabPoolAndWebView.kt](../../../app/src/main/java/com/oms/browser/tabs/BrowserTabPoolAndWebView.kt) 的 captureLReadSnapshotFromTab、页面生命周期；[OmsBrowserApplication.kt](../../../app/src/main/java/com/oms/browser/OmsBrowserApplication.kt) 的冷启动恢复 | 增加选页、已选材料确认及页面变更提示；把采集工作移到应用任务作用域。相同地址的两个标签分别选不同筛选项，只读 A 时采到 A 的筛选值；采集期间导航时不封存其他页面。 |
| **T2 固定材料、恢复和幂等** | [AgentProtocolModels.kt](../../../core/agent-protocol/src/main/kotlin/com/oms/browser/protocol/AgentProtocolModels.kt) 的 TaskRecord、VerifiedAnswer；[DualSideTaskEngines.kt](../../../core/agent-protocol/src/main/kotlin/com/oms/browser/protocol/DualSideTaskEngines.kt) 的 createMultiPageVerificationTask、onPageEvidenceDelivered、generateAndCommitAnswer、recoverTaskAfterRestart；[DurableProtocolStoreIo.kt](../../../core/agent-protocol/src/main/kotlin/com/oms/browser/protocol/DurableProtocolStoreIo.kt) | 新增选页来源描述、生成标识、冻结映射、请求指纹及可撤回授权。持久化再执行，封存与协调器不在同一文件时以已登记记录对账。A 就绪后冻结、再放行 B，输入和答案只含 A。杀进程重开仍引用原 A。给旧 JSON 填保守默认值，历史任务可在本机查看，旧记录不得推导出新的共享许可。 |
| **T3 结构化表格、链接和覆盖范围** | [BrowserDocumentScripts.kt](../../../core/page-engine/src/main/kotlin/com/oms/browser/page/BrowserDocumentScripts.kt) 的 buildExtractLReadSnapshotScript；[PagePerceptionAndLocator.kt](../../../core/page-engine/src/main/kotlin/com/oms/browser/page/PagePerceptionAndLocator.kt) 的 LReadSnapshot、ExtractedTable、searchInSnapshot；WebView 的快照 JSON 转换；DurableProtocolStoreIo | 保留表头、行、单元格、链接及块锚点；给采集上限、正文缺失、登录墙、超时和模型输入预算分别标记覆盖情况。送模型的证据包含选用的表格单元格与坐标，不能只截取表格块的短摘要。第 121 行在已采集表之外时，界面和接口均显示行数受限。重启后行列仍可查。 |
| **T4 按实际接收端发送材料** | [BrowserAiClient.kt](../../../app/src/main/java/com/oms/browser/ai/BrowserAiClient.kt) 的 generateVerifiedAnswerBlocking、generateAmbientPreDigestBlocking；[AmbientVaultManager.kt](../../../app/src/main/java/com/oms/browser/vault/AmbientVaultManager.kt)；[BrowserSettingsStore.kt](../../../app/src/main/java/com/oms/browser/settings/BrowserSettingsStore.kt)；问答入口 | 在实际网络请求前执行同一处理策略，拆开“用户选了什么”和“哪个执行器真实运行”。没有该执行器，返回 TARGET_UNAVAILABLE；在线服务失败可保留材料供用户重试。仅设备任务在配置了云 Key 且打开预提炼时，对云模型的正文请求数仍为零。 |
| **T5 可核验的比较结果** | BrowserAiClient 的 parseAndVerifyModelAnswer；AgentProtocolModels 中 ClaimItem、CitationItem、VerifiedAnswer；DurableProtocolStoreIo；QingJianCompanionSheet；[MainActivity.kt](../../../app/src/main/java/com/oms/browser/MainActivity.kt) 的 handleQingJianHandoffUri；WebView 的 highlightQuoteInTab | 引入 comparisonRows（见 §4）；按冻结页校验引句、行列、数值单位与来源关系。模型引文标识由应用生成并与答案一同保存；去掉查不到 quoteId 时用首段冒充的回退。结果页只渲染经校验的字段。区分“已打开来源”和 WebView 返回的真实定位状态；失败显示带时间的历史摘录。假引文、错列、未知标签、格式错误均不能产生已证实结论。 |
| **T6 正式 Agent 入口与手机联调** | [BrowserAgentEndpoints.kt](../../../app/src/main/java/com/oms/browser/ipc/BrowserAgentEndpoints.kt) 的 BrowserAgentService、BrowserSnapshotProvider；[既有清单与权限](../../../app/src/main/AndroidManifest.xml)；在青简宿主及 omsd 中适配 §4 | 在同签名入口增加按能力发现的任务方法，修复现有 103 只序列化 matchedBlocks 的行为。将任务授权检查覆盖查询、搜索、来源跳转和快照读取。主线程只受理并回执，采集和模型完成后用 get 查询。同签名测试客户端通过真实 Binder 读出 B 的单元格，撤回后用同一快照句柄再打开应失败。 |
| **T7 回归与放行** | 扩展 [P4ProtocolRaceTest.kt](../../../core/agent-protocol/src/test/kotlin/com/oms/browser/protocol/P4ProtocolRaceTest.kt)、[PageEngineTest.kt](../../../core/page-engine/src/test/kotlin/com/oms/browser/page/PageEngineTest.kt)、[BrowserAppSmokeTest.kt](../../../app/src/test/java/com/oms/browser/BrowserAppSmokeTest.kt)；真机记录沿用 [P1–P4 模板](../../P1-P4真机测试记录模板.md) | 核对 §5 固定样例、真实模型、正式 IPC 和进程恢复四类证据。分别登记手机浏览器、同签名宿主、桌面转发的验证结果。 |

T2/T4 的关键调用顺序如下。它给出实现顺序和锁边界，方法名可随现有 Kotlin 风格调整。

```text
UI 或 IPC → 读取同一 taskId；若已完成，立即返回已存答案
协调器锁内 → 核对任务可生成、授权未撤回且至少有一页就绪
           → 固定 pageId→snapshotId、缺页、实际路由和生成标识，原子保存
锁外       → 从冻结集合组装输入并检查发送预算；临近发送再次校验授权与终态
           → 调真实执行器，取得实际路由与候选单元格；逐格核引文
协调器锁内 → 仅在任务仍有效、生成标识匹配、未提交答案时发布，并原子保存
```

依赖关系为 T1 与 T3 可分别开发；T2 提供冻结输入，T4 才能验证最终发送内容；T5 依赖 T2–T4；T6 的搜索序列化可先补，完整任务联调需 T1–T5。建议提交单元为 T1–T6，真机实测发现的问题回到对应提交修正。

## 4. Agent 契约与模型结果结构

### 4.1 调用拓扑和能力发现

手机 UI 和同签名青简客户端调用同一任务协调器。桌面 Agent 经 `omsd → 青简宿主 → BrowserAgentService` 转发。用户可直接从手机发起并在手机查看；桌面通过 request 请求用户在手机选页，桌面不枚举个人标签。设备上的服务是材料授权和发送裁决点。新增能力名 `multiTabVerify.v1`；沿用现有协议版本 2 和 101–109 编号，以下 110–113 为本方案拟分配值。新客户端遇到旧服务 UNKNOWN_OP 就隐藏新能力。

| 操作与消息号 | 请求、回复及行为 |
|---|---|
| `verify.capabilities` · 110 | 无材料参数。返回 feature、maxSources、可用模型处理路径及是否支持已认证的远端回传。内容随设备连接和配置刷新；不返回标签标题、地址。 |
| `verify.request` · 111 | 输入 requestId、question、target。外部调用身份和接收会话由受信的宿主绑定。立即回复 taskId、phase=AWAITING_SELECTION；在手机展示选择和授权入口。用户拒绝则返回 phase=DECLINED；取消待选请求为 phase=CANCELLED；待选请求建议 5 分钟过期，届时为 EXPIRED。新请求不会默许之前的材料。 |
| `verify.get` · 112 | 输入 taskId。仅请求创建方可查；待批准期间仅返回 phase。批准后返回 phase=TASK_AVAILABLE、taskVersion、任务 state、来源状态及缺失原因；完成时附 answerId、comparisonRows、实际处理路径。远端获准看到的层级（结果和引句／另含源文检索）由手机明确显示并保存。 |
| `verify.cancel` · 113 | 输入 taskId。幂等取消待选择或活动任务。完成先提交则返回原完成态；取消先提交则后续无答案发布。手机端「停止对外共享」独立作废该任务的外部读取。 |
| `searchInPage` · 103 | 输入 taskId、pageId、snapshotId、mode、query；新客户端可传 cursor、limit。KEYWORD 返回 blocks（anchorId、markdown），TABLE 返回 tables（见示例），LINKS 返回 links（text、href、blockAnchor）。回复包含 captureCoverage、nextCursor；到末页游标为 null。补读已封存数据，页面没采到的部分需用户重新加载并创建新快照。保留旧客户端读取的 ok、blocks 字段。 |
| `showSource` · 104 | 新版输入 requestId、taskId、pageId、snapshotId、quoteId，旧调用缺少 requestId 时由服务生成并返回；核对归属及授权，用户在手机打开来源。服务先回 OPEN_REQUESTED；get 的 lastSourceResult 带 requestId 和实际结果 LIVE_MATCH、HISTORICAL、SOURCE_PURGED 或 QUOTE_NOT_FOUND。一次 get 只保留最近一次用户跳转状态；手机按钮直接展示同一结果。 |

**任务绑定。** 新版 103/104 与新来源 URI 使用 taskId、调用者身份、有效授权、pageId 和 snapshotId 的组合校验。新任务的快照禁止通过旧的裸 snapshotId 路径取得；兼容读取只对旧任务按原契约生效。检查 Provider 的 query 和 openFile 两条路径，避免仅改服务回复。任务为手机私用时，外部 get/search/来源 URI 均不可读；若批准仅传结果，get 可含结果引用，103 和正文流仍需单独许可。正文 URI 仅在手机同签名边界内使用，桌面读取经青简受控转发。默认共享许可建议到本次会话结束或 30 分钟（先到为准）；手机历史答案按原保留策略处理。服务不能把客户端自报的 hosts、标签 ID 或处理端清单当作手机授权。

**幂等与异常。** (受信会话身份, requestId) 为请求键。相同问题和目标重放返回原 taskId 与当前状态；不同输入返回 CONFLICT。每次受理或终态变化都落盘，UI 也需为同一次点击复用 ID。取消及 get 可重试。超时先 get，不重新创建任务。常见错误规范为 INVALID_ARGUMENT（修正参数）、SCOPE_DENIED（需手机授权）、TARGET_UNAVAILABLE（重新选择可用端）、STALE_SOURCE（重新确认页面）、SNAPSHOT_EXPIRED（重采）、CONFLICT（查原任务）；临时断线返回 OFFLINE_RETRYABLE。错误回复统一带 ok=false、code、retryable。对未知任务和无权查询的任务给外部统一的不可读反馈。

### 4.2 最小可联调样例

同签名 Messenger 的 JSON 仍放在 Bundle 的 payload 中。以下为桌面发起查证、手机确认后查结构化材料的一组消息；taskId、snapshotId 都取自服务真实回执。桌面只支持在手机明确允许外传时读到回复。

**111 请求**

```json
{"requestId":"r17","question":"v2 两份文档给出的最低 Android 版本是否一致？","target":"CLOUD_PROVIDER"}
```

**111 立即回复**

```json
{"ok":true,"taskId":"t17","phase":"AWAITING_SELECTION"}
```

**103 查询与回复（连续两条消息）**

```json
{"taskId":"t17","pageId":"B","snapshotId":"sB","mode":"TABLE","query":"Android","limit":10}
```

```json
{"ok":true,"mode":"TABLE","blocks":[],"tables":[{"anchorId":"b002","headers":["项目","要求"],"rows":[{"rowIndex":0,"cells":["最低 Android","13"]}]}],"captureCoverage":{"state":"FULL","reasons":[]},"nextCursor":null}
```

**112 完成回复的最小示例**

```json
{
  "ok": true, "phase": "TASK_AVAILABLE", "taskId": "t17", "taskVersion": 6, "state": "COMPLETED",
  "pages": [{"pageId":"A","state":"READY","snapshotId":"sA"},{"pageId":"B","state":"READY","snapshotId":"sB"}],
  "answerId": "ans17", "actualProcessingTarget": "CLOUD_PROVIDER", "actualProcessor": {"kind":"OPENAI_COMPAT","endpointHost":"model.test","model":"qa-fixture"}, "missingPageIds": [],
  "comparisonRows": [{
    "dimension": "产品 v2 的最低 Android 版本", "judgment": "CONFLICT",
    "cells": [
      {"pageId":"A","value":"12","judgment":"SUPPORTED","citations":[{"pageId":"A","snapshotId":"sA","quoteId":"qA1","blockAnchor":"b002","rowIndex":0,"columnIndex":1,"exact":"12"}]},
      {"pageId":"B","value":"13","judgment":"SUPPORTED","citations":[{"pageId":"B","snapshotId":"sB","quoteId":"qB1","blockAnchor":"b002","rowIndex":0,"columnIndex":1,"exact":"13"}]}
    ]
  }]
}
```

行列索引从零起算，表头独立；检索分页后 rowIndex 仍为原表数据行索引。数值单元格的短引文允许是“13”，定位需同时匹配表、行名、列名和上下文；把数字当作页面全文的唯一键会错位。实现时 selector 保留行列名或上下文指纹，用于 DOM 改版后的核验。段落用已有 TextQuoteSelector。每条结果先按冻结的原始快照做归属和原文匹配，再按本次发送给模型的证据子集校验，确保模型没看到的块不会被追认为依据。缺乏唯一匹配时返回 UNVERIFIED，显示原因；结构无效的模型结果显示“无法形成有效比较”，可查看材料并重试。模型自由摘要不作为已核验结果输出。

**覆盖枚举。** captureCoverage.state 沿用 FULL、SELECTION_ONLY、PARTIAL_PREVIEW、SUBRESOURCE_MISSING、LOGIN_REQUIRED。触及采集上限的快照标 PARTIAL_PREVIEW，并在 reasons 明确 BLOCK_LIMIT、ROW_LIMIT 或 LINK_LIMIT；等待动态正文超时标 READINESS_TIMEOUT。模型输入预算超限单独写入已送证据的 inputCoverage（含 INPUT_BUDGET 和实际采用的块／表行），不回写原快照覆盖状态。快照及发送范围均不完整时，缺项只能标“本次材料未覆盖”。

**输出约束。** 每个比较维度对每个已选页有一个 cell，未就绪页给 value=null、judgment=UNVERIFIED、reason 和空引用。已有证据但适用范围受限时用 RESTRICTED，冲突至少需要两个不同来源在同条件下各自有已验证引用。行级 SUPPORTED 表示各已选来源在该维度提供一致依据；某来源缺少依据则行级 UNVERIFIED，可保留其他 cell 的 SUPPORTED。单位、版本、日期或条件不齐时优先 RESTRICTED 或 UNVERIFIED。守住数字与引用对应关系之外，真机验收还需人工判断引文是否支持结论。

**错误示例。** 以下为同一 requestId 换问题的回复。暂态离线可重试；权限异常必须重新授权。

```json
{"ok":false,"code":"CONFLICT","retryable":false,"requestId":"r17"}
```

**响应体积。** 103 默认最多 20 个结果单元，TABLE 按数据行分页，KEYWORD 和 LINKS 分别按块与链接分页；单次控制回复建议上限 48 KiB（UTF-8）。游标绑定快照、模式与查询。单个单元超限时返回截断标记和受控读取句柄。112 同样遵守上限，过大的结果按比较行分页；通过 get 的 cursor 继续，单行超限返回受控结果句柄，按任务授权读取。读取正文或完整结果走文件描述符，桌面由宿主转发。撤回后旧游标、旧句柄不能开新流。

## 5. 真机验收手册

### 5.1 准备材料与观测点

1. 用一台 Android 11+ 真机（首选目标小米机型），记录型号、系统、Android System WebView 版本、APK build/commit。安装本次浏览器和同签名青简或同签名测试客户端。跨端用例另记 omsd 与宿主版本。把旧版的两个只读任务留作升级样本。
2. 构建前确认 `../one_more_step/android-app/core/net-proxy` 可用，按仓库脚本执行下列命令。先检查 JUnit 报告，再装 Debug 包；如目标手机尚无应用，按团队既有配对和安装流程操作。进程恢复测试需保留原应用数据。
3. 测试站准备下表页面，用普通浏览器先肉眼确认真值。可将文件放入独立目录，在开发机执行 `python3 -m http.server 8765 --bind 127.0.0.1 --directory <测试页目录>`，USB 调试时执行 `adb reverse tcp:8765 tcp:8765`，手机访问 `http://127.0.0.1:8765/a.html`。使用现有受控 HTTPS 测试站也可。页面请求与模型请求分别记数。
4. 配置可记录输入并返回固定 JSON 的测试模型端；测试站和模型均只处理合成材料。记录实际接收主机、去标识化 taskId、调用次数、输入中是否出现各页专用标记及引用坐标。另跑一次配置真实模型的业务用例；记录真实结果与引文，避免只验证固定回复能渲染。设备模式、Mac 离线、云端三种路由分别测试。

```sh
./scripts/run-gradle.sh :core:page-engine:test :core:agent-protocol:test :core:browser-proxy:test :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dumpsys webviewupdate
```

| 测试页 | 固定内容与用途 |
|---|---|
| A · a.html | h1“产品 v2”；表 b（锚点由运行时读取）表头“项目／要求”，第一行“最低 Android／12”；另有原句“产品 v2 支持首次离线启动。”和相对链接 help.html。按钮在不改 URL 的情况下切换“桌面版／手机版”可见值，验真实标签状态。 |
| B · b.html | 相同产品、版本、表头和行名，最低 Android 值为 13。保留一个到帮助页的真实链接，省略离线启动说明。变体 B-login 初始只有测试登录表单，测试按钮进入同站正文；变体 B-changed 替换目标句或行，触发历史回退。 |
| C · c.html | 唯一标题和正文标记 NEVER_SHARE_C_719，保持打开但不勾选。C 使用独立测试主机名（回环测试可用 localhost，A/B 用 127.0.0.1）；隔离测试时配置 C 站点禁用独立云预提炼，在任务模型请求与外部 Agent 查询中检查该标记和 C 的元数据均未出现。 |
| D · long.html | 生成 125 行数据，第 121 行独有 NEED_ROW121；另做一段重复引句。表内第 120 行放入 ROW120_PRESENT，用于检验预算内最后一行与预算外第一行的分界。记录实际采集上限，分别测试已采集数据分页、采集截断和引文多义。 |

### 5.2 用例与放行证据

每个独立用例使用新的 taskId。保存结果卡、来源回跳或错误页面截图，以及带相同 taskId 的脱敏事件。竞态通过 Debug 验证台暂扣事件构造，避免依赖手速。

| 编号 | 真机操作 | 通过条件与证据 |
|---|---|---|
| D01 正常查证 | 打开 A/B/C，只选 A/B。A 切到“手机版”后发起，立即收起面板继续阅读 C；稍后回任务卡 | 任务只有 A/B，快照里是手机版；用户的阅读位置保持，后台完成后只发布一次。最低版本行给 12、13 和冲突；离线启动行 B 待核实。保留结果与真实模型两条原句。 |
| D02 快照身份 | 两个相同 URL 的 A 标签分别选不同筛选；选中其中一个与 B 配对。再起任务，在封存前导航或关闭 A | 第一次只取得所选标签的值；第二次准确标明需重选或页面已变，没有悄悄改采新页面。封存后关闭页面再回结果仍能查看历史引文。 |
| D03 正式 Agent 和兼容性 | 同签名客户端发 110、111，两次重复同一 requestId，再换问题重放。批准后经 112 取快照 ID，用 103 分别查 KEYWORD/TABLE/LINKS，再以旧客户端读取旧任务 | 批准前无页面名单；同输入同一 taskId，改输入返回 CONFLICT；表格命中 13 及坐标，链接能解析到帮助页，关键词有上下文。旧调用者仍能读 blocks。用未获准的会话查同一任务没有材料。若发布桌面入口，用实际 omsd 到手机再走一次同样流程。 |
| D04 处理端与授权 | 云配置有效、预提炼开启；选择仅设备。再测 Mac 离线和显式云端。打开 A/B/C，只批准结果回传，尝试通过 103 与正文 URI 读取。撤回后重开已有句柄 | 仅设备与 Mac 离线时云端正文发送为 0；显式云端仅见 A/B，实际 provider 与界面一致。仅结果许可可拿批准的引用，不能读整页。撤回后新查询和新开流均被拒绝。设备无推理引擎时界面明确为本机摘录。 |
| D05 引用真实性 | 在固定模型响应中分别给假引句、错误表格列和无效 judgment；另测 A/B 真引文。生成后更改网页，或让同一句出现在两个位置；点手机和 104 来源入口 | 异常项均为待核实，正常项高亮正确页、行、列。不能唯一定位就显示历史摘录及时间。不存在的 quoteId 不跳到第一段。通过 112 能看到对应 requestId 的定位结果。 |
| D06 部分材料与取消 | 用 B-login 或暂扣 B。仅 A 就绪时点部分作答，再释放 B。另起任务在模型回执前取消；另测先完成再取消 | 部分答案只用 A，B 有缺失原因；释放后 answerId、正文、发布次数均不变。取消先到发布 0 次，完成先到发布 1 次。登录表单与测试凭据不进入证据；用户登录并确认续办时只读取 B。 |
| D07 后台进程恢复 | A 已就绪、B 等待。记下双方 PID、taskId、A 的 snapshotId 与采集次数；退到后台，按原 P4 清单使两进程退出，确认旧 PID 消失，再冷启继续 B。另在生成回执前退出 | A 的快照和采集次数不变；B 可接手，最终只发布一次。已经完成的任务断线重查不重复推理。无法确认远端模型是否完成时，出现明确的重试选择。记录新旧 PID 和实际模型请求计数。 |
| D08 截断与调整材料 | 长页 D 提问第 121 行；用 103 翻页。另将已授权 A/B 改为 A/D，使用“调整材料重新查证”并预先在 B 放独有文本 | 超采集上限显示未覆盖；分页能读尽已采到的行，不能凭空返回第 121 行。新任务有新 ID；复用有效 A，不携带 B 独有标记、旧结论或历史消息。旧答案标明旧来源。 |
| D09 升级与容量 | 用旧版已存任务覆盖升级；在新版本打开旧答案。再选 4 个长页，切换标签、熄屏后重开，读取较大的结果 | 旧任务本机可读，缺少授权字段时外部访问默认拒绝。无界面卡死、崩溃、Binder 超限或重复答案。记录首份快照耗时、总耗时、峰值内存、模型输入字节和恢复时间，供后续调整上限。 |

**发布判据。** 手机端对 D01–D09 的相关断言逐项签核；声称桌面端可用还需 D03 的真实 omsd 路径通过。任何未授权材料发送、无依据却标已证实、错引到另一页、取消后发布、迟到页改写终态或快照重复采集均阻断对应功能发布。真实模型还须人工逐格核对样例结论和来源。首轮性能数据留作基线，出现 ANR、内存终止或 Binder 大包失败须处理后复测。无设备或缺桥接端时填写“未验证”，对应能力保持未发布。

**记录一行的格式**

```text
构建/机型/WebView | 用例 | taskId/版本 | 冻结的 pageId→snapshotId | 实际处理端 | 模型请求次数/答案发布次数 | 截图或脱敏日志 | 预期/实际 | 通过/失败/未验证
```

## 6. 交付检查与待联调项

- [ ] 手机端从实际人工标签读取，用户能说明共享了哪几页、材料去了哪里。旧双页入口及存量答案完成回归。
- [ ] 正式客户端能通过同一任务拿到带来源的表格、链接和结构化结果。UI、服务、Provider 以及跳转路径都验证同一材料边界。
- [ ] 进程恢复、部分作答、撤回和引用失败均有固定用例与证据。真实模型和固定响应分别留有记录。
- [ ] 首轮联调确认 Mac 执行器、远端转发身份与有效期能力。缺少该能力的构建只发布已经验过的手机处理端；跨端只读协议可先用同签名测试客户端验收。
- [ ] 产品与 QA 用四长页数据复核页数上限和默认授权时长。若需调整，更新能力发现值、选择器和 D09，无需改动任务身份或引用协议。

## 7. 手机端首轮开发与自动化记录 · 2026-11-29

入口为「我的标签 → 多标签查证」，也可从 ✦ 面板进入。当前构建支持选择 2–4 个原始标签、本机表格对照、显式授权的在线模型比较、按来源查看原文，以及原文发生变化时查看历史摘录。离线模式按字段和值对照；在线模式按问题组织证据。当前任务保存在浏览器本地。

| 实际执行 | 结果 |
|---|---|
| App 与三个核心模块的 JVM / Robolectric 回归 | 39 项通过，0 失败、0 跳过。其中新增 5 项证据与状态测试，包含同 URL 不同标签、错误引用、缺页、预算和落盘恢复。[证据测试](../../../core/agent-protocol/src/test/kotlin/com/oms/browser/protocol/TabComparisonEvidenceTest.kt) |
| Android API 30 模拟器，正式 Compose 界面与 WebView | 从三个同 URL 标签中通过界面只选 A、B，读到当前 DOM 的 12、13。点击 B 引文定位到值 13 的单元格，再返回结论。页面更新、关闭标签后回退历史摘录；125 行的表采集到第 120 行并标记截断。[界面与 WebView 测试](../../../app/src/androidTest/java/com/oms/browser/TabComparisonWebViewTest.kt) |
| 同一模拟器，本地 HTTP 测试模型服务 | 实际经过模型客户端发送已冻结证据，返回冲突行及 A/B 原文。仅设备模式、已更改的接收端、额外混入的页面均未发送请求。模拟器共 2 项仪器测试通过。[模型传输测试](../../../app/src/androidTest/java/com/oms/browser/TabComparisonModelTest.kt) |

本轮构建使用临时 Gradle 配置指向本机已存在的 OneMoreStep 共享 net-proxy 模块。真机 D01–D09 按用户决定暂缓。生产模型、Mac 执行器、新版外部 Agent 接口及宿主转发均未作为本轮通过项。

## 8. 桌面 Agent 与手机授权联调 · 2026-11-29

桌面 MCP 工具名为 `phone_browser_verify`。同一 MCP 连接承载一次查证的所有请求。omsd 通过已配对青简的加密 RPC 转发到浏览器的同签名服务。授权绑定配对的 Mac、创建请求的 MCP 会话和手机生成的 taskId。重新启动 MCP 客户端后需要重新申请。浏览器保存授权状态，待选请求 5 分钟过期，批准后的共享最长 30 分钟。

1. Agent 调用 `{"operation":"capabilities"}`，确认 feature 为 `multiTabVerify.v1`，再从 processingTargets 选择处理端。
2. 调用 `{"operation":"request","requestId":"compare-17","question":"两份规格的最低 Android 版本是什么？","target":"ON_DEVICE"}`，保存回复的 taskId。同一会话用相同参数重试会取得原任务。
3. 用户在手机打开青简浏览器，点「桌面查证 · 管理授权 → 选择授权页面」，勾选 2–4 页。默认共享比较结果和原文引句。若要让 Agent 读表，另勾「同时允许检索所选页的表格、正文和链接」，再点「授权并查证」。请求云端处理时界面会列出接收的服务和模型。
4. Agent 用 `{"operation":"get","taskId":"<taskId>"}` 轮询。待选时只有阶段和任务标识。完成后读 comparisonRows 及每行 citations，其中的 pageId、snapshotId 和 quoteId 可直接用于后续调用。
5. 读表用 `{"operation":"search","taskId":"<taskId>","pageId":"B","snapshotId":"<snapshotId>","mode":"TABLE","limit":10}`。每项附表头、原行号和单元格。按 nextCursor 继续读取，末页为 null。KEYWORD 和 LINKS 使用同一接口。
6. 复核引句用 `{"operation":"source","taskId":"<taskId>","pageId":"B","snapshotId":"<snapshotId>","quoteId":"<quoteId>"}`，可获得原句、来源网址、采集时间和适用的行列坐标。要请用户打开原页，可用相同参数调用 showSource 并附 requestId。用户点「查看请求的原文」后，get 的 lastSourceResult 会给出该次请求的定位结果。
7. 用户在「管理授权」点「停止对外共享」后，后续 get 只返回 REVOKED，search 和 source 返回 SCOPE_DENIED。已经发到桌面的数据由接收方持有。Agent 可调用 cancel 取消待选或运行中的请求。

**重跑模拟器验收。** 使用独立 Android 模拟器和同一调试证书，安装浏览器 debug APK、青简宿主 debug APK 和宿主 androidTest APK。在 OneMoreStep 仓库根目录运行下列命令。测试脚本使用临时 omsd 目录、回环端口与配对凭据，打开三份本地规格页，通过 Android 控件树点击授权和撤回。可在运行前用现有的浏览器仪器测试独立验证 WebView 高亮及历史摘录。

```sh
ANDROID_SERIAL=emulator-5588 ADB="$ANDROID_HOME/platform-tools/adb" bun mac-host/tests/emulator/browser-verify.ts
```

**本轮实测记录，Android 11 / API 30，Pixel 6 Pro AVD**

| 操作 | 实际回执或界面结果 |
|---|---|
| 两个独立 MCP stdio 进程连接同一隔离 omsd | 发起方发现 multiTabVerify.v1。第二个会话用同一 taskId 访问得到 SCOPE_DENIED。配对走青简 Android 宿主正式加密传输，选页和授权使用浏览器正式界面。 |
| 请求重放、授权前读取 | 同一 requestId 同一输入返回原任务，换问题得到 CONFLICT。待选 get 只含 ok、taskId、phase，search 和 source 被拒。 |
| 在 A、B、C 三页中仅勾 A、B，并开启材料检索 | 桌面得到两份来源。Android 行引句分别为 12 和 13。读取 B 的首行得到 Android、13，使用下一页游标得到 RAM、8 GB。关键词、链接和带原文坐标的引用读取通过。所有回包均检查了 C 页专用标记。 |
| 桌面请求 B 的引文定位，手机确认，再停止共享 | get 返回 LIVE_MATCH。撤回后 get 为 REVOKED，原 taskId 和 snapshotId 的材料及引文重读均被拒。 |
| 新任务仅授权结果，另测取消和拒绝 | 结果中的原引句仍可核对，search 返回 SCOPE_DENIED。待选取消为 CANCELLED，手机拒绝为 DECLINED。 |
| 本地回归 | 浏览器 JVM / Robolectric 及三个核心模块合计 41 项通过，含过期授权和拒绝后的重启重放。同一 AVD 的干净启动另跑 2 项仪器测试，WebView 回跳、历史摘录和固定模型响应均通过。桌面 TypeScript 类型检查通过，现有 MCP、omsd 回归 3 项通过。 |

本轮对照在手机本机生成。桌面 MCP、omsd、Android 宿主和浏览器均使用工作区构建；真机、生产模型及发布安装留待后续验收。

## 9. 日常青简与 Codex 本机部署 · 2026-11-29

日常青简宿主的适配基线为 v3.7.1（6d4c5a2）。用户级 LaunchAgent `com.oms.daemon` 已重启并从该仓库加载实现。Codex 全局 MCP 名为 `qingjian-verify`，启动命令为 `bun <青简宿主仓库>/mac-host/src/cli/index.ts mcp --browser-verify-only`。它只提供 `phone_browser_verify`。新 Codex 会话已实际发现并调用该工具。

| 验收位置 | 验证内容 |
|---|---|
| 日常 omsd 与本机 Codex | Codex app-server 临时会话调用已注册工具。日常 omsd 在向手机分发之前拒绝超出 4 KiB 的测试请求，返回 INVALID_ARGUMENT。检查 launchd 状态为 running。 |
| 同一份 v3.7.1 实现，隔离配对目录，Android 11 模拟器 | 测试仅给该临时 Codex 进程覆盖 MCP 的 OMS_HOME，并先确认探针到达测试套接字。选 A、B 后经 Codex 读出最低 Android 版本 12、13；读 B 的下一行得到 RAM、8 GB。查 B 的引句返回 13，模拟器确认查看原文后 Codex 收到 LIVE_MATCH。 |
| 授权边界 | 覆盖待选、重放、跨会话访问、未选来源、结果专用许可、拒绝、取消、撤回。普通青简 MCP 保留完整工具目录，查证专用入口单独检查了其他工具和资源均不可读。 |

日常配对目录沿用原设置，模拟器验收使用临时身份。Android 宿主 debug APK 已在日常仓库构建，模拟器安装的 versionName 为 3.7.1，versionCode 为 72。真机安装和 OTA 发布仍暂缓。

在日常青简仓库根目录，以下命令可分别复查日常 Codex 调用和重跑模拟器场景。后者需要已经启动的测试模拟器，以及匹配的浏览器、宿主和宿主 androidTest APK。

```sh
python3 mac-host/tests/emulator/codex-verify.py
OMS_TEST_CODEX=1 ANDROID_SERIAL=emulator-5588 ADB="$ANDROID_HOME/platform-tools/adb" bun mac-host/tests/emulator/browser-verify.ts
```

## 10. 运行中撤回与复杂表格 · 2026-11-29

- 手机上的「停止对外共享」会取消该任务的采集协程与正在执行的模型 HTTP 请求。若撤回先于发布，迟到的证据和模型响应不能产生答案。若答案已提交，则保留本地历史及原 answerId，桌面随后只能读取 REVOKED 状态。已交给外部服务的字节无法收回。
- HTML 表格的快照和原文回跳使用同一套逻辑行列坐标。它按行组处理 rowspan、colspan 和多层表头，保存完整列名及每个数据行的行标题列。桌面 TABLE 结果中的 rowIndex、rowHeaderColumns 及引用的 columnIndex 均从 0 起算。回跳时重新核对行标题、列名、表题和原值，再选中当前 DOM 的原始单元格。
- 单张表最多保留 120 个数据行、256 个逻辑列，超限时通过 captureCoverage 报告。缺少对应版本的页面不给引用，比较行标为 UNVERIFIED。旧快照若缺少逻辑网格信息，遇到合并表格时使用历史摘录。
- Codex 固定用例中，两页的「专业版 / 容量」分别在逻辑列 3、0，推荐内存均为 16 GB。测试网页监测选区，确认两次跳转都选中各自的跨行原始单元格。仅 A 有「旗舰版」时，比较结果只引用 A。
- 撤回仪器用例使用设备回环上的测试模型服务。在采集期间撤回，服务收到 0 个请求；收到完整请求并暂扣响应时撤回，服务观察到连接关闭，再释放响应也没有发布答案。另测已完成任务在撤回后仍保留本地结果。测试不需要生产模型密钥。

最终 debug 构建在干净的 Android 11 / API 30 模拟器通过 3 项仪器测试，注册的 Codex 查证工具端到端用例全部通过。浏览器及核心模块 42 项 JVM / Robolectric 测试通过，0 跳过。查证继续使用日常 v3.7.1 宿主和隔离的模拟器配对目录。真机及 OTA 仍暂缓。
