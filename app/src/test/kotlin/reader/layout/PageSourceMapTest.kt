package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P02 JVM contract (`pageSourceIntervalsPartitionChapter`):
 * ownership intervals are separate from drawn ranges; adjacent pages share a half-open
 * boundary; the last page owns to chapter end; each readable chapter starts a new page;
 * hidden/zero-page nodes create no page but their source is explicitly assigned so a whole
 * book is partitioned exactly once (including hidden prefixes, trailing whitespace, title-only
 * chapters, cross-block pages and chapter ends).
 */
class PageSourceMapTest {
    private fun draws(start: Int, endExclusive: Int) = PageDrawRange(start, endExclusive)

    private fun chapter(
        id: String,
        start: Int,
        end: Int,
        pages: List<PageDrawRange>,
        hidden: List<HiddenNode> = emptyList(),
    ) = ChapterPageDraws(id, start, end, pages, hidden)

    @Test
    fun pageSourceIntervalsPartitionChapter() {
        val chapters = listOf(
            // Page starts fixed at 0, 10 and 23. Offset 20..22 (including the newline at 22) is
            // owned by page 1 ([10,23)), never by page 2; 0..8 drawn only.
            chapter(
                "ch-a", 0, 40,
                listOf(draws(0, 8), draws(10, 20), draws(23, 35)),
                listOf(HiddenNode(1, 20, 23)),
            ),
            // Hidden prefix 40..44 is owned by the chapter's first page ([40,60)) but not drawn;
            // trailing whitespace 55..60 is owned there too.
            chapter("ch-b", 40, 60, listOf(draws(45, 55)), listOf(HiddenNode(2, 40, 45))),
            // Entirely hidden chapter: zero pages; its source goes to the next readable page.
            chapter("ch-c", 60, 70, emptyList(), listOf(HiddenNode(3, 62, 68))),
            // Cross-block visible page content is represented by one draw range [72,85); hidden
            // prefix 70..71 belongs to it.
            chapter("ch-d", 70, 90, listOf(draws(72, 85)), listOf(HiddenNode(4, 70, 72))),
            // Trailing run of zero-page chapters before a title-only readable chapter: their
            // source is absorbed as hidden prefix of the title-only page.
            chapter("ch-e", 90, 100, emptyList()),
            chapter("ch-f", 100, 110, listOf(draws(100, 110))),
            // A readable cross-block chapter: two pages starting at 110 and 120.
            chapter("ch-g", 110, 130, listOf(draws(110, 118), draws(120, 130))),
            // Trailing zero-page chapter at book end: owned by the previous last page.
            chapter("ch-h", 130, 140, emptyList()),
        )

        val map = PageSourceIndex.build(chapters)
        val expectedOwned = listOf(
            0 to 10, 10 to 23, 23 to 40, 40 to 60, 60 to 90, 90 to 110, 110 to 120, 120 to 140,
        )
        val expectedDraw = listOf(
            0 to 8, 10 to 20, 23 to 35, 45 to 55, 72 to 85, 100 to 110, 110 to 118, 120 to 130,
        )
        assertEquals(expectedOwned.size, map.pageCount)
        assertEquals(0, map.bookStart)
        assertEquals(140, map.bookEnd)
        for (i in expectedOwned.indices) {
            val page = map.pages[i]
            assertEquals("page $i index", i, page.pageIndex)
            assertEquals("page $i owned start", expectedOwned[i].first, page.owned.start)
            assertEquals("page $i owned end", expectedOwned[i].second, page.owned.endExclusive)
            assertEquals("page $i draw start", expectedDraw[i].first, page.draw.start)
            assertEquals("page $i draw end", expectedDraw[i].second, page.draw.endExclusive)
            assertEquals(map.pages[i].owned, map.ownedSpan(i))
            assertEquals(map.pages[i].draw, map.drawSpan(i))
        }
        // Adjacent pages share the exact half-open boundary; first starts at book start, last
        // ends at book end; nothing unowned or overlapping remains.
        for (i in 0 until map.pageCount - 1) {
            assertEquals(
                "boundary between page $i and ${i + 1}",
                map.pages[i].owned.endExclusive,
                map.pages[i + 1].owned.start,
            )
            assertTrue(map.pages[i].owned.endExclusive > map.pages[i].owned.start)
        }
        assertEquals(0, map.pages.first().owned.start)
        assertEquals(140, map.pages.last().owned.endExclusive)
        assertTrue(map.unownedRanges.isEmpty())

        // The explicit regression: offset 22 (newline before the page-2 draw start 23) belongs to
        // page index 1, not page index 2.
        assertEquals(1, map.pageOfSourceOffset(22))
        assertEquals(2, map.pageOfSourceOffset(23))
        assertEquals(1, map.pageOfSourceOffset(10))
        assertEquals(0, map.pageOfSourceOffset(9))
        assertEquals(-1, map.pageOfSourceOffset(140))
        assertEquals(-1, map.pageOfSourceOffset(-1))

        // Exhaustive per-code-unit forward and reverse lookup: every source offset maps to
        // exactly one page, and every offset in a page's ownership maps back to that page.
        for (offset in 0 until 140) {
            val expectedPage = expectedOwned.indexOfFirst { offset >= it.first && offset < it.second }
            assertTrue("offset $offset must be owned", expectedPage >= 0)
            assertEquals("forward page at $offset", expectedPage, map.pageOfSourceOffset(offset))
            val page = map.pages[expectedPage]
            assertTrue("offset $offset in owned span of page $expectedPage", page.owned.start <= offset && offset < page.owned.endExclusive)
        }
        for (i in expectedOwned.indices) {
            for (offset in expectedOwned[i].first until expectedOwned[i].second) {
                assertEquals("reverse page of offset $offset", i, map.pageOfSourceOffset(offset))
            }
        }
        // Ownership differs from drawing at hidden prefixes, hidden gaps/newlines and trailing
        // whitespace: those offsets are owned by a page but are not drawn by any page.
        val notDrawn = listOf(
            8, 9, 20, 21, 22, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44,
            55, 56, 57, 58, 59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71,
            85, 86, 87, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99,
            118, 119, 130, 131, 132, 133, 134, 135, 136, 137, 138, 139,
        )
        for (offset in notDrawn) {
            assertTrue("offset $offset must still be owned", map.pageOfSourceOffset(offset) >= 0)
            assertEquals("offset $offset must not be drawn", -1, map.pageOfDrawOffset(offset))
        }
        for (i in expectedDraw.indices) {
            for (offset in expectedDraw[i].first until expectedDraw[i].second) {
                assertEquals("draw reverse at $offset", i, map.pageOfDrawOffset(offset))
            }
        }

        // Readable chapters start a fresh page (never share a page with the previous chapter),
        // and a title-only chapter owns a normal page.
        assertEquals(0, map.chapterFirstPage(0))
        assertEquals(3, map.chapterFirstPage(1))
        assertNull("zero-page chapter has no page", map.chapterFirstPage(2))
        assertEquals(4, map.chapterFirstPage(3))
        assertNull(map.chapterFirstPage(4))
        assertEquals(5, map.chapterFirstPage(5))
        assertEquals(6, map.chapterFirstPage(6))
        assertNull(map.chapterFirstPage(7))
        for (i in 1 until chapters.size) {
            val previousLast = map.pages.lastOrNull { it.chapterIndex == i - 1 }
            val currentFirst = map.pages.firstOrNull { it.chapterIndex == i }
            if (previousLast != null && currentFirst != null) {
                assertTrue(
                    "chapter $i must start a new page",
                    currentFirst.pageIndex > previousLast.pageIndex,
                )
            }
        }

        // Zero-page nodes are declared with their assigned page; none is left unowned.
        val zeroByKey = map.zeroPageNodes.associateBy { it.nodeKey }
        assertEquals(1, zeroByKey.getValue("node:1").assignedPageIndex)
        assertEquals(3, zeroByKey.getValue("node:2").assignedPageIndex)
        assertEquals(4, zeroByKey.getValue("chapter:ch-c").assignedPageIndex)
        assertEquals(4, zeroByKey.getValue("node:3").assignedPageIndex)
        assertEquals(4, zeroByKey.getValue("node:4").assignedPageIndex)
        assertEquals(5, zeroByKey.getValue("chapter:ch-e").assignedPageIndex)
        assertEquals(7, zeroByKey.getValue("chapter:ch-h").assignedPageIndex)
        for (node in map.zeroPageNodes) {
            assertTrue("zero-page node ${node.nodeKey} has page", node.assignedPageIndex >= 0)
            val assigned = map.pages[node.assignedPageIndex]
            assertTrue(
                "zero-page node ${node.nodeKey} lies in assigned page's ownership",
                node.sourceSpan.start >= assigned.owned.start &&
                    node.sourceSpan.endExclusive <= assigned.owned.endExclusive,
            )
            assertTrue(node.sourceSpan.start < node.sourceSpan.endExclusive)
        }
        // A hidden node in a readable chapter is zero-page itself: its bytes are not drawn, but
        // they do not become a separate page.
        assertFalse(map.pages.any { it.draw.start >= 20 && it.draw.endExclusive <= 23 })
        assertEquals(-1, map.pageOfDrawOffset(22))

        // A book with no readable page has no pages and declares all source unowned.
        run {
            val hiddenBook = PageSourceIndex.build(
                listOf(
                    chapter("h1", 0, 10, emptyList()),
                    chapter("h2", 10, 20, emptyList(), listOf(HiddenNode(9, 12, 16))),
                ),
            )
            assertEquals(0, hiddenBook.pageCount)
            assertEquals(listOf(0 to 20), hiddenBook.unownedRanges.map { it.start to it.endExclusive })
            assertEquals(-1, hiddenBook.pageOfSourceOffset(5))
            assertEquals(-1, hiddenBook.pageOfDrawOffset(5))
            assertTrue(hiddenBook.zeroPageNodes.isNotEmpty())
            assertTrue(hiddenBook.zeroPageNodes.all { it.assignedPageIndex == -1 })
            assertNull(hiddenBook.chapterFirstPage(0))
        }

        // Invalid page intervals (overlap, out-of-chapter, non-contiguous chapters) are rejected.
        run {
            var threw = false
            try {
                PageSourceIndex.build(
                    listOf(chapter("x", 0, 20, listOf(draws(0, 12), draws(10, 16)))),
                )
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("overlapping draw ranges must be rejected", threw)
            threw = false
            try {
                PageSourceIndex.build(listOf(chapter("x", 0, 20, listOf(draws(5, 25)))))
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("draw range outside chapter must be rejected", threw)
            threw = false
            try {
                PageSourceIndex.build(
                    listOf(chapter("x", 0, 10, listOf(draws(0, 10))), chapter("y", 11, 20, listOf(draws(11, 20)))),
                )
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("non-contiguous chapters must be rejected", threw)
        }

        println(
            "[P02] pages=${map.pageCount} owned=${map.pages.sumOf { it.owned.endExclusive - it.owned.start }} " +
                "zeroPageNodes=${map.zeroPageNodes.size} unowned=${map.unownedRanges.size}",
        )
    }
}
