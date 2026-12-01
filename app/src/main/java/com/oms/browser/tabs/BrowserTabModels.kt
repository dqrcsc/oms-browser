package com.oms.browser.tabs

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Message
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume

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
)

data class TabLoadErrorInfo(
    val failedHost: String,
    val errorCode: Int,
    val description: String,
    val routeAction: RouteAction,
    val gatewayStage: ConnectionStage?,
    val gatewayDetail: String
)

data class ClosedTabMemento(
    val url: String,
    val title: String,
    val closedAtMs: Long = System.currentTimeMillis()
)

class TouchUnimpededWebView(context: Context) : WebView(context) {
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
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
    var title by mutableStateOf(initialUrl)
    var progress by mutableIntStateOf(0)
    var isLoading by mutableStateOf(false)
    var readerModeActive by mutableStateOf(false)
    var bilingualActive by mutableStateOf(false)
    var bilingualStatusText by mutableStateOf("")
    var bilingualTranslations by mutableStateOf<Map<String, String>>(emptyMap())
    var desktopMode by mutableStateOf(false)
    var selectedText by mutableStateOf("")
    var selectedBlockAnchor by mutableStateOf("")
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
    var maxScrollDeltaPx by mutableIntStateOf(0)
    var maxVideoWatchedSec by mutableIntStateOf(0)
    var pendingRestoreScrollY: Int = 0
    /** When this tab was last the foreground tab; used to discard the least recently used WebViews. */
    var lastActiveAtMs: Long = System.currentTimeMillis()
    /** Set when the tab has a URL but no loaded WebView (restored at cold start or discarded to save memory). */
    var needsReloadOnShow: Boolean = false

    val observedPageHosts = LinkedHashSet<String>()
    val blockedAdRuleIds = LinkedHashSet<String>()

    var contextWrapper: MutableContextWrapper? = null
    var webView: TouchUnimpededWebView? = null
}
