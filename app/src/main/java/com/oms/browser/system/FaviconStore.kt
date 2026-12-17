package com.oms.browser.system

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded host-keyed favicon store with strict regular vs. incognito separation:
 * - Normal browsing icons are downscaled to <= 64x64, cached in memory (64 hosts) and persisted
 *   as small PNG files under `cacheDir/favicons` (max 120 files) off the main thread.
 * - Incognito icons live strictly in an isolated in-memory LRU (24 hosts), never read/write disk,
 *   and are wiped when the last private tab closes.
 */
class FaviconStore(
    appContext: Context,
    private val scope: CoroutineScope
) {
    internal val diskDir = File(appContext.cacheDir, "favicons")
    private val regularMemory = LruCache<String, Bitmap>(REGULAR_MEM_LIMIT)
    private val privateMemory = LruCache<String, Bitmap>(PRIVATE_MEM_LIMIT)
    private val pendingDiskReads = ConcurrentHashMap.newKeySet<String>()
    private val diskLock = Any()

    var revision by mutableIntStateOf(0)
        private set

    fun normalizeHost(urlOrHost: String): String? {
        val raw = urlOrHost.trim()
        if (raw.isEmpty()) return null
        val parsedHost = (if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            raw.toHttpUrlOrNull()?.host
        } else if (!raw.contains("://") && !raw.contains(' ')) {
            "https://$raw".toHttpUrlOrNull()?.host
        } else {
            null
        }) ?: return null
        val clean = parsedHost.lowercase(Locale.US).removePrefix("www.").trim('.')
        return clean.takeIf { it.isNotEmpty() }
    }

    fun putIcon(urlOrHost: String, icon: Bitmap?, isIncognito: Boolean) {
        if (icon == null || icon.isRecycled || icon.width <= 0 || icon.height <= 0) return
        val host = normalizeHost(urlOrHost) ?: return
        val copy = copyAndScaleIcon(icon) ?: return
        if (isIncognito) {
            privateMemory.put(host, copy)
            bumpRevision()
            return
        }
        regularMemory.put(host, copy)
        bumpRevision()
        scope.launch(Dispatchers.IO) {
            writeIconToDisk(host, copy)
        }
    }

    fun iconForUrl(url: String, isIncognito: Boolean): Bitmap? {
        revision // Subscribe Compose callers to async disk/WebView icon updates.
        val host = normalizeHost(url) ?: return null
        if (isIncognito) {
            return privateMemory.get(host)
        }
        regularMemory.get(host)?.let { return it }
        if (pendingDiskReads.add(host)) {
            scope.launch(Dispatchers.IO) {
                val decoded = readIconFromDisk(host)
                if (decoded != null) {
                    regularMemory.put(host, decoded)
                    bumpRevision()
                }
            }
        }
        return null
    }

    /** Preloads the most recently updated cached icons off the main thread during startup. */
    fun preloadTopIconsBlocking(limit: Int = 32): Int {
        if (!diskDir.isDirectory) return 0
        val files = diskDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(limit)
            .orEmpty()
        var loaded = 0
        for (file in files) {
            val host = decodeFileHost(file.name) ?: continue
            if (regularMemory.get(host) != null) continue
            val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: continue
            if (!bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                regularMemory.put(host, bmp)
                loaded++
            }
        }
        if (loaded > 0) {
            bumpRevision()
        }
        return loaded
    }

    fun clearPrivateIcons() {
        privateMemory.evictAll()
        bumpRevision()
    }

    internal fun diskFileForHost(host: String): File {
        val hash = sha256Prefix(host)
        val safeHost = host.replace(Regex("""[^a-z0-9.-]"""), "_").take(48)
        return File(diskDir, "${safeHost}__$hash.png")
    }

    private fun decodeFileHost(fileName: String): String? {
        if (!fileName.endsWith(".png")) return null
        val stem = fileName.removeSuffix(".png")
        val sep = stem.lastIndexOf("__")
        return if (sep > 0) stem.substring(0, sep) else null
    }

    private fun readIconFromDisk(host: String): Bitmap? {
        val file = diskFileForHost(host)
        if (!file.isFile) return null
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath)?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        }.getOrNull()
    }

    private fun writeIconToDisk(host: String, bitmap: Bitmap) {
        synchronized(diskLock) {
            runCatching {
                diskDir.mkdirs()
                val target = diskFileForHost(host)
                val tmp = File(diskDir, "${target.name}.tmp")
                tmp.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (tmp.length() > 0L) {
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) tmp.delete()
                } else {
                    tmp.delete()
                }
                pruneDiskCacheLocked()
            }
        }
    }

    private fun pruneDiskCacheLocked() {
        val pngs = diskDir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: return
        if (pngs.size <= REGULAR_DISK_LIMIT) return
        pngs.sortedBy { it.lastModified() }
            .take(pngs.size - REGULAR_DISK_LIMIT)
            .forEach { runCatching { it.delete() } }
    }

    private fun copyAndScaleIcon(src: Bitmap): Bitmap? = runCatching {
        val w = src.width
        val h = src.height
        val maxSide = maxOf(w, h)
        if (maxSide > MAX_ICON_PX) {
            val ratio = MAX_ICON_PX.toFloat() / maxSide.toFloat()
            val targetW = (w * ratio).toInt().coerceAtLeast(1)
            val targetH = (h * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, targetW, targetH, true)
        } else {
            src.copy(Bitmap.Config.ARGB_8888, false)
        }
    }.getOrNull()

    private fun bumpRevision() {
        scope.launch(Dispatchers.Main.immediate) {
            revision++
        }
    }

    private fun sha256Prefix(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(10)

    companion object {
        private const val MAX_ICON_PX = 64
        private const val REGULAR_MEM_LIMIT = 64
        private const val PRIVATE_MEM_LIMIT = 24
        private const val REGULAR_DISK_LIMIT = 120
    }
}
