package com.oms.browser.pdf

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.IOException

/** The tab owns the anonymous descriptor. Android closes it on process death. */
sealed class PdfPreviewFile : Closeable {
    abstract fun openForRead(): ParcelFileDescriptor

    class Saved(private val file: File) : PdfPreviewFile() {
        override fun openForRead(): ParcelFileDescriptor =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

        override fun close() = Unit
    }

    class Private private constructor(private val backing: ParcelFileDescriptor) : PdfPreviewFile() {
        @Synchronized
        override fun openForRead(): ParcelFileDescriptor = backing.dup()

        @Synchronized
        override fun close() = backing.close()

        fun saveCopy(destination: File) {
            openForRead().use { source ->
                if (!destination.createNewFile()) throw IOException("同名文件已存在")
                try {
                    destination.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var offset = 0L
                        while (true) {
                            val count = try {
                                Os.pread(source.fileDescriptor, buffer, 0, buffer.size, offset)
                            } catch (err: ErrnoException) {
                                throw IOException("无法读取 PDF 预览", err)
                            }
                            if (count == 0) break
                            output.write(buffer, 0, count)
                            offset += count
                        }
                    }
                } catch (error: Throwable) {
                    destination.delete()
                    throw error
                }
            }
        }

        companion object {
            fun create(bytes: ByteArray): Private {
                val fd = Os.memfd_create("oms-pdf-preview", OsConstants.MFD_CLOEXEC)
                try {
                    var offset = 0
                    while (offset < bytes.size) {
                        val written = Os.write(fd, bytes, offset, bytes.size - offset)
                        if (written <= 0) throw IOException("无法写入 PDF 预览")
                        offset += written
                    }
                    Os.lseek(fd, 0, OsConstants.SEEK_SET)
                    return Private(ParcelFileDescriptor.dup(fd))
                } finally {
                    Os.close(fd)
                }
            }
        }
    }
}
