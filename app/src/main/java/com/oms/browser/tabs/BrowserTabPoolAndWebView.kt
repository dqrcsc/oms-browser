package com.oms.browser.tabs

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.oms.browser.settings.PermissionPolicy
import com.oms.browser.settings.SensitiveSitePermission
import com.oms.browser.settings.SitePermission
import com.oms.browser.system.DownloadFiles
import com.oms.browser.system.DownloadNotificationHelper
import com.oms.browser.system.GalleryImageExporter
import com.oms.browser.system.WebFilePicker
import com.oms.browser.BrowserRuntimeHub
import com.oms.browser.ai.AiSearchRouter
import com.oms.browser.ai.ResolvedSearchPlan
import com.oms.browser.ai.SearchEngineTarget
import com.oms.browser.page.BrowserDocumentScripts
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.page.ExtractedLink
import com.oms.browser.page.ExtractedTable
import com.oms.browser.page.InteractiveNode
import com.oms.browser.page.InteractivePageObservation
import com.oms.browser.page.LReadSnapshot
import com.oms.browser.page.NavigationSchemeVerdict
import com.oms.browser.page.PageBlock
import com.oms.browser.page.RequestFilterVerdict
import com.oms.browser.page.TextQuoteLocator
import com.oms.browser.page.UaAndUrlSanitizer
import com.oms.browser.pdf.PdfDocumentEngine
import com.oms.browser.pdf.PdfPreviewFile
import com.oms.browser.pdf.PdfTabState
import com.oms.browser.protocol.PageActionCommand
import com.oms.browser.proxy.ConnectionStage
import com.oms.browser.proxy.RouteAction
import com.oms.browser.vault.WebVideoTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

internal enum class StoppedLoad { BEFORE_CONTENT, PARTIAL }

enum class TabPlane {
    HUMAN, // 「我的标签」
    AGENT  // 「✦ 青简协作」后台标签组
}

data class BlockedHijackPrompt(
    val scheme: String,
    val appName: String,
    val rawUrl: String
)

data class LongPressHitTarget(
    val linkUrl: String? = null,
    val imageUrl: String? = null
) {
    companion object {
        internal fun fromWebView(link: String?, image: String?, allowInline: Boolean = true): LongPressHitTarget? {
            fun webUrl(value: String?): String? {
                val parsed = value?.toHttpUrlOrNull() ?: return null
                return value.takeIf { parsed.username.isEmpty() && parsed.password.isEmpty() }
            }
            val href = webUrl(link)
            val src = webUrl(image) ?: image?.takeIf { allowInline && it.startsWith("data:image/", ignoreCase = true) }
            return if (href == null && src == null) null else LongPressHitTarget(href, src)
        }
    }
}

data class TabLoadErrorInfo(
    val failedHost: String,
    val errorCode: Int,
    val description: String,
    val routeAction: RouteAction,
    val gatewayStage: ConnectionStage?,
    val gatewayDetail: String
) {
    val isSslError: Boolean get() = errorCode == SSL_ERROR_CODE

    companion object {
        const val SSL_ERROR_CODE = -1000

        internal fun describeSslPrimaryError(primaryError: Int): String = when (primaryError) {
            SslError.SSL_EXPIRED -> "网站安全证书已过期（或设备系统时间不准确）"
            SslError.SSL_IDMISMATCH -> "网站安全证书与当前访问域名不匹配"
            SslError.SSL_UNTRUSTED -> "网站安全证书不受系统信任（可能是自签名或中间人劫持）"
            SslError.SSL_NOTYETVALID -> "网站安全证书尚未生效（请检查设备系统时间）"
            SslError.SSL_DATE_INVALID -> "网站安全证书日期无效"
            else -> "网站 HTTPS 安全证书校验失败"
        }
    }
}

internal class PendingWebPermissionPrompt(
    val tabId: String,
    val documentId: String,
    val origin: String,
    val isIncognito: Boolean,
    val permissions: List<SensitiveSitePermission>,
    val resources: Array<String>,
    val request: PermissionRequest
)

internal class PendingGeolocationPrompt(
    val tabId: String,
    val documentId: String,
    val origin: String,
    val isIncognito: Boolean,
    val callback: GeolocationPermissions.Callback
)

internal class PendingHttpAuthPrompt(
    val tabId: String,
    val documentId: String,
    val host: String,
    val realm: String,
    val handler: HttpAuthHandler
)

data class ClosedTabMemento(
    val url: String,
    val title: String,
    val closedAtMs: Long = System.currentTimeMillis(),
    val scrollY: Int = 0,
    val navigation: JSONObject? = null,
    val groupName: String = ""
)

class TouchUnimpededWebView(context: Context) : WebView(context) {
    internal fun verticalScrollLimit(): Int = (computeVerticalScrollRange() - height).coerceAtLeast(0)

    var onTouchDown: (() -> Unit)? = null
    var onVerticalDrag: ((Float) -> Unit)? = null
    private var lastTouchY = 0f
    internal var pullStart: android.graphics.PointF? = null
        private set
    internal var onPull: ((Float, Boolean) -> Unit)? = null
    private var pullDistance = 0f
    internal var skipEmptyRestoreFrame = false

    override fun onDraw(canvas: Canvas) {
        if (skipEmptyRestoreFrame) {
            skipEmptyRestoreFrame = false
            // Keep the first window frame from waiting for Chromium to draw an empty surface.
            if (canvas.isHardwareAccelerated && contentHeight == 0) {
                postInvalidateOnAnimation()
                return
            }
        }
        super.onDraw(canvas)
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev != null) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                onTouchDown?.invoke()
                pullStart = if (scrollY == 0 && !canScrollVertically(-1)) android.graphics.PointF(ev.x, ev.y) else null
                pullDistance = 0f
            }
            pullStart?.let { start ->
                val dx = kotlin.math.abs(ev.x - start.x)
                val dy = ev.y - start.y
                val unit = resources.displayMetrics.density
                when {
                    ev.pointerCount != 1 || scrollY > 0 || ev.actionMasked == MotionEvent.ACTION_CANCEL ||
                        dy < -8 * unit || dx > maxOf(12 * unit, dy * 0.7f) -> {
                        pullStart = null
                        onPull?.invoke(0f, false)
                    }
                    ev.actionMasked == MotionEvent.ACTION_MOVE -> {
                        pullDistance = ((dy / unit - 18f) / 94f).coerceIn(0f, 1f)
                        onPull?.invoke(pullDistance, false)
                    }
                    ev.actionMasked == MotionEvent.ACTION_UP -> {
                        onPull?.invoke(0f, pullDistance >= 1f)
                        pullStart = null
                    }
                    else -> Unit
                }
            }
            if (ev.actionMasked == MotionEvent.ACTION_MOVE && ev.pointerCount == 1) {
                onVerticalDrag?.invoke(lastTouchY - ev.y)
            }
            lastTouchY = ev.y
        }
        when (ev?.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.dispatchTouchEvent(ev)
    }
}

@Stable
class BrowserTabItem(
    val tabId: String,
    var plane: TabPlane,
    initialUrl: String,
    val boundTaskId: String? = null,
    val boundPageId: String? = null,
    val isIncognito: Boolean = false
) {
    var documentId by mutableStateOf(java.util.UUID.randomUUID().toString())
        internal set
    var comparisonDocument: String? = null
    var comparisonReturnTaskId: String? = null
    var url by mutableStateOf(initialUrl)
    internal var groupName by mutableStateOf("")
    internal var openerId: String? = null
    internal var popup = false
    internal var pinned by mutableStateOf(false)
    internal var rendererLost by mutableStateOf(false)
    internal var backgroundSince = System.nanoTime() / 1_000_000
    internal var probeRunning = false
    internal var externalEntry = false
    var title by mutableStateOf(initialUrl)
    var progress by mutableIntStateOf(0)
    var isLoading by mutableStateOf(false)
    internal var stoppedLoad by mutableStateOf<StoppedLoad?>(null)
    internal var waitingForResponse = false
    var readerModeActive by mutableStateOf(false)
    var bilingualActive by mutableStateOf(false)
    var bilingualStatusText by mutableStateOf("")
    var bilingualTranslations by mutableStateOf<Map<String, String>>(emptyMap())
    var desktopMode by mutableStateOf(false)
    var selectedText by mutableStateOf("")
    var selectedBlockAnchor by mutableStateOf("")
    internal var readerIndex = 0
    internal var readerOffset = 0
    var readerSnapshot by mutableStateOf<LReadSnapshot?>(null)
    private var currentPdf by mutableStateOf<PdfTabState?>(null)
    var pdfState: PdfTabState?
        get() = currentPdf
        internal set(value) {
            if (currentPdf?.preview !== value?.preview) currentPdf?.preview?.close()
            currentPdf = value
        }
    var isPdfLoading by mutableStateOf(false)
    var pdfLoadJob: Job? = null
    var blockedAppHijack by mutableStateOf<BlockedHijackPrompt?>(null)
    var longPressTarget by mutableStateOf<LongPressHitTarget?>(null)
    var loadError by mutableStateOf<TabLoadErrorInfo?>(null)
    var returnToTaskBanner by mutableStateOf<String?>(null)
    var awaitingHumanLogin by mutableStateOf(false)
    var aiSearchSummaryBadge by mutableStateOf<String?>(null)
    var resultDigestDismissed by mutableStateOf(false)
    var lastScrollY: Int = 0
    internal var readingPercent by mutableIntStateOf(0)
    internal var pullProgress by androidx.compose.runtime.mutableFloatStateOf(0f)
    internal var dockCollapsed by mutableStateOf(false)
    private var dragged = 0f

    internal fun trackReadingDrag(delta: Float, threshold: Float) {
        if (delta == 0f) return
        if (delta * dragged < 0f) dragged = 0f
        dragged += delta
        if (kotlin.math.abs(dragged) >= threshold) {
            dockCollapsed = dragged > 0
            dragged = 0f
        }
    }

    internal fun showDock() {
        dockCollapsed = false
        dragged = 0f
    }

    internal var canJumpToTop by mutableStateOf(false)

    internal fun updateReadingProgress(y: Int, limit: Int, viewport: Int) {
        if (y <= 0) showDock()
        val longPage = viewport > 0 && limit / viewport >= 2
        readingPercent = if (longPage) (y.toLong() * 100 / limit).coerceIn(0, 100).toInt() else 0
        canJumpToTop = longPage && y >= viewport
    }

    var maxScrollDeltaPx by mutableIntStateOf(0)
    var maxVideoWatchedSec by mutableIntStateOf(0)
    var pendingRestoreScrollY: Int = 0
    internal var awaitingRestore = false
    internal var savedNavigation: JSONObject? = null
    internal var savedNavigationUrl: String? = null
    internal var lastSelectedAt: Long = 0

    val observedPageHosts = LinkedHashSet<String>()
    val blockedAdRuleIds = LinkedHashSet<String>()

    var contextWrapper: MutableContextWrapper? = null
    var webView: TouchUnimpededWebView? = null

    internal fun captureReadingNavigation() {
        val view = webView ?: return
        if (isIncognito || plane != TabPlane.HUMAN || isPdfLoading || pdfState != null ||
            view.url != url || !(url.startsWith("https://") || url.startsWith("http://"))) return
        savedNavigation = ReadingNavigationState.capture(view, url)
        savedNavigationUrl = url
    }
}

/**
 * Dual-Plane (`HUMAN` + `AGENT`) Tab Pool backed by `MutableContextWrapper`:
 * - Background `AGENT` tabs measure/layout offscreen at `1080x2340` so SPAs render without stealing screen;
 * - Mounting into `MainActivity` swaps `MutableContextWrapper` to `Activity` context so system `Autofill`,
 *   `<select>` menus, OAuth `onCreateWindow` popups, and file choosers never throw `BadTokenException`!
 */
