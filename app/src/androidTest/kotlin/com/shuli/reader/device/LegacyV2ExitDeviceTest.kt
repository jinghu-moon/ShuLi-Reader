package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.LegacyV2Exit
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.LegacyV2Archive
import com.shuli.reader.data.LocalBook
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.ChapterFile
import reader.layout.SourceFingerprint
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class LegacyV2ExitDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

    @Test
    fun editedBookWithoutSourceCanExitV2() = runBlocking {
        val cache = context.cacheDir
        val slb = File(cache, "legacy-v2-exit-${System.nanoTime()}.slb")
        val out = File(cache, "legacy-v2-exit-out-${System.nanoTime()}")
        try {
            val (cf, writer) = ChapterFile.startBuilding(slb, SourceFingerprint.NONE, rulesVersion = 41)
            writer.onChapter("第一章 渡口", hasHeading = true)
            writer.onRawChapter("第一章 渡口\n星桥下的秘密，校对后的正文。".toCharArray())
            writer.onChapter("第二章 归途", hasHeading = true)
            writer.onRawChapter("第二章 归途\n归途仍有旧字与新字。".toCharArray())
            writer.complete()
            val before = sha256(slb)
            val book = LocalBook(
                id = "legacy-edited",
                title = "没有外部源文件的校对书",
                sourceName = "missing-source.txt",
                charset = "UTF-8",
                byteSize = 0,
                chapterCount = cf.chapterCount,
                totalChars = cf.totalChars,
                importedAt = 1,
                lastChapter = 0,
                lastCharOffset = 0,
                progress = 0f,
                rulesVersion = 41,
                editCount = 2,
                linkedSourceUri = null,
            )
            val report = LegacyV2Exit.exportAll(
                books = listOf(book),
                revisions = emptyList(),
                bookmarks = emptyList(),
                outputDirectory = out,
                snapshotChapterCount = { 1 },
                sourceAvailable = { false },
                exportBook = { _, file ->
                    runCatching {
                        OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8).use { writerOut ->
                            for (i in 0 until cf.chapterCount) {
                                writerOut.write(cf.readChapter(i))
                                writerOut.write("\n")
                            }
                        }
                    }
                },
            )
            assertEquals(1, report.exportedCount)
            assertEquals(1, report.needsAttentionCount)
            val exported = File(out, "book-legacy-edited.txt")
            assertTrue(exported.isFile)
            val text = exported.readText()
            assertTrue(text.contains("星桥下的秘密"))
            assertTrue(text.contains("旧字与新字"))
            assertTrue(report.manifestFile.readText().contains("sourceAvailable=false"))
            assertTrue(report.manifestFile.readText().contains("revisionCount=0"))
            assertFalse(report.manifestFile.readText().contains("bookId=other"))
            assertEquals(before, sha256(slb))
            cf.close()
        } finally {
            slb.delete()
            out.deleteRecursively()
        }
    }

    @Test
    fun legacyLibraryArchiveIncludesCurrentTextAndManifest() = runBlocking {
        val zip = File(context.cacheDir, "legacy-v2-library-${System.nanoTime()}.zip")
        val sample = File(context.cacheDir, "legacy-v2-archive-sample-${System.nanoTime()}.txt")
        var importedId: String? = null
        try {
            val repository = BookRepository(context)
            if (repository.books.value.isEmpty()) {
                sample.writeText("第一章 归档样本\n归档样本正文。\n", Charsets.UTF_8)
                importedId = repository.import(android.net.Uri.fromFile(sample)).getOrThrow().id
            }
            val bookmarks = com.shuli.reader.data.BookmarkStore(context).bookmarks.value
            val summary = LegacyV2Archive.exportToZip(
                context = context,
                targetUri = android.net.Uri.fromFile(zip),
                repository = repository,
                bookmarks = bookmarks,
            ).getOrThrow()
            assertTrue(zip.isFile && zip.length() > 0)
            var entries = 0
            var manifest = false
            ZipInputStream(zip.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entries++
                    if (entry.name == LegacyV2Exit.MANIFEST_NAME) manifest = true
                    zis.closeEntry()
                }
            }
            assertTrue("ZIP must contain a manifest", manifest)
            assertTrue("ZIP must contain the manifest and at least one TXT", entries >= 2)
            assertTrue(summary.manifestIncluded)
            assertEquals(repository.books.value.size, summary.exportedBooks + summary.failedBooks)
        } finally {
            zip.delete()
            sample.delete()
            importedId?.let { id ->
                runCatching { BookRepository(context).delete(id) }
            }
        }
    }
}
