package com.oms.browser.system

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient.FileChooserParams
import androidx.core.content.FileProvider
import java.io.File

internal class WebFilePicker private constructor(
    val types: List<String>,
    val multiple: Boolean,
    val captureEnabled: Boolean
) {
    fun acceptsImages(): Boolean = types.isEmpty() || types.any { it.startsWith("image/") }

    fun acceptsOnlyImages(): Boolean = types.isNotEmpty() && types.all { it.startsWith("image/") }

    fun intent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = types.singleOrNull() ?: "*/*"
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    }

    /**
     * Builds the chooser launch intent, offering camera capture alongside system documents when
     * the page accepts images (or launching camera directly when HTML `capture` requests images).
     */
    fun prepareLaunchIntent(context: Context): Pair<Intent, File?> {
        val docIntent = intent()
        if (!captureEnabled && !acceptsImages()) {
            return docIntent to null
        }
        val cameraDir = File(context.cacheDir, "camera_uploads").apply { mkdirs() }
        purgeStaleCameraCaptures(cameraDir)
        val captureFile = runCatching {
            File.createTempFile("capture_", ".jpg", cameraDir)
        }.getOrNull() ?: return docIntent to null
        val captureUri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", captureFile)
        }.getOrNull()
        if (captureUri == null) {
            captureFile.delete()
            return docIntent to null
        }
        val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, captureUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val hasCameraApp = runCatching {
            cameraIntent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)
        if (!hasCameraApp) {
            captureFile.delete()
            return docIntent to null
        }
        if (captureEnabled && acceptsOnlyImages()) {
            return cameraIntent to captureFile
        }
        val chooser = Intent.createChooser(docIntent, "选择文件或拍照").apply {
            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
        }
        return chooser to captureFile
    }

    fun selected(context: Context, code: Int, data: Intent?, captureFile: File? = null): Array<Uri>? {
        if (code != Activity.RESULT_OK) {
            captureFile?.delete()
            return null
        }
        val candidates = buildSet {
            data?.data?.let(::add)
            data?.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add)
            }
        }
        if (candidates.isEmpty()) {
            if (captureFile != null && captureFile.isFile && captureFile.length() > 0L) {
                val uri = runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", captureFile)
                }.getOrNull()
                if (uri != null) return arrayOf(uri)
            }
            captureFile?.delete()
            return null
        }
        captureFile?.delete()
        if (!multiple && candidates.size > 1) return null
        val accepted = candidates.filter { uri ->
            val authority = uri.authority ?: return@filter false
            uri.scheme == "content" &&
                context.packageManager.resolveContentProvider(authority.substringAfterLast('@'), 0)?.applicationInfo?.uid != Process.myUid() &&
                context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        }
        return accepted.takeIf { it.isNotEmpty() && it.size == candidates.size }?.toTypedArray()
    }

    companion object {
        private const val STALE_CAPTURE_TTL_MS = 30L * 60L * 1000L

        fun purgeCameraCaptures(context: Context) {
            val dir = File(context.cacheDir, "camera_uploads")
            dir.listFiles()?.forEach { runCatching { it.delete() } }
        }

        private fun purgeStaleCameraCaptures(dir: File) {
            val cutoff = System.currentTimeMillis() - STALE_CAPTURE_TTL_MS
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        }

        fun from(mode: Int, accept: Array<String>, captureEnabled: Boolean = false): WebFilePicker? {
            if (mode != FileChooserParams.MODE_OPEN && mode != FileChooserParams.MODE_OPEN_MULTIPLE) return null
            val types = accept.flatMap { it.split(',') }.mapNotNull {
                val token = it.trim().lowercase()
                when {
                    token.startsWith('.') -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(token.drop(1))
                        ?: java.net.URLConnection.guessContentTypeFromName("file$token")
                    token.matches(Regex("""[a-z0-9*.+_-]+/[a-z0-9*.+_-]+""")) -> token
                    else -> null
                }
            }.distinct()
            return WebFilePicker(
                types = if ("*/*" in types) emptyList() else types,
                multiple = mode == FileChooserParams.MODE_OPEN_MULTIPLE,
                captureEnabled = captureEnabled
            )
        }
    }
}
