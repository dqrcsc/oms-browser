package com.oms.browser.system

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.Locale

/** Exports saved webpage images into Android's public Pictures/OmsBrowser gallery via MediaStore. */
internal object GalleryImageExporter {
    fun saveToGallery(context: Context, sourceFile: File, mimeType: String): Uri? {
        if (!sourceFile.isFile || sourceFile.length() <= 0L) return null
        val cleanMime = mimeType.substringBefore(';').trim().lowercase(Locale.US)
            .takeIf { it.startsWith("image/") }
            ?: inferImageMime(sourceFile.extension)
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Images.Media.MIME_TYPE, cleanMime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/OmsBrowser")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } ?: throw java.io.IOException("Unable to open MediaStore output stream")
            val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
            uri
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun inferImageMime(ext: String): String = when (ext.lowercase(Locale.US)) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        else -> "image/jpeg"
    }
}
