package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException

/**
 * I06 JVM contract (real draft files + real sealed `.slb3`, in-memory root port): an
 * interruption at sample replay, body write, checksum or root publish never changes the
 * active root; the draft stays resumable, retry verifies the source, and sealing publishes
 * exactly one root only after checksums and file sync succeeded.
 */
class ContentImportTransactionTest {
    private val text = "第一章 新稿\n新正文第一段。\n第二段继续。\n"
    private val sourceSize = text.length.toLong()
    private val digest = ByteArray(32) { (it + 7).toByte() }

    private class FakeDraftRepo : ImportDraftRepository {
        val drafts = LinkedHashMap<String, ImportDraftRecord>()
        override fun upsertImportDraft(draft: ImportDraftRecord): Boolean {
            drafts[draft.draftId] = draft.copy(sourceDigest = draft.sourceDigest.copyOf())
            return true
        }
        override fun readImportDraft(draftId: String): ImportDraftRecord? = drafts[draftId]
        override fun listImportDrafts(bookId: String?): List<ImportDraftRecord> =
            drafts.values.filter { bookId == null || it.bookId == bookId }.sortedByDescending { it.updatedAt }
        override fun deleteImportDraft(draftId: String): Boolean = drafts.remove(draftId) != null
    }

    private class FakeCommitPort(initial: ImportRootRef?) : ImportCommitPort {
        var root: ImportRootRef? = initial
        var commitCalls = 0
        override fun ensureImportingBook(bookId: String, sourceDigest: ByteArray, now: Long): Boolean = true
        override fun activeRoot(bookId: String): ImportRootRef? = root
        override fun commit(payload: ImportCommitPayload): Boolean {
            if (root?.revisionId == payload.revisionId && root?.structureId == payload.structureId) return true
            if (root?.revisionId != payload.parentRevision) return false
            root = ImportRootRef(payload.revisionId, payload.structureId)
            commitCalls += 1
            return true
        }
    }

