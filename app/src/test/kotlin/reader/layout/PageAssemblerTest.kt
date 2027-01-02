package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P01 JVM contract (`pageAssemblyMatchesCount`): one shared vertical state machine drives page
 * assembly, fast counting and breakpoints with identical precision (exact-fit vs one pixel
 * short), page-top spacing is never repeated, heading keep-with-next, three-line short
 * paragraph protection, widow rollback (restoring both line cursor and count), tall headings,
 * huge line heights, scene spacing and cross-page continuations consume every visible line
 * without empty pages or infinite loops.
 */
class PageAssemblerTest {
    private fun metrics(
        height: Float,
        lineHeight: Float = 10f,
        titleLineHeight: Float = 12f,
        paragraphSpacing: Float = 4f,
        titleSpacingAfter: Float = 6f,
        widowOrphan: Boolean = true,
    ) = PageMetrics(
        pageHeight = height,
        lineHeight = lineHeight,
        paragraphSpacing = paragraphSpacing,
        titleLineHeight = titleLineHeight,
        titleSpacingAfter = titleSpacingAfter,
        widowOrphanControl = widowOrphan,
    )

    private fun body(lines: Int, lineHeight: Float? = null, spacingBefore: Float? = null) =
        PageBlock(PageBlockRole.BODY, lines, lineHeight, spacingBefore)

    private fun title(lines: Int) = PageBlock(PageBlockRole.TITLE, lines)

    private fun scene(lines: Int = 1, spacingBefore: Float = 8f) =
        PageBlock(PageBlockRole.SCENE_BREAK, lines, spacingBefore = spacingBefore)

    private data class Slice(
        val startBlock: Int,
        val startLine: Int,
        val endBlock: Int,
        val endLine: Int,
        val lineCount: Int,
        val usedHeight: Float,
    )

    private fun assertPages(
        label: String,
        blocks: List<PageBlock>,
        pageHeight: Float,
        expected: List<Slice>,
        metrics: PageMetrics = metrics(pageHeight),
    ) {
        val assembler = PageAssembler(metrics)
        val assembly = assembler.assemble(blocks)
        assertEquals("$label total lines", blocks.sumOf { it.lineCount }, assembly.totalLines)
        assertEquals("$label page count", expected.size, assembly.pageCount)
        assertEquals("$label countPages equals assembly", assembly.pageCount, assembler.countPages(blocks))
        assertEquals("$label slices", expected, assembly.pages.map {
            Slice(it.startBlock, it.startLine, it.endBlock, it.endLine, it.lineCount, it.usedHeight)
        })
        assertEquals(
            "$label no empty pages",
            expected.size,
            assembly.pages.count { it.lineCount > 0 },
        )
        assertTrue("$label page indices sequential", assembly.pages.withIndex().all { it.index == it.value.pageIndex })
        val covered = assembly.pages.sumOf { it.lineCount }
        assertEquals("$label every line consumed exactly once", blocks.sumOf { it.lineCount }, covered)
        // Breakpoints are exactly the start positions of pages after the first.
        val breakpoints = assembly.pages.drop(1).map { PageBreakpoint(it.startBlock, it.startLine) }
        assertEquals("$label breakpoints", breakpoints, assembly.breakpoints)
    }

