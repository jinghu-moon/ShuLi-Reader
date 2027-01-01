package com.shuli.reader.data

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import reader.layout.AnchorAffinity
import reader.layout.ChapterSpan
import reader.layout.SourceAnchorIndex
import reader.layout.SourceRange
import reader.layout.TextContentFiles
import java.io.File
import java.nio.file.Files

/**
 * S05 JVM contract: the authoritative position is a book + revision + absolute UTF-16 offset
 * + affinity. Restructuring the same source only swaps structure spans; it must not alter the
 * content file, its digests or the saved anchor, and late saves must be rejected.
 */
class ContentPositionTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("shuli-s05-jvm").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun structuralChangeLeavesSourceUntouched() {
        val text = "第一章 起风\n甲乙丙丁戊。\n己庚辛壬癸。\n第二章 落雨\n子丑寅卯辰。\n巳午未申酉。\n"
        val sourceDigest = ByteArray(32) { (it * 7 + 3).toByte() }
        val file = File(dir, "book.slb3")
        TextContentFiles.write(file, text, sourceDigest)
        val beforeBytes = file.readBytes()
        val beforeFileDigest = TextContentFiles.sha256(beforeBytes)
        val beforeLength = text.length.toLong()

        val oldStructure = SourceAnchorIndex(
            listOf(
                ChapterSpan("old-1", SourceRange(0L, text.indexOf("己").toLong())),
                ChapterSpan("old-2", SourceRange(text.indexOf("己").toLong(), beforeLength)),
            ),
        )
        // Same source, different chapter boundaries, headings and empty lines.
        val newStructure = SourceAnchorIndex(
            listOf(
                ChapterSpan("new-1", SourceRange(0L, text.indexOf("第二章").toLong())),
                ChapterSpan("new-2", SourceRange(text.indexOf("第二章").toLong(), text.indexOf("子丑寅卯辰").toLong())),
                ChapterSpan("new-3", SourceRange(text.indexOf("子丑寅卯辰").toLong(), beforeLength)),
            ),
        )

        val anchor = text.indexOf("子丑寅卯辰").toLong()
        val saved = ContentReadingPosition(
            bookId = "b1",
            revisionId = "r1",
            utf16 = anchor,
            affinity = AnchorAffinity.After,
            context = "子丑寅卯辰。",
            writeSequence = 3L,
        )
        assertEquals("r1", saved.revisionId)
        assertEquals(anchor, saved.utf16)

        val oldLocation = oldStructure.locate(anchor)!!
        val newLocation = newStructure.locate(anchor)!!
        assertEquals(anchor, oldIndexed(oldStructure, oldLocation.chapterIndex, oldLocation.charOffset))
        assertEquals(anchor, newIndexed(newStructure, newLocation.chapterIndex, newLocation.charOffset))
        assertEquals("子丑寅卯辰。", text.substring(anchor.toInt(), anchor.toInt() + "子丑寅卯辰。".length))
        assertEquals('子', text[newLocation.globalOffset.toInt()])
        assertEquals("old-2", oldLocation.chapterId)
        assertEquals("new-3", newLocation.chapterId)

        // A chapter-boundary anchor keeps its absolute position and still points at the same sentence.
        val boundary = text.indexOf("第二章").toLong()
        val oldBoundary = oldStructure.locate(boundary)!!
        val newBoundary = newStructure.locate(boundary)!!
        assertEquals(boundary, oldBoundary.globalOffset)
        assertEquals(boundary, newBoundary.globalOffset)
        assertEquals('第', text[oldBoundary.globalOffset.toInt()])
        assertEquals('第', text[newBoundary.globalOffset.toInt()])
        assertEquals("old-2", oldBoundary.chapterId)
        assertEquals("new-2", newBoundary.chapterId)
        assertTrue(PositionWritePolicy.acceptsRevision(saved.revisionId, "r1"))
        assertTrue(PositionWritePolicy.anchorFits(saved.utf16, beforeLength))
        assertTrue(PositionWritePolicy.acceptsSequence(2L, saved.writeSequence))

        val afterBytes = file.readBytes()
        assertArrayEquals(beforeBytes, afterBytes)
        assertArrayEquals(beforeFileDigest, TextContentFiles.sha256(afterBytes))
        assertEquals(beforeLength, text.length.toLong())
        TextContentFiles.open(file, "r1").use { snapshot ->
            assertEquals(beforeLength, snapshot.readableEnd)
            assertTrue(snapshot.sealed)
            val dest = CharArray("子丑寅卯辰。".length)
            kotlinx.coroutines.runBlocking { snapshot.readInto(anchor, dest, 0, dest.size) }
            assertEquals("子丑寅卯辰。", dest.concatToString())
        }
        assertArrayEquals(beforeFileDigest, TextContentFiles.sha256(file.readBytes()))
    }

    @Test
    fun positionPolicyRejectsOldRevisionAndLateWrites() {
        assertTrue(PositionWritePolicy.acceptsRevision("r1", "r1"))
        assertFalse(PositionWritePolicy.acceptsRevision("r0", "r1"))
        assertFalse(PositionWritePolicy.acceptsRevision("r1", null))
        assertTrue(PositionWritePolicy.acceptsSequence(null, 0L))
        assertTrue(PositionWritePolicy.acceptsSequence(0L, 1L))
        assertTrue(PositionWritePolicy.acceptsSequence(5L, 6L))
        assertFalse(PositionWritePolicy.acceptsSequence(5L, 5L))
        assertFalse(PositionWritePolicy.acceptsSequence(5L, 4L))
        assertFalse(PositionWritePolicy.acceptsSequence(5L, -1L))
        assertTrue(PositionWritePolicy.anchorFits(0L, 0L))
        assertTrue(PositionWritePolicy.anchorFits(10L, 10L))
        assertFalse(PositionWritePolicy.anchorFits(11L, 10L))
        assertFalse(PositionWritePolicy.anchorFits(-1L, 10L))
    }

    private fun oldIndexed(index: SourceAnchorIndex, chapterIndex: Int, charOffset: Long): Long =
        index.globalOffset(chapterIndex, charOffset)

    private fun newIndexed(index: SourceAnchorIndex, chapterIndex: Int, charOffset: Long): Long =
        index.globalOffset(chapterIndex, charOffset)
}
