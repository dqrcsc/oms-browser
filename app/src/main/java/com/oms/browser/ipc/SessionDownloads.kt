package com.oms.browser.ipc

import android.os.SystemClock
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oms.browser.proxy.BrowserStrictProxyGateway
import com.oms.browser.proxy.ControlledDownloadResult
import com.oms.browser.proxy.DownloadHttpException
import com.oms.browser.tabs.BrowserTabItem
import com.oms.browser.tabs.BrowserTabPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

class DownloadSessionException(val response: JSONObject) : IOException(response.optString("code"))

data class DownloadApproval(
    val token: String,
    val peer: String,
    val url: String,
    val filename: String,
    val documentId: String,
    val tabId: String,
    val page: String,
    val expiresAt: Long,
    val approved: Boolean = false
)

/** A paired desktop can fetch public files immediately. Using WebView credentials
 * requires a one-use approval for one file and one currently open human document. */
class SessionDownloads internal constructor(
    private val tabs: BrowserTabPool,
    private val download: (String, Int, ((String) -> String?)?) -> ControlledDownloadResult
) {
    constructor(tabs: BrowserTabPool, gateway: BrowserStrictProxyGateway) : this(tabs, { url, limit, cookies ->
        gateway.executeControlledDownload(url, maxBytes = limit, sessionCookies = cookies, denyPrivateNetwork = true)
    })

    var pending by mutableStateOf<DownloadApproval?>(null)
        private set

    private fun sameOrigin(page: String, resource: HttpUrl): Boolean {
        val url = page.toHttpUrlOrNull() ?: return false
        return url.scheme == resource.scheme && url.host == resource.host && url.port == resource.port
    }

    private fun visibleSource(tab: BrowserTabItem, url: HttpUrl) =
        !tab.isIncognito && !tab.isLoading && tab.loadError == null && sameOrigin(tab.url, url) &&
            (tab.webView?.url?.let { sameOrigin(it, url) } == true || tab.pdfState != null)

    private fun stillOpen(g: DownloadApproval): Boolean {
        val url = g.url.toHttpUrlOrNull() ?: return false
        return tabs.humanTabs.any { tab ->
            tab.tabId == g.tabId && tab.documentId == g.documentId && tab.url == g.page && visibleSource(tab, url)
        }
    }

    fun decide(token: String, approve: Boolean) {
        val current = pending?.takeIf { it.token == token } ?: return
        pending = if (approve && SystemClock.elapsedRealtime() < current.expiresAt && stillOpen(current)) {
            current.copy(approved = true)
        } else null
    }

    private fun failed(code: String, grant: DownloadApproval? = null): Nothing {
        val response = JSONObject().put("ok", false).put("code", code)
            .put("retryable", grant != null || code == "ANOTHER_DOWNLOAD_PENDING")
        if (grant != null) response.put("sessionApproval", grant.token)
            .put("message", "请在手机浏览器确认使用当前页面的登录态，然后带回 sessionApproval 并用原参数重试")
        throw DownloadSessionException(response)
    }

    suspend fun fetch(url: String, name: String, token: String, maxBytes: Int, peer: String): ControlledDownloadResult {
        val target = url.toHttpUrlOrNull() ?: failed("INVALID_ARGUMENT")
        if (target.encodedUsername.isNotEmpty() || target.encodedPassword.isNotEmpty()) failed("INVALID_ARGUMENT")
        val grant = withContext(Dispatchers.Main.immediate) {
            val current = pending
            if (current != null && SystemClock.elapsedRealtime() >= current.expiresAt) pending = null
            if (token.isEmpty()) return@withContext null
            val approved = pending?.takeIf { it.token == token && it.peer == peer && it.url == url && it.filename == name }
                ?: failed("SESSION_APPROVAL_INVALID")
            if (!stillOpen(approved)) {
                pending = null
                failed("SOURCE_PAGE_CHANGED")
            }
            if (!approved.approved) failed("AWAITING_PHONE_APPROVAL", approved)
            pending = null
            approved
        }

        val result = withContext(Dispatchers.IO) {
            try {
                download(url, maxBytes, if (grant == null) null else { hop -> CookieManager.getInstance().getCookie(hop) })
            } catch (e: DownloadHttpException) {
                if (e.status == 401 || e.status == 403) null else throw e
            }
        }
        if (result != null && !looksLikeLoginResponse(result, name, target)) return result
        if (grant != null) failed("LOGIN_REQUIRED")
        withContext(Dispatchers.Main.immediate) {
            val candidates = tabs.humanTabs.filter { visibleSource(it, target) }
            val tab = candidates.firstOrNull { it == tabs.activeTab } ?: candidates.firstOrNull() ?: failed("LOGIN_REQUIRED")
            if (peer.isBlank() || CookieManager.getInstance().getCookie(url).isNullOrBlank()) failed("LOGIN_REQUIRED")
            val existing = pending
            if (existing != null && SystemClock.elapsedRealtime() < existing.expiresAt) failed("ANOTHER_DOWNLOAD_PENDING")
            val request = DownloadApproval(UUID.randomUUID().toString(), peer, url, name, tab.documentId, tab.tabId,
                tab.url, SystemClock.elapsedRealtime() + 120_000)
            pending = request
            failed("AWAITING_PHONE_APPROVAL", request)
        }
    }

    private fun looksLikeLoginResponse(result: ControlledDownloadResult, name: String, target: HttpUrl): Boolean {
        val mime = result.contentType.substringBefore(';').trim().lowercase()
        val prefix = result.bytes.decodeToString(0, minOf(result.bytes.size, 4096)).trimStart()
        if (mime !in setOf("text/html", "application/xhtml+xml") &&
            !prefix.startsWith("<!doctype html", true) && !prefix.startsWith("<html", true)) return false
        if (result.contentDisposition.substringBefore(';').trim().equals("attachment", true)) return false
        val filename = name.ifBlank { target.pathSegments.last() }
        val ext = filename.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && ext !in setOf("html", "htm", "xhtml")) return true
        return Regex("""type\s*=\s*["']?password\b""", RegexOption.IGNORE_CASE).containsMatchIn(
            result.bytes.decodeToString(0, minOf(result.bytes.size, 64 * 1024))
        )
    }
}
