package com.oms.browser.ipc

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.data.MacHandoffQueueItem
import com.oms.browser.data.OmsBrowserDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.util.UUID

enum class MacHandoffStatus {
    OPENED_ON_MAC,
    OPENED_ON_MAC_BACKGROUND,
    QUEUED_OFFLINE,
    REJECTED_INVALID_URL,
    FAILED
}

data class MacHandoffOutcome(
    val status: MacHandoffStatus,
    val requestId: String = "",
    val peerName: String = "",
    val fallbackBrowser: Boolean = false,
    val code: String = "",
    val message: String = ""
) {
    val isSuccess: Boolean
        get() = status == MacHandoffStatus.OPENED_ON_MAC ||
            status == MacHandoffStatus.OPENED_ON_MAC_BACKGROUND ||
            status == MacHandoffStatus.QUEUED_OFFLINE
}

data class MacBatchHandoffOutcome(
    val totalRequested: Int,
    val openedCount: Int,
    val queuedCount: Int,
    val rejectedCount: Int,
    val failedCount: Int,
    val peerName: String = ""
) {
    val succeededCount: Int
        get() = openedCount + queuedCount
}

/**
 * Orchestrates Phone -> Mac Chrome link handoff:
 * - Strict `http://` / `https://` scheme validation before touching bridge or SQLite.
 * - Direct live opening via `mac.chrome.open_url` when Mac is online (foreground or background tab).
 * - Offline SQLite persistence (`OmsBrowserDb.enqueueMacHandoff`) when Mac / bridge is unavailable.
 * - Automatic reconnect flush using `mac.chrome.enqueue_offline` ONLY (never auto-popping tabs).
 */
