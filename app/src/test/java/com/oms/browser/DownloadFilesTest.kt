package com.oms.browser

import com.oms.browser.system.DownloadFiles
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun concurrentWritesPreserveBothFilesAndExtension() {
        val store = DownloadFiles(folder.root)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val results = listOf("first", "second").map { value ->
                workers.submit<File> { store.save("报告.pdf") { it.write(value.toByteArray()) } }
            }.map { it.get() }
            assertEquals(setOf("报告.pdf", "报告_2.pdf"), results.map { it.name }.toSet())
            assertEquals(setOf("first", "second"), results.map { it.readText() }.toSet())
            assertEquals(2L, store.revision.value)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun failedWriteNeverPublishesPartialFileOrOverwritesExistingOne() {
        val store = DownloadFiles(folder.root)
        val first = store.save("test.txt") { it.write(42) }
        assertThrows(IOException::class.java) {
            store.save("test.txt") {
                it.write(1)
                throw IOException("interrupted")
            }
        }
        assertArrayEquals(byteArrayOf(42), first.readBytes())
        assertEquals(listOf(first), folder.root.listFiles()!!.filter { it.isFile })
        assertTrue(File(folder.root, ".incoming").listFiles()!!.isEmpty())
        assertEquals(1L, store.revision.value)
    }

    @Test fun pathsAndLongNamesStayInsideDownloads() {
        val store = DownloadFiles(folder.root)
        for (name in listOf("../../secret.txt", "..\\name\n.txt", ".incoming", "..", "长".repeat(128) + ".pdf")) {
            val file = store.save(name) { it.write(7) }
            assertEquals(folder.root.canonicalFile, file.canonicalFile.parentFile)
            assertFalse(file.isHidden)
            assertFalse(file.name.contains('\n'))
            assertFalse(file.name.contains('\\'))
        }
    }

    @Test fun unchangedPreviewReusesFileAndNewContentPreservesPreviousVersion() {
        val store = DownloadFiles(folder.root)
        val a = store.savePreview("doc.pdf", byteArrayOf(1))
        assertEquals(a, store.savePreview("doc.pdf", byteArrayOf(1)))
        val b = store.savePreview("doc.pdf", byteArrayOf(2))
        assertNotEquals(a, b)
        assertArrayEquals(byteArrayOf(1), a.readBytes())
        assertArrayEquals(byteArrayOf(2), b.readBytes())
        assertEquals(b, store.savePreview("doc.pdf", byteArrayOf(2)))
    }
}
