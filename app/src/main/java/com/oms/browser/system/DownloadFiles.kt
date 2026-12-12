package com.oms.browser.system

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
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

    private fun publish(name: String, preview: ByteArray?, write: (OutputStream) -> Unit): File {
        val cleaned = name.replace(Regex("""[/\\\p{Cntrl}]"""), "_")
            .trim().trim('.').ifBlank { "download.bin" }
        val base = File(cleaned)
        val extension = base.extension.takeIf { it.length in 1..16 }?.let { ".$it" }.orEmpty()
        val rawStem = cleaned.removeSuffix(extension).take(120)
        val stem = if (rawStem.toByteArray().size <= 180) rawStem else rawStem.take(60)
        fun destination(index: Int) = File(directory, if (index == 1) "$stem$extension" else "${stem}_$index$extension")
        var index = 1
        if (preview != null && matches(destination(1), preview)) return destination(1)
        val staging = File(directory, ".incoming").apply { mkdirs() }
        val part = File.createTempFile("download-", ".part", staging)
        try {
            part.outputStream().use(write)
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
        } finally {
            part.delete()
        }
    }
}