class MacChromeHandoffManager(
    context: Context? = null,
    private val db: OmsBrowserDb,
    private val bridgeCall: suspend (method: String, params: JSONObject) -> JSONObject,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {

    companion object {
        const val METHOD_OPEN_URL = "mac.chrome.open_url"
        const val METHOD_ENQUEUE_OFFLINE = "mac.chrome.enqueue_offline"
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DELIVERED = "DELIVERED"
        const val STATUS_REJECTED = "REJECTED"

        private const val PREFS_NAME = "oms_browser_handoff_prefs"
        private const val KEY_DEFAULT_OPEN_IN_BACKGROUND = "mac_chrome_open_in_background"
        private const val MAX_URL_LENGTH = 4096

        private val OFFLINE_QUEUE_CODES = setOf(
            "MAC_OFFLINE",
            "HOST_UNAVAILABLE",
            "TIMEOUT",
            "TRANSPORT_DISCONNECTED"
        )

        fun isValidHttpUrl(rawUrl: String?): Boolean {
            val trimmed = rawUrl?.trim() ?: return false
            if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return false
            if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return false
            return try {
                val parsed = URL(trimmed)
                val scheme = parsed.protocol.lowercase()
                if (scheme != "http" && scheme != "https") return false
                val host = parsed.host
                host.isNotBlank() && host.none { it.isWhitespace() }
            } catch (_: Exception) {
                false
            }
        }
    }

    private val prefs: SharedPreferences? =
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val flushMutex = Mutex()

    private var _defaultOpenInBackground by mutableStateOf(
        prefs?.getBoolean(KEY_DEFAULT_OPEN_IN_BACKGROUND, false) ?: false
    )

    var defaultOpenInBackground: Boolean
        get() = _defaultOpenInBackground
        set(value) {
            _defaultOpenInBackground = value
            prefs?.edit()?.putBoolean(KEY_DEFAULT_OPEN_IN_BACKGROUND, value)?.apply()
        }

    var pendingOfflineCount by mutableIntStateOf(
        runCatching { db.listPendingMacHandoffs().size }.getOrDefault(0)
    )
        private set

    suspend fun refreshPendingCount(): Int {
        val count = withContext(Dispatchers.IO) {
            runCatching { db.listPendingMacHandoffs().size }.getOrDefault(0)
        }
        pendingOfflineCount = count
        return count
    }

    suspend fun sendUrlToMacChrome(
        url: String,
        title: String,
        openInBackground: Boolean = defaultOpenInBackground
    ): MacHandoffOutcome {
        val cleanUrl = url.trim()
        if (!isValidHttpUrl(cleanUrl)) {
            return MacHandoffOutcome(
                status = MacHandoffStatus.REJECTED_INVALID_URL,
                code = "INVALID_URL_SCHEME",
                message = "仅支持发送 http:// 或 https:// 网页链接"
            )
        }

        val createdAt = nowMs()
        val requestId = generateRequestId(createdAt)
        val cleanTitle = title.trim().ifBlank { cleanUrl }.take(140)
        val params = buildRpcParams(requestId, cleanUrl, cleanTitle, openInBackground, createdAt)

        val response = invokeBridgeSafe(METHOD_OPEN_URL, params)
        if (response.optBoolean("ok", false)) {
            val peerName = response.optString("peerName", "")
            val remoteStatus = response.optString("status", "")
            val fallback = response.optBoolean("fallbackBrowser", false)
            val status = if (
                remoteStatus == "OPENED_IN_CHROME_BACKGROUND" ||
                (openInBackground && remoteStatus != "OPENED_IN_CHROME")
            ) {
                MacHandoffStatus.OPENED_ON_MAC_BACKGROUND
            } else {
                MacHandoffStatus.OPENED_ON_MAC
            }
            val hostLabel = peerName.ifBlank { "Mac" }
            val browserLabel = if (fallback) "默认浏览器" else "Chrome"
            val msg = if (status == MacHandoffStatus.OPENED_ON_MAC_BACKGROUND) {
                "已在 $hostLabel $browserLabel 后台标签打开"
            } else {
                "已在 $hostLabel $browserLabel 打开"
            }
            return MacHandoffOutcome(
                status = status,
                requestId = requestId,
                peerName = peerName,
                fallbackBrowser = fallback,
                code = remoteStatus,
                message = msg
            )
        }

        val code = response.optString("code", "").uppercase()
        val peerName = response.optString("peerName", "")
        if (code in OFFLINE_QUEUE_CODES) {
            enqueueOfflineItem(
                requestId = requestId,
                url = cleanUrl,
                title = cleanTitle,
                openInBackground = openInBackground,
                createdAtMs = createdAt
            )
            return MacHandoffOutcome(
                status = MacHandoffStatus.QUEUED_OFFLINE,
                requestId = requestId,
                peerName = peerName,
                code = code,
                message = "Mac 当前离线，已暂存，重连后将通知你在 Chrome 打开"
            )
        }

        if (code == "INVALID_URL_SCHEME") {
            return MacHandoffOutcome(
                status = MacHandoffStatus.REJECTED_INVALID_URL,
                requestId = requestId,
                code = code,
                message = response.optString("message").ifBlank { "无效的网页链接协议" }
            )
        }

        val failMsg = response.optString("message").ifBlank {
            when (code) {
                "SCOPE_DENIED" -> "青简互联签名校验未通过，无法连接 Mac"
                else -> "发送到 Mac Chrome 失败${if (code.isNotBlank()) "（$code）" else ""}"
            }
        }
        return MacHandoffOutcome(
            status = MacHandoffStatus.FAILED,
            requestId = requestId,
            peerName = peerName,
            code = code,
            message = failMsg
        )
    }

    /**
     * Sends multiple `(url, title)` pairs to Mac Chrome.
     * If the first network attempt determines Mac/bridge is offline, remaining valid items are
     * persisted directly to the SQLite offline queue without repeating bridge timeouts.
     */
    suspend fun sendBatchToMacChrome(
        items: List<Pair<String, String>>,
        openInBackground: Boolean = defaultOpenInBackground
    ): MacBatchHandoffOutcome {
        var opened = 0
        var queued = 0
        var rejected = 0
        var failed = 0
        var lastPeer = ""
        var offlineDetected = false

        for ((rawUrl, rawTitle) in items) {
            val cleanUrl = rawUrl.trim()
            if (!isValidHttpUrl(cleanUrl)) {
                rejected++
                continue
            }
            if (offlineDetected) {
                val createdAt = nowMs()
                enqueueOfflineItem(
                    requestId = generateRequestId(createdAt),
                    url = cleanUrl,
                    title = rawTitle.trim().ifBlank { cleanUrl }.take(140),
                    openInBackground = openInBackground,
                    createdAtMs = createdAt
                )
                queued++
                continue
            }

            val outcome = sendUrlToMacChrome(cleanUrl, rawTitle, openInBackground)
            if (outcome.peerName.isNotBlank()) {
                lastPeer = outcome.peerName
            }
            when (outcome.status) {
                MacHandoffStatus.OPENED_ON_MAC,
                MacHandoffStatus.OPENED_ON_MAC_BACKGROUND -> opened++
                MacHandoffStatus.QUEUED_OFFLINE -> {
                    queued++
                    offlineDetected = true
                }
                MacHandoffStatus.REJECTED_INVALID_URL -> rejected++
                MacHandoffStatus.FAILED -> failed++
            }
        }

        return MacBatchHandoffOutcome(
            totalRequested = items.size,
            openedCount = opened,
            queuedCount = queued,
            rejectedCount = rejected,
            failedCount = failed,
            peerName = lastPeer
        )
    }

    /**
     * Flushes offline-queued links to Mac using `mac.chrome.enqueue_offline` ONLY
     * (never `mac.chrome.open_url`, so Mac shows a notification instead of auto-popping tabs).
     */
    suspend fun flushOfflineQueue(): Int = flushMutex.withLock {
        val pending = withContext(Dispatchers.IO) {
            runCatching { db.listPendingMacHandoffs() }.getOrDefault(emptyList())
        }
        if (pending.isEmpty()) {
            pendingOfflineCount = 0
            return@withLock 0
        }

        var delivered = 0
        for (item in pending) {
            if (!isValidHttpUrl(item.url)) {
                withContext(Dispatchers.IO) {
                    db.markMacHandoffStatus(item.requestId, STATUS_REJECTED, nowMs())
                }
                continue
            }

            val params = buildRpcParams(
                requestId = item.requestId,
                url = item.url,
                title = item.title,
                openInBackground = item.openInBackground,
                createdAtMs = item.createdAtMs
            )
            val response = invokeBridgeSafe(METHOD_ENQUEUE_OFFLINE, params)
            if (response.optBoolean("ok", false)) {
                withContext(Dispatchers.IO) {
                    db.markMacHandoffStatus(item.requestId, STATUS_DELIVERED, nowMs())
                }
                delivered++
            } else {
                val code = response.optString("code", "").uppercase()
                if (code == "INVALID_URL_SCHEME") {
                    withContext(Dispatchers.IO) {
                        db.markMacHandoffStatus(item.requestId, STATUS_REJECTED, nowMs())
                    }
                    continue
                }
                // Stop flushing on offline / transient failure so remaining items retry later
                break
            }
        }

        refreshPendingCount()
        delivered
    }

    private suspend fun enqueueOfflineItem(
        requestId: String,
        url: String,
        title: String,
        openInBackground: Boolean,
        createdAtMs: Long
    ) {
        val pendingCount = withContext(Dispatchers.IO) {
            db.enqueueMacHandoff(
                MacHandoffQueueItem(
                    requestId = requestId,
                    url = url,
                    title = title,
                    openInBackground = openInBackground,
                    status = STATUS_QUEUED,
                    createdAtMs = createdAtMs,
                    updatedAtMs = createdAtMs
                )
            )
            db.listPendingMacHandoffs().size
        }
        pendingOfflineCount = pendingCount
    }

    private suspend fun invokeBridgeSafe(method: String, params: JSONObject): JSONObject {
        return try {
            bridgeCall(method, params)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            OmsHostBridgeClient.errorJson("HOST_UNAVAILABLE", retryable = true, message = t.message)
        }
    }

    private fun buildRpcParams(
        requestId: String,
        url: String,
        title: String,
        openInBackground: Boolean,
        createdAtMs: Long
    ): JSONObject = JSONObject()
        .put("requestId", requestId)
        .put("url", url)
        .put("title", title)
        .put("openInBackground", openInBackground)
        .put("createdAtMs", createdAtMs)

    private fun generateRequestId(timestampMs: Long): String =
        "mch_${timestampMs}_${UUID.randomUUID().toString().take(8)}"
}
