package com.oms.browser.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oms.browser.page.ContentCompleteness
import com.oms.browser.pdf.PdfTabState
import com.oms.browser.ui.theme.BrowserIcons
import com.oms.browser.ui.theme.BrowserPrimaryButton
import com.oms.browser.ui.theme.BrowserSecondaryButton
import com.oms.browser.ui.theme.BrowserSurfaceCard
import com.oms.browser.ui.theme.BrowserTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.oms.browser.pdf.PdfPreviewFile
import kotlin.math.roundToInt

internal fun defaultPdfBitmapCacheBudgetBytes(
    maxMemoryBytes: Long = Runtime.getRuntime().maxMemory()
): Int = (maxMemoryBytes / 8L)
    .coerceIn(8L * 1024L * 1024L, 48L * 1024L * 1024L)
    .toInt()

/**
 * Byte-budgeted LRU cache for rendered PDF page bitmaps (tracked in KiB to avoid int overflow).
 * Prevents high-DPI zoomed bitmaps (up to ~30 MiB each) from causing OOM when capped only by count.
 */
internal class PdfBitmapCache(
    maxBytes: Int = defaultPdfBitmapCacheBudgetBytes()
) {
    private val cache = object : LruCache<String, Bitmap>((maxBytes / 1024).coerceAtLeast(1)) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    fun evictAll() {
        cache.evictAll()
    }

    /** Drops cached bitmaps rendered for previous zoom widths so zoom changes free memory promptly. */
    fun evictOtherWidths(keepWidthPx: Int) {
        val suffix = "_$keepWidthPx"
        for (key in cache.snapshot().keys) {
            if (!key.endsWith(suffix)) {
                cache.remove(key)
            }
        }
    }

    fun sizeKb(): Int = cache.size()

    fun maxSizeKb(): Int = cache.maxSize()

    fun entryCount(): Int = cache.snapshot().size
}

private class PdfRendererSession(private val preview: PdfPreviewFile) {
    private val mutex = Mutex()
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var openAttempted: Boolean = false

    @Volatile
    private var closed: Boolean = false

    var openedPageCount by mutableIntStateOf(0)
        private set

    var openFailed by mutableStateOf(false)
        private set

    private suspend fun ensureOpenedLocked(): Boolean {
        if (closed) return false
        if (openAttempted) return renderer != null
        openAttempted = true
        var openedPfd: ParcelFileDescriptor? = null
        var openedRenderer: PdfRenderer? = null
        var count = 0
        runCatching {
            openedPfd = preview.openForRead()
            openedRenderer = PdfRenderer(openedPfd!!)
            count = openedRenderer!!.pageCount
        }.onFailure {
            runCatching { openedRenderer?.close() }
            runCatching { openedPfd?.close() }
            openedRenderer = null
            openedPfd = null
            count = 0
        }
        if (closed) {
            runCatching { openedRenderer?.close() }
            runCatching { openedPfd?.close() }
            return false
        }
        pfd = openedPfd
        renderer = openedRenderer
        val failed = openedRenderer == null || count <= 0
        withContext(Dispatchers.Main.immediate) {
            openedPageCount = count
            openFailed = failed
        }
        return !failed
    }

    suspend fun open() {
        if (closed) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureOpenedLocked()
            }
        }
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (closed || pageIndex < 0) return null
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!ensureOpenedLocked()) return@withLock null
                val r = renderer
                if (closed || r == null || pageIndex < 0 || pageIndex >= r.pageCount) {
                    return@withLock null
                }
                runCatching {
                    r.openPage(pageIndex).use { page ->
                        val safeWidth = targetWidthPx.coerceIn(320, 2200)
                        val ratio = if (page.width > 0) page.height.toFloat() / page.width.toFloat() else 1.414f
                        val safeHeight = (safeWidth * ratio).roundToInt().coerceIn(320, 3400)
                        val bmp = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.getOrNull()
            }
        }
    }

    fun close() {
        closed = true
        // Dispose after any current render has closed its Page; the UI scope is already leaving.
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                try {
                    renderer?.close()
                } finally {
                    pfd?.close()
                    renderer = null
                    pfd = null
                }
            }
        }
    }
}

@Composable
fun PdfLoadingViewport(
    url: String,
    onCancel: () -> Unit
) {
    val palette = BrowserTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        BrowserSurfaceCard(
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(22.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.4.dp,
                    color = palette.accent
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "正在按站代理安全下载并解析 PDF…",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = url,
                        fontSize = 11.5.sp,
                        color = palette.textTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            BrowserSecondaryButton(
                label = "取消加载",
                height = 34.dp,
                onClick = onCancel
            )
        }
    }
}

