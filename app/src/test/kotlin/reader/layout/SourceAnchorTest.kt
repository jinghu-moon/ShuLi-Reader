package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceAnchorTest {

    private fun span(id: String, start: Long, end: Long) =
        ChapterSpan(id, SourceRange(start, end))

    @Test
    fun `source anchors survive rechaptering`() {
        // "甲\n乙\n丙" has 5 UTF-16 code units; 丙 is at 4 regardless of chapter boundaries.
        val before = SourceAnchorIndex(listOf(span("a", 0, 2), span("b", 2, 4), span("c", 4, 5)))
        val after = SourceAnchorIndex(listOf(span("merged", 0, 5)))
        val anchor = TextAnchor("book-1", textRevision = 7, utf16 = 4)
        assertEquals(4L, anchor.utf16)
        assertEquals("c", before.locate(4)!!.chapterId)
        assertEquals("merged", after.locate(4)!!.chapterId)
        assertEquals(4L, before.globalOffset(2, 0))
        assertEquals(4L, after.globalOffset(0, 4))
        assertEquals(4L, before.locate(4)!!.globalOffset)
        assertEquals(4L, after.locate(4)!!.globalOffset)
    }

    @Test
    fun `source ranges are left closed and right open`() {
        val range = SourceRange(2, 4)
        assertTrue(range.contains(2))
        assertTrue(range.contains(3))
        assertFalse(range.contains(4))
        assertFalse(range.contains(1))
        assertEquals(2L, range.length)
        assertTrue(SourceRange(4, 4).isEmpty)
        assertThrows(IllegalArgumentException::class.java) { SourceRange(3, 2) }
        assertThrows(IllegalArgumentException::class.java) { SourceRange(-1, 2) }
    }

    @Test
    fun `source anchors use long offsets and reject invalid input`() {
        val huge = SourceAnchorIndex(listOf(span("huge", 0, 3_000_000_000L)))
        assertEquals(2_999_999_999L, huge.globalOffset(0, 2_999_999_999L))
        assertEquals(2_999_999_999L, huge.locate(2_999_999_999L)!!.globalOffset)
        assertNull(huge.locate(3_000_000_000L))
        assertNull(SourceAnchorIndex(listOf(span("x", 0, 0))).locate(0))
        assertThrows(IllegalArgumentException::class.java) {
            TextAnchor("book", textRevision = 1, utf16 = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SourceAnchorIndex(listOf(span("a", 0, 2), span("b", 3, 5)))
        }
    }

    @Test
    fun `anchor affinity and edit shift keep a deterministic boundary`() {
        val before = TextAnchor("book", 1, utf16 = 4, affinity = AnchorAffinity.Before)
        val after = TextAnchor("book", 1, utf16 = 4, affinity = AnchorAffinity.After)
        assertEquals(4L, before.utf16)
        assertEquals(4L, after.utf16)
        assertEquals(6L, after.shiftedBy(2).utf16)
        assertEquals(0L, before.shiftedBy(-99).utf16)
        assertEquals("book", after.shiftedBy(5).bookId)
    }
}
