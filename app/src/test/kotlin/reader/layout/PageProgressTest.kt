package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H02 JVM contract (`unknownIsDifferentFromZero`):
 * chapter page counts [3,0,5,?] must not place global page 4 into the zero-page chapter 1, and
 * chapter 3 page 2 (1-based) must still resolve to global page 5. Long prefix sums, completion
 * bits and binary reverse lookup are separate: known prefix + real chapter page index publish an
 * exact current page while a later unknown chapter/hole cannot be labelled exact; local results
 * after a hole remain local. Overflow and out-of-range are rejected, never wrapped.
 */
class PageProgressTest {
    @Test
    fun unknownIsDifferentFromZero() {
        // [3, 0, 5, ?] - an empty known chapter and a trailing unknown chapter.
        val index = PageProgressIndex(listOf(3L, 0L, 5L, null))
        assertEquals(0L, index.prefixBefore(0))
        assertEquals(3L, index.prefixBefore(1))
        assertEquals(3L, index.prefixBefore(2))
        assertEquals(8L, index.prefixBefore(3))
        assertNull("prefix after unknown chapter is unknown", index.prefixBefore(4))
        assertNull(index.totalPages)
        assertFalse(index.isComplete)
        assertTrue(index.isChapterKnown(1))
        assertEquals(0L, index.chapterCount(1))
        assertFalse(index.isChapterKnown(3))
        assertNull(index.chapterCount(3))

        // Known prefix + current chapter page index publish exact pages even with a later hole.
        assertEquals(1L, index.globalPageOf(0, 0))
        assertEquals(3L, index.globalPageOf(0, 2))
        assertEquals(4L, index.globalPageOf(2, 0))
        assertEquals("chapter 3 page 2 (1-based) is global page 5", 5L, index.globalPageOf(2, 1))
        assertEquals(8L, index.globalPageOf(2, 4))
        assertNull("zero-page chapter has no page", index.globalPageOf(1, 0))
        assertNull("unknown chapter cannot publish a global page", index.globalPageOf(3, 0))
        assertNull("out-of-range chapter page", index.globalPageOf(2, 5))
        assertNull(index.globalPageOf(0, -1))
        assertNull(index.globalPageOf(-1, 0))

        // Reverse lookup: global page 4 lands on chapter index 2 (the zero-page chapter 1 is
        // skipped), and global page 5 is chapter 3's second page (index 2, page 1).
        assertEquals(PageLocation(0, 0), index.locateGlobalPage(1))
        assertEquals(PageLocation(0, 2), index.locateGlobalPage(3))
        assertEquals("global page 4 skips the empty chapter", PageLocation(2, 0), index.locateGlobalPage(4))
        assertEquals("chapter 3 page 2 global page 5", PageLocation(2, 1), index.locateGlobalPage(5))
        assertEquals(PageLocation(2, 4), index.locateGlobalPage(8))
        assertNull(index.locateGlobalPage(0))
        assertNull(index.locateGlobalPage(-1))
        assertNull("global 9 is after the known prefix", index.locateGlobalPage(9))
        assertNull(index.locateGlobalPage(1_000_000))

        // Local result after a prefix hole is publishable as local-only, never as exact global.
        val local = index.localPageProgress(3, 1)
        // chapter 3 is unknown -> no local result; add a known chapter after the hole.
        assertNull(local)
        val withKnownAfterHole = PageProgressIndex(listOf(3L, 0L, 5L, null, 7L))
        val afterHole = withKnownAfterHole.localPageProgress(4, 1)!!
        assertEquals(4, afterHole.chapterIndex)
        assertEquals(1L, afterHole.pageInChapter)
        assertEquals(7L, afterHole.chapterPageCount)
        assertEquals(2L, afterHole.chapterPageNumber)
        assertEquals(2.0 / 7.0, afterHole.chapterPercent, 1e-12)
        assertNull("hole makes global page inexact", afterHole.globalPage)
        assertFalse(afterHole.globalExact)
        assertNull(afterHole.totalPages)
        assertNull(withKnownAfterHole.globalPageOf(4, 0))
        assertNull(withKnownAfterHole.locateGlobalPage(9))
        // The local chapter can still cache its own page list: localPageProgress repeatedly is stable.
        assertEquals(afterHole, withKnownAfterHole.localPageProgress(4, 1))
        assertNull("zero-page chapter has no local progress", withKnownAfterHole.localPageProgress(1, 0))
        assertNull(withKnownAfterHole.localPageProgress(3, 0))

        // Exact local page in a chapter before the hole also carries a locally exact global page
        // and an explicit "total unknown" field.
        val exactBeforeHole = withKnownAfterHole.localPageProgress(2, 1)!!
        assertEquals(5L, exactBeforeHole.globalPage)
        assertTrue(exactBeforeHole.globalExact)
        assertNull(exactBeforeHole.totalPages)
        assertEquals(5L, exactBeforeHole.chapterPageCount)

        // Unknown and known-zero are different: zero-page chapters are skipped both ways.
        val zeros = PageProgressIndex(listOf(0L, 3L, 0L, 0L))
        assertEquals(3L, zeros.totalPages)
        assertTrue(zeros.isComplete)
        assertTrue(zeros.isChapterKnown(0))
        assertEquals(0L, zeros.chapterCount(0))
        assertTrue(zeros.isChapterKnown(2))
        assertEquals(0L, zeros.chapterCount(2))
        assertEquals(PageLocation(1, 0), zeros.locateGlobalPage(1))
        assertEquals(PageLocation(1, 2), zeros.locateGlobalPage(3))
        assertNull(zeros.locateGlobalPage(4))
        assertNull(zeros.globalPageOf(0, 0))
        assertNull(zeros.globalPageOf(2, 0))

        // Dynamic counting: unknown -> known zero changes the prefix without shifting pages.
        val dynamic = PageProgressIndex(listOf(3L, null, 2L))
        assertNull(dynamic.totalPages)
        assertNull(dynamic.globalPageOf(2, 0))
        assertNull(dynamic.locateGlobalPage(4))
        dynamic.setChapterCount(1, 0L)
        assertEquals(5L, dynamic.totalPages)
        assertTrue(dynamic.isComplete)
        assertEquals(4L, dynamic.globalPageOf(2, 0))
        assertEquals(5L, dynamic.globalPageOf(2, 1))
        assertEquals(PageLocation(2, 0), dynamic.locateGlobalPage(4))
        assertEquals(PageLocation(2, 1), dynamic.locateGlobalPage(5))
        dynamic.setChapterCount(1, null)
        assertNull(dynamic.totalPages)
        assertFalse(dynamic.isComplete)
        assertNull(dynamic.globalPageOf(2, 0))
        assertEquals("local page survives an unknown earlier chapter", 2L, dynamic.localPageProgress(2, 1)!!.chapterPageCount)
        assertFalse(dynamic.localPageProgress(2, 1)!!.globalExact)

        // Truncation: first invalid chapter count stops prefix sums; local results before it stay.
        val tailUnknown = PageProgressIndex(listOf(2L, 3L, null, 4L))
        assertEquals(5L, tailUnknown.prefixBefore(2))
        assertNull(tailUnknown.prefixBefore(3))
        assertNull(tailUnknown.prefixBefore(4))
        assertNull(tailUnknown.totalPages)
        assertEquals(5L, tailUnknown.globalPageOf(1, 2))
        assertEquals(PageLocation(1, 2), tailUnknown.locateGlobalPage(5))
        assertNull(tailUnknown.locateGlobalPage(6))
        // Chapter 3 has a known local count even though chapter 2 is unknown: local-only result.
        val localTail = tailUnknown.localPageProgress(3, 0)!!
        assertEquals(4L, localTail.chapterPageCount)
        assertEquals(1L, localTail.chapterPageNumber)
        assertNull(localTail.globalPage)
        assertFalse(localTail.globalExact)
        assertNull(localTail.totalPages)

        // Long overflow: prefix sums never wrap; earlier exact pages remain usable.
        val huge = PageProgressIndex(listOf(Long.MAX_VALUE, 1L, 0L))
        assertEquals(0L, huge.prefixBefore(0))
        assertEquals(Long.MAX_VALUE, huge.prefixBefore(1))
        assertNull(huge.prefixBefore(2))
        assertNull(huge.totalPages)
        assertFalse(huge.isComplete)
        assertEquals(1L, huge.globalPageOf(0, 0))
        assertEquals(Long.MAX_VALUE, huge.globalPageOf(0, Long.MAX_VALUE - 1))
        assertNull(huge.globalPageOf(0, Long.MAX_VALUE))
        assertNull("overflowing chapter cannot publish exact global page", huge.globalPageOf(1, 0))
        assertEquals(PageLocation(0, Long.MAX_VALUE - 1), huge.locateGlobalPage(Long.MAX_VALUE))
        assertNull(huge.locateGlobalPage(0))
        // A later known chapter after overflow never becomes an exact global prefix.
        val recovered = PageProgressIndex(listOf(Long.MAX_VALUE, 1L, 2L))
        assertNull(recovered.globalPageOf(2, 0))
        assertEquals(2L, recovered.localPageProgress(2, 1)!!.chapterPageCount)

        // Empty book: complete with zero pages; every lookup is empty.
        val empty = PageProgressIndex(emptyList())
        assertTrue(empty.isComplete)
        assertEquals(0L, empty.totalPages)
        assertNull(empty.locateGlobalPage(1))
        assertEquals(0L, empty.prefixBefore(0))

        // Invalid counts are rejected.
        var threw = false
        try {
            PageProgressIndex(listOf(-1L))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("negative page count must be rejected", threw)
        threw = false
        try {
            zeros.setChapterCount(0, -2L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("negative dynamic count must be rejected", threw)

        println(
            "[H02] chapters=${index.chapterCount} total=${index.totalPages} " +
                "global4=${index.locateGlobalPage(4)} global5=${index.locateGlobalPage(5)} " +
                "localAfterHole=${afterHole.globalPage}/${afterHole.globalExact}",
        )
        println("[H02] criteria satisfied: unknown != zero, prefix holes, Long overflow, binary reverse lookup")
    }
}
