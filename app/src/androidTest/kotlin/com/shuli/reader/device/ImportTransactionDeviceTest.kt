package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import com.shuli.reader.data.ImportCoordinator
import com.shuli.reader.data.ImportFaultPoint
import com.shuli.reader.data.ImportStage
import com.shuli.reader.data.ShelfBookMetadata
import com.shuli.reader.data.ShelfEntryState
import com.shuli.reader.data.ShelfSessionBinding
import com.shuli.reader.data.SqliteImportCommitPort
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import reader.layout.TextSnapshot
import java.io.File
import java.io.IOException

/**
 * I06 real SQLite/.slb3 device test: an interruption at sample replay, body write, checksum
 * or root publish never changes the active root; draft state survives a store reopen; retry
 * resumes, verifies checksums and publishes the complete root once; a source change rebuilds
 * the draft while the old root stays visible. Shelf binding never exposes a half book.
 */
@RunWith(AndroidJUnit4::class)
class ImportTransactionDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private lateinit var contentRoot: File
    private var store: ContentMetadataStore? = null

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val oldText = "第一章 旧稿\n旧正文。\n"
    private val newText = "第一章 新稿\n新正文第一段。\n第二段继续。\n"

    private fun digest(seed: Int): ByteArray = ByteArray(32) { ((seed * 13 + it) and 0xFF).toByte() }

    private fun openStore(): ContentMetadataStore = ContentMetadataStore.open(dbFile)

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "i06-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "content.db")
        contentRoot = File(dir, "content").apply { mkdirs() }
        store = openStore()
    }

    @After
    fun tearDown() {
        store?.close()
        store = null
        dir.deleteRecursively()
    }

    private suspend fun readAllText(snapshot: TextSnapshot): String {
        val out = StringBuilder()
        val buffer = CharArray(7)
        while (true) {
            val n = snapshot.readInto(out.length.toLong(), buffer, 0, buffer.size)
            if (n <= 0) break
            out.append(buffer, 0, n)
        }
        return out.toString()
    }

    /** Creates an existing, fully committed old root for [bookId]. */
    private fun seedOldRoot(s: ContentMetadataStore, bookId: String) {
        val oldDigest = digest(bookId.hashCode())
        val relative = "books/$bookId/old.slb3"
        val file = File(contentRoot, relative)
        TextContentFiles.write(file, oldText, oldDigest)
        val bytes = file.length()
        assertTrue(s.createBook(bookId, oldDigest, now = 1L))
        assertTrue(
            s.registerFile(
                ContentFileRegistration(
                    fileId = "old-$bookId",
                    bookId = bookId,
                    relativePath = relative,
                    kind = "base",
                    format = "utf16le",
                    committedBytes = bytes,
                    checksumStart = 0L,
                    checksumLength = bytes,
                    digest = digest(bookId.hashCode() + 1),
                    status = "committed",
                ),
            ),
        )
        assertTrue(
            s.publishRevision(
                revisionId = "old-$bookId-r1",
                bookId = bookId,
                parentRevision = null,
                length = oldText.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, "old-$bookId", 0L, oldText.length)),
            ),
        )
        assertTrue(
            s.publishStructure(
                structureId = "old-$bookId-s1",
                bookId = bookId,
                revisionId = "old-$bookId-r1",
                rulesDigest = digest(bookId.hashCode() + 2),
                chapters = listOf(
                    ChapterSpec(
                        chapterId = "old-$bookId-c1",
                        start = 0L,
                        end = oldText.length.toLong(),
                        headingStart = 0L,
                        headingEnd = 3L,
                        title = "旧章",
                        kind = "body",
                        ordinal = 0,
                    ),
                ),
            ),
        )
        assertTrue(s.publishRoot(bookId, expectedRevision = null, revisionId = "old-$bookId-r1", structureId = "old-$bookId-s1"))
    }

    private fun assertOldRoot(s: ContentMetadataStore, bookId: String) {
        val root = s.readRoot(bookId)!!
        assertEquals("old-$bookId-r1", root.activeRevision)
        assertEquals("old-$bookId-s1", root.activeStructure)
        assertEquals(oldText.length.toLong(), root.revision.length)
        assertEquals("old-$bookId-c1", root.chapters.single().chapterId)
        assertEquals("旧章", root.chapters.single().title)
    }

    @Test
    fun interruptedImportPreservesActiveRoot() = runBlocking {
        for (point in ImportFaultPoint.entries) {
            val s = store!!
            val bookId = "b-${point.name.lowercase()}"
            seedOldRoot(s, bookId)
            val newDigest = digest(200 + point.ordinal)
            var activeFault: ImportFaultPoint? = null
            val coordinator = ImportCoordinator(s, SqliteImportCommitPort(s), contentRoot) { fault ->
                if (fault == activeFault) throw IOException("simulated interruption at $fault")
            }
            val tx = coordinator.beginOrResume(bookId, newDigest, newText.length.toLong(), now = 10L)
            val first = newText.substring(0, 10)
            val rest = newText.substring(10)
            activeFault = point
            var interrupted = false
            try {
                when (point) {
                    ImportFaultPoint.SampleReplay -> tx.replaySample(first, first.length.toLong())
                    ImportFaultPoint.BodyWrite -> {
                        tx.replaySample(first, first.length.toLong())
                        tx.appendBody(rest, rest.length.toLong())
                    }
                    ImportFaultPoint.BeforeVerify, ImportFaultPoint.BeforeRootPublish -> {
                        tx.replaySample(first, first.length.toLong())
                        tx.appendBody(rest, rest.length.toLong())
                        tx.sealAndCommit()
                    }
                }
            } catch (expected: IOException) {
                interrupted = true
            }
            assertTrue("interruption at $point must throw", interrupted)
            // Active book, old .slb3 root and shelf stay on the old committed version.
            assertOldRoot(s, bookId)
            val binding = ShelfSessionBinding(
                s,
                mapOf(bookId to ShelfBookMetadata(bookId = bookId, title = "旧书")),
            )
            val shelfEntry = binding.snapshot().entries.first { it.bookId == bookId }
            assertEquals(ShelfEntryState.Ready, shelfEntry.state)
            assertEquals("old-$bookId-r1", shelfEntry.revisionId)
            assertEquals(tx.readableChars, s.listImportDrafts(bookId).single().readableChars)
            assertEquals(ImportStage.Failed, s.listImportDrafts(bookId).single().stage)
            assertTrue(File(contentRoot, "imports/${tx.draftId}.utf16").isFile)

            // Reopen the real database: the draft is durable, the active root is still old.
            s.close()
            store = null
            val reopened = openStore()
            store = reopened
            assertEquals(3, reopened.schemaVersion())
            assertOldRoot(reopened, bookId)
            val failedDraft = reopened.listImportDrafts(bookId).single()
            assertEquals(tx.draftId, failedDraft.draftId)
            assertEquals(tx.readableChars, failedDraft.readableChars)

            // Retry with the same source resumes the persisted draft and completes.
            activeFault = null
            val retryCoordinator = ImportCoordinator(reopened, SqliteImportCommitPort(reopened), contentRoot)
            val retry = retryCoordinator.beginOrResume(bookId, newDigest, newText.length.toLong(), now = 20L)
            assertEquals(failedDraft.draftId, retry.draftId)
            assertEquals(failedDraft.readableChars, retry.readableChars)
            if (retry.readableChars < newText.length) {
                val from = retry.readableChars.toInt()
                retry.appendBody(newText.substring(from), (newText.length - from).toLong())
            }
            val result = retry.sealAndCommit()
            val root = reopened.readRoot(bookId)!!
            assertEquals(result.revisionId, root.activeRevision)
            assertEquals(result.structureId, root.activeStructure)
            assertEquals(newText.length.toLong(), root.revision.length)
            assertEquals("正文", root.chapters.single().title) // single imported chapter title is 正文
            val finalFile = File(contentRoot, result.relativePath)
            TextContentFiles.open(finalFile, result.revisionId).use { snapshot ->
                snapshot.verifyAll()
                assertEquals(newText.length.toLong(), snapshot.readableEnd)
                assertEquals(newText, readAllText(snapshot))
            }
            assertTrue(reopened.listImportDrafts(bookId).isEmpty())

            // Repeating finalize returns the same result and does not publish again.
            val again = retry.sealAndCommit()
            assertEquals(result.revisionId, again.revisionId)
            assertEquals(result.revisionId, reopened.readRoot(bookId)!!.activeRevision)
            assertEquals(result.structureId, reopened.readRoot(bookId)!!.activeStructure)

            // Reopen after success: complete new root, no half book and no draft left.
            reopened.close()
            store = null
            val after = openStore()
            store = after
            val afterRoot = after.readRoot(bookId)!!
            assertEquals(result.revisionId, afterRoot.activeRevision)
            assertEquals(result.structureId, afterRoot.activeStructure)
            assertEquals(newText.length.toLong(), afterRoot.revision.length)
            assertTrue(after.listImportDrafts(bookId).isEmpty())
            TextContentFiles.open(finalFile, result.revisionId).use { snapshot ->
                snapshot.verifyAll()
            }
        }
    }

    @Test
    fun sourceChangeRebuildsDraftAndKeepsOldRoot() {
        val s = store!!
        val bookId = "b-reimport"
        seedOldRoot(s, bookId)
        val firstDigest = digest(31)
        val secondDigest = digest(32)
        val coordinator = ImportCoordinator(s, SqliteImportCommitPort(s), contentRoot)
        val first = coordinator.beginOrResume(bookId, firstDigest, 4L, now = 1L)
        first.replaySample("旧草", 3L)
        val firstDraftId = first.draftId
        assertOldRoot(s, bookId)

        // External source changed: begin rebuilds a different draft and deletes the old body.
        val rebuilt = coordinator.beginOrResume(bookId, secondDigest, 4L, now = 2L)
        assertNotEquals(firstDraftId, rebuilt.draftId)
        assertFalse(File(contentRoot, "imports/$firstDraftId.utf16").exists())
        assertEquals(1, s.listImportDrafts(bookId).size)
        assertOldRoot(s, bookId)

        rebuilt.replaySample("新草", 2L)
        rebuilt.appendBody("正文", 2L)
        val result = rebuilt.sealAndCommit()
        assertEquals(result.revisionId, s.readRoot(bookId)!!.activeRevision)
        assertNotNull(s.readRoot(bookId)!!.revision)
        assertTrue(s.listImportDrafts(bookId).isEmpty())
    }
}