@Composable
fun PdfReaderViewport(
    pdfState: PdfTabState,
    onAskCompanion: () -> Unit,
    onSaveToAmbient: () -> Unit,
    onSavePrivateCopy: () -> Unit,
    onSendToMac: () -> Unit,
    onExitPdf: () -> Unit
) {
    val palette = BrowserTheme.colors
    val density = LocalDensity.current
    var textMode by remember(pdfState.preview) { mutableStateOf(false) }
    var zoomFactor by remember(pdfState.preview) { mutableFloatStateOf(1.0f) }

    val session = remember(pdfState.preview) { PdfRendererSession(pdfState.preview) }
    val bitmapCache = remember(pdfState.preview) { PdfBitmapCache() }

    LaunchedEffect(session) {
        session.open()
    }

    DisposableEffect(session) {
        onDispose {
            bitmapCache.evictAll()
            session.close()
        }
    }

    val totalVisualPages = when {
        session.openFailed -> 0
        session.openedPageCount > 0 -> session.openedPageCount
        else -> pdfState.pageCount
    }
    val totalPages = totalVisualPages.coerceAtLeast(1)

    val visualListState = rememberLazyListState()
    val textListState = rememberLazyListState()
    val requestedPage = pdfState.pendingCitationPage
    LaunchedEffect(pdfState, requestedPage) {
        if (requestedPage != null) {
            textMode = false
            visualListState.scrollToItem(requestedPage - 1)
            pdfState.consumeCitation(requestedPage)
        }
    }
    val currentPageNumber by remember(pdfState, textMode, totalPages) {
        derivedStateOf {
            if (textMode) {
                val noticeCount = if (pdfState.snapshot.completeness == ContentCompleteness.PARTIAL_PREVIEW) 1 else 0
                val index = (textListState.firstVisibleItemIndex - noticeCount).coerceAtLeast(0)
                pdfState.snapshot.blocks.getOrNull(index)?.anchorId?.removePrefix("p")?.toIntOrNull() ?: 1
            } else {
                (visualListState.firstVisibleItemIndex + 1).coerceIn(1, totalPages)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
    ) {
        // SuJian Top Toolbar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.barSurface)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        imageVector = BrowserIcons.BookOpen,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = pdfState.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .background(palette.subtleSurface, RoundedCornerShape(10.dp))
                            .border(0.6.dp, palette.hairline, RoundedCornerShape(10.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "$currentPageNumber / $totalPages",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textSecondary
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                BrowserSecondaryButton(
                    label = "关闭 PDF",
                    height = 30.dp,
                    onClick = onExitPdf
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BrowserSecondaryButton(
                    label = if (textMode) "视觉原页" else "文字模式",
                    icon = if (textMode) BrowserIcons.Eye else BrowserIcons.BookOpen,
                    contentColor = palette.accent,
                    height = 30.dp,
                    onClick = { textMode = !textMode }
                )
                BrowserSecondaryButton(
                    label = "-",
                    height = 30.dp,
                    enabled = zoomFactor > 1.01f,
                    onClick = { zoomFactor = (zoomFactor - 0.25f).coerceAtLeast(1.0f) }
                )
                Text(
                    text = "${(zoomFactor * 100).roundToInt()}%",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
                BrowserSecondaryButton(
                    label = "+",
                    height = 30.dp,
                    enabled = zoomFactor < 2.49f,
                    onClick = { zoomFactor = (zoomFactor + 0.25f).coerceAtMost(2.5f) }
                )
                BrowserPrimaryButton(
                    label = "✦ 问 PDF",
                    height = 30.dp,
                    onClick = onAskCompanion
                )
                if (pdfState.preview is PdfPreviewFile.Private) {
                    BrowserSecondaryButton(label = "保存到下载", height = 30.dp, onClick = onSavePrivateCopy)
                }
                BrowserSecondaryButton(
                    label = "+ 待审箱",
                    height = 30.dp,
                    onClick = onSaveToAmbient
                )
                BrowserSecondaryButton(
                    label = "发 Mac",
                    icon = BrowserIcons.Desktop,
                    height = 30.dp,
                    onClick = onSendToMac
                )
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)

        if (textMode) {
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = textListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.canvas)
                        .padding(horizontal = 18.dp),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (pdfState.snapshot.completeness == ContentCompleteness.PARTIAL_PREVIEW) {
                        item(key = "pdf_text_notice") {
                            BrowserSurfaceCard(
                                cornerRadius = 14.dp,
                                containerColor = palette.warningSoft,
                                borderColor = palette.warning.copy(alpha = 0.45f),
                                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "未提取到完整文本层（可能是扫描版或特殊字库编码），建议切换「视觉原页」阅读。",
                                    fontSize = 12.5.sp,
                                    color = palette.textPrimary,
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }

                    itemsIndexed(pdfState.snapshot.blocks, key = { idx, blk -> "${blk.anchorId}_$idx" }) { _, blk ->
                        val fontSp = (15f * (0.9f + (zoomFactor - 1f) * 0.35f)).coerceIn(13.5f, 22f)
                        BrowserSurfaceCard(
                            cornerRadius = 14.dp,
                            contentPadding = PaddingValues(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "第 ${blk.anchorId.removePrefix("p").toIntOrNull()} 页 · #${blk.anchorId}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.accent
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = blk.plainText,
                                fontSize = fontSp.sp,
                                lineHeight = (fontSp * 1.65f).sp,
                                color = palette.textPrimary
                            )
                        }
                    }
                }
            }
        } else {
            if (totalVisualPages <= 0) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    BrowserSurfaceCard(
                        cornerRadius = 18.dp,
                        contentPadding = PaddingValues(20.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "无法以系统渲染器打开该 PDF 文件",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "文件可能已损坏或受密码保护。您可以尝试切换「文字模式」查看提取文本，或「发 Mac」在桌面打开。",
                            fontSize = 12.5.sp,
                            color = palette.textSecondary,
                            lineHeight = 18.sp
                        )
                    }
                }
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val baseWidthDp = (maxWidth - 20.dp).coerceAtLeast(240.dp)
                    val zoomedWidthDp = baseWidthDp * zoomFactor
                    val renderWidthPx = with(density) { zoomedWidthDp.toPx().roundToInt() }.coerceIn(480, 2200)

                    LaunchedEffect(bitmapCache, renderWidthPx) {
                        bitmapCache.evictOtherWidths(renderWidthPx)
                    }

                    LazyColumn(
                        state = visualListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (palette.isDark) Color(0xFF111315) else Color(0xFFEDEAE3)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(count = totalVisualPages, key = { idx -> "pdf_page_$idx" }) { pageIndex ->
                            PdfRenderedPageCard(
                                session = session,
                                bitmapCache = bitmapCache,
                                pageIndex = pageIndex,
                                totalPages = totalVisualPages,
                                zoomedWidthDp = zoomedWidthDp,
                                renderWidthPx = renderWidthPx,
                                enableHorizontalPan = zoomFactor > 1.02f
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfRenderedPageCard(
    session: PdfRendererSession,
    bitmapCache: PdfBitmapCache,
    pageIndex: Int,
    totalPages: Int,
    zoomedWidthDp: androidx.compose.ui.unit.Dp,
    renderWidthPx: Int,
    enableHorizontalPan: Boolean
) {
    val palette = BrowserTheme.colors
    val cacheKey = "${pageIndex}_$renderWidthPx"
    var bitmap by remember(cacheKey) { mutableStateOf(bitmapCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (bitmap == null) {
            val cached = bitmapCache.get(cacheKey)
            if (cached != null) {
                bitmap = cached
            } else {
                val rendered = session.renderPage(pageIndex, renderWidthPx)
                if (rendered != null) {
                    bitmapCache.put(cacheKey, rendered)
                    bitmap = rendered
                }
            }
        }
    }

    val pageShape = RoundedCornerShape(10.dp)
    val panModifier = if (enableHorizontalPan) {
        Modifier.horizontalScroll(rememberScrollState())
    } else {
        Modifier
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(panModifier),
            contentAlignment = Alignment.Center
        ) {
            val bmp = bitmap
            if (bmp != null) {
                val aspect = if (bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else 0.707f
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "PDF 第 ${pageIndex + 1} 页",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .width(zoomedWidthDp)
                        .aspectRatio(aspect)
                        .shadow(elevation = if (palette.isDark) 0.dp else 2.dp, shape = pageShape)
                        .clip(pageShape)
                        .background(Color.White)
                        .border(0.5.dp, palette.hairline, pageShape)
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(zoomedWidthDp)
                        .aspectRatio(0.707f)
                        .clip(pageShape)
                        .background(Color.White)
                        .border(0.5.dp, palette.hairline, pageShape)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = palette.accent
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "渲染第 ${pageIndex + 1} / $totalPages 页…",
                            fontSize = 11.5.sp,
                            color = Color(0xFF6B7280)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${pageIndex + 1} / $totalPages",
            fontSize = 11.sp,
            color = palette.textTertiary
        )
    }
}
