package com.oms.browser.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.webkit.CookieManager
import androidx.core.content.FileProvider
import com.oms.browser.BrowserRuntimeHub
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ProcessExitForensicEntry(
    val pid: Int,
    val reasonCode: Int,
    val reasonLabel: String,
    val timestampFormatted: String,
    val pssMb: Long,
    val description: String
)

/**
 * Zero-USB / Zero-ADB real-device verification helper:
 * 1. Reads Android 11+ `ActivityManager.getHistoricalProcessExitReasons` to prove `Old PID -> New PID` (`P4 R1-R3`);
 * 2. Provides safe state-flushing background process self-kill for P4 recovery walk-throughs without `adb shell am kill`;
 * 3. Exports a strictly redacted Markdown verification report and shares it directly to QingJian (`🚀 发给 Mac Inbox`) or WeChat!
 */
object DeviceForensicsAndReporter {

    val currentProcessPid: Int = Process.myPid()
    val currentProcessStartedAtMs: Long = System.currentTimeMillis()

    fun formatTimestamp(ms: Long): String {
        if (ms <= 0L) return "未知"
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
    }

    fun readHistoricalExitInfos(context: Context, maxNum: Int = 6): List<ProcessExitForensicEntry> {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
            am.getHistoricalProcessExitReasons(context.packageName, 0, maxNum).map { info ->
                ProcessExitForensicEntry(
                    pid = info.pid,
                    reasonCode = info.reason,
                    reasonLabel = exitReasonName(info.reason),
                    timestampFormatted = formatTimestamp(info.timestamp),
                    pssMb = info.pss / 1024L,
                    description = info.description.orEmpty().take(80)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF (模拟进程回收)"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (系统信号终止)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (系统内存回收)"
        ApplicationExitInfo.REASON_CRASH -> "CRASH (异常退出)"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED (am kill / 划卡回收)"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER (系统后台管理)"
        else -> "REASON_$reason"
    }

    /**
     * Flushes Cookies, tabs, and dual-side task states atomically to disk, backgrounds the app,
     * and terminates the process so reopening verifies true P4 cold-process recovery without ADB!
     */
    suspend fun flushAndSimulateProcessDeath(activity: Activity?, runtime: BrowserRuntimeHub) {
        runCatching { CookieManager.getInstance().flush() }
        runtime.persistTabsStateNow()
        runtime.agentEngine.flushToDisk()
        runtime.localCoordinator.flushToDisk()
        activity?.moveTaskToBack(true)
        delay(450L)
        Process.killProcess(Process.myPid())
    }

    fun buildRedactedVerificationReport(context: Context, runtime: BrowserRuntimeHub): String {
        val exits = readHistoricalExitInfos(context, 6)
        val rules = runtime.ruleEngine.listUserRules()
        val tasks = runtime.localCoordinator.allTasksSnapshot()
        val pages = runtime.agentEngine.allPageRecordsSnapshot()
        val diags = runtime.proxyGateway.diagnostics.recentSnapshot(25)

        return buildString {
            appendLine("# 青简浏览器 P1–P4 真机脱敏验收报告")
            appendLine("- 生成时间：${formatTimestamp(System.currentTimeMillis())}")
            appendLine("- 手机型号：${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
            appendLine("- WebView 内核：${runtime.webViewProviderSummary}")
            appendLine("- PROXY_OVERRIDE 支持：${runtime.proxyOverrideSupported} · ${runtime.proxyReadyStatus}")
            appendLine("- 当前业务进程 PID：$currentProcessPid（启动于 ${formatTimestamp(currentProcessStartedAtMs)}）")
            appendLine("- 代理候选池状态：${runtime.router.describeSelection()}（不含节点地址与密钥）")
            appendLine("- 模型推理模式：${runtime.aiClient.loadConfig().provider} (${runtime.aiClient.loadConfig().effectiveModel})")
            appendLine()

            appendLine("## 1. 历史进程退出取证记录（ApplicationExitInfo · 免 ADB 对照 R1–R3）")
            if (exits.isEmpty()) {
                appendLine("- 尚无历史退出记录（首次安装启动）")
            } else {
                exits.forEach { e ->
                    appendLine("- 旧 PID `${e.pid}` | `${e.reasonLabel}` | ${e.timestampFormatted} | PSS ${e.pssMb}MB ${e.description}")
                }
            }
            appendLine()

            appendLine("## 2. P1 按站分流规则与最近连接阶段（脱敏 ConnectionDiagnosticRing）")
            appendLine("- 已配置站点规则数：${rules.size}（外部订阅规则开关：${runtime.ruleEngine.subscriptionRulesEnabled}）")
            rules.take(20).forEach { r ->
                appendLine("  - `${if (r.includeSubdomains) "*.${r.pattern}" else r.pattern}` -> `${r.action}`")
            }
            appendLine("- 最近网关连接观测（共 ${diags.size} 条）：")
            diags.takeLast(15).forEach { d ->
                appendLine("  - #${d.attemptId} `${d.targetHost}:${d.targetPort}` | 策略 `${d.action}` | 阶段 `${d.stage}` | 节点 `${d.selectedNodeAlias ?: "DIRECT"}` | ${d.durationMs}ms ${d.errorSummary}")
            }
            appendLine()

            appendLine("## 3. P2 页面过滤与打开标签快照")
            appendLine("- 站点过滤例外列表：${runtime.adAndSchemeGuard.listSiteExceptions().joinToString(", ").ifEmpty { "无" }}")
            appendLine("- 当前打开标签：我的标签 ${runtime.tabPool.humanTabs.size} 个，青简协作标签 ${runtime.tabPool.agentTabs.size} 个")
            runtime.tabPool.tabs.forEach { t ->
                appendLine("  - [${t.plane}] `${t.tabId}` | 拦广告规则命中 ${t.blockedAdRuleIds.size} 条 (${t.blockedAdRuleIds.joinToString(",")})")
            }
            appendLine()

            appendLine("## 4. P3 / P4 持久化任务与页面快照计数（重启对账证据）")
            appendLine("- 持久化任务总数：${tasks.size}，页面记录总数：${pages.size}")
            tasks.take(10).forEach { t ->
                appendLine("  - 任务 `${t.taskId}` | 场景 `${t.scenario}` | 状态 `${t.state}` (v${t.taskVersion}) | 已采纳快照 `${t.adoptedSnapshots.keys}` | 模型调用 ${t.modelInvocationCount} 次 | 答案发布 ${t.answerPublishCount} 次")
            }
            pages.take(15).forEach { p ->
                appendLine("  - 页面 `${p.taskId}/${p.pageId}` | 状态 `${p.state}` (v${p.pageVersion}) | **实际采集次数 `${p.captureAttemptCount}`** | 快照 `${p.snapshotId ?: "无"}` | 备注 `${p.pauseOrErrorReason}`")
            }
        }
    }

    fun exportAndShareReport(context: Context, runtime: BrowserRuntimeHub, targetQingJianDirectly: Boolean = false) {
        val reportText = buildRedactedVerificationReport(context, runtime)
        val reportsDir = File(context.filesDir, "reports").apply { mkdirs() }
        val file = File(reportsDir, "oms_browser_report_${System.currentTimeMillis()}.md")
        file.writeText(reportText, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_TITLE, "青简浏览器真机验收报告")
            putExtra(Intent.EXTRA_SUBJECT, "青简浏览器真机验收报告")
            putExtra(Intent.EXTRA_TEXT, reportText)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (targetQingJianDirectly) {
                setPackage("com.oms.client")
            }
        }
        runCatching {
            if (targetQingJianDirectly) {
                context.startActivity(sendIntent)
            } else {
                context.startActivity(
                    Intent.createChooser(sendIntent, "导出验收报告到青简或微信")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }.onFailure {
            // Fallback to system chooser if direct package target not resolved
            sendIntent.setPackage(null)
            context.startActivity(
                Intent.createChooser(sendIntent, "导出验收报告")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
