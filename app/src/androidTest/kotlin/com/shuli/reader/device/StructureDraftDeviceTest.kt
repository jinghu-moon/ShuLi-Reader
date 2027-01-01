package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentBookmark
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import com.shuli.reader.data.ContentReadingPosition
import com.shuli.reader.data.StaleStructureDraftException
import com.shuli.reader.data.StructureDraft
import com.shuli.reader.data.StructureDraftChapter
import com.shuli.reader.data.StructureDraftEditor
import com.shuli.reader.data.StructureDraftException
import com.shuli.reader.data.StructureDraftState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.AnchorAffinity
import reader.layout.ChapterSpan
import reader.layout.SourceAnchorIndex
import reader.layout.SourceRange
import reader.layout.TextContentFiles
import java.io.File

/**
 * C06 real-device evidence: a structure draft persisted in SQLite survives a cold reopen, can
 * be edited (rename/split/merge/ignore/undo) with unchanged ids and split/merge mappings, and
 * commits its structure in one transaction. The content file, revision, digests, reading
 * position and bookmarks stay unchanged and still resolve to the original sentence. Drafts
 * produced for an old structure, old revision or old rules cannot commit.
 */
@RunWith(AndroidJUnit4::class)
class StructureDraftDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private lateinit var contentFile: File
    private var store: ContentMetadataStore? = null

    private val text = "第一章 起风\n甲句一。\n第二章 落雨\n乙句一。\n丙句二。\n"
    private val sourceDigest = ByteArray(32) { ((it * 5 + 11) and 0xFF).toByte() }
    private val rulesDigest = TextContentFiles.sha256("segmentation-spec-v1".toByteArray(Charsets.UTF_8))
    private val otherRulesDigest = TextContentFiles.sha256("segmentation-spec-v2".toByteArray(Charsets.UTF_8))

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openStore(): ContentMetadataStore = ContentMetadataStore.open(dbFile)

    private fun initialChapters(): List<ChapterSpec> {
        val second = text.indexOf("第二章").toLong()
        val firstHeadingEnd = text.indexOf("\n").toLong()
        val secondHeadingEnd = text.indexOf("\n", second.toInt()).toLong()
        return listOf(
            ChapterSpec("ch-0", 0L, second, 0L, firstHeadingEnd, "第一章 起风", "body", 0),
            ChapterSpec("ch-1", second, text.length.toLong(), second, secondHeadingEnd, "第二章 落雨", "body", 1),
        )
    }

    private fun initialDraft(baseStructureId: String, revisionId: String = "r1", draftId: String = "d1"): StructureDraft {
        val root = store!!.readRoot("b1")!!
        val chapters = root.chapters.map {
            StructureDraftChapter(
                chapterId = it.chapterId,
                start = it.start,
                end = it.end,
                headingStart = it.headingStart,
                headingEnd = it.headingEnd,
                title = it.title,
                kind = it.kind,
                ordinal = it.ordinal,
            )
        }
        return StructureDraft(
            draftId = draftId,
            bookId = "b1",
            revisionId = revisionId,
            baseStructureId = baseStructureId,
            specDigest = rulesDigest,
            chapters = chapters,
        )
    }

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "c06-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "content.db")
        contentFile = File(dir, "book.slb3")
        TextContentFiles.write(contentFile, text, sourceDigest)
        val bytes = contentFile.length()
        val fileDigest = TextContentFiles.sha256(contentFile.readBytes())
        val s = openStore()
        store = s
        assertTrue(s.createBook("b1", sourceDigest, now = 10L))
        assertTrue(
            s.registerFile(
                ContentFileRegistration(
                    fileId = "f1",
                    bookId = "b1",
                    relativePath = "books/b1/book.slb3",
                    kind = "base",
                    format = "utf16le",
                    committedBytes = bytes,
                    checksumStart = 0L,
                    checksumLength = bytes,
                    digest = fileDigest,
                    status = "committed",
                ),
            ),
        )
        assertTrue(
            s.publishRevision("r1", "b1", null, text.length.toLong(), listOf(ContentPieceSpec(0L, "f1", 0L, text.length))),
        )
        assertTrue(s.publishStructure("s1", "b1", "r1", rulesDigest, initialChapters()))
        assertTrue(s.publishRoot("b1", expectedRevision = null, revisionId = "r1", structureId = "s1"))
    }

    @After
    fun tearDown() {
        store?.close()
        store = null
        dir.deleteRecursively()
    }

    private suspend fun readAll(snapshot: reader.layout.TextSnapshot, start: Long, count: Int): String {
        val out = StringBuilder()
        val buffer = CharArray(count)
        while (out.length < count) {
            val n = snapshot.readInto(start + out.length, buffer, 0, count - out.length)
            if (n <= 0) break
            out.append(buffer, 0, n)
        }
        return out.toString()
    }

    @Test
    fun staleStructureDraftCannotCommit() = runBlocking {
        val s = store!!
        val sentence = "乙句一。"
        val anchor = text.indexOf(sentence).toLong()
        val savedPosition = ContentReadingPosition(
            bookId = "b1",
            revisionId = "r1",
            utf16 = anchor,
            affinity = AnchorAffinity.After,
            context = sentence,
            writeSequence = 3L,
            updatedAt = 50L,
        )
        val savedBookmark = ContentBookmark(
            bookmarkId = "bm1",
            bookId = "b1",
            revisionId = "r1",
            utf16 = anchor,
            affinity = AnchorAffinity.Before,
            context = sentence,
            label = "原句",
            createdAt = 60L,
            updatedAt = 60L,
            writeSequence = 1L,
        )
        assertTrue(s.saveReadingPosition(savedPosition))
        assertTrue(s.addBookmark(savedBookmark))
        val beforeBytes = contentFile.readBytes()
        val beforeFileDigest = TextContentFiles.sha256(beforeBytes)
        val beforeSourceDigest = s.readBookSummary("b1")!!.sourceDigest.copyOf()

        // Save the draft, close and reopen the real database: the draft survives cold reopen.
        val first = initialDraft(baseStructureId = "s1")
        assertTrue(s.saveStructureDraft(first, now = 100L))
        s.close()
        store = null
        val reopened = openStore()
        store = reopened
        val persisted = reopened.readStructureDraft("d1")
        assertTrue(persisted != null)
        assertEquals(StructureDraftState.Editing, persisted!!.state)
        assertEquals(first.chapters, persisted.draft.chapters)
        assertArrayEquals(rulesDigest, persisted.draft.specDigest)
        assertEquals("r1", persisted.draft.revisionId)
        assertEquals("s1", persisted.draft.baseStructureId)

        // Edit: rename chapter 1, split chapter 2 (keeping original id for the first part).
        val editor = StructureDraftEditor(persisted.draft)
        val renamed = editor.renameChapter("ch-0", "第一章 改名")
        val splitOffset = text.indexOf("丙句二").toLong()
        val split = editor.splitChapter("ch-1", splitOffset, newChapterId = "ch-1b", secondTitle = "第二章 续")
        assertEquals(listOf("ch-0", "ch-1", "ch-1b"), split.chapters.map { it.chapterId })
        assertEquals("第一章 改名", split.chapters[0].title)
        assertEquals(splitOffset, split.chapters[1].end)
        assertEquals(splitOffset, split.chapters[2].start)
        assertEquals(text.length.toLong(), split.chapters[2].end)
        assertEquals(1, split.splits.size)
        assertEquals(listOf("ch-1", "ch-1b"), split.splits.single().resultingChapterIds)
        // Undo reverts the split, then redo it; merge + ignore + undo restore the complete draft.
        assertEquals(renamed, editor.undo())
        val redone = editor.splitChapter("ch-1", splitOffset, newChapterId = "ch-1b", secondTitle = "第二章 续")
        val merged = editor.mergeChapters("ch-0", "ch-1")
        assertEquals(listOf("ch-0", "ch-1b"), merged.chapters.map { it.chapterId })
        assertEquals(splitOffset, merged.chapters[0].end)
        assertEquals(listOf("ch-0", "ch-1"), merged.merges.last().sourceChapterIds)
        assertEquals(redone, editor.undo())
        val ignored = editor.ignoreHeading("ch-1b")
        assertEquals(listOf("ch-0", "ch-1"), ignored.chapters.map { it.chapterId })
        assertEquals(text.length.toLong(), ignored.chapters[1].end)
        assertEquals("第二章 落雨", ignored.chapters[1].title)
        assertEquals(redone, editor.undo())

        // Persist the edited draft, then commit it into a new structure in one transaction.
        assertTrue(reopened.saveStructureDraft(editor.current, now = 200L))
        val committed = reopened.commitStructureDraft("d1", "s2", currentSpecDigest = rulesDigest, now = 300L)
        assertTrue(committed)
        assertEquals(StructureDraftState.Committed, reopened.readStructureDraft("d1")!!.state)

        val afterRoot = reopened.readRoot("b1")!!
        assertEquals("r1", afterRoot.activeRevision)
        assertEquals("s2", afterRoot.activeStructure)
        assertEquals("r1", afterRoot.structure.revisionId)
        assertEquals(text.length.toLong(), afterRoot.revision.length)
        assertEquals(listOf("ch-0", "ch-1", "ch-1b"), afterRoot.chapters.map { it.chapterId })
        assertEquals("第一章 改名", afterRoot.chapters[0].title)
        assertEquals(splitOffset, afterRoot.chapters[1].end)
        assertEquals("第二章 续", afterRoot.chapters[2].title)
        assertArrayEquals(rulesDigest, afterRoot.structure.rulesDigest)

        // Content file, source digest and digest table rows are untouched by the structure switch.
        assertArrayEquals(beforeBytes, contentFile.readBytes())
        assertArrayEquals(beforeFileDigest, TextContentFiles.sha256(contentFile.readBytes()))
        assertArrayEquals(beforeSourceDigest, reopened.readBookSummary("b1")!!.sourceDigest)
        assertEquals("ready", reopened.readBookSummary("b1")!!.importState)

        // Reading position and bookmark remain bound to the same revision + absolute offset and
        // resolve to the original sentence under the new structure.
        val position = reopened.readReadingPosition("b1")!!
        assertEquals("r1", position.revisionId)
        assertEquals(anchor, position.utf16)
        assertEquals(3L, position.writeSequence)
        assertEquals(sentence, position.context)
        val bookmark = reopened.readBookmark("bm1")!!
        assertEquals("r1", bookmark.revisionId)
        assertEquals(anchor, bookmark.utf16)
        val index = SourceAnchorIndex(afterRoot.chapters.map { ChapterSpan(it.chapterId, SourceRange(it.start, it.end)) })
        val located = index.locate(position.utf16)!!
        assertEquals(anchor, located.globalOffset)
        assertEquals("ch-1", located.chapterId)
        TextContentFiles.open(contentFile, "r1").use { snapshot ->
            assertEquals(sentence, readAll(snapshot, located.globalOffset, sentence.length))
        }

        // A draft based on the old structure s1 cannot commit after s2 became active.
        val oldDraft = first.copy(draftId = "d-old", baseStructureId = "s1")
        assertTrue(reopened.saveStructureDraft(oldDraft, now = 400L))
        assertThrows(StaleStructureDraftException::class.java) {
            reopened.commitStructureDraft("d-old", "s-old-switch", currentSpecDigest = rulesDigest)
        }
        assertEquals("s2", reopened.readRoot("b1")!!.activeStructure)

        // Rules change makes a draft stale even when revision and base structure match.
        val specDraft = initialDraft(baseStructureId = "s2", draftId = "d-spec")
        assertTrue(reopened.saveStructureDraft(specDraft, now = 500L))
        assertThrows(StaleStructureDraftException::class.java) {
            reopened.commitStructureDraft("d-spec", "s-spec-switch", currentSpecDigest = otherRulesDigest)
        }
        assertEquals("s2", reopened.readRoot("b1")!!.activeStructure)

        // Cancel/discard a draft: root untouched, discarded draft can never commit.
        assertTrue(reopened.discardStructureDraft("d-spec", now = 550L))
        assertEquals(StructureDraftState.Discarded, reopened.readStructureDraft("d-spec")!!.state)
        assertFalse(reopened.discardStructureDraft("d-spec"))
        assertThrows(StaleStructureDraftException::class.java) {
            reopened.commitStructureDraft("d-spec", "s-spec-switch", currentSpecDigest = rulesDigest)
        }
        assertEquals("s2", reopened.readRoot("b1")!!.activeStructure)

        // A new content revision (same bytes) makes drafts produced for r1 stale.
        assertTrue(
            reopened.publishRevision("r2", "b1", "r1", text.length.toLong(), listOf(ContentPieceSpec(0L, "f1", 0L, text.length))),
        )
        val r2chapters = afterRoot.chapters.map {
            ChapterSpec(it.chapterId, it.start, it.end, it.headingStart, it.headingEnd, it.title, it.kind, it.ordinal)
        }
        assertTrue(reopened.publishStructure("s2-r2", "b1", "r2", rulesDigest, r2chapters))
        assertTrue(reopened.publishRoot("b1", expectedRevision = "r1", revisionId = "r2", structureId = "s2-r2"))
        val revisionDraft = initialDraft(baseStructureId = "s2-r2", revisionId = "r2", draftId = "d-rev")
        assertTrue(reopened.saveStructureDraft(revisionDraft, now = 600L))
        assertTrue(
            reopened.publishRevision("r3", "b1", "r2", text.length.toLong(), listOf(ContentPieceSpec(0L, "f1", 0L, text.length))),
        )
        assertTrue(reopened.publishStructure("s3-r3", "b1", "r3", rulesDigest, r2chapters))
        assertTrue(reopened.publishRoot("b1", expectedRevision = "r2", revisionId = "r3", structureId = "s3-r3"))
        val stale = assertThrows(StaleStructureDraftException::class.java) {
            reopened.commitStructureDraft("d-rev", "srev-switch", currentSpecDigest = rulesDigest)
        }
        assertTrue(stale.message!!.contains("revision", ignoreCase = true))
        assertEquals("s3-r3", reopened.readRoot("b1")!!.activeStructure)
        assertEquals("r3", reopened.readRoot("b1")!!.activeRevision)

        // A draft with a gap is rejected before it is persisted.
        val badDraft = first.copy(
            draftId = "d-bad",
            baseStructureId = "s3-r3",
            revisionId = "r3",
            chapters = listOf(
                StructureDraftChapter("x0", 0L, 5L, 0L, 2L, "X", ordinal = 0),
                StructureDraftChapter("x1", 7L, text.length.toLong(), 7L, 8L, "Y", ordinal = 1),
            ),
        )
        assertThrows(StructureDraftException::class.java) { reopened.saveStructureDraft(badDraft) }
        assertEquals(null, reopened.readStructureDraft("d-bad"))
    }
}
