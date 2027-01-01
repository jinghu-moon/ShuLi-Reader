package com.shuli.reader.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LegacyV2ExitTest {

    private fun book(
        id: String,
        title: String = "书 $id",
        editCount: Int = 0,
        linked: Boolean = false,
        chapterCount: Int = 3,
    ) = LocalBook(
        id = id,
        title = title,
        sourceName = "$title.txt",
        charset = "UTF-8",
        byteSize = 1024,
        chapterCount = chapterCount,
        totalChars = 1000,
        importedAt = 1,
        lastChapter = 0,
        lastCharOffset = 0,
        progress = 0f,
        rulesVersion = 41,
        editCount = editCount,
        linkedSourceUri = if (linked) "content://source/$id" else null,
    )

    private fun revision(bookId: String, chapter: Int = 0) = ChapterRevision(
        id = "r-$bookId-$chapter",
        bookId = bookId,
        chapterIndex = chapter,
        chapterTitle = "第 ${chapter + 1} 章",
        editStart = 0,
        oldSnippet = "旧",
        newSnippet = "新",
        contextBefore = "",
        contextAfter = "",
        delta = 0,
        timestamp = 1,
        source = "quick",
    )

    private fun bookmark(bookId: String) = BookBookmark(
        id = "b-$bookId",
        bookId = bookId,
        chapterIndex = 1,
        charOffset = 5,
        chapterTitle = "第 2 章",
        snippet = "摘录",
        createdAt = 1,
    )

    private fun tempDir(): File = Files.createTempDirectory("legacy-v2-exit-test-").toFile()

    @Test
    fun `inventory flags edited and source-less books and counts metadata`() {
        val books = listOf(
            book("edited", editCount = 2, linked = false),
            book("clean", linked = true),
        )
        val summaries = LegacyV2Exit.inventory(
            books = books,
            revisions = listOf(revision("edited"), revision("edited", 1)),
            bookmarks = listOf(bookmark("edited")),
            snapshotChapterCount = { if (it.id == "edited") 2 else 0 },
            sourceAvailable = { it.id == "clean" },
        )
        assertEquals(listOf("edited", "clean"), summaries.map { it.bookId })
        val edited = summaries.single { it.bookId == "edited" }
        assertTrue(edited.needsAttention)
        assertFalse(edited.hasLinkedSource)
        assertFalse(edited.sourceAvailable)
        assertEquals(2, edited.editCount)
        assertEquals(2, edited.revisionCount)
        assertEquals(1, edited.bookmarkCount)
        assertEquals(2, edited.snapshotChapterCount)
        val clean = summaries.single { it.bookId == "clean" }
        assertFalse(clean.needsAttention)
        assertTrue(clean.sourceAvailable)
    }

    @Test
    fun `export writes every book and a manifest that records metadata not carried by txt`() = runBlocking {
        val output = tempDir()
        val books = listOf(book("a", title = "甲", editCount = 1), book("b", title = "乙"))
        val exported = ArrayList<String>()
        val report = LegacyV2Exit.exportAll(
            books = books,
            revisions = listOf(revision("a"), revision("a", 1)),
            bookmarks = listOf(bookmark("a")),
            outputDirectory = output,
            snapshotChapterCount = { if (it.id == "a") 1 else 0 },
            sourceAvailable = { it.id == "b" },
            exportBook = { target, file ->
                exported += target.id
                file.writeText("text-${target.id}")
                Result.success(Unit)
            },
        )
        assertEquals(listOf("a", "b"), exported)
        assertEquals(2, report.exportedCount)
        assertEquals(0, report.failedCount)
        assertEquals(1, report.needsAttentionCount)
        assertFalse(report.cancelled)
        assertTrue(File(output, "book-a.txt").isFile)
        assertTrue(File(output, "book-b.txt").isFile)
        assertTrue(report.manifestFile.isFile)
        val manifest = report.manifestFile.readText()
        assertTrue(manifest.contains(LegacyV2Exit.NOTE))
        assertTrue(manifest.contains("bookId=a"))
        assertTrue(manifest.contains("title=甲"))
        assertTrue(manifest.contains("revisionCount=2"))
        assertTrue(manifest.contains("bookmarkCount=1"))
        assertTrue(manifest.contains("snapshotChapters=1"))
        assertTrue(manifest.contains("sourceAvailable=false"))
        assertTrue(manifest.contains("exported=true"))
    }

    @Test
    fun `cancelled export stops and still writes a manifest`() = runBlocking {
        val output = tempDir()
        val books = listOf(book("a"), book("b"), book("c"))
        var calls = 0
        val report = LegacyV2Exit.exportAll(
            books = books,
            revisions = emptyList(),
            bookmarks = emptyList(),
            outputDirectory = output,
            exportBook = { target, file ->
                calls++
                file.writeText(target.id)
                Result.success(Unit)
            },
            isCancelled = { calls >= 1 },
        )
        assertEquals(1, calls)
        assertTrue(report.cancelled)
        assertEquals(1, report.entries.size)
        assertTrue(File(output, "book-a.txt").isFile)
        assertFalse(File(output, "book-b.txt").exists())
        assertTrue(report.manifestFile.isFile)
        assertTrue(report.manifestFile.readText().contains("cancelled=true"))
    }

    @Test
    fun `failed book is reported and does not stop later exports`() = runBlocking {
        val output = tempDir()
        val report = LegacyV2Exit.exportAll(
            books = listOf(book("bad"), book("good")),
            revisions = emptyList(),
            bookmarks = emptyList(),
            outputDirectory = output,
            exportBook = { target, file ->
                if (target.id == "bad") Result.failure(IllegalStateException("disk full"))
                else {
                    file.writeText("ok")
                    Result.success(Unit)
                }
            },
        )
        assertEquals(1, report.exportedCount)
        assertEquals(1, report.failedCount)
        val bad = report.entries.single { it.summary.bookId == "bad" }
        assertFalse(bad.exported)
        assertNotNull(bad.error)
        assertNull(bad.fileName)
        assertTrue(report.entries.single { it.summary.bookId == "good" }.exported)
        assertTrue(report.manifestFile.readText().contains("error=disk full"))
    }
}
