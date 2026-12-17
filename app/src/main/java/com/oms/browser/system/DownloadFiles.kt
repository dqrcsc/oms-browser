package com.oms.browser.system

import java.io.File
import java.io.OutputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** All completed downloads are published on the app's private filesystem. */
class DownloadFiles(private val directory: File) {
    val revision = MutableStateFlow(0L)

    fun changed() = revision.update { it + 1 }

    // Reopening an unchanged PDF should not create a new copy on every visit.
    fun savePreview(name: String, bytes: ByteArray): File =
        publish(name, bytes) { it.write(bytes) }

    private fun matches(file: File, bytes: ByteArray): Boolean {
        if (!file.isFile || file.length() != bytes.size.toLong()) return false
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(buffer)
                if (count <= 0 || count > bytes.size - offset) return false
                for (i in 0 until count) if (buffer[i] != bytes[offset + i]) return false
                offset += count
            }
            return true
        }
    }

    fun save(name: String, write: (OutputStream) -> Unit): File = publish(name, null, write)

    /**
     * Streams content into a private `.part` file first so the final filename can be derived from
     * HTTP headers (`Content-Disposition` / final redirected URL / MIME) before atomic publish.
     */
    fun saveStreaming(writeToTemp: (File) -> String): File {
        val staging = File(directory, ".incoming").apply { mkdirs() }
        val part = File.createTempFile("download-", ".part", staging)
        try {
            val resolvedName = writeToTemp(part)
            return publishPreparedPart(resolvedName, part, preview = null)
        } finally {
            part.delete()
        }
    }

    private fun publish(name: String, preview: ByteArray?, write: (OutputStream) -> Unit): File {
        val (stem, extension) = sanitizeNameParts(name)
        if (preview != null && matches(File(directory, "$stem$extension"), preview)) {
            return File(directory, "$stem$extension")
        }
        val staging = File(directory, ".incoming").apply { mkdirs() }
        val part = File.createTempFile("download-", ".part", staging)
        try {
            part.outputStream().use(write)
            return publishPreparedPart(name, part, preview)
        } finally {
            part.delete()
        }
    }

    private fun sanitizeNameParts(name: String): Pair<String, String> {
        val cleaned = name.replace(Regex("""[/\\\p{Cntrl}]"""), "_")
            .trim().trim('.').ifBlank { "download.bin" }
        val base = File(cleaned)
        val extension = base.extension.takeIf { it.length in 1..16 }?.let { ".$it" }.orEmpty()
        val rawStem = cleaned.removeSuffix(extension).take(120)
        val stem = if (rawStem.toByteArray().size <= 180) rawStem else rawStem.take(60)
        return stem.ifBlank { "download" } to extension
    }

    private fun publishPreparedPart(name: String, part: File, preview: ByteArray?): File {
        val (stem, extension) = sanitizeNameParts(name)
        fun destination(index: Int) = File(directory, if (index == 1) "$stem$extension" else "${stem}_$index$extension")
        var index = 1
        // All download writers share this store. Only serialize name selection and the
        // same-filesystem move. Android can deny hard links even in private app storage.
        synchronized(this) {
            while (destination(index).exists()) {
                val file = destination(index++)
                if (preview != null && matches(file, preview)) return file
            }
            val file = destination(index)
            Files.move(part.toPath(), file.toPath())
            changed()
            return file
        }
    }

    companion object {
        private val MIME_EXTENSION_FALLBACKS = mapOf(
            "application/pdf" to "pdf",
            "application/zip" to "zip",
            "application/x-zip-compressed" to "zip",
            "application/gzip" to "gz",
            "application/x-gzip" to "gz",
            "application/json" to "json",
            "application/vnd.android.package-archive" to "apk",
            "application/msword" to "doc",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
            "application/vnd.ms-excel" to "xls",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
            "application/vnd.ms-powerpoint" to "ppt",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
            "text/plain" to "txt",
            "text/csv" to "csv",
            "text/markdown" to "md",
            "text/html" to "html",
            "image/jpeg" to "jpg",
            "image/jpg" to "jpg",
            "image/png" to "png",
            "image/webp" to "webp",
            "image/gif" to "gif",
            "image/svg+xml" to "svg",
            "image/avif" to "avif",
            "video/mp4" to "mp4",
            "video/webm" to "webm",
            "audio/mpeg" to "mp3",
            "audio/mp4" to "m4a",
            "audio/wav" to "wav",
            "audio/ogg" to "ogg"
        )

        private val EXT_STAR_REGEX = Regex("""filename\*\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE)
        private val QUOTED_FILENAME_REGEX = Regex("""filename\s*=\s*"([^"\r\n]+)"""", RegexOption.IGNORE_CASE)
        private val BARE_FILENAME_REGEX = Regex("""filename\s*=\s*([^;\r\n"']+)""", RegexOption.IGNORE_CASE)

        fun resolveDownloadFileName(
            finalUrl: String,
            contentDisposition: String = "",
            mimeType: String = "",
            fallbackName: String = ""
        ): String {
            val fromDisposition = parseContentDispositionFileName(contentDisposition)
            val fromUrl = runCatching {
                val rawPath = URI(finalUrl.trim()).rawPath.orEmpty()
                val seg = rawPath.substringAfterLast('/')
                if (seg.isBlank()) "" else decodePercent(seg, Charsets.UTF_8)
            }.getOrDefault("")
            val rawCandidate = listOf(fromDisposition, fallbackName, fromUrl)
                .map { stripPathPrefix(it) }
                .firstOrNull { it.isNotBlank() && it != "." && it != ".." }
                ?: "download"
            val cleanMime = mimeType.substringBefore(';').trim().lowercase(Locale.US)
            val extFromMime = extensionForMimeType(cleanMime)
            val currentExt = File(rawCandidate).extension
            val hasReasonableExt = currentExt.length in 1..10 && currentExt.all { it.isLetterOrDigit() }
            return if (!hasReasonableExt && !extFromMime.isNullOrBlank()) {
                "${rawCandidate.trimEnd('.')}.$extFromMime"
            } else {
                rawCandidate
            }
        }

        internal fun parseContentDispositionFileName(header: String): String {
            if (header.isBlank()) return ""
            EXT_STAR_REGEX.find(header)?.groupValues?.getOrNull(1)?.trim()?.let { raw ->
                val unquoted = raw.trim('"', '\'', ' ')
                val parts = unquoted.split('\'', limit = 3)
                val decoded = if (parts.size == 3) {
                    val charset = runCatching { Charset.forName(parts[0].ifBlank { "UTF-8" }) }.getOrDefault(Charsets.UTF_8)
                    decodePercent(parts[2], charset)
                } else {
                    decodePercent(unquoted, Charsets.UTF_8)
                }
                val clean = stripPathPrefix(decoded)
                if (clean.isNotBlank()) return clean
            }
            QUOTED_FILENAME_REGEX.find(header)?.groupValues?.getOrNull(1)?.let { raw ->
                val clean = stripPathPrefix(decodePercentIfEncoded(raw))
                if (clean.isNotBlank()) return clean
            }
            BARE_FILENAME_REGEX.find(header)?.groupValues?.getOrNull(1)?.let { raw ->
                val clean = stripPathPrefix(decodePercentIfEncoded(raw))
                if (clean.isNotBlank()) return clean
            }
            return ""
        }

        fun extensionForMimeType(mimeType: String): String? {
            val clean = mimeType.substringBefore(';').trim().lowercase(Locale.US)
            if (clean.isBlank() || clean == "application/octet-stream" || clean == "*/*") return null
            MIME_EXTENSION_FALLBACKS[clean]?.let { return it }
            return runCatching {
                android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(clean)
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }

        private fun stripPathPrefix(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return trimmed.substringAfterLast('/').substringAfterLast('\\').trim()
        }

        private fun decodePercentIfEncoded(raw: String): String {
            return if ('%' in raw) decodePercent(raw, Charsets.UTF_8) else raw
        }

        private fun decodePercent(raw: String, charset: Charset): String {
            return runCatching {
                // URLDecoder turns '+' into space; preserve literal '+' in filenames!
                URLDecoder.decode(raw.replace("+", "%2B"), charset.name())
            }.getOrDefault(raw)
        }
    }
}