class BrowserTabPool(
    private val appContext: Context,
    private val runtime: BrowserRuntimeHub
) {
    companion object {
        const val DESKTOP_CHROME_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    val tabs = mutableStateListOf<BrowserTabItem>()
    private val closedStore by lazy { appContext.getSharedPreferences("oms_browser_prefs", Context.MODE_PRIVATE) }
    val recentlyClosedTabs by lazy {
        val records = runCatching { JSONArray(closedStore.getString("closed_pages", "[]")) }.getOrElse { JSONArray() }
        mutableStateListOf<ClosedTabMemento>().apply {
            for (i in 0 until minOf(10, records.length())) {
                val entry = records.optJSONObject(i) ?: continue
                val url = entry.optString("url")
                val parsed = url.toHttpUrlOrNull() ?: continue
                if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) continue
                add(ClosedTabMemento(url, entry.optString("title"), entry.optLong("time"),
                    entry.optInt("scroll").coerceAtLeast(0), groupName = entry.optString("group").take(24)))
            }
        }
    }

    // Only a small, bounded list of ordinary pages survives restart. No WebView bundles or pixels.
    private fun saveClosedPages() {
        val records = JSONArray()
        recentlyClosedTabs.forEach { page ->
            val parsed = page.url.toHttpUrlOrNull() ?: return@forEach
            if (page.url.length <= 8192 && parsed.username.isEmpty() && parsed.password.isEmpty()) {
                records.put(JSONObject().put("url", page.url).put("title", page.title.take(512))
                    .put("time", page.closedAtMs).put("scroll", page.scrollY).put("group", page.groupName))
            }
        }
        closedStore.edit().putString("closed_pages", records.toString()).apply()
    }

    internal fun clearClosedPages() {
        recentlyClosedTabs.clear()
        lastUndoableClosedTab = null
        closedStore.edit().remove("closed_pages").apply()
    }

    internal fun assignGroup(targets: List<BrowserTabItem>, name: String) {
        val clean = name.trim().take(24)
        targets.filter { it in tabs && it.plane == TabPlane.HUMAN && !it.isIncognito }
            .forEach { it.groupName = clean }
        runtime.persistTabsState()
    }

    private val previews = android.util.LruCache<String, Bitmap>(8)

    private var previewRevision by mutableIntStateOf(0)
    private val previewHandler = Handler(Looper.getMainLooper())
    private val updatePreview = Runnable { activeTab?.let(::capturePreview) }

    internal fun schedulePreview(tab: BrowserTabItem, delayMs: Long = 350) {
        if (tab !== activeTab || tab.plane != TabPlane.HUMAN || tab.isIncognito) return
        previewHandler.removeCallbacks(updatePreview)
        previewHandler.postDelayed(updatePreview, delayMs)
    }

    private fun capturePreview(tab: BrowserTabItem) {
        if (tab !== activeTab || tab.isIncognito || tab.plane != TabPlane.HUMAN ||
            tab.isLoading || tab.loadError != null || tab.pdfState != null || tab.isPdfLoading ||
            tab.readerModeActive || tab.url.isBlank() || tab.stoppedLoad != null) return
        val view = tab.webView ?: return
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0 || view.url != tab.url) return
        // Render directly at card size. At most eight 280 x 144 RGB565 bitmaps, all in memory.
        runCatching {
            val bitmap = Bitmap.createBitmap(280, 144, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            val scale = bitmap.width.toFloat() / view.width
            canvas.scale(scale, scale)
            view.draw(canvas)
            previews.put(tab.documentId, bitmap)
            previewRevision++
        }
    }

    internal fun preview(tab: BrowserTabItem): Bitmap? {
        if (tab.isIncognito || tab.plane != TabPlane.HUMAN || tab.url.isBlank() ||
            tab.loadError != null || tab.isLoading || tab.pdfState != null) return null
        previewRevision // Recompose visible cards when a deferred capture completes.
        return previews.get(tab.documentId)
    }

    var lastUndoableClosedTab by mutableStateOf<ClosedTabMemento?>(null)
    private var selectedTabId by mutableStateOf<String?>(null)
    private var lastSelectionTime = 0L
    var activeTabId: String?
        get() = selectedTabId
        set(value) {
            if (value != selectedTabId) selectedTabId?.let { previous ->
                tabs.firstOrNull { it.tabId == previous }?.let {
                    it.backgroundSince = System.nanoTime() / 1_000_000
                    it.longPressTarget = null
                    it.pullProgress = 0f
                }
                dismissPromptsForTab(previous)
                runtime.youtubeSubtitles.stopFor(previous)
            }
            selectedTabId = value
            tabs.firstOrNull { it.tabId == value }?.let {
                lastSelectionTime = maxOf(System.currentTimeMillis(), lastSelectionTime + 1)
                it.showDock()
                it.lastSelectedAt = lastSelectionTime
                it.backgroundSince = 0
                if (it.webView != null) schedulePreview(it)
                scheduleTrim()
            }
        }
    private var trimJob: Job? = null

    private fun scheduleTrim() {
        if (tabs.count { it.webView != null } <= 5 || trimJob?.isActive == true) return
        trimJob = runtime.scope.launch {
            do {
                delay(120_000L)
                trimBackgroundTabs(underPressure = false)
            } while (humanTabs.count { it.webView != null && !it.pinned && !it.isIncognito } > 5)
        }
    }

    private fun canSleep(tab: BrowserTabItem): Boolean =
        tab in tabs && tab !== activeTab && tab.plane == TabPlane.HUMAN && !tab.isIncognito &&
            !tab.pinned && !tab.popup && !tab.awaitingHumanLogin && tab.boundTaskId == null &&
            !tab.isLoading && !tab.awaitingRestore && tab.loadError == null && tab.stoppedLoad == null &&
            !tab.isPdfLoading && tab.pdfState == null && !tab.readerModeActive && !tab.bilingualActive &&
            tab.comparisonDocument == null && tab.comparisonReturnTaskId == null && tab.selectedText.isEmpty() &&
            tab.maxVideoWatchedSec == 0 && tab.url.toHttpUrlOrNull() != null &&
            tabs.none { it.openerId == tab.tabId && it.popup } && pendingFileChooser == null &&
            fullscreenCustomView == null && !runtime.tabComparison.busy && runtime.sessionDownloads.pending == null &&
            downloadTasks.none { !it.failed } && tab.webView?.isAttachedToWindow == false

    internal fun trimBackgroundTabs(underPressure: Boolean) {
        if (underPressure) {
            previewHandler.removeCallbacks(updatePreview)
            previews.evictAll()
            previewRevision++
        }
        val now = System.nanoTime() / 1_000_000
        val background = humanTabs.filter { it !== activeTab && it.webView != null }
            .sortedByDescending { it.lastSelectedAt }
        for (tab in background.drop(if (underPressure) 0 else 4)) {
            if (!underPressure && now - tab.backgroundSince < 120_000L) continue
            if (!canSleep(tab) || tab.probeRunning) continue
            val view = tab.webView ?: continue
            val document = tab.documentId
            val selected = tab.lastSelectedAt
            // A missing or inconclusive response never authorizes discarding a live page.
            tab.probeRunning = true
            view.evaluateJavascript(BrowserDocumentScripts.tabSleepSafetyProbeScript) { safe ->
                tab.probeRunning = false
                if (safe != "true" || tab.webView !== view || tab.documentId != document ||
                    tab.lastSelectedAt != selected || !canSleep(tab) || view.url != tab.url) return@evaluateJavascript
                tab.captureReadingNavigation()
                if (tab.savedNavigation == null || tab.savedNavigationUrl != tab.url) return@evaluateJavascript
                tab.pendingRestoreScrollY = maxOf(tab.lastScrollY, tab.pendingRestoreScrollY)
                tab.awaitingRestore = true
                tab.webView = null
                tab.contextWrapper = null
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                runtime.persistTabsState()
            }
        }
    }

    internal fun rendererGone(tab: BrowserTabItem, view: WebView) {
        if (view !== tab.webView) return
        tab.webView = null
        tab.contextWrapper = null
        tab.probeRunning = false
        runtime.youtubeSubtitles.stopFor(tab.tabId)
        if (tab === activeTab) {
            if (fullscreenCustomView != null) exitFullscreenIfActive()
            finishFileChooser(Activity.RESULT_CANCELED, null)
        }
        dismissPromptsForTab(tab.tabId)
        tab.isLoading = false
        tab.waitingForResponse = false
        tab.pendingRestoreScrollY = maxOf(tab.pendingRestoreScrollY, tab.lastScrollY)
        previews.remove(tab.documentId)
        tab.documentId = java.util.UUID.randomUUID().toString()
        tab.selectedText = ""
        tab.rendererLost = true
        tab.stoppedLoad = StoppedLoad.BEFORE_CONTENT
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    var fullscreenCustomView by mutableStateOf<View?>(null)
    var fullscreenIsPortrait by mutableStateOf(false)
        internal set
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    var isUiDarkMode: Boolean = false
        private set
    var webCanvasArgb: Int = 0xFFFAF9F5.toInt()
        private set

    internal fun shouldDarkenWebPage(tab: BrowserTabItem): Boolean {
        if (!isUiDarkMode || !runtime.settings.webAutoDarkEnabled) return false
        val currentUrl = tab.url
        return currentUrl.isBlank() ||
            runtime.settings.sitePermissions(tab.isIncognito).allows(currentUrl, SitePermission.AUTO_DARK)
    }

    fun applyWebAppearance(isDark: Boolean, canvasArgb: Int) {
        isUiDarkMode = isDark
        webCanvasArgb = canvasArgb
        refreshWebAppearanceForAllTabs()
    }

    fun refreshWebAppearanceForAllTabs() {
        tabs.forEach { applyWebAppearanceToTab(it) }
    }

    fun applyWebAppearanceToTab(tab: BrowserTabItem) {
        val wv = tab.webView ?: return
        val darkPage = shouldDarkenWebPage(tab)
        wv.setBackgroundColor(if (isUiDarkMode && !darkPage) android.graphics.Color.WHITE else webCanvasArgb)
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, darkPage)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDark(
                    wv.settings,
                    if (darkPage) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF
                )
                if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                    @Suppress("DEPRECATION")
                    WebSettingsCompat.setForceDarkStrategy(
                        wv.settings,
                        WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                    )
                }
            }
        }
    }

    fun applyWebTextZoomToAllTabs() {
        val zoom = runtime.settings.webTextZoom
        tabs.forEach { tab ->
            tab.webView?.settings?.textZoom = zoom
        }
    }
    private var pendingFileChooser: ((Int, Intent?) -> Unit)? = null
    var onRequestOpenFileChooser: ((Intent) -> Unit)? = null
    var onRequestRuntimePermissions: ((Array<String>, (Map<String, Boolean>) -> Unit) -> Unit)? = null

    internal var pendingWebPermissionPrompt by mutableStateOf<PendingWebPermissionPrompt?>(null)
        private set
    internal var pendingGeolocationPrompt by mutableStateOf<PendingGeolocationPrompt?>(null)
        private set
    internal var pendingHttpAuthPrompt by mutableStateOf<PendingHttpAuthPrompt?>(null)
        private set

    fun dismissPromptsForTab(tabId: String? = null) {
        pendingWebPermissionPrompt?.let { prompt ->
            if (tabId == null || prompt.tabId == tabId) {
                pendingWebPermissionPrompt = null
                runCatching { prompt.request.deny() }
            }
        }
        pendingGeolocationPrompt?.let { prompt ->
            if (tabId == null || prompt.tabId == tabId) {
                pendingGeolocationPrompt = null
                runCatching { prompt.callback.invoke(prompt.origin, false, false) }
            }
        }
        pendingHttpAuthPrompt?.let { prompt ->
            if (tabId == null || prompt.tabId == tabId) {
                pendingHttpAuthPrompt = null
                runCatching { prompt.handler.cancel() }
            }
        }
    }

    private fun requiredAndroidPermissions(perms: List<SensitiveSitePermission>): List<String> = buildList {
        if (SensitiveSitePermission.CAMERA in perms) add(Manifest.permission.CAMERA)
        if (SensitiveSitePermission.MICROPHONE in perms) add(Manifest.permission.RECORD_AUDIO)
        if (SensitiveSitePermission.GEOLOCATION in perms) {
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun ensureAndroidRuntimePermissions(needed: List<String>, onResult: (Boolean) -> Unit) {
        if (needed.isEmpty()) {
            onResult(true)
            return
        }
        val isLocationOnly = needed.all {
            it == Manifest.permission.ACCESS_COARSE_LOCATION || it == Manifest.permission.ACCESS_FINE_LOCATION
        }
        val alreadyGranted = if (isLocationOnly) {
            needed.any { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
        } else {
            needed.all { ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
        }
        if (alreadyGranted) {
            onResult(true)
            return
        }
        val requester = onRequestRuntimePermissions
        if (requester == null) {
            onResult(false)
            return
        }
        requester(needed.toTypedArray()) { grants ->
            val ok = if (isLocationOnly) {
                needed.any { grants[it] == true || ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
            } else {
                needed.all { grants[it] == true || ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED }
            }
            onResult(ok)
        }
    }

    fun respondToWebPermissionPrompt(allow: Boolean, remember: Boolean) {
        val prompt = pendingWebPermissionPrompt ?: return
        pendingWebPermissionPrompt = null
        val tab = tabs.firstOrNull { it.tabId == prompt.tabId }
        if (remember) {
            val sites = runtime.settings.sitePermissions(prompt.isIncognito)
            val decision = if (allow) PermissionPolicy.ALLOW else PermissionPolicy.BLOCK
            prompt.permissions.forEach { sites.setPolicy(prompt.origin, it, decision) }
        }
        if (!allow || tab == null || tab !== activeTab || tab.documentId != prompt.documentId) {
            runCatching { prompt.request.deny() }
            return
        }
        ensureAndroidRuntimePermissions(requiredAndroidPermissions(prompt.permissions)) { granted ->
            if (granted && tab === activeTab && tab.documentId == prompt.documentId) {
                runCatching { prompt.request.grant(prompt.resources) }
            } else {
                runCatching { prompt.request.deny() }
                if (!granted) lastToastMessage = "未授予系统权限，已拒绝网页请求"
            }
        }
    }

    fun respondToGeolocationPrompt(allow: Boolean, remember: Boolean) {
        val prompt = pendingGeolocationPrompt ?: return
        pendingGeolocationPrompt = null
        val tab = tabs.firstOrNull { it.tabId == prompt.tabId }
        if (remember) {
            val sites = runtime.settings.sitePermissions(prompt.isIncognito)
            sites.setPolicy(
                prompt.origin,
                SensitiveSitePermission.GEOLOCATION,
                if (allow) PermissionPolicy.ALLOW else PermissionPolicy.BLOCK
            )
        }
        if (!allow || tab == null || tab !== activeTab || tab.documentId != prompt.documentId) {
            runCatching { prompt.callback.invoke(prompt.origin, false, false) }
            return
        }
        ensureAndroidRuntimePermissions(requiredAndroidPermissions(listOf(SensitiveSitePermission.GEOLOCATION))) { granted ->
            if (granted && tab === activeTab && tab.documentId == prompt.documentId) {
                // Keep persistence inside SitePermissions so incognito sessions stay zero-disk and reset uniformly.
                runCatching { prompt.callback.invoke(prompt.origin, true, false) }
            } else {
                runCatching { prompt.callback.invoke(prompt.origin, false, false) }
                if (!granted) lastToastMessage = "未授予系统定位权限，已拒绝网页请求"
            }
        }
    }

    fun respondToHttpAuthPrompt(username: String?, password: String?) {
        val prompt = pendingHttpAuthPrompt ?: return
        pendingHttpAuthPrompt = null
        val tab = tabs.firstOrNull { it.tabId == prompt.tabId }
        if (username != null && password != null && tab != null && tab === activeTab && tab.documentId == prompt.documentId) {
            runCatching { prompt.handler.proceed(username, password) }
        } else {
            runCatching { prompt.handler.cancel() }
        }
    }

    fun finishFileChooser(code: Int, data: Intent?) {
        val finish = pendingFileChooser
        pendingFileChooser = null
        finish?.invoke(code, data)
    }
    var lastToastMessage by mutableStateOf("")

    private var currentActivity: Activity? = null

    val activeTab: BrowserTabItem?
        get() = tabs.firstOrNull { it.tabId == activeTabId } ?: tabs.firstOrNull { it.plane == TabPlane.HUMAN }

    val humanTabs: List<BrowserTabItem>
        get() = tabs.filter { it.plane == TabPlane.HUMAN }

    val agentTabs: List<BrowserTabItem>
        get() = tabs.filter { it.plane == TabPlane.AGENT }

    val agentAttentionCount: Int
        get() = tabs.count {
            it.plane == TabPlane.AGENT && (it.awaitingHumanLogin || it.loadError != null || runtime.exploreController.hasPendingL3ForTab(it))
        }

    fun attachActivity(activity: Activity) {
        currentActivity = activity
        tabs.forEach { it.contextWrapper?.baseContext = activity }
    }

    fun detachActivity(activity: Activity) {
        if (currentActivity === activity) {
            currentActivity = null
            onRequestOpenFileChooser = null
            onRequestRuntimePermissions = null
            if (activity.isFinishing) {
                finishFileChooser(Activity.RESULT_CANCELED, null)
                dismissPromptsForTab(null)
            }
            tabs.forEach { it.contextWrapper?.baseContext = appContext }
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun openHumanTab(url: String, switchToTab: Boolean = true): BrowserTabItem =
        createHumanTab(url, switchToTab, false, null)

    fun openPrivateTab(url: String, switchToTab: Boolean = true): BrowserTabItem? =
        try {
            createHumanTab(url, switchToTab, true, null)
        } catch (_: IncognitoWebProfile.Unavailable) {
            lastToastMessage = "无法建立独立无痕会话，请更新 Android 系统 WebView 后重试"
            null
        }

    fun openLinkFrom(source: BrowserTabItem, url: String, switchToTab: Boolean): BrowserTabItem? =
        (if (source.isIncognito) openPrivateTab(url, switchToTab) else openHumanTab(url, switchToTab))?.also {
            if (source.plane == TabPlane.HUMAN && source in tabs) {
                it.openerId = source.tabId
                it.groupName = source.groupName
                runtime.persistTabsState()
            }
        }

    private fun openerOf(tab: BrowserTabItem) = tabs.firstOrNull {
        it !== tab && it.tabId == tab.openerId && it.plane == TabPlane.HUMAN && it.isIncognito == tab.isIncognito
    }

    internal fun shouldReturnToCaller(tab: BrowserTabItem): Boolean =
        tab === activeTab && tab.externalEntry && tab.webView?.canGoBack() != true

    private fun createHumanTab(
        url: String, switchToTab: Boolean, isIncognito: Boolean, closed: ClosedTabMemento?
    ): BrowserTabItem {
        val clean = normalizeInputToUrl(url)
        val tab = BrowserTabItem(
            tabId = "tab_${System.currentTimeMillis()}_${tabs.size}",
            plane = TabPlane.HUMAN,
            initialUrl = clean,
            isIncognito = isIncognito
        )
        if (isIncognito) ensureWebViewCreated(tab)
        if (closed != null) {
            tab.title = closed.title
            tab.groupName = closed.groupName
            tab.lastScrollY = closed.scrollY
            tab.pendingRestoreScrollY = closed.scrollY
            tab.savedNavigation = closed.navigation
            tab.savedNavigationUrl = clean
        }
        tabs.add(tab)
        if (switchToTab || activeTabId == null) {
            activeTabId = tab.tabId
        }
        if (clean.isNotBlank()) {
            if (PdfDocumentEngine.isLikelyPdfUrl(clean)) {
                openPdfInTab(tab, clean)
            } else {
                loadTabUrlWhenGateReady(tab, clean)
            }
        }
        runtime.persistTabsState()
        return tab
    }

    /**
     * Opens or reuses a background Agent Tab (`✦ 青简协作`) WITHOUT switching `activeTabId`
     * so the user's current foreground reading is never interrupted!
     */
    fun openOrReuseAgentTab(taskId: String, pageId: String, targetUrl: String): BrowserTabItem {
        val existing = tabs.firstOrNull { it.boundTaskId == taskId && it.boundPageId == pageId }
        if (existing != null) {
            return existing
        }
        val tab = BrowserTabItem(
            tabId = "agent_${taskId}_$pageId",
            plane = TabPlane.AGENT,
            initialUrl = targetUrl.trim(),
            boundTaskId = taskId,
            boundPageId = pageId
        )
        tabs.add(tab)
        loadTabUrlWhenGateReady(tab, targetUrl.trim(), isBackgroundAgentRead = true)
        runtime.persistTabsState()
        return tab
    }

    fun promoteAgentTabToHuman(tabId: String) {
        tabs.firstOrNull { it.tabId == tabId }?.let {
            it.plane = TabPlane.HUMAN
            activeTabId = it.tabId
            runtime.persistTabsState()
        }
    }

    fun focusTabForHandoff(tabId: String, bannerText: String? = null) {
        tabs.firstOrNull { it.tabId == tabId }?.let {
            it.comparisonReturnTaskId = null
            if (bannerText != null) it.returnToTaskBanner = bannerText
            activeTabId = it.tabId
        }
    }

    // Only close the exact objects presented for confirmation, even if new tabs arrived meanwhile.
    internal fun closeConfirmedGroup(confirmed: List<BrowserTabItem>, incognito: Boolean) {
        val targets = confirmed.filter { it in tabs && !it.pinned && it.plane == TabPlane.HUMAN && it.isIncognito == incognito }
        if (targets.isEmpty()) return
        val selected = activeTab
        targets.sortedBy { it === selected }.forEach { closeTab(it.tabId, batch = true) }
        if (!incognito) {
            saveClosedPages()
            runCatching { CookieManager.getInstance().flush() }
        }
        if (humanTabs.isEmpty() || (!incognito && selected in targets && humanTabs.none { !it.isIncognito })) {
            openHumanTab("")
        } else {
            runtime.persistTabsState()
        }
    }

    fun closeTab(tabId: String) = closeTab(tabId, batch = false)

    private fun closeTab(tabId: String, batch: Boolean) {
        val idx = tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return
        dismissPromptsForTab(tabId)
        runtime.youtubeSubtitles.stopFor(tabId)
        val removed = tabs.removeAt(idx)
        previews.remove(removed.documentId)
        com.oms.browser.ui.CompanionChatSessionStore.release(tabId)
        removed.pdfLoadJob?.cancel()
        removed.pdfLoadJob = null
        runtime.bilingualTranslator.cancelForTab(removed)
        if (!removed.isIncognito && !removed.popup &&
            removed.plane == TabPlane.HUMAN &&
            (removed.url.startsWith("http://", ignoreCase = true) || removed.url.startsWith("https://", ignoreCase = true))
        ) {
            removed.captureReadingNavigation()
            val memento = ClosedTabMemento(
                url = removed.url,
                title = removed.title.ifBlank { removed.url },
                scrollY = removed.pendingRestoreScrollY.takeIf { it > 0 } ?: removed.lastScrollY,
                navigation = removed.savedNavigation.takeIf { removed.savedNavigationUrl == removed.url },
                groupName = removed.groupName
            )
            recentlyClosedTabs.add(0, memento)
            while (recentlyClosedTabs.size > 10) {
                recentlyClosedTabs.removeAt(recentlyClosedTabs.lastIndex)
            }
            if (!batch) saveClosedPages()
            lastUndoableClosedTab = memento
        }
        removed.pdfState = null
        removed.isPdfLoading = false
        removed.webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                if (removed.isIncognito) {
                    wv.clearCache(true)
                    wv.clearHistory()
                    wv.clearFormData()
                }
                if (!removed.isIncognito) wv.loadUrl("about:blank")
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
        }
        removed.webView = null
        if (activeTabId == tabId) {
            val humans = humanTabs.asReversed()
            val previous = humans.filter { it.isIncognito == removed.isIncognito }.maxByOrNull { it.lastSelectedAt }
            activeTabId = openerOf(removed)?.tabId ?: previous?.tabId ?: humans.maxByOrNull { it.lastSelectedAt }?.tabId ?: tabs.lastOrNull()?.tabId
        }
        if (!batch) runtime.persistTabsState()
        if (removed.isIncognito && tabs.none { it.isIncognito }) {
            // Last incognito tab gone: drop its cookies/storage instead of keeping them for next time.
            runtime.settings.endPrivateSession()
            runtime.faviconStore.clearPrivateIcons()
            IncognitoWebProfile.endSession()
            WebFilePicker.purgeCameraCaptures(appContext)
        } else if (!removed.isIncognito && !batch) {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun undoCloseLastTab(): BrowserTabItem? {
        if (recentlyClosedTabs.isEmpty()) {
            lastUndoableClosedTab = null
            return null
        }
        return reopenClosedTab(recentlyClosedTabs.first())
    }

    fun reopenClosedTab(memento: ClosedTabMemento): BrowserTabItem? {
        val index = recentlyClosedTabs.indexOfFirst { it === memento }
        if (index < 0) return null
        recentlyClosedTabs.removeAt(index)
        saveClosedPages()
        if (lastUndoableClosedTab === memento) lastUndoableClosedTab = null
        return createHumanTab(memento.url, switchToTab = true, isIncognito = false, closed = memento)
    }

    internal fun adjacentTab(delta: Int): BrowserTabItem? {
        val privateMode = activeTab?.isIncognito == true
        val list = humanTabs.filter { it.isIncognito == privateMode }
        if (list.isEmpty()) return null
        val current = list.indexOfFirst { it.tabId == activeTabId }
        if (current < 0) return null
        return list[Math.floorMod(current + delta, list.size)]
    }

    fun switchAdjacentHumanTab(delta: Int): BrowserTabItem? {
        val target = adjacentTab(delta) ?: return null
        activeTabId = target.tabId
        runtime.persistTabsState()
        return target
    }

    fun recordPageVisitIfAllowed(tab: BrowserTabItem, url: String, title: String) {
        if (tab.plane == TabPlane.HUMAN && !tab.isIncognito && url.isNotBlank()) {
            runtime.recordHistory(url, title)
        }
    }

    fun clearSiteDataForHost(tab: BrowserTabItem, host: String): Boolean {
        val cleanHost = host.trim().lowercase()
        if (tab !== activeTab || cleanHost.isEmpty() ||
            !Uri.parse(tab.url).host.equals(cleanHost, ignoreCase = true)
        ) return false
        return runCatching {
            val cm: CookieManager
            val ws: WebStorage
            if (tab.isIncognito) {
                val view = tab.webView ?: return false
                val profile = IncognitoWebProfile.currentProfile(view) ?: return false
                cm = profile.cookieManager
                ws = profile.webStorage
            } else {
                cm = CookieManager.getInstance()
                ws = WebStorage.getInstance()
            }
            val origins = listOf("https://$cleanHost", "http://$cleanHost")
            for (origin in origins) {
                ws.deleteOrigin(origin)
                ws.deleteOrigin("$origin/")
            }
            val rootDomain = cleanHost.removePrefix("www.")
            for (origin in origins) {
                val raw = cm.getCookie(origin) ?: continue
                raw.split(';').forEach { cookiePair ->
                    val name = cookiePair.substringBefore('=').trim()
                    if (name.isNotEmpty()) {
                        cm.setCookie(origin, "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                        cm.setCookie(origin, "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=$cleanHost; Path=/")
                        if (rootDomain != cleanHost) {
                            cm.setCookie(origin, "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Domain=.$rootDomain; Path=/")
                        }
                    }
                }
            }
            cm.flush()
            tab.webView?.clearCache(true)
        }.isSuccess
    }

    fun openLocalPdfFile(file: File): BrowserTabItem? {
        if (!file.exists() || !file.isFile) return null
        val fileUri = Uri.fromFile(file).toString()
        val targetTab = activeTab?.takeIf { it.plane == TabPlane.HUMAN && it.url.isBlank() }
            ?: openHumanTab("", switchToTab = true)
        targetTab.pdfLoadJob?.cancel()
        targetTab.documentId = java.util.UUID.randomUUID().toString()
        targetTab.url = fileUri
        targetTab.title = file.name
        targetTab.readerModeActive = false
        targetTab.loadError = null
        targetTab.blockedAppHijack = null
        targetTab.selectedText = ""
        targetTab.pdfState = null
        targetTab.isPdfLoading = true
        targetTab.isLoading = true
        targetTab.progress = 35
        activeTabId = targetTab.tabId
        runtime.bilingualTranslator.cancelForTab(targetTab)

        targetTab.pdfLoadJob = runtime.scope.launch {
            try {
                val parsedState = withContext(Dispatchers.IO) {
                    val bytes = file.readBytes()
                    val extracted = PdfDocumentEngine.extractPagesTextFromBytes(appContext, bytes)
                    val preview = PdfPreviewFile.Saved(file)
                    val pageCount = PdfDocumentEngine.openPdfPageCount(preview)
                    val snapshot = PdfDocumentEngine.buildLReadSnapshotFromPdf(
                        url = fileUri,
                        title = file.name,
                        pagesText = extracted.pages,
                        incomplete = extracted.incomplete || extracted.pages.size != pageCount
                    )
                    PdfTabState(
                        preview = preview,
                        title = file.name,
                        sourceUrl = fileUri,
                        pageCount = pageCount,
                        pagesText = extracted.pages,
                        snapshot = snapshot
                    )
                }
                targetTab.pdfState = parsedState
                targetTab.isPdfLoading = false
                targetTab.isLoading = false
                targetTab.progress = 100
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                targetTab.isPdfLoading = false
                targetTab.isLoading = false
                targetTab.progress = 0
                lastToastMessage = "本地 PDF 打开失败：${err.message}"
            }
        }
        return targetTab
    }

    fun exitFullscreenIfActive(): Boolean {
        if (fullscreenCustomView != null) {
            runCatching { fullscreenCallback?.onCustomViewHidden() }
            fullscreenCallback = null
            fullscreenCustomView = null
            fullscreenIsPortrait = false
            return true
        }
        return false
    }

    fun normalizeInputToUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return AiSearchRouter.resolveDeterministically(
            rawInput = trimmed,
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = runtime.proxyNodeCount > 0
        ).targetUrl
    }

    fun resumeRestoredTab(tab: BrowserTabItem) {
        if (!tab.awaitingRestore) return
        runtime.scope.launch {
            runtime.awaitProxyGateReady()
            if (tab.awaitingRestore && tab in tabs) {
                navigateTab(tab, tab.url, preserveRestoreScroll = true)
            }
        }
    }

    fun goBackOrHome(tab: BrowserTabItem): Boolean {
        tab.showDock()
        val view = tab.webView
        if (view?.canGoBack() == true) {
            view.goBack()
            return true
        }
        if (tab === activeTab && openerOf(tab) != null) {
            closeTab(tab.tabId)
            return true
        }
        tab.externalEntry = false
        if (tab.url.isBlank()) return false
        runtime.youtubeSubtitles.stopFor(tab.tabId)
        previews.remove(tab.documentId)
        tab.webView = null
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            view.stopLoading()
            view.webViewClient = WebViewClient()
            view.destroy()
        }
        tab.url = ""
        tab.rendererLost = false
        tab.title = "新标签页"
        tab.isLoading = false
        tab.stoppedLoad = null
        tab.loadError = null
        tab.savedNavigation = null
        tab.awaitingRestore = false
        tab.pendingRestoreScrollY = 0
        tab.lastScrollY = 0
        if (tab.isIncognito) {
            try {
                ensureWebViewCreated(tab)
            } catch (_: IncognitoWebProfile.Unavailable) {
                closeTab(tab.tabId)
                lastToastMessage = "无法继续独立无痕会话，已关闭该标签"
            }
        }
        runtime.persistTabsState()
        return true
    }

    fun stopPageLoad(tab: BrowserTabItem) {
        if (tab !== activeTab || !tab.isLoading || tab.isPdfLoading) return
        val view = tab.webView ?: return
        tab.stoppedLoad = if (view.copyBackForwardList().currentItem?.url == tab.url) {
            StoppedLoad.PARTIAL
        } else StoppedLoad.BEFORE_CONTENT
        tab.waitingForResponse = false
        tab.isLoading = false
        view.stopLoading()
        runtime.adAndSchemeGuard.clearTemporaryRawLoadForTab(tab.tabId)
        if (tab.stoppedLoad == StoppedLoad.PARTIAL) lastToastMessage = "已停止加载，可点刷新重试"
    }

    fun reloadOrStop(tab: BrowserTabItem) {
        if (tab !== activeTab) return
        when {
            tab.isPdfLoading -> exitPdfInTab(tab)
            tab.pdfState != null || PdfDocumentEngine.isLikelyPdfUrl(tab.url) ->
                openPdfInTab(tab, tab.pdfState?.sourceUrl ?: tab.url)
            tab.isLoading -> stopPageLoad(tab)
            tab.url.isNotBlank() -> reloadPage(tab)
        }
    }

    fun reloadPage(tab: BrowserTabItem) {
        val view = tab.webView
        tab.loadError = null
        if (view == null || tab.stoppedLoad == StoppedLoad.BEFORE_CONTENT) {
            navigateTab(tab, tab.url, preserveRestoreScroll = tab.rendererLost)
        } else {
            beginWebRequest(tab)
            view.reload()
        }
    }

    // Some providers delay onPageStarted until the server sends its response.
    private fun beginWebRequest(tab: BrowserTabItem) {
        if (tab.plane != TabPlane.HUMAN) return
        tab.stoppedLoad = null
        tab.waitingForResponse = true
        tab.progress = 0
        tab.isLoading = true
    }

    fun navigateTab(tab: BrowserTabItem, rawInput: String, preserveRestoreScroll: Boolean = false) {
        val plan = AiSearchRouter.resolveDeterministically(
            rawInput = rawInput,
            preferredEngine = SearchEngineTarget.AUTO_AI,
            hasProxyNodes = runtime.proxyNodeCount > 0
        )
        if (plan.targetUrl.isBlank()) return
        applyResolvedNavigation(
            tab = tab,
            url = plan.targetUrl,
            badge = if (plan.suggestResultDigest) plan.summaryBadge else AiSearchRouter.detectResultPageBadge(plan.targetUrl),
            preserveRestoreScroll = preserveRestoreScroll
        )
    }

    fun openOrNavigateSearchPlan(plan: ResolvedSearchPlan, targetTab: BrowserTabItem? = null): BrowserTabItem? {
        if (plan.targetUrl.isBlank()) return null
        val badge = if (plan.suggestResultDigest) {
            plan.summaryBadge
        } else {
            AiSearchRouter.detectResultPageBadge(plan.targetUrl)
        }
        val tab = targetTab ?: BrowserTabItem(
            tabId = "tab_${System.currentTimeMillis()}_${tabs.size}",
            plane = TabPlane.HUMAN,
            initialUrl = plan.targetUrl
        ).also {
            tabs.add(it)
            activeTabId = it.tabId
        }
        activeTabId = tab.tabId
        applyResolvedNavigation(tab, plan.targetUrl, badge, preserveRestoreScroll = false)
        return tab
    }

    private fun applyResolvedNavigation(
        tab: BrowserTabItem,
        url: String,
        badge: String?,
        preserveRestoreScroll: Boolean
    ) {
        tab.longPressTarget = null
        tab.selectedText = ""
        tab.url = url
        tab.awaitingRestore = false
        if (tab.rendererLost) {
            tab.rendererLost = false
            tab.stoppedLoad = null
        }
        if (!preserveRestoreScroll) {
            tab.externalEntry = false
            tab.savedNavigation = null
            tab.pendingRestoreScrollY = 0
        }
        tab.readerModeActive = false
        tab.pdfLoadJob?.cancel()
        tab.pdfLoadJob = null
        tab.pdfState = null
        tab.isPdfLoading = false
        runtime.bilingualTranslator.cancelForTab(tab)
        tab.loadError = null
        tab.blockedAppHijack = null
        tab.aiSearchSummaryBadge = badge
        tab.resultDigestDismissed = false
        if (PdfDocumentEngine.isLikelyPdfUrl(url)) {
            openPdfInTab(tab, url)
        } else {
            loadTabUrlWhenGateReady(tab, url)
        }
        runtime.persistTabsState()
    }

    fun openPdfInTab(
        tab: BrowserTabItem,
        pdfUrl: String,
        isBackgroundAgentRead: Boolean = false
    ) {
        val cleanUrl = pdfUrl.trim()
        if (cleanUrl.isBlank()) return
        tab.pdfLoadJob?.cancel()
        val documentId = java.util.UUID.randomUUID().toString()
        tab.documentId = documentId
        tab.url = cleanUrl
        tab.title = PdfDocumentEngine.deriveTitleFromUrl(cleanUrl)
        tab.readerModeActive = false
        tab.loadError = null
        tab.blockedAppHijack = null
        tab.selectedText = ""
        tab.pdfState = null
        tab.isPdfLoading = true
        tab.isLoading = true
        tab.progress = 20
        runtime.bilingualTranslator.cancelForTab(tab)

        tab.pdfLoadJob = runtime.scope.launch {
            val gateOk = runtime.awaitProxyGateReady()
            if (!gateOk) {
                val host = runCatching { Uri.parse(cleanUrl).host.orEmpty() }.getOrDefault("")
                tab.isPdfLoading = false
                tab.isLoading = false
                tab.progress = 0
                tab.loadError = TabLoadErrorInfo(
                    failedHost = host,
                    errorCode = -1,
                    description = "当前设备 WebView 缺少按站代理能力，已阻断受保护请求",
                    routeAction = RouteAction.STRICT_PROXY,
                    gatewayStage = ConnectionStage.BLOCKED_BY_POLICY,
                    gatewayDetail = runtime.proxyReadyStatus
                )
                return@launch
            }

            var unadopted: PdfPreviewFile? = null
            try {
                val downloadResult = withContext(Dispatchers.IO) {
                    runtime.proxyGateway.executeControlledDownload(
                        initialUrl = cleanUrl,
                        maxBytes = 60 * 1024 * 1024
                    )
                }

                if (tab.documentId != documentId) return@launch

                // Fallback cleanly to WebView when an auth/captcha HTML interstitial was returned instead of PDF bytes.
                if (downloadResult.contentType.contains("text/html", ignoreCase = true) &&
                    !PdfDocumentEngine.hasPdfMagicHeader(downloadResult.bytes)
                ) {
                    tab.isPdfLoading = false
                    tab.isLoading = false
                    loadUrlInWebViewDirect(tab, downloadResult.finalUrl, isBackgroundAgentRead)
                    return@launch
                }

                tab.progress = 75
                val parsedState = withContext(Dispatchers.IO) {
                    val preview = if (tab.isIncognito) {
                        PdfPreviewFile.Private.create(downloadResult.bytes)
                    } else {
                        val name = buildSafePdfFileName(downloadResult.finalUrl)
                        val file = runtime.downloadFiles.savePreview(name, downloadResult.bytes)
                        PdfPreviewFile.Saved(file)
                    }
                    unadopted = preview
                    val extracted = PdfDocumentEngine.extractPagesTextFromBytes(appContext, downloadResult.bytes)
                    val pageCount = PdfDocumentEngine.openPdfPageCount(preview)
                    val derivedTitle = PdfDocumentEngine.deriveTitleFromUrl(downloadResult.finalUrl)
                    val snapshot = PdfDocumentEngine.buildLReadSnapshotFromPdf(
                        url = downloadResult.finalUrl,
                        title = derivedTitle,
                        pagesText = extracted.pages,
                        incomplete = extracted.incomplete || extracted.pages.size != pageCount
                    )
                    PdfTabState(
                        preview = preview,
                        title = derivedTitle,
                        sourceUrl = downloadResult.finalUrl,
                        pageCount = pageCount,
                        pagesText = extracted.pages,
                        snapshot = snapshot
                    )
                }

                if (tab.documentId != documentId) return@launch
                tab.url = parsedState.sourceUrl
                tab.title = parsedState.title
                tab.pdfState = parsedState
                unadopted = null
                tab.isPdfLoading = false
                tab.isLoading = false
                tab.progress = 100
                recordPageVisitIfAllowed(tab, parsedState.sourceUrl, parsedState.title)
                runtime.persistTabsState()

                if (isBackgroundAgentRead && tab.boundTaskId != null && tab.boundPageId != null) {
                    val snap = parsedState.snapshot.copy(
                        snapshotId = "snap_${tab.boundTaskId}_${tab.boundPageId}_${System.currentTimeMillis()}"
                    )
                    tab.awaitingHumanLogin = false
                    runtime.persistSnapshotFile(snap)
                    val defaultQuote = snap.blocks.firstOrNull()?.let { blk ->
                        listOf(TextQuoteLocator.createSelectorFromBlock("Q_${tab.boundPageId}_1", blk, blk.plainText.take(48)))
                    }.orEmpty()
                    runtime.agentEngine.sealPageSnapshot(
                        taskId = tab.boundTaskId,
                        pageId = tab.boundPageId,
                        finalUrl = parsedState.sourceUrl,
                        snapshot = snap,
                        quotes = defaultQuote,
                        coordinatorHook = runtime.localCoordinator::onPageEvidenceDelivered
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (tab.documentId != documentId) return@launch
                val failedHost = runCatching { Uri.parse(cleanUrl).host.orEmpty() }.getOrDefault("")
                val decision = runtime.ruleEngine.decide(failedHost)
                val latestDiag = runtime.proxyGateway.diagnostics.latestForHost(failedHost)
                tab.isPdfLoading = false
                tab.isLoading = false
                tab.progress = 0
                tab.loadError = TabLoadErrorInfo(
                    failedHost = failedHost,
                    errorCode = -2,
                    description = err.message ?: "PDF 下载或解析失败",
                    routeAction = decision.action,
                    gatewayStage = latestDiag?.stage,
                    gatewayDetail = latestDiag?.errorSummary.orEmpty()
                )
                lastToastMessage = "PDF 加载失败: ${err.message}"
                if (isBackgroundAgentRead && tab.boundTaskId != null && tab.boundPageId != null) {
                    runtime.agentEngine.markPageRetryableProxyError(
                        tab.boundTaskId,
                        tab.boundPageId,
                        tab.loadError?.gatewayDetail?.ifBlank { tab.loadError?.description.orEmpty() }.orEmpty()
                    )
                }
            } finally {
                unadopted?.close()
            }
        }
    }

    fun exitPdfInTab(tab: BrowserTabItem) {
        tab.pdfLoadJob?.cancel()
        tab.pdfLoadJob = null
        tab.pdfState = null
        tab.isPdfLoading = false
        tab.isLoading = false
        tab.loadError = null
        val prevWebUrl = tab.webView?.url?.trim().orEmpty()
        if (prevWebUrl.startsWith("http") && !PdfDocumentEngine.isLikelyPdfUrl(prevWebUrl)) {
            tab.url = prevWebUrl
            tab.title = tab.webView?.title?.trim().orEmpty().ifBlank { prevWebUrl }
        } else {
            tab.url = ""
            tab.title = "新标签页"
        }
        runtime.persistTabsState()
    }

    suspend fun savePrivatePdf(pdf: PdfTabState) {
        val preview = pdf.preview as? PdfPreviewFile.Private ?: return
        withContext(Dispatchers.IO) {
            runtime.downloadFiles.save(buildSafePdfFileName(pdf.sourceUrl), preview::writeTo)
        }
    }

    private fun buildSafePdfFileName(finalUrl: String): String {
        val rawSeg = runCatching { Uri.parse(finalUrl).lastPathSegment.orEmpty() }.getOrDefault("")
        val sanitizedBase = rawSeg.removeSuffix(".pdf").removeSuffix(".PDF")
            .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            .trim('_')
            .take(48)
            .ifBlank { "document" }
        val shortHash = MessageDigest.getInstance("SHA-256")
            .digest(finalUrl.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "${sanitizedBase}_$shortHash.pdf"
    }

    private data class PendingBlobDownload(
        val tabId: String,
        val documentId: String,
        val suggestedName: String,
        val mimeType: String,
        val incognito: Boolean,
        val saveToGallery: Boolean,
        val expiresAtMs: Long
    )

    private val downloadNotifier by lazy { DownloadNotificationHelper(appContext) }
    private val nextDownloadNotificationId = AtomicInteger(4000)
    private val pendingBlobDownloads = ConcurrentHashMap<String, PendingBlobDownload>()

    class DownloadTask(
        val url: String,
        val suggestedName: String = "",
        val mimeType: String = "",
        val contentDisposition: String = "",
        val referer: String? = null,
        val userAgent: String? = null,
        val incognito: Boolean = false,
        val saveToGallery: Boolean = false,
        internal val sourceTabId: String? = null,
        internal val notificationId: Int = 0
    ) {
        var receivedBytes by mutableLongStateOf(0L)
            internal set
        val received: Int
            get() = receivedBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        var expected by mutableStateOf(-1L)
        var failed by mutableStateOf(false)
        internal val cancelFlag = AtomicBoolean(false)
        internal var job: Job? = null
        @Volatile
        internal var activeCallCancel: (() -> Unit)? = null

        val displayName: String
            get() = suggestedName.ifBlank {
                DownloadFiles.resolveDownloadFileName(url, contentDisposition, mimeType)
            }
    }

    val downloadTasks = mutableStateListOf<DownloadTask>()

    fun saveImageToGallery(imageUrl: String, source: BrowserTabItem) {
        downloadUrlControlled(
            rawUrl = imageUrl,
            source = source,
            mimeType = "image/*",
            saveToGallery = true
        )
    }

    fun downloadUrlControlled(
        rawUrl: String,
        source: BrowserTabItem,
        userAgent: String? = null,
        contentDisposition: String = "",
        mimeType: String = "",
        saveToGallery: Boolean = false
    ) {
        val clean = rawUrl.trim()
        when {
            clean.startsWith("data:", ignoreCase = true) -> {
                saveDataUriDownload(clean, source, contentDisposition, mimeType, saveToGallery)
            }
            clean.startsWith("blob:", ignoreCase = true) -> {
                requestBlobDownload(clean, source, contentDisposition, mimeType, saveToGallery)
            }
            clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true) -> {
                val resolvedHint = DownloadFiles.resolveDownloadFileName(
                    finalUrl = clean,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType
                )
                val task = DownloadTask(
                    url = clean,
                    suggestedName = resolvedHint,
                    mimeType = mimeType,
                    contentDisposition = contentDisposition,
                    referer = source.url.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) },
                    userAgent = userAgent?.takeIf { it.isNotBlank() } ?: source.webView?.settings?.userAgentString,
                    incognito = source.isIncognito,
                    saveToGallery = saveToGallery,
                    sourceTabId = source.tabId,
                    notificationId = nextDownloadNotificationId.getAndIncrement()
                )
                if (!source.isIncognito) downloadTasks.add(0, task)
                startDownload(task)
            }
            else -> {
                lastToastMessage = "暂不支持保存此类链接"
            }
        }
    }

    fun cancelDownload(task: DownloadTask) {
        task.cancelFlag.set(true)
        runCatching { task.activeCallCancel?.invoke() }
        task.job?.cancel()
        task.job = null
        downloadTasks.remove(task)
        if (task.notificationId > 0) downloadNotifier.cancel(task.notificationId)
        lastToastMessage = "已取消下载"
    }

    fun retryDownload(task: DownloadTask) {
        if (task.failed && task in downloadTasks) startDownload(task)
    }

    private fun resolveProfileCookieReader(task: DownloadTask): ((String) -> String?)? {
        if (task.incognito) {
            val view = tabs.firstOrNull { it.tabId == task.sourceTabId && it.isIncognito }?.webView ?: return null
            val profile = IncognitoWebProfile.currentProfile(view) ?: return null
            val cm = profile.cookieManager
            return { targetUrl -> runCatching { cm.getCookie(targetUrl) }.getOrNull() }
        }
        return { targetUrl -> runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull() }
    }

    private fun startDownload(task: DownloadTask) {
        task.cancelFlag.set(false)
        task.activeCallCancel = null
        task.receivedBytes = 0L
        task.expected = -1L
        task.failed = false
        lastToastMessage = if (task.saveToGallery) "正在保存图片" else "正在下载"
        val cookieReader = resolveProfileCookieReader(task)
        var lastNotifyMs = 0L
        if (!task.incognito && task.notificationId > 0) {
            downloadNotifier.showProgress(task.notificationId, task.displayName, 0L, -1L)
        }
        task.job = runtime.scope.launch {
            try {
                val (saved, finalMime) = withContext(Dispatchers.IO) {
                    var resolvedMime = task.mimeType
                    val file = runtime.downloadFiles.saveStreaming { part ->
                        val result = part.outputStream().buffered().use { out ->
                            runtime.proxyGateway.executeControlledStreamingDownload(
                                initialUrl = task.url,
                                output = out,
                                sessionCookies = cookieReader,
                                referer = task.referer,
                                userAgent = task.userAgent,
                                isCancelled = { task.cancelFlag.get() },
                                onCallCreated = { call -> task.activeCallCancel = { call.cancel() } },
                                onProgress = { size, total ->
                                    task.receivedBytes = size
                                    task.expected = total
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    if (!task.incognito && task.notificationId > 0 && now - lastNotifyMs >= 350L) {
                                        lastNotifyMs = now
                                        downloadNotifier.showProgress(task.notificationId, task.displayName, size, total)
                                    }
                                }
                            )
                        }
                        resolvedMime = result.contentType.ifBlank { task.mimeType }
                        val disposition = result.contentDisposition.ifBlank { task.contentDisposition }
                        DownloadFiles.resolveDownloadFileName(
                            finalUrl = result.finalUrl,
                            contentDisposition = disposition,
                            mimeType = resolvedMime,
                            fallbackName = task.suggestedName
                        )
                    }
                    file to resolvedMime
                }
                val galleryUri = if (task.saveToGallery) {
                    withContext(Dispatchers.IO) {
                        GalleryImageExporter.saveToGallery(appContext, saved, finalMime)
                    }
                } else null
                downloadTasks.remove(task)
                if (!task.incognito && task.notificationId > 0) {
                    downloadNotifier.showCompleted(task.notificationId, saved, finalMime, savedToGallery = galleryUri != null)
                }
                lastToastMessage = if (galleryUri != null) {
                    "已保存到相册（OmsBrowser）"
                } else {
                    "已保存 ${saved.name}"
                }
            } catch (cancelled: CancellationException) {
                downloadTasks.remove(task)
                if (task.notificationId > 0) downloadNotifier.cancel(task.notificationId)
                throw cancelled
            } catch (_: InterruptedIOException) {
                downloadTasks.remove(task)
                if (task.notificationId > 0) downloadNotifier.cancel(task.notificationId)
            } catch (_: Exception) {
                if (task.cancelFlag.get()) {
                    downloadTasks.remove(task)
                    if (task.notificationId > 0) downloadNotifier.cancel(task.notificationId)
                } else {
                    task.failed = true
                    if (!task.incognito && task.notificationId > 0) {
                        downloadNotifier.showFailed(task.notificationId, task.displayName)
                    }
                    lastToastMessage = if (task in downloadTasks) "下载失败，可在下载管理中重试" else "下载失败，请在原网页重试"
                }
            } finally {
                task.activeCallCancel = null
                task.job = null
            }
        }
    }

    private fun decodeBoundedDataUri(dataUri: String, maxBytes: Int = 25 * 1024 * 1024): Pair<ByteArray, String> {
        val commaIdx = dataUri.indexOf(',')
        require(commaIdx > 5) { "无效的 Data URI" }
        val header = dataUri.substring(5, commaIdx)
        val payload = dataUri.substring(commaIdx + 1)
        val mime = header.substringBefore(';').trim().lowercase().ifBlank { "application/octet-stream" }
        val isBase64 = header.split(';').any { it.trim().equals("base64", ignoreCase = true) }
        val bytes = if (isBase64) {
            // Reject obviously oversized base64 payloads before decoding into heap.
            require(payload.length <= (maxBytes.toLong() * 4L / 3L + 64L)) { "文件超过 25 MB 限制" }
            Base64.decode(payload, Base64.DEFAULT)
        } else {
            Uri.decode(payload).toByteArray(Charsets.UTF_8)
        }
        require(bytes.isNotEmpty()) { "文件内容为空" }
        require(bytes.size <= maxBytes) { "文件超过 25 MB 限制" }
        return bytes to mime
    }

    private fun saveDataUriDownload(
        dataUri: String,
        source: BrowserTabItem,
        contentDisposition: String,
        mimeHint: String,
        saveToGallery: Boolean
    ) {
        lastToastMessage = if (saveToGallery) "正在保存图片" else "正在保存文件"
        val notifyId = nextDownloadNotificationId.getAndIncrement()
        runtime.scope.launch {
            try {
                val (saved, mime) = withContext(Dispatchers.IO) {
                    val (bytes, detectedMime) = decodeBoundedDataUri(dataUri)
                    val effectiveMime = detectedMime.takeIf { it != "application/octet-stream" } ?: mimeHint
                    val name = DownloadFiles.resolveDownloadFileName(
                        finalUrl = "",
                        contentDisposition = contentDisposition,
                        mimeType = effectiveMime,
                        fallbackName = if (saveToGallery) "image" else "export"
                    )
                    runtime.downloadFiles.save(name) { it.write(bytes) } to effectiveMime
                }
                val galleryUri = if (saveToGallery) {
                    withContext(Dispatchers.IO) { GalleryImageExporter.saveToGallery(appContext, saved, mime) }
                } else null
                if (!source.isIncognito) {
                    downloadNotifier.showCompleted(notifyId, saved, mime, savedToGallery = galleryUri != null)
                }
                lastToastMessage = if (galleryUri != null) "已保存到相册（OmsBrowser）" else "已保存 ${saved.name}"
            } catch (err: Exception) {
                lastToastMessage = "保存失败：${err.message ?: "无法解析内联文件"}"
            }
        }
    }

    private fun requestBlobDownload(
        blobUrl: String,
        source: BrowserTabItem,
        contentDisposition: String,
        mimeType: String,
        saveToGallery: Boolean
    ) {
        val view = source.webView
        if (source !== activeTab || view == null || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            lastToastMessage = "当前页面暂不支持导出此临时文件"
            return
        }
        val now = System.currentTimeMillis()
        pendingBlobDownloads.entries.removeIf { it.value.expiresAtMs < now }
        val token = java.util.UUID.randomUUID().toString()
        val suggested = DownloadFiles.resolveDownloadFileName(
            finalUrl = "",
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            fallbackName = "export"
        )
        pendingBlobDownloads[token] = PendingBlobDownload(
            tabId = source.tabId,
            documentId = source.documentId,
            suggestedName = suggested,
            mimeType = mimeType,
            incognito = source.isIncognito,
            saveToGallery = saveToGallery,
            expiresAtMs = now + 30_000L
        )
        lastToastMessage = "正在导出文件…"
        val js = """
            (function(){
              var u = ${JSONObject.quote(blobUrl)};
              var t = ${JSONObject.quote(token)};
              fetch(u).then(function(r){ return r.blob(); }).then(function(b){
                if (!b || b.size > 26214400) {
                  window.omsBridge && window.omsBridge.postMessage(JSON.stringify({type:'blob_download', token:t, error:'导出文件超过 25 MB 限制'}));
                  return;
                }
                var fr = new FileReader();
                fr.onloadend = function(){
                  window.omsBridge && window.omsBridge.postMessage(JSON.stringify({type:'blob_download', token:t, dataUrl:String(fr.result || ''), mimeType:String(b.type || '')}));
                };
                fr.onerror = function(){
                  window.omsBridge && window.omsBridge.postMessage(JSON.stringify({type:'blob_download', token:t, error:'读取导出数据失败'}));
                };
                fr.readAsDataURL(b);
              }).catch(function(){
                window.omsBridge && window.omsBridge.postMessage(JSON.stringify({type:'blob_download', token:t, error:'临时文件已失效'}));
              });
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    internal fun handleBlobDownloadBridgeMessage(tab: BrowserTabItem, obj: JSONObject) {
        val token = obj.optString("token")
        if (token.isBlank()) return
        val pending = pendingBlobDownloads.remove(token) ?: return
        if (pending.expiresAtMs < System.currentTimeMillis() ||
            pending.tabId != tab.tabId ||
            pending.documentId != tab.documentId
        ) return
        val err = obj.optString("error")
        if (err.isNotBlank()) {
            lastToastMessage = err
            return
        }
        val dataUrl = obj.optString("dataUrl")
        if (!dataUrl.startsWith("data:", ignoreCase = true)) {
            lastToastMessage = "导出文件失败"
            return
        }
        val mime = obj.optString("mimeType").ifBlank { pending.mimeType }
        saveDataUriDownload(
            dataUri = dataUrl,
            source = tab,
            contentDisposition = "attachment; filename=\"${pending.suggestedName}\"",
            mimeHint = mime,
            saveToGallery = pending.saveToGallery
        )
    }

    /**
     * Fetches a webpage image for multimodal vision analysis:
     * - Supports inline `data:image/...;base64,...` URIs directly;
     * - Fetches `http://` / `https://` URLs exclusively through [BrowserStrictProxyGateway.executeControlledDownload]
     *   (`maxBytes = 15 MB`) so every redirect hop obeys `STRICT_PER_HOST`;
     * - Downscales proportionally to `<= 1280px` on the longest side and compresses to `WEBP_LOSSY` (quality 82),
     *   falling back cleanly to raw bytes + detected MIME when `BitmapFactory` cannot decode (e.g. SVG/AVIF/Robolectric).
     */
    suspend fun fetchAndCompressImageForVision(imageUrl: String): Pair<ByteArray, String> =
        withContext(Dispatchers.IO) {
            val cleanUrl = imageUrl.trim()
            require(cleanUrl.isNotEmpty()) { "图片地址为空" }

            val maxBytes = 15 * 1024 * 1024
            val (rawBytes, detectedMime) = if (cleanUrl.startsWith("data:", ignoreCase = true)) {
                val commaIdx = cleanUrl.indexOf(',')
                require(commaIdx > 5) { "无效的 Data URI 图片格式" }
                val header = cleanUrl.substring(5, commaIdx)
                val payload = cleanUrl.substring(commaIdx + 1)
                val mime = header.substringBefore(';').trim().lowercase()
                    .takeIf { it.startsWith("image/") } ?: "image/png"
                val isBase64 = header.split(';').any { it.trim().equals("base64", ignoreCase = true) }
                val bytes = if (isBase64) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    Uri.decode(payload).toByteArray(Charsets.UTF_8)
                }
                require(bytes.isNotEmpty()) { "内联图片数据为空" }
                require(bytes.size <= maxBytes) { "内联图片体积超出 15 MB 上限" }
                bytes to mime
            } else {
                val lower = cleanUrl.lowercase()
                require(lower.startsWith("http://") || lower.startsWith("https://")) {
                    "不支持的图片链接协议，仅支持 http(s) 与 data:image"
                }
                val downloadRes = runtime.proxyGateway.executeControlledDownload(
                    initialUrl = cleanUrl,
                    maxBytes = maxBytes
                )
                require(downloadRes.bytes.isNotEmpty()) { "下载的图片内容为空" }
                val headerMime = downloadRes.contentType.substringBefore(';').trim().lowercase()
                val mime = if (headerMime.startsWith("image/")) {
                    headerMime
                } else {
                    inferImageMimeFromUrl(downloadRes.finalUrl)
                }
                downloadRes.bytes to mime
            }

            val decoded = runCatching {
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            }.getOrNull() ?: return@withContext rawBytes to detectedMime

            var scaled: Bitmap? = null
            try {
                val width = decoded.width
                val height = decoded.height
                if (width <= 0 || height <= 0) {
                    return@withContext rawBytes to detectedMime
                }
                val maxDim = maxOf(width, height)
                val targetBitmap = if (maxDim > 1280) {
                    val ratio = 1280f / maxDim.toFloat()
                    val targetW = (width * ratio).toInt().coerceAtLeast(1)
                    val targetH = (height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                        if (it !== decoded) scaled = it
                    }
                } else {
                    decoded
                }
                val baos = ByteArrayOutputStream()
                val compressedOk = runCatching {
                    targetBitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, baos)
                }.getOrDefault(false)
                val outBytes = baos.toByteArray()
                if (compressedOk && outBytes.isNotEmpty()) {
                    outBytes to "image/webp"
                } else {
                    rawBytes to detectedMime
                }
            } finally {
                if (scaled != null && scaled !== decoded && !scaled!!.isRecycled) {
                    scaled!!.recycle()
                }
                if (!decoded.isRecycled) {
                    decoded.recycle()
                }
            }
        }

    private fun inferImageMimeFromUrl(url: String): String {
        val path = runCatching { Uri.parse(url).path.orEmpty().lowercase() }.getOrDefault(url.lowercase())
        return when {
            path.endsWith(".png") -> "image/png"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".svg") -> "image/svg+xml"
            path.endsWith(".avif") -> "image/avif"
            path.endsWith(".bmp") -> "image/bmp"
            else -> "image/jpeg"
        }
    }

    private fun loadTabUrlWhenGateReady(
        tab: BrowserTabItem,
        url: String,
        isBackgroundAgentRead: Boolean = false
    ) {
        if (PdfDocumentEngine.isLikelyPdfUrl(url)) {
            openPdfInTab(tab, url, isBackgroundAgentRead = isBackgroundAgentRead)
            return
        }
        runtime.scope.launch {
            val gateOk = runtime.awaitProxyGateReady()
            if (tab !in tabs || tab.url != url) return@launch
            if (!gateOk) {
                val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
                tab.loadError = TabLoadErrorInfo(
                    failedHost = host,
                    errorCode = -1,
                    description = "当前设备 WebView 缺少按站代理能力，已阻断受保护请求",
                    routeAction = RouteAction.STRICT_PROXY,
                    gatewayStage = ConnectionStage.BLOCKED_BY_POLICY,
                    gatewayDetail = runtime.proxyReadyStatus
                )
                return@launch
            }
            loadUrlInWebViewDirect(tab, url, isBackgroundAgentRead)
        }
    }

    private fun loadUrlInWebViewDirect(
        tab: BrowserTabItem,
        url: String,
        isBackgroundAgentRead: Boolean
    ) {
        val firstReadingView = tab.webView == null && tab.plane == TabPlane.HUMAN && tab === activeTab
        val wv = ensureWebViewCreated(tab)
        if (firstReadingView && tab.savedNavigationUrl == url && tab.savedNavigation != null) {
            wv.skipEmptyRestoreFrame = true
        }
        if (tab.plane == TabPlane.AGENT && wv.parent == null) {
            // Offscreen standard mobile viewport (1080x2340) so responsive layout & lazy-load compute cleanly!
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, 1080, 2340)
        }
        beginWebRequest(tab)
        val history = tab.savedNavigation.takeIf { tab.savedNavigationUrl == url && wv.url == null }
        if (history == null || !ReadingNavigationState.restore(wv, history)) wv.loadUrl(url)
        if (isBackgroundAgentRead && tab.boundTaskId != null && tab.boundPageId != null) {
            awaitSpaReadinessAndSealAgentSnapshot(tab)
        }
    }

    /**
     * SPA Readiness Gate (`MutationObserver` quiet window >= 600ms up to 8s budget) for background L1 reads.
     */
    private fun awaitSpaReadinessAndSealAgentSnapshot(tab: BrowserTabItem) {
        val taskId = tab.boundTaskId ?: return
        val pageId = tab.boundPageId ?: return
        runtime.scope.launch {
            val deadline = System.currentTimeMillis() + 8_500L
            while (System.currentTimeMillis() < deadline) {
                delay(450L)
                if (tab.loadError != null) {
                    runtime.agentEngine.markPageRetryableProxyError(
                        taskId,
                        pageId,
                        tab.loadError?.gatewayDetail?.ifBlank { tab.loadError?.description.orEmpty() }.orEmpty()
                    )
                    return@launch
                }
                if (!tab.isLoading && tab.progress >= 90) {
                    val quietCheck = evaluateJs(tab, "(Date.now() - (window.__omsLastMutationMs || 0)) >= 600")
                    if (quietCheck == "true") break
                }
            }
            delay(200L)
            val snap = captureLReadSnapshotFromTab(tab, snapshotId = "snap_${taskId}_${pageId}_${System.currentTimeMillis()}")
            if (snap == null) return@launch
            if (snap.completeness == ContentCompleteness.LOGIN_REQUIRED) {
                tab.awaitingHumanLogin = true
                val host = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault(tab.url)
                runtime.agentEngine.markPageWaitingLogin(taskId, pageId, host)
                return@launch
            }
            tab.awaitingHumanLogin = false
            runtime.persistSnapshotFile(snap)
            val defaultQuote = snap.blocks.firstOrNull()?.let { blk ->
                listOf(TextQuoteLocator.createSelectorFromBlock("Q_${pageId}_1", blk, blk.plainText.take(48)))
            }.orEmpty()
            runtime.agentEngine.sealPageSnapshot(
                taskId = taskId,
                pageId = pageId,
                finalUrl = tab.url,
                snapshot = snap,
                quotes = defaultQuote,
                coordinatorHook = runtime.localCoordinator::onPageEvidenceDelivered
            )
        }
    }

    suspend fun captureLReadSnapshotFromTab(
        tab: BrowserTabItem,
        snapshotId: String = "snap_${System.currentTimeMillis()}",
        expectedUrl: String? = null
    ): LReadSnapshot? {
        tab.pdfState?.let { pdf ->
            if (expectedUrl != null && pdf.sourceUrl != expectedUrl && tab.url != expectedUrl) return null
            return pdf.snapshot.copy(snapshotId = snapshotId)
        }
        val rawJson = evaluateJs(tab, BrowserDocumentScripts.buildExtractLReadSnapshotScript())
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.has("error") || (expectedUrl != null && root.optString("rawUrl") != expectedUrl)) return null
            val isLogin = root.optBoolean("isLoginWall", false)
            val blocksArr = root.optJSONArray("blocks")
            val blocks = ArrayList<PageBlock>()
            if (blocksArr != null) {
                for (i in 0 until blocksArr.length()) {
                    val o = blocksArr.getJSONObject(i)
                    blocks.add(
                        PageBlock(
                            anchorId = o.optString("anchorId", "b${i + 1}"),
                            tag = o.optString("tag", "p"),
                            plainText = o.optString("plainText"),
                            markdown = o.optString("markdown", o.optString("plainText"))
                        )
                    )
                }
            }
            val tablesArr = root.optJSONArray("tables")
            val tables = ArrayList<ExtractedTable>()
            if (tablesArr != null) {
                for (i in 0 until tablesArr.length()) {
                    val o = tablesArr.getJSONObject(i)
                    val hdrs = ArrayList<String>()
                    o.optJSONArray("headers")?.let { ha -> for (j in 0 until ha.length()) hdrs.add(ha.optString(j)) }
                    val rows = ArrayList<List<String>>()
                    o.optJSONArray("rows")?.let { ra ->
                        for (r in 0 until ra.length()) {
                            val rowCells = ArrayList<String>()
                            ra.optJSONArray(r)?.let { ca -> for (c in 0 until ca.length()) rowCells.add(ca.optString(c)) }
                            rows.add(rowCells)
                        }
                    }
                    val headerColumns = o.optJSONArray("rowHeaderColumns")?.let { labels ->
                        List(labels.length()) { r ->
                            val columns = labels.getJSONArray(r)
                            List(columns.length()) { c -> columns.getInt(c) }
                        }
                    }.orEmpty()
                    tables.add(ExtractedTable(o.optString("anchorId"), o.optString("caption"), hdrs, rows,
                        rowHeaderColumns = headerColumns))
                }
            }
            val linksArr = root.optJSONArray("links")
            val links = ArrayList<ExtractedLink>()
            if (linksArr != null) {
                for (i in 0 until linksArr.length()) {
                    val o = linksArr.getJSONObject(i)
                    links.add(ExtractedLink(o.optString("text"), o.optString("href"), o.optString("blockAnchor")))
                }
            }
            LReadSnapshot(
                snapshotId = snapshotId,
                canonicalUrl = root.optString("url", tab.url),
                title = root.optString("title", tab.title),
                author = root.optString("author", ""),
                completeness = when {
                    isLogin -> ContentCompleteness.LOGIN_REQUIRED
                    root.optString("coverageNote").isNotBlank() -> ContentCompleteness.PARTIAL_PREVIEW
                    else -> ContentCompleteness.FULL
                },
                completenessNote = root.optString("coverageNote"),
                blocks = blocks,
                tables = tables,
                links = links
            )
        }.getOrNull()
    }

    suspend fun toggleReaderMode(tab: BrowserTabItem) {
        tab.showDock()
        if (tab.readerModeActive) {
            tab.readerModeActive = false
            return
        }
        val document = tab.documentId
        val snap = captureLReadSnapshotFromTab(tab)
        if (tab !== activeTab || tab.documentId != document) return
        if (snap != null && snap.blocks.isNotEmpty()) {
            tab.readerIndex = 0
            tab.readerOffset = 0
            tab.readerSnapshot = snap
            tab.readerModeActive = true
        } else {
            lastToastMessage = "当前页面暂未识别到可重排的文章主体"
        }
    }

    suspend fun restoreHiddenElementsOnTab(tab: BrowserTabItem) {
        val count = evaluateJs(tab, "window.__omsRestoreHiddenElements ? window.__omsRestoreHiddenElements() : 0")
        lastToastMessage = "已恢复本页隐藏元素与滚动状态 ($count 处)"
    }

    fun reloadTabUnfilteredOnce(tab: BrowserTabItem) {
        tab.readerModeActive = false
        runtime.adAndSchemeGuard.enableTemporaryRawLoadForTab(tab.tabId)
        tab.webView?.reload()
        lastToastMessage = "本次已按原样重新加载（强制代理规则保持不变）"
    }

    suspend fun highlightQuoteInTab(tab: BrowserTabItem, exactQuote: String, blockAnchor: String, expectedUrl: String? = null): String {
        tab.pdfState?.let { pdf ->
            if (expectedUrl != null && tab.url != expectedUrl) return "STALE"
            return if (pdf.showCitation(blockAnchor, exactQuote)) "LOCATED_UNIQUE" else "NOT_FOUND"
        }
        tab.readerModeActive = false
        val js = BrowserDocumentScripts.buildHighlightQuoteScript(
            escapedExact = JSONObject.quote(exactQuote),
            escapedBlockAnchor = JSONObject.quote(blockAnchor),
            escapedUrl = expectedUrl?.let(JSONObject::quote) ?: "null"
        )
        val raw = evaluateJs(tab, js)
        return runCatching { JSONObject(raw).optString("status", "NOT_FOUND") }.getOrDefault("NOT_FOUND")
    }

    suspend fun observeLInteractFromTab(tab: BrowserTabItem): InteractivePageObservation? {
        if (tab.webView == null) return null
        val rawJson = evaluateJs(tab, BrowserDocumentScripts.buildExtractLInteractObservationScript())
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            val nodesArr = root.optJSONArray("nodes")
            val nodes = ArrayList<InteractiveNode>()
            if (nodesArr != null) {
                for (i in 0 until nodesArr.length()) {
                    val o = nodesArr.getJSONObject(i)
                    nodes.add(
                        InteractiveNode(
                            elementId = o.optString("elementId"),
                            tag = o.optString("tag"),
                            role = o.optString("role"),
                            label = o.optString("label"),
                            href = o.optString("href"),
                            currentValue = o.optString("currentValue"),
                            inViewport = o.optBoolean("inViewport", true)
                        )
                    )
                }
            }
            InteractivePageObservation(
                pageUrl = root.optString("pageUrl", tab.url),
                title = root.optString("title", tab.title),
                snapshotRevision = root.optLong("snapshotRevision", 1L),
                nodes = nodes,
                isLoginOrCaptchaWall = root.optBoolean("isLoginOrCaptchaWall", false)
            )
        }.getOrNull()
    }

    suspend fun executePageActionOnTab(tab: BrowserTabItem, command: PageActionCommand, confirmation: JSONObject? = null): JSONObject? {
        if (tab.webView == null) return null
        val actionObj = JSONObject()
            .put("actionType", command.actionType.name)
            .put("elementId", command.elementId)
            .put("inputValue", command.inputValue)
            .put("confirmation", confirmation)
        val raw = evaluateJs(tab, BrowserDocumentScripts.buildExecutePageActionScript(actionObj.toString()))
        if (raw.isBlank()) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    suspend fun highlightL3PrefillOnTab(tab: BrowserTabItem, elementId: String, label: String, confirmation: JSONObject? = null): Boolean {
        if (tab.webView == null) return false
        val js = BrowserDocumentScripts.buildHighlightL3PrefillScript(elementId, label, confirmation?.toString())
        val raw = evaluateJs(tab, js)
        return runCatching { JSONObject(raw).optBoolean("ok", false) }.getOrDefault(false)
    }

    /**
     * Captures either active `<video>` + CC captions or `L-Read` article/paper blocks into `AmbientVaultManager`.
     */
    suspend fun captureTabForAmbientOrManualReview(tab: BrowserTabItem, forceManual: Boolean = false) {
        if (tab.isIncognito && !forceManual) return
        if (tab.url.isBlank() || tab.comparisonDocument == tab.documentId) return
        val rawVideoJson = evaluateJs(tab, BrowserDocumentScripts.buildExtractVideoTelemetryScript())
        if (tab.comparisonDocument == tab.documentId) return
        if (rawVideoJson.isNotBlank() && rawVideoJson != "null") {
            val vo = runCatching { JSONObject(rawVideoJson) }.getOrNull()
            if (vo != null && vo.optString("type") == "video_telemetry") {
                runtime.ambientVault.onVideoTelemetryReceived(
                    telemetry = WebVideoTelemetry(
                        url = vo.optString("url", tab.url),
                        title = vo.optString("title", tab.title),
                        channelName = vo.optString("channel"),
                        durationSec = vo.optInt("durationSec", 0),
                        watchedSec = vo.optInt("watchedSec", 0),
                        description = vo.optString("description"),
                        captionLang = vo.optString("captionLang"),
                        captionTranscript = vo.optString("captionTranscript")
                    ),
                    forceManual = forceManual
                )
                return
            }
        }
        val snap = captureLReadSnapshotFromTab(tab, "snap_amb_${System.currentTimeMillis()}") ?: return
        if (tab.comparisonDocument == tab.documentId) return
        if (snap.completeness == ContentCompleteness.LOGIN_REQUIRED && !forceManual) return
        runtime.ambientVault.captureArticleOrPaperSnapshot(snap, tab.url, forceManual = forceManual)
    }

    suspend fun evaluateJs(tab: BrowserTabItem, script: String): String = withContext(Dispatchers.Main) {
        val wv = tab.webView ?: return@withContext ""
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(script) { raw ->
                if (!cont.isActive) return@evaluateJavascript
                val unquoted = if (raw != null && raw.startsWith("\"") && raw.endsWith("\"")) {
                    runCatching { JSONObject("{\"v\":$raw}").optString("v", "") }.getOrDefault(raw)
                } else {
                    raw ?: ""
                }
                cont.resume(unquoted)
            }
        }
    }

    fun applyUserAgentMode(tab: BrowserTabItem) {
        val settings = tab.webView?.settings ?: return
        // Otherwise pages without a viewport declaration start at desktop width (~980 CSS px).
        settings.useWideViewPort = tab.desktopMode
        settings.loadWithOverviewMode = tab.desktopMode
        settings.userAgentString = if (tab.desktopMode) {
            DESKTOP_CHROME_USER_AGENT
        } else {
            UaAndUrlSanitizer.sanitizeStandardChromeUserAgent(
                WebSettings.getDefaultUserAgent(appContext)
            )
        }
    }

    suspend fun wakeTabForCapture(tab: BrowserTabItem, timeoutMs: Long = 10_000L): Boolean {
        if (tab.pdfState != null) return true
        if (tab.webView == null) {
            if (!tab.url.startsWith("http")) return false
            val started = runCatching {
                withContext(Dispatchers.Main) {
                    val wv = ensureWebViewCreated(tab)
                    if (wv.parent == null) {
                        wv.measure(
                            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
                        )
                        wv.layout(0, 0, 1080, 2340)
                    }
                    tab.loadError = null
                    tab.isLoading = true
                    tab.progress = 0
                    if (tab.awaitingRestore) resumeRestoredTab(tab) else loadTabUrlWhenGateReady(tab, tab.url)
                }
                true
            }.getOrDefault(false)
            if (!started) return false
        } else if (!tab.isLoading) {
            return tab.loadError == null
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (tab.loadError != null) return false
            if (!tab.isLoading && tab.progress >= 90) {
                delay(200L)
                return tab.loadError == null
            }
            delay(150L)
        }
        return !tab.isLoading && tab.progress >= 90 && tab.loadError == null
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun ensureWebViewCreated(tab: BrowserTabItem): TouchUnimpededWebView {
        tab.webView?.let { return it }
        val wrapper = MutableContextWrapper(currentActivity ?: appContext)
        tab.contextWrapper = wrapper

        if (tab.isIncognito && !IncognitoWebProfile.isolationAvailable) throw IncognitoWebProfile.Unavailable()
        val wv = TouchUnimpededWebView(wrapper).apply {
            var touchSequence = 0
            onTouchDown = {
                touchSequence++
                tab.pendingRestoreScrollY = 0
            }
            onPull = { progress, released ->
                val allowed = activeTab === tab && tab.plane == TabPlane.HUMAN && !tab.isLoading &&
                    tab.selectedText.isBlank() && tab.longPressTarget == null && tab.loadError == null &&
                    fullscreenCustomView == null && tab.webView === this && tab.url == url
                if (allowed && progress == 1f && tab.pullProgress < 1f) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
                val refresh = released && allowed && tab.pullProgress == 1f
                tab.pullProgress = if (allowed) progress else 0f
                if (refresh) {
                    val doc = tab.documentId
                    val touch = touchSequence
                    val x = pullStart?.x ?: 0f
                    val y = pullStart?.y ?: 0f
                    // Leave editable content, media and nested scrollers in control of their own gestures.
                    evaluateJavascript("""(function(){
                        if (window.scrollY > 0 || document.querySelector('input:focus,textarea:focus,[contenteditable=true]:focus')) return false;
                        var scale = window.devicePixelRatio * (window.visualViewport ? visualViewport.scale : 1);
                        var el = document.elementFromPoint($x/scale, $y/scale);
                        if (!el || el.closest('input,textarea,select,[contenteditable],video,audio,iframe,canvas')) return false;
                        for (; el && el !== document.body; el = el.parentElement) {
                            if (el.scrollHeight > el.clientHeight && /auto|scroll/.test(getComputedStyle(el).overflowY)) return false;
                        }
                        return true;
                    })()""", { ready ->
                        if (ready == "true" && tab === activeTab && tab.webView === this &&
                            tab.documentId == doc && touchSequence == touch && !tab.isLoading && scrollY == 0
                        ) reloadPage(tab)
                    })
                }
            }
            val threshold = resources.displayMetrics.density * 36f
            onVerticalDrag = { delta ->
                if (tab === activeTab && tab.plane == TabPlane.HUMAN && !tab.isLoading &&
                    tab.selectedText.isBlank() && verticalScrollLimit() > height
                ) {
                    if (delta < 0 || scrollY > threshold) tab.trackReadingDrag(delta, threshold)
                }
            }
            // Profile binding must happen before the WebView is used for anything else.
            val cm = if (tab.isIncognito) {
                try {
                    IncognitoWebProfile.attach(this)
                } catch (e: IncognitoWebProfile.Unavailable) {
                    destroy()
                    throw e
                }
            } else CookieManager.getInstance()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true // Private tabs already have their own verified profile.
                databaseEnabled = !tab.isIncognito
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                textZoom = runtime.settings.webTextZoom
                if (tab.isIncognito) {
                    @Suppress("DEPRECATION")
                    saveFormData = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                }
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
                allowFileAccess = false
                allowContentAccess = true
            }

            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, !tab.isIncognito)

            // Install modern AndroidX DocumentStartJavaScript + WebMessageListener (replaces @JavascriptInterface!)
            val hasBridge = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
            val hasDocumentStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            if (hasBridge) {
                WebViewCompat.addWebMessageListener(
                    this,
                    "omsBridge",
                    setOf("*")
                ) { _, message, sourceOrigin, isMainFrame, _ ->
                    if (this !== tab.webView) return@addWebMessageListener
                    val data = message.data ?: return@addWebMessageListener
                    // Only the top-level document of the page this tab shows may talk to the bridge;
                    // ad/embed iframes could otherwise forge vault captures or selections.
                    if (!OmsBridgeMessagePolicy.acceptsSource(tab.url, sourceOrigin.toString(), isMainFrame)) {
                        return@addWebMessageListener
                    }
                    runCatching {
                        val obj = JSONObject(data)
                        when (obj.optString("type")) {
                            "selection_changed" -> {
                                tab.selectedText = OmsBridgeMessagePolicy.clip(
                                    obj.optString("text"), OmsBridgeMessagePolicy.MAX_SELECTION_CHARS
                                )
                                tab.selectedBlockAnchor = OmsBridgeMessagePolicy.clip(obj.optString("blockAnchor"), 64)
                            }
                            "video_telemetry" -> {
                                if (tab.plane == TabPlane.HUMAN && !tab.isIncognito && tab.comparisonDocument != tab.documentId) {
                                    val watchedSec = obj.optInt("watchedSec", 0)
                                    tab.maxVideoWatchedSec = maxOf(tab.maxVideoWatchedSec, watchedSec)
                                    runtime.ambientVault.onVideoTelemetryReceived(
                                        WebVideoTelemetry(
                                            // A page-supplied URL is kept only when same-origin with the tab,
                                            // so a page cannot file captures under another site's identity.
                                            url = OmsBridgeMessagePolicy.trustedPageUrl(tab.url, obj.optString("url")),
                                            title = OmsBridgeMessagePolicy.clip(
                                                obj.optString("title", tab.title), OmsBridgeMessagePolicy.MAX_TITLE_CHARS
                                            ),
                                            channelName = OmsBridgeMessagePolicy.clip(
                                                obj.optString("channel"), OmsBridgeMessagePolicy.MAX_TITLE_CHARS
                                            ),
                                            durationSec = obj.optInt("durationSec", 0),
                                            watchedSec = watchedSec,
                                            description = OmsBridgeMessagePolicy.clip(
                                                obj.optString("description"), OmsBridgeMessagePolicy.MAX_DESCRIPTION_CHARS
                                            ),
                                            captionLang = OmsBridgeMessagePolicy.clip(obj.optString("captionLang"), 32),
                                            captionTranscript = OmsBridgeMessagePolicy.clip(
                                                obj.optString("captionTranscript"), OmsBridgeMessagePolicy.MAX_TRANSCRIPT_CHARS
                                            )
                                        ),
                                        forceManual = false
                                    )
                                }
                            }
                            "blob_download" -> {
                                handleBlobDownloadBridgeMessage(tab, obj)
                            }
                        }
                    }
                }
            }
            if (hasDocumentStart) {
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    BrowserDocumentScripts.buildDocumentStartBootstrapScript(
                        blockWebRtcUdp = true,
                        enableCosmeticClean = !runtime.adAndSchemeGuard.isTemporaryRawLoadEnabled(tab.tabId)
                    ),
                    setOf("*")
                )
            }

            webViewClient = object : WebViewClient() {
                // P1-6: Automatically answer ONLY our in-process loopback gateway's 407 challenge;
                // prompt user natively for regular website HTTP Basic/Digest authentication.
                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    val gw = runtime.proxyGateway
                    if (handler != null && gw.matchesLocalAuthChallenge(host, gw.port, realm)) {
                        handler.proceed(gw.authUser, gw.authSecret)
                    } else if (handler != null && view === tab.webView && tab === activeTab && tab.plane == TabPlane.HUMAN) {
                        dismissPromptsForTab(tab.tabId)
                        pendingHttpAuthPrompt = PendingHttpAuthPrompt(
                            tabId = tab.tabId,
                            documentId = tab.documentId,
                            host = host.orEmpty().ifBlank { runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("") },
                            realm = realm.orEmpty(),
                            handler = handler
                        )
                    } else {
                        handler?.cancel()
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    handler?.cancel()
                    if (view !== tab.webView) return
                    val failedUrl = error?.url.orEmpty()
                    val failedHost = runCatching { Uri.parse(failedUrl).host.orEmpty() }.getOrDefault("")
                    val tabHost = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("")
                    if (failedHost.isNotEmpty() && tabHost.isNotEmpty() && !failedHost.equals(tabHost, ignoreCase = true)) {
                        return
                    }
                    val targetHost = failedHost.ifBlank { tabHost }
                    tab.waitingForResponse = false
                    tab.isLoading = false
                    val decision = runtime.ruleEngine.decide(targetHost)
                    val latestDiag = runtime.proxyGateway.diagnostics.latestForHost(targetHost)
                    tab.loadError = TabLoadErrorInfo(
                        failedHost = targetHost,
                        errorCode = TabLoadErrorInfo.SSL_ERROR_CODE,
                        description = TabLoadErrorInfo.describeSslPrimaryError(error?.primaryError ?: -1),
                        routeAction = decision.action,
                        gatewayStage = latestDiag?.stage,
                        gatewayDetail = latestDiag?.errorSummary.orEmpty()
                    )
                }

                // P2-2: Return empty 204 ONLY on verified ad blacklist hits; return `null` for all allowed requests!
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    val reqUrl = req.url?.toString().orEmpty()
                    req.url?.host?.let { h -> tab.observedPageHosts.add(h.lowercase()) }
                    if (!runtime.settings.adBlockEnabled) return null
                    return when (val v = runtime.adAndSchemeGuard.evaluateRequest(
                        tabId = tab.tabId,
                        pageUrl = tab.url,
                        requestUrl = reqUrl,
                        isMainFrame = req.isForMainFrame
                    )) {
                        is RequestFilterVerdict.AllowToKernel -> null
                        is RequestFilterVerdict.BlockEmptyResponse -> {
                            tab.blockedAdRuleIds.add(v.ruleId)
                            WebResourceResponse(
                                "text/plain",
                                "UTF-8",
                                204,
                                "No Content",
                                mapOf("Access-Control-Allow-Origin" to "*"),
                                ByteArrayInputStream(ByteArray(0))
                            )
                        }
                    }
                }

                // P2-3: Block automatic external App scheme hijacking (`intent://`, `zhihu://`, `tbopen://`)
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val rawTarget = request?.url?.toString().orEmpty()
                    return when (val v = runtime.adAndSchemeGuard.evaluateNavigationScheme(rawTarget)) {
                        is NavigationSchemeVerdict.AllowInBrowser -> {
                            if (request?.isForMainFrame != false && PdfDocumentEngine.isLikelyPdfUrl(rawTarget)) {
                                openPdfInTab(tab, rawTarget)
                                true
                            } else {
                                false
                            }
                        }
                        is NavigationSchemeVerdict.BlockAppHijack -> {
                            tab.blockedAppHijack = BlockedHijackPrompt(v.scheme, v.appDisplayName, v.rawUrl)
                            true
                        }
                        is NavigationSchemeVerdict.AllowExternalAppOnce,
                        is NavigationSchemeVerdict.PromptSystemAction -> {
                            runCatching {
                                val intent = android.content.Intent.parseUri(rawTarget, android.content.Intent.URI_INTENT_SCHEME)
                                // Web-originated intents may only reach BROWSABLE activities, never an
                                // explicit component or selector chosen by the page.
                                intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                                intent.component = null
                                intent.selector = null
                                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                (currentActivity ?: appContext).startActivity(intent)
                            }
                            true
                        }
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (view !== tab.webView) return
                    dismissPromptsForTab(tab.tabId)
                    runtime.youtubeSubtitles.stopFor(tab.tabId)
                    tab.longPressTarget = null
                    previews.remove(tab.documentId)
                    tab.documentId = java.util.UUID.randomUUID().toString()
                    tab.stoppedLoad = null
                    tab.waitingForResponse = false
                    tab.loadError = null
                    tab.progress = 0
                    tab.isLoading = true
                    tab.readerModeActive = false
                    tab.readerSnapshot = null
                    tab.updateReadingProgress(0, 0, 0)
                    tab.selectedText = ""
                    tab.maxScrollDeltaPx = 0
                    tab.maxVideoWatchedSec = 0
                    tab.pdfState = null
                    tab.isPdfLoading = false
                    runtime.bilingualTranslator.cancelForTab(tab)
                    if (!url.isNullOrBlank()) {
                        if (tab.url != url) tab.pendingRestoreScrollY = 0
                        tab.url = url
                        tab.observedPageHosts.clear()
                        Uri.parse(url).host?.let { tab.observedPageHosts.add(it.lowercase()) }
                        applyWebAppearanceToTab(tab)
                        if (favicon != null) {
                            runtime.faviconStore.putIcon(url, favicon, isIncognito = tab.isIncognito)
                        }
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (view !== tab.webView) return
                    if (tab.url != url) tab.longPressTarget = null
                    if (!url.isNullOrBlank() &&
                        (url.startsWith("http://") || url.startsWith("https://")) &&
                        url.substringBefore('#') != tab.url.substringBefore('#')
                    ) {
                        runtime.youtubeSubtitles.stopFor(tab.tabId)
                        previews.remove(tab.documentId)
                        tab.showDock()
                        tab.readerModeActive = false
                        tab.readerSnapshot = null
                        tab.url = url
                        tab.documentId = java.util.UUID.randomUUID().toString()
                        tab.selectedText = ""
                        tab.maxScrollDeltaPx = 0
                        tab.maxVideoWatchedSec = 0
                        runtime.bilingualTranslator.clearForTab(tab)
                        applyWebAppearanceToTab(tab)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (view !== tab.webView || tab.stoppedLoad != null) return
                    tab.isLoading = false
                    runtime.adAndSchemeGuard.clearTemporaryRawLoadForTab(tab.tabId)
                    if (tab.loadError != null) return
                    if (!url.isNullOrBlank()) {
                        tab.url = url
                        val detectedBadge = AiSearchRouter.detectResultPageBadge(url)
                        if (detectedBadge != null && tab.aiSearchSummaryBadge == null) {
                            tab.aiSearchSummaryBadge = detectedBadge
                        } else if (detectedBadge == null && tab.aiSearchSummaryBadge != null && !url.contains("search") && !url.contains("scholar")) {
                            // Clear search result digest pill when user clicks through into an article/paper detail page
                            tab.aiSearchSummaryBadge = null
                        }
                    }
                    if (hasBridge && !hasDocumentStart && tab.plane == TabPlane.HUMAN) {
                        view?.evaluateJavascript(BrowserDocumentScripts.buildSelectionWatcherScript(), null)
                    }
                    val pageTitle = view?.title?.trim().orEmpty()
                    if (pageTitle.isNotBlank()) tab.title = pageTitle
                    if (tab.pendingRestoreScrollY > 0 && view != null) {
                        val targetY = tab.pendingRestoreScrollY
                        val document = tab.documentId
                        fun applyScroll(attempt: Int) {
                            if (tab.webView !== view || tab.documentId != document || tab.pendingRestoreScrollY != targetY) return
                            view.scrollTo(0, targetY)
                            if (view.scrollY >= targetY || attempt >= 12) {
                                tab.pendingRestoreScrollY = 0
                                tab.lastScrollY = view.scrollY
                                tab.maxScrollDeltaPx = 0
                            } else view.postDelayed({ applyScroll(attempt + 1) }, 100L)
                        }
                        // The renderer may still adjust its history scroll for an image above the
                        // viewport after onPageFinished. Wait for the loaded layout to reach a frame.
                        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                view.postOnAnimation { applyScroll(0) }
                            }
                        })
                    }
                    if (!url.isNullOrBlank()) {
                        recordPageVisitIfAllowed(tab, url, tab.title)
                    }
                    tab.captureReadingNavigation()
                    schedulePreview(tab)
                    scheduleTrim()
                    runtime.persistTabsState()
                    if (!tab.isIncognito) {
                        runCatching { CookieManager.getInstance().flush() }
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    rendererGone(tab, view)
                    return true
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame != true || view !== tab.webView || tab.stoppedLoad != null) return
                    tab.waitingForResponse = false
                    tab.isLoading = false
                    val failedHost = request.url?.host.orEmpty()
                    val decision = runtime.ruleEngine.decide(failedHost)
                    val latestDiag = runtime.proxyGateway.diagnostics.latestForHost(failedHost)
                    tab.loadError = TabLoadErrorInfo(
                        failedHost = failedHost,
                        errorCode = error?.errorCode ?: -1,
                        description = error?.description?.toString().orEmpty(),
                        routeAction = decision.action,
                        gatewayStage = latestDiag?.stage,
                        gatewayDetail = latestDiag?.errorSummary.orEmpty()
                    )
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (view !== tab.webView || tab.isPdfLoading) return
                    tab.progress = newProgress
                    // Only end requests without a document (e.g. HTTP 204) here.
                    // WebView may report 100 while a document still waits for images.
                    if (newProgress == 100 && tab.waitingForResponse) {
                        tab.waitingForResponse = false
                        tab.isLoading = false
                    }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (view === tab.webView && !title.isNullOrBlank()) tab.title = title
                }

                override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                    if (view == null || view !== tab.webView || icon == null) return
                    val sourceUrl = view.url?.takeIf { it.startsWith("http", true) } ?: tab.url
                    runtime.faviconStore.putIcon(sourceUrl, icon, isIncognito = tab.isIncognito)
                }

                // B0: OAuth popup child window support (`target="_blank"` / `window.open` sign-in flows)
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    if (!isUserGesture || view !== tab.webView || tab !== activeTab) return false
                    val permissions = runtime.settings.sitePermissions(tab.isIncognito)
                    if (!permissions.allows(view?.url ?: tab.url, SitePermission.NEW_WINDOW)) {
                        lastToastMessage = "已阻止新窗口，可在网站权限中开启"
                        return false
                    }
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popupTab = openLinkFrom(tab, "", switchToTab = true) ?: return false
                    popupTab.popup = true
                    val childWv = ensureWebViewCreated(popupTab)
                    transport.webView = childWv
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (tab.popup && window != null && window === tab.webView && tab in tabs) {
                        closeTab(tab.tabId)
                    }
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    if (tab.plane != TabPlane.HUMAN || tab !== activeTab || tab.webView !== this@apply) {
                        runCatching { request.deny() }
                        return
                    }
                    val mapped = mutableListOf<SensitiveSitePermission>()
                    val supportedResources = mutableListOf<String>()
                    request.resources.orEmpty().forEach { res ->
                        when (res) {
                            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                                mapped.add(SensitiveSitePermission.CAMERA)
                                supportedResources.add(res)
                            }
                            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                                mapped.add(SensitiveSitePermission.MICROPHONE)
                                supportedResources.add(res)
                            }
                            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> {
                                mapped.add(SensitiveSitePermission.PROTECTED_MEDIA)
                                supportedResources.add(res)
                            }
                        }
                    }
                    val origin = request.origin?.toString().orEmpty().ifBlank { tab.url }
                    if (mapped.isEmpty() || origin.isBlank()) {
                        runCatching { request.deny() }
                        return
                    }
                    val perms = mapped.distinct()
                    val resArray = supportedResources.distinct().toTypedArray()
                    val sites = runtime.settings.sitePermissions(tab.isIncognito)
                    val policies = perms.map { sites.policy(origin, it) }
                    when {
                        policies.any { it == PermissionPolicy.BLOCK } -> {
                            runCatching { request.deny() }
                        }
                        policies.all { it == PermissionPolicy.ALLOW } -> {
                            val docId = tab.documentId
                            ensureAndroidRuntimePermissions(requiredAndroidPermissions(perms)) { granted ->
                                if (granted && tab === activeTab && tab.documentId == docId) {
                                    runCatching { request.grant(resArray) }
                                } else {
                                    runCatching { request.deny() }
                                }
                            }
                        }
                        else -> {
                            dismissPromptsForTab(tab.tabId)
                            pendingWebPermissionPrompt = PendingWebPermissionPrompt(
                                tabId = tab.tabId,
                                documentId = tab.documentId,
                                origin = origin,
                                isIncognito = tab.isIncognito,
                                permissions = perms,
                                resources = resArray,
                                request = request
                            )
                        }
                    }
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                    if (request != null && pendingWebPermissionPrompt?.request === request) {
                        pendingWebPermissionPrompt = null
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    if (callback == null) return
                    val cleanOrigin = origin.orEmpty().ifBlank { tab.url }
                    if (tab.plane != TabPlane.HUMAN || tab !== activeTab || tab.webView !== this@apply || cleanOrigin.isBlank()) {
                        runCatching { callback.invoke(origin, false, false) }
                        return
                    }
                    val sites = runtime.settings.sitePermissions(tab.isIncognito)
                    when (sites.policy(cleanOrigin, SensitiveSitePermission.GEOLOCATION)) {
                        PermissionPolicy.BLOCK -> {
                            runCatching { callback.invoke(cleanOrigin, false, false) }
                        }
                        PermissionPolicy.ALLOW -> {
                            val docId = tab.documentId
                            ensureAndroidRuntimePermissions(requiredAndroidPermissions(listOf(SensitiveSitePermission.GEOLOCATION))) { granted ->
                                val allowNow = granted && tab === activeTab && tab.documentId == docId
                                runCatching { callback.invoke(cleanOrigin, allowNow, false) }
                            }
                        }
                        PermissionPolicy.ASK -> {
                            dismissPromptsForTab(tab.tabId)
                            pendingGeolocationPrompt = PendingGeolocationPrompt(
                                tabId = tab.tabId,
                                documentId = tab.documentId,
                                origin = cleanOrigin,
                                isIncognito = tab.isIncognito,
                                callback = callback
                            )
                        }
                    }
                }

                override fun onGeolocationPermissionsHidePrompt() {
                    if (pendingGeolocationPrompt?.tabId == tab.tabId) {
                        pendingGeolocationPrompt = null
                    }
                }

                // B0: File upload chooser (`<input type="file">`) with optional camera capture
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    val callback = filePathCallback ?: return false
                    val picker = fileChooserParams?.let { WebFilePicker.from(it.mode, it.acceptTypes, it.isCaptureEnabled) }
                    val launch = onRequestOpenFileChooser
                    if (picker == null || launch == null || pendingFileChooser != null || webView !== tab.webView || tab !== activeTab) {
                        callback.onReceiveValue(null)
                        return true
                    }
                    val permissions = runtime.settings.sitePermissions(tab.isIncognito)
                    val page = webView?.url ?: tab.url
                    if (!permissions.allows(page, SitePermission.FILE_PICKER)) {
                        lastToastMessage = "已阻止文件选择，可在网站权限中开启"
                        callback.onReceiveValue(null)
                        return true
                    }
                    val (launchIntent, captureFile) = picker.prepareLaunchIntent(appContext)
                    val document = tab.documentId
                    pendingFileChooser = { code, data ->
                        val sameDocument = tab === activeTab && tab.webView === webView && tab.documentId == document
                        val uris = if (sameDocument && permissions.allows(page, SitePermission.FILE_PICKER)) {
                            picker.selected(appContext, code, data, captureFile)
                        } else {
                            captureFile?.delete()
                            null
                        }
                        callback.onReceiveValue(uris)
                    }
                    try {
                        launch(launchIntent)
                    } catch (_: android.content.ActivityNotFoundException) {
                        finishFileChooser(Activity.RESULT_CANCELED, null)
                        lastToastMessage = "系统文件选择器不可用"
                    } catch (_: SecurityException) {
                        finishFileChooser(Activity.RESULT_CANCELED, null)
                        lastToastMessage = "系统限制了文件选择，请检查设备设置"
                    }
                    return true
                }

                // B0: Fullscreen video playback
                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    fullscreenIsPortrait = false
                    fullscreenCustomView = view
                    fullscreenCallback = callback
                    if (tab === activeTab && tab.webView === this@apply) {
                        evaluateJavascript(
                            "(function(){var v=document.fullscreenElement&&document.fullscreenElement.tagName==='VIDEO'?document.fullscreenElement:document.querySelector('video');return v&&v.videoHeight>v.videoWidth?'portrait':'landscape';})()"
                        ) { orientation ->
                            if (fullscreenCustomView === view) {
                                fullscreenIsPortrait = orientation == "\"portrait\""
                            }
                        }
                    }
                }

                override fun onHideCustomView() {
                    fullscreenCustomView = null
                    fullscreenCallback = null
                    fullscreenIsPortrait = false
                }
            }

            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (tab.plane == TabPlane.HUMAN && scrollY > 0 && bottom - top != oldBottom - oldTop) {
                    tab.updateReadingProgress(scrollY, verticalScrollLimit(), height)
                }
            }

            // Track scroll offset for cold-restart tab recovery & active reading engagement
            setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (tab.webView !== this) return@setOnScrollChangeListener
                tab.lastScrollY = scrollY
                if (tab.plane == TabPlane.HUMAN) {
                    tab.updateReadingProgress(scrollY, verticalScrollLimit(), height)
                    if (!tab.isLoading) schedulePreview(tab)
                }
                val delta = kotlin.math.abs(scrollY - oldScrollY)
                if (delta > 0) {
                    tab.maxScrollDeltaPx = (tab.maxScrollDeltaPx + delta).coerceAtMost(100_000)
                }
            }

            setOnLongClickListener {
                if (tab !== activeTab || this !== tab.webView) return@setOnLongClickListener false
                val hit = hitTestResult
                val target = when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> LongPressHitTarget.fromWebView(hit.extra, null)
                    WebView.HitTestResult.IMAGE_TYPE -> LongPressHitTarget.fromWebView(null, hit.extra, allowInline = !tab.isIncognito)
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        // HitTestResult.extra cannot distinguish the surrounding anchor from its image.
                        val document = tab.documentId
                        val touch = touchSequence
                        val selection = tab.lastSelectedAt
                        val page = tab.url
                        val reply = Handler(Looper.getMainLooper()) { message ->
                            if (tab === activeTab && this === tab.webView && document == tab.documentId &&
                                touch == touchSequence && page == tab.url && selection == tab.lastSelectedAt && tab in tabs
                            ) {
                                tab.longPressTarget = LongPressHitTarget.fromWebView(
                                    message.data.getString("url"), message.data.getString("src"), allowInline = !tab.isIncognito
                                )
                            }
                            true
                        }
                        requestFocusNodeHref(reply.obtainMessage())
                        return@setOnLongClickListener true
                    }
                    else -> null
                } ?: return@setOnLongClickListener false
                tab.longPressTarget = target
                true
            }

            // P1-5 & B0: Self-governed proxy-aware downloader & native PDF interception
            setDownloadListener { dlUrl, userAgent, contentDisposition, mimeType, _ ->
                if ((dlUrl.startsWith("http://", true) || dlUrl.startsWith("https://", true)) &&
                    (mimeType.equals("application/pdf", ignoreCase = true) || PdfDocumentEngine.isLikelyPdfUrl(dlUrl)) &&
                    !contentDisposition.contains("attachment", ignoreCase = true)
                ) {
                    openPdfInTab(tab, dlUrl)
                } else {
                    downloadUrlControlled(
                        rawUrl = dlUrl,
                        source = tab,
                        userAgent = userAgent,
                        contentDisposition = contentDisposition,
                        mimeType = mimeType
                    )
                }
            }
        }

        tab.webView = wv
        applyUserAgentMode(tab)
        applyWebAppearanceToTab(tab)
        return wv
    }
}