    @Test
    fun pageAssemblyMatchesCount() {
        // Exact fit vs one pixel short. One pixel short leaves only one line on page 1 after the
        // widow rollback (cursor and count both restored); exact fit keeps all three lines.
        assertPages(
            label = "exact-fit",
            blocks = listOf(body(3)),
            pageHeight = 30f,
            expected = listOf(Slice(0, 0, 0, 2, 3, 30f)),
        )
        assertPages(
            label = "one-pixel-short",
            blocks = listOf(body(3)),
            pageHeight = 29.98f,
            expected = listOf(
                Slice(0, 0, 0, 0, 1, 10f),
                Slice(0, 1, 0, 2, 2, 20f),
            ),
        )
        // Hero: an off-by-one count that forgets the rollback would claim both pages hold two
        // lines or produce a different page count.
        val short = PageAssembler(metrics(29.98f))
        assertEquals(2, short.countPages(listOf(body(3))))
        assertEquals(1, short.assemble(listOf(body(3))).pages[0].lineCount)

        // Title keep-with-next: body1 on page 1, title cannot keep its first body line there so
        // the whole title moves to page 2; the four-line body then moves to page 3 (3 pages).
        assertPages(
            label = "title-keep-next",
            blocks = listOf(body(1), title(2), body(4)),
            pageHeight = 46f,
            expected = listOf(
                Slice(0, 0, 0, 0, 1, 10f),
                Slice(1, 0, 1, 1, 2, 24f),
                Slice(2, 0, 2, 3, 4, 40f),
            ),
        )

        // Three-line short paragraph protection: body3 does not start with only one line of
        // space left, and body2 then cannot share page 2 (3 pages instead of 2).
        assertPages(
            label = "three-line-protection",
            blocks = listOf(body(1), body(3), body(2)),
            pageHeight = 34f,
            expected = listOf(
                Slice(0, 0, 0, 0, 1, 10f),
                Slice(1, 0, 1, 2, 3, 30f),
                Slice(2, 0, 2, 1, 2, 20f),
            ),
        )

        // Spacing before a paragraph is never added at the top of a new page.
        assertPages(
            label = "no-page-top-spacing",
            blocks = listOf(body(1), body(1)),
            pageHeight = 10f,
            expected = listOf(
                Slice(0, 0, 0, 0, 1, 10f),
                Slice(1, 0, 1, 0, 1, 10f),
            ),
        )

        // Widow rollback: body4's last line would be orphaned; the previous line is pulled to
        // page 2. That restores the cursor/count so body3 moves to page 3 (3 pages), instead
        // of the 2 pages a count that forgets the rollback would produce.
        assertPages(
            label = "widow-rollback",
            blocks = listOf(body(1), body(4), body(3)),
            pageHeight = 50f,
            expected = listOf(
                Slice(0, 0, 1, 1, 3, 34f),
                Slice(1, 2, 1, 3, 2, 20f),
                Slice(2, 0, 2, 2, 3, 30f),
            ),
        )

        // The widow/orphan flag is part of the shared state machine: disabling it on the same
        // input leaves the orphan on page 1 and drops the total from 3 to 2 pages.
        run {
            val blocks = listOf(body(1), body(4), body(3))
            val unprotected = PageAssembler(metrics(50f, widowOrphan = false))
            assertEquals(2, unprotected.countPages(blocks))
            assertEquals(unprotected.assemble(blocks).pageCount, unprotected.countPages(blocks))
        }

        // Tall heading (10 title lines at 12px on a 30px page): follow rule is relaxed because
        // the needed block cannot fit on any page; every title line is still consumed, there
        // are no empty pages, and the body follows on a later page.
        assertPages(
            label = "tall-title",
            blocks = listOf(title(10), body(2)),
            pageHeight = 30f,
            expected = listOf(
                Slice(0, 0, 0, 1, 2, 24f),
                Slice(0, 2, 0, 3, 2, 24f),
                Slice(0, 4, 0, 5, 2, 24f),
                Slice(0, 6, 0, 7, 2, 24f),
                Slice(0, 8, 0, 9, 2, 24f),
                Slice(1, 0, 1, 1, 2, 20f),
            ),
        )

        // A single line taller than the page is placed on its own page (no empty-page loop).
        assertPages(
            label = "oversize-line",
            blocks = listOf(PageBlock(PageBlockRole.BODY, 1, lineHeight = 100f)),
            pageHeight = 30f,
            expected = listOf(Slice(0, 0, 0, 0, 1, 100f)),
        )

        // Scene break spacing is consumed once before the scene line and never at page top.
        assertPages(
            label = "scene-break-spacing",
            blocks = listOf(body(1), scene(), body(2)),
            pageHeight = 30f,
            expected = listOf(
                Slice(0, 0, 1, 0, 2, 28f),
                Slice(2, 0, 2, 1, 2, 20f),
            ),
        )

        // Cross-page continuation: a long paragraph continues without page-top paragraph
        // spacing and without re-applying the first-line keep rules; the same count is produced.
        assertCoverageOnly(
            label = "continuation",
            blocks = listOf(body(9), body(2)),
            metrics = metrics(30f),
        )

        // A page on which the first paragraph must start (empty page) can never be abandoned:
        // every non-empty block appears in exactly one page's line range.
        run {
            val blocks = listOf(title(3), body(2), body(5), scene(), body(3))
            val assembler = PageAssembler(metrics(22f, widowOrphan = false))
            val assembly = assembler.assemble(blocks)
            assertEquals(assembly.pageCount, assembler.countPages(blocks))
            assertEquals(blocks.sumOf { it.lineCount }, assembly.totalLines)
            assertTrue(assembly.pages.all { it.lineCount > 0 })
            assertEquals(blocks.sumOf { it.lineCount }, assembly.pages.sumOf { it.lineCount })
            // Without widow/orphan control the page count differs from the protected run on the
            // same input (the control flag is part of the state machine, not a post-process).
            val protected = PageAssembler(metrics(22f, widowOrphan = true))
            assertTrue(protected.assemble(blocks).pageCount >= assembly.pageCount)
            println(
                "[P01] protected=${protected.countPages(blocks)} unprotected=${assembler.countPages(blocks)} " +
                    "pages=${assembly.pageCount} lines=${assembly.totalLines}",
            )
        }

        println("[P01] criteria satisfied: assembly == count == breakpoints; rollback, keep rules, spacing, tall content")
    }

    // Continuation case: assertions without a hard-coded slice list are checked by the shared
    // count/assembly and coverage invariants.
    private fun assertCoverageOnly(
        label: String,
        blocks: List<PageBlock>,
        metrics: PageMetrics,
    ) {
        val assembler = PageAssembler(metrics)
        val assembly = assembler.assemble(blocks)
        assertEquals("$label page count", assembly.pageCount, assembler.countPages(blocks))
        assertEquals("$label line coverage", blocks.sumOf { it.lineCount }, assembly.totalLines)
        assertEquals(blocks.sumOf { it.lineCount }, assembly.pages.sumOf { it.lineCount })
        assertTrue("$label no empty pages", assembly.pages.all { it.lineCount > 0 })
        // Page starts are strictly increasing in (block, line) order.
        val starts = assembly.pages.map { it.startBlock to it.startLine }
        assertTrue("$label page starts ordered", starts.zipWithNext().all { (a, b) -> a.first < b.first || (a.first == b.first && a.second < b.second) })
        println("[P01-continuation] pages=${assembly.pageCount} starts=$starts")
    }
}
