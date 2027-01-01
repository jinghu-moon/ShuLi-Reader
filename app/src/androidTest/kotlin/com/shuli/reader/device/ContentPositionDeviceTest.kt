package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentBookmark
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataException
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import com.shuli.reader.data.ContentReadingPosition
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
 * S05 real-device evidence: rewriting chapter structure (boundaries, headings, titles) over the
 * same immutable content revision must leave the source file untouched and keep reading
 * position and bookmarks attached to the original sentence. Late position saves are rejected.
 */
@RunWith(AndroidJUnit4::class)
class ContentPositionDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private lateinit var contentFile: File
    private var store: ContentMetadataStore? = null
    private val text = "第一章 起风\n甲乙丙丁戊。\n己庚辛壬癸。\n第二章 落雨\n子丑寅卯辰。\n巳午未申酉。\n"
    private lateinit var sourceDigest: ByteArray

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openStore(): ContentMetadataStore = ContentMetadataStore.open(dbFile)

    private fun rules(seed: Int): ByteArray = ByteArray(32) { ((seed * 13 + it) and 0xFF).toByte() }

    private fun chapter(
        id: String,
        start: Long,
        end: Long,
        ordinal: Int,
        title: String,
        headingStart: Long = start,
        headingEnd: Long = (start + 3).coerceAtMost(end),
    ) = ChapterSpec(id, start, end, headingStart, headingEnd, title, "body", ordinal)

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "s05-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "content.db")
        contentFile = File(dir, "book.slb3")
        sourceDigest = ByteArray(32) { ((it * 5 + 11) and 0xFF).toByte() }
        TextContentFiles.write(contentFile, text, sourceDigest)
        val bytes = contentFile.length()
        val digest = TextContentFiles.sha256(contentFile.readBytes())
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
                    digest = digest,
                    status = "committed",
                ),
            ),
        )
        assertTrue(
            s.publishRevision(
                revisionId = "r1",
                bookId = "b1",
                parentRevision = null,
                length = text.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, "f1", 0L, text.length)),
            ),
        )
    }

    @After
    fun tearDown() {
        store?.close()
        store = null
        dir.deleteRecursively()
    }

    private fun oldChapters(): List<ChapterSpec> {
        val second = text.indexOf("第二章").toLong()
        return listOf(
            chapter("old-1", 0L, second, 0, "第一章 起风"),
            chapter("old-2", second, text.length.toLong(), 1, "第二章 落雨"),
        )
    }

    private fun newChapters(): List<ChapterSpec> {
        val a = text.indexOf("己").toLong()
        val b = text.indexOf("第二章").toLong()
        val c = text.indexOf("子丑寅卯辰").toLong()
        return listOf(
            chapter("new-1", 0L, a, 0, "一"),
            chapter("new-2", a, b, 1, "二"),
            chapter("new-3", b, c, 2, "三"),
            chapter("new-4", c, text.length.toLong(), 3, "四"),
        )
    }

    @Test
    fun structuralChangeLeavesSourceUntouched() {
        val s = store!!
        val anchor = text.indexOf("子丑寅卯辰").toLong()
        val bookmarkOffset = text.indexOf("己庚辛壬癸").toLong()
        val sentence = "子丑寅卯辰。"
        val bookmarkSentence = "己庚辛壬癸。"

        assertTrue(s.publishStructure("s1", "b1", "r1", rules(1), oldChapters()))
        assertTrue(s.publishRoot("b1", expectedRevision = null, revisionId = "r1", structureId = "s1"))
        val beforeBytes = contentFile.readBytes()
        val beforeLength = contentFile.length()
        val beforeDigest = TextContentFiles.sha256(beforeBytes)

        val position = ContentReadingPosition(
            bookId = "b1",
            revisionId = "r1",
            utf16 = anchor,
            affinity = AnchorAffinity.After,
            context = sentence,
            writeSequence = 5L,
        )
        val bookmark = ContentBookmark(
            bookmarkId = "bm1",
            bookId = "b1",
            revisionId = "r1",
            utf16 = bookmarkOffset,
            affinity = AnchorAffinity.Before,
            context = bookmarkSentence,
            label = "原句",
            createdAt = 100L,
            updatedAt = 100L,
            writeSequence = 1L,
        )
        assertTrue(s.saveReadingPosition(position))
        assertTrue(s.addBookmark(bookmark))
        // Duplicate bookmark id is refused without replacing the original association.
        assertFalse(s.addBookmark(bookmark.copy(label = "覆盖")))
        assertEquals("原句", s.readBookmark("bm1")!!.label)

        // Re-chapter the same immutable revision: 2 chapters become 4 with new boundaries,
        // headings and titles, but the content revision id and file stay exactly the same.
        assertTrue(s.publishStructure("s2", "b1", "r1", rules(2), newChapters()))
        assertTrue(s.publishRoot("b1", expectedRevision = "r1", revisionId = "r1", structureId = "s2"))
        val root = s.readRoot("b1")!!
        assertEquals("r1", root.activeRevision)
        assertEquals("s2", root.activeStructure)
        assertEquals("r1", root.structure.revisionId)
        assertEquals(4, root.chapters.size)
        assertEquals(text.length.toLong(), root.revision.length)
        assertEquals(listOf("new-1", "new-2", "new-3", "new-4"), root.chapters.map { it.chapterId })

        assertArrayEquals(beforeBytes, contentFile.readBytes())
        assertEquals(beforeLength, contentFile.length())
        assertArrayEquals(beforeDigest, TextContentFiles.sha256(contentFile.readBytes()))

        // Reopen to prove persistence rather than in-memory state.
        s.close()
        store = null
        val reopened = openStore()
        store = reopened
        val saved = reopened.readReadingPosition("b1")!!
        assertEquals("b1", saved.bookId)
        assertEquals("r1", saved.revisionId)
        assertEquals(anchor, saved.utf16)
        assertEquals(AnchorAffinity.After, saved.affinity)
        assertEquals(sentence, saved.context)
        assertEquals(5L, saved.writeSequence)
        val savedBookmark = reopened.readBookmark("bm1")!!
        assertEquals("bm1", savedBookmark.bookmarkId)
        assertEquals("b1", savedBookmark.bookId)
        assertEquals("r1", savedBookmark.revisionId)
        assertEquals(bookmarkOffset, savedBookmark.utf16)
        assertEquals(AnchorAffinity.Before, savedBookmark.affinity)
        assertEquals(bookmarkSentence, savedBookmark.context)
        assertEquals("原句", savedBookmark.label)
        assertEquals(listOf("bm1"), reopened.listBookmarks("b1").map { it.bookmarkId })

        // Resolve the saved book+revision+absolute offset against the NEW structure: the
        // original chapter ordinal changed, yet the anchor still resolves to the same sentence.
        val newRoot = reopened.readRoot("b1")!!
        val index = SourceAnchorIndex(newRoot.chapters.map { ChapterSpan(it.chapterId, SourceRange(it.start, it.end)) })
        val located = index.locate(saved.utf16)!!
        assertEquals(anchor, located.globalOffset)
        assertEquals("new-4", located.chapterId)
        val bookmarkLocated = index.locate(savedBookmark.utf16)!!
        assertEquals(bookmarkOffset, bookmarkLocated.globalOffset)
        assertEquals("new-2", bookmarkLocated.chapterId)
        TextContentFiles.open(contentFile, "r1").use { snapshot ->
            assertEquals(text.length.toLong(), snapshot.readableEnd)
            assertTrue(snapshot.sealed)
            val dest = CharArray(sentence.length)
            runBlocking { snapshot.readInto(located.globalOffset, dest, 0, dest.size) }
            assertEquals(sentence, dest.concatToString())
            val bookmarkDest = CharArray(bookmarkSentence.length)
            runBlocking { snapshot.readInto(bookmarkLocated.globalOffset, bookmarkDest, 0, bookmarkDest.size) }
            assertEquals(bookmarkSentence, bookmarkDest.concatToString())
        }

        // Late/duplicate sequence saves and saves bound to the old revision are dropped.
        assertFalse(reopened.saveReadingPosition(position.copy(utf16 = anchor + 1, writeSequence = 5L)))
        assertFalse(reopened.saveReadingPosition(position.copy(utf16 = anchor + 1, writeSequence = 4L)))
        assertEquals(anchor, reopened.readReadingPosition("b1")!!.utf16)
        assertTrue(reopened.saveReadingPosition(position.copy(utf16 = anchor + 1, writeSequence = 6L)))
        assertEquals(anchor + 1, reopened.readReadingPosition("b1")!!.utf16)
        assertThrows(ContentMetadataException::class.java) {
            reopened.saveReadingPosition(position.copy(utf16 = text.length.toLong() + 1L, writeSequence = 99L))
        }
        assertEquals(anchor + 1, reopened.readReadingPosition("b1")!!.utf16)

        // Moving to a new content revision does not make an old-position save authoritative.
        assertTrue(
            reopened.publishRevision(
                revisionId = "r2",
                bookId = "b1",
                parentRevision = "r1",
                length = text.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, "f1", 0L, text.length)),
            ),
        )
        assertTrue(reopened.publishStructure("s3", "b1", "r2", rules(3), newChapters()))
        assertTrue(reopened.publishRoot("b1", expectedRevision = "r1", revisionId = "r2", structureId = "s3"))
        assertFalse(reopened.saveReadingPosition(position.copy(utf16 = anchor, writeSequence = 100L)))
        val stillOld = reopened.readReadingPosition("b1")!!
        assertEquals("r1", stillOld.revisionId)
        assertEquals(anchor + 1, stillOld.utf16)
        assertEquals("r2", reopened.readRoot("b1")!!.activeRevision)
        assertArrayEquals(beforeDigest, TextContentFiles.sha256(contentFile.readBytes()))

        // Deleting a bookmark only removes the association; the source and position survive.
        assertTrue(reopened.deleteBookmark("bm1"))
        assertNull(reopened.readBookmark("bm1"))
        assertFalse(reopened.deleteBookmark("bm1"))
        assertTrue(reopened.listBookmarks("b1").isEmpty())
        assertEquals(anchor + 1, reopened.readReadingPosition("b1")!!.utf16)
        assertArrayEquals(beforeBytes, contentFile.readBytes())
        assertEquals(beforeLength, contentFile.length())
    }
}