    @Test
    fun interruptedImportPreservesActiveRoot() {
        for (point in ImportFaultPoint.entries) {
            val dir = Files.createTempDirectory("shuli-i06").toFile()
            try {
                val repo = FakeDraftRepo()
                val port = FakeCommitPort(ImportRootRef("old-revision", "old-structure"))
                var activeFault: ImportFaultPoint? = null
                val coordinator = ImportCoordinator(repo, port, dir) { fault ->
                    if (fault == activeFault) throw IOException("interrupted at $fault")
                }
                val tx = coordinator.beginOrResume("b1", digest, sourceSize, now = 100L)
                val first = text.substring(0, 10)
                val rest = text.substring(10)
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
                assertTrue("fault $point must interrupt", interrupted)
                assertEquals("active root must survive fault $point", ImportRootRef("old-revision", "old-structure"), port.root)
                assertEquals("no root commit before verification/CAS at $point", 0, port.commitCalls)
                val failed = repo.drafts.values.single()
                assertEquals(ImportStage.Failed, failed.stage)
                assertEquals(tx.readableChars, failed.readableChars)
                assertTrue(dir.resolve("imports/${failed.draftId}.utf16").isFile)

                activeFault = null
                val retry = coordinator.beginOrResume("b1", digest, sourceSize, now = 200L)
                assertEquals("same source resumes the same draft at $point", failed.draftId, retry.draftId)
                assertEquals(failed.readableChars, retry.readableChars)
                if (retry.readableChars < text.length) {
                    val from = retry.readableChars.toInt()
                    retry.appendBody(text.substring(from), (text.length - from).toLong())
                }
                val result = retry.sealAndCommit()
                assertEquals(ImportRootRef(result.revisionId, result.structureId), port.root)
                assertEquals("exactly one root publish at $point", 1, port.commitCalls)
                assertEquals(text.length.toLong(), result.length)
                assertTrue(repo.drafts.isEmpty())

                val second = retry.sealAndCommit()
                assertEquals(result.revisionId, second.revisionId)
                assertEquals("second finalize must not publish again", 1, port.commitCalls)
                val fresh = ImportCoordinator(repo, port, dir)
                assertTrue(fresh.listDrafts("b1").isEmpty())
                assertEquals(ImportRootRef(result.revisionId, result.structureId), port.root)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun cancellationAndSourceChangeRebuildDraft() {
        val dir = Files.createTempDirectory("shuli-i06-cancel").toFile()
        try {
            val repo = FakeDraftRepo()
            val port = FakeCommitPort(ImportRootRef("old-revision", "old-structure"))
            var cancelSample = true
            val coordinator = ImportCoordinator(repo, port, dir) { point ->
                if (cancelSample && point == ImportFaultPoint.SampleReplay) {
                    throw CancellationException("cancelled by user")
                }
            }
            val tx = coordinator.beginOrResume("b1", digest, sourceSize, now = 1L)
            val first = text.substring(0, 5)
            var cancelled = false
            try {
                tx.replaySample(first, first.length.toLong())
            } catch (expected: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            val cancelledDraft = repo.drafts.values.single()
            assertEquals(ImportStage.Cancelled, cancelledDraft.stage)
            assertEquals("old-revision", port.root?.revisionId)
            assertEquals(0, port.commitCalls)

            // Retry with the same source resumes the cancelled draft; a new source rebuilds.
            cancelSample = false
            val retry = coordinator.beginOrResume("b1", digest, sourceSize, now = 2L)
            assertEquals(cancelledDraft.draftId, retry.draftId)
            val from = retry.readableChars.toInt()
            retry.appendBody(text.substring(from), (text.length - from).toLong())
            val result = retry.sealAndCommit()
            assertEquals(1, port.commitCalls)
            assertEquals(result.revisionId, port.root?.revisionId)

            // Same-book re-import starts a new draft while the active root stays untouched.
            val digest2 = ByteArray(32) { 9 }
            val tx2 = coordinator.beginOrResume("b1", digest2, 10L, now = 3L)
            assertEquals(result.revisionId, port.root?.revisionId)
            tx2.appendBody("another", 7L)
            assertEquals(result.revisionId, port.root?.revisionId)

            // The external source changed: cannot safely resume, old draft is discarded.
            assertNull(coordinator.resume(tx2.draftId, ByteArray(32) { 5 }, 10L, now = 4L))
            assertTrue(repo.drafts.isEmpty())
            assertFalse(dir.resolve("imports/${tx2.draftId}.utf16").exists())
            assertEquals(result.revisionId, port.root?.revisionId)

            val digest3 = ByteArray(32) { 5 }
            val tx3 = coordinator.beginOrResume("b1", digest3, 7L, now = 5L)
            assertNotEquals(tx2.draftId, tx3.draftId)
            tx3.appendBody("changed", 7L)
            val result3 = tx3.sealAndCommit()
            assertEquals(2, port.commitCalls)
            assertEquals(result3.revisionId, port.root?.revisionId)
            assertNotEquals(result.revisionId, result3.revisionId)

            // A missing/unreadable draft body also triggers rebuild, never a corrupt resume.
            val digest4 = ByteArray(32) { 6 }
            val tx4 = coordinator.beginOrResume("b1", digest4, 4L, now = 6L)
            tx4.replaySample("abc", 3L)
            val tx4File = dir.resolve("imports/${tx4.draftId}.utf16")
            assertTrue(tx4File.delete())
            val rebuilt = coordinator.beginOrResume("b1", digest4, 4L, now = 7L)
            assertNotEquals(tx4.draftId, rebuilt.draftId)
            assertEquals(0L, rebuilt.readableChars)
            assertEquals(1, repo.drafts.size)
            coordinator.discard(rebuilt.draftId)
            assertTrue(repo.drafts.isEmpty())
            assertEquals(result3.revisionId, port.root?.revisionId)
        } finally {
            dir.deleteRecursively()
        }
    }
}
