package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H01 JVM contract (`pageInfoSeparatesResumeAndProgress`, 06 §1/§3, 01 §6.1, N05/N06):
 *
 * One immutable [BookPageInfo] must keep four independently derived things apart:
 *  - the resume anchor: source revision + structure + absolute UTF-16 offset + affinity (+ an
 *    optional captured first-line hint). Changing typography/layout never rewrites it from the
 *    new screen's tail;
 *  - the screen-tail percentage: a numerator and denominator from the SAME text revision,
 *    following the single-page-first-screen 0% / sealed last-page 100% / explicit-finish rules;
 *  - the current chapter's page number and page count (current layout only);
 *  - the global page and total pages (exact only when the prefix/chapter counts justify it).
 * Importing and unknown totals never show 100%. Scroll mode pitches a "reference page" only for
 * a valid viewport and otherwise falls back to the percentage.
 */
class PageInfoTest {
    private val version = PageVersion(
        bookId = "book-1",
        textRevision = "rev-1",
        structureRevision = "struct-1",
        layoutKey = "layout-a",
    )

    private fun anchor(
        utf16: Long = 120L,
        firstLine: ScreenLineReference? = ScreenLineReference(lineInPage = 1, offsetInLine = 4),
        structure: String = "struct-1",
        revision: String = "rev-1",
        affinity: AnchorAffinity = AnchorAffinity.After,
    ): PageResumeAnchor = PageResumeAnchor(
        bookId = "book-1",
        textRevision = revision,
        structureRevision = structure,
        utf16 = utf16,
        affinity = affinity,
        firstLine = firstLine,
    )

    private fun point(utf16: Long, revision: String = "rev-1"): PageSourcePoint =
        PageSourcePoint(textRevision = revision, utf16 = utf16)

    private fun request(
        version: PageVersion = this.version,
        mode: PageReadingMode = PageReadingMode.PAGED,
        layoutValid: Boolean = true,
        sealed: Boolean = true,
        total: Long? = 1000L,
        tail: Long? = 500L,
        totalRevision: String = "rev-1",
        tailRevision: String = "rev-1",
        firstScreen: Boolean = false,
        lastScreen: Boolean = false,
        finished: Boolean = false,
        anchor: PageResumeAnchor = anchor(),
        chapterIndex: Int? = 0,
        pageInChapter: Long? = 0L,
        chapterPageCount: Long? = 10L,
        pageIndex: PageProgressIndex? = null,
        scrollReferencePage: Long? = null,
        scrollReferenceTotalPages: Long? = null,
    ): BookPageInfoRequest = BookPageInfoRequest(
        version = version,
        mode = mode,
        resumeAnchor = anchor,
        layoutValid = layoutValid,
        sealed = sealed,
        totalLength = total?.let { point(it, totalRevision) },
        tail = tail?.let { point(it, tailRevision) },
        firstScreenOfBook = firstScreen,
        lastScreenOfBook = lastScreen,
        explicitlyFinished = finished,
        chapterIndex = chapterIndex,
        pageInChapter = pageInChapter,
        chapterPageCount = chapterPageCount,
        pageIndex = pageIndex,
        scrollReferencePage = scrollReferencePage,
        scrollReferenceTotalPages = scrollReferenceTotalPages,
    )

    /**
     * The TDD target. Before the fix the anchor followed the screen tail and unknown totals
     * reported 100%; after it the four fields below stay separate across a relayout.
     */
    @Test
    fun pageInfoSeparatesResumeAndProgress() {
        val before = BookPageInfoFactory.create(
            request(
                version = version,
                total = 1000L,
                tail = 300L,
                anchor = anchor(120L),
                chapterIndex = 0,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(5L, 0L, 5L, 5L)),
            ),
        )
        // Anchor: original sentence at 120. Tail: screen bottom at 300. They are different facts.
        assertEquals(120L, before.resumeAnchor.utf16)
        assertEquals(300L, before.tailProgress.numerator)
        assertEquals(1000L, before.tailProgress.denominator)
        assertEquals("rev-1", before.tailProgress.textRevision)
        assertEquals("rev-1", before.version.textRevision)
        assertEquals("struct-1", before.resumeAnchor.structureRevision)
        assertEquals(AnchorAffinity.After, before.resumeAnchor.affinity)
        assertEquals(ScreenLineReference(1, 4), before.resumeAnchor.firstLine)
        assertEquals(PageConfidence.EXACT, before.resumeConfidence)
        // Chapter scope: page 2 of 5 in this layout.
        assertEquals(2L, before.chapterProgress?.pageNumber)
        assertEquals(5L, before.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, before.chapterConfidence)
        // Global scope: page 2 of 15 in the complete index.
        assertEquals(2L, before.globalProgress.page)
        assertEquals(15L, before.globalProgress.totalPages)
        assertEquals(PageConfidence.EXACT, before.globalProgress.confidence)
        assertEquals(PageConfidence.EXACT, before.globalProgress.totalConfidence)
        assertFalse(before.globalProgress.isReference)
        assertEquals(ProgressDisplay.GLOBAL_RANGE, before.display)
        assertEquals(0.3, before.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(0.4, before.chapterProgress?.fraction ?: Double.NaN, 1e-12)
        assertEquals(40.0, before.chapterProgress?.percent ?: Double.NaN, 1e-12)

        // The reader adjusts the font size: a new layout re-paginates chapter 0 from 5 to 8 pages
        // and the new screen tail is at 220. The caller keeps the captured sentence anchor (120).
        val relayoutVersion = version.copy(layoutKey = "layout-b")
        val after = BookPageInfoFactory.create(
            request(
                version = relayoutVersion,
                total = 1000L,
                tail = 220L,
                anchor = anchor(120L),
                chapterIndex = 0,
                pageInChapter = 1L,
                chapterPageCount = 8L,
                pageIndex = PageProgressIndex(listOf(8L, 0L, 8L, 8L)),
            ),
        )
        assertEquals("layout-b", after.version.layoutKey)
        // The resume anchor is identical (including its captured first-line hint); it did not
        // follow the new screen's tail or page.
        assertEquals(before.resumeAnchor, after.resumeAnchor)
        assertEquals(120L, after.resumeAnchor.utf16)
        assertEquals(ScreenLineReference(1, 4), after.resumeAnchor.firstLine)
        assertNotEquals(after.tailProgress.numerator, after.resumeAnchor.utf16)
        assertEquals(PageConfidence.EXACT, after.resumeConfidence)
        assertEquals("rev-1", after.resumeAnchor.textRevision)
        // The screen-tail percentage changes independently with the new layout.
        assertEquals(220L, after.tailProgress.numerator)
        assertEquals(1000L, after.tailProgress.denominator)
        assertEquals("rev-1", after.tailProgress.textRevision)
        assertEquals(0.22, after.tailProgress.fraction ?: Double.NaN, 1e-12)
        assertEquals(PageConfidence.EXACT, after.tailProgress.confidence)
        // Chapter and global page scopes come from the new layout too.
        assertEquals(2L, after.chapterProgress?.pageNumber)
        assertEquals(8L, after.chapterProgress?.pageCount)
        assertEquals(2L, after.globalProgress.page)
        assertEquals(24L, after.globalProgress.totalPages)
        assertEquals(ProgressDisplay.GLOBAL_RANGE, after.display)
        println("[H01] before anchor=${before.resumeAnchor.utf16} tail=${before.tailProgress.numerator} " +
            "chapter=${before.chapterProgress?.pageNumber}/${before.chapterProgress?.pageCount} " +
            "global=${before.globalProgress.page}/${before.globalProgress.totalPages}; " +
            "after anchor=${after.resumeAnchor.utf16} tail=${after.tailProgress.numerator} " +
            "chapter=${after.chapterProgress?.pageNumber}/${after.chapterProgress?.pageCount} " +
            "global=${after.globalProgress.page}/${after.globalProgress.totalPages}")
    }

    @Test
    fun singlePageFirstOpenIsZeroUntilExplicitFinish() {
        val firstOpen = request(
            total = 100L,
            tail = 100L,
            firstScreen = true,
            lastScreen = true,
            finished = false,
            anchor = anchor(10L, firstLine = null),
            chapterIndex = 0,
            pageInChapter = 0L,
            chapterPageCount = 1L,
            pageIndex = PageProgressIndex(listOf(1L)),
        )
        val info = BookPageInfoFactory.create(firstOpen)
        assertEquals(0.0, info.tailProgress.fraction ?: Double.NaN, 0.0)
        assertFalse("single page first open must not show 100%", info.tailProgress.isHundredPercent)
        assertEquals(ProgressDisplay.GLOBAL_RANGE, info.display)
        assertFalse(info.isFinished)
        assertTrue(info.tailProgress.sealed)
        assertEquals(0.0, info.percent ?: Double.NaN, 0.0)
        assertEquals(0L, info.tailProgress.numerator)
        assertEquals(100L, info.tailProgress.denominator)
        assertEquals("rev-1", info.tailProgress.textRevision)
        assertEquals(PageConfidence.EXACT, info.tailProgress.confidence)
        // Page scopes are still true: the book has one page in this layout.
        assertEquals(1L, info.chapterProgress?.pageNumber)
        assertEquals(1L, info.chapterProgress?.pageCount)
        assertEquals(1L, info.globalProgress.page)
        assertEquals(1L, info.globalProgress.totalPages)
        assertEquals(10L, info.resumeAnchor.utf16)

        // N06: an explicit finish event marks the book finished but never rewrites the ratio.
        // The single page stays at 0% even after "read to end" (progress still < 1).
        val finished = BookPageInfoFactory.create(firstOpen.copy(explicitlyFinished = true))
        assertTrue(finished.isFinished)
        assertEquals(0.0, finished.tailProgress.fraction ?: Double.NaN, 0.0)
        assertFalse(finished.tailProgress.isHundredPercent)
        assertEquals(0L, finished.tailProgress.numerator)
        assertEquals(100L, finished.tailProgress.denominator)
        assertEquals("rev-1", finished.tailProgress.textRevision)
        assertEquals(10L, finished.resumeAnchor.utf16)
    }

    @Test
    fun lastPagePercentAndExplicitFinishAreSeparate() {
        // Sealed last page: the percentage may reach 100%, but finishing is still a separate event.
        val lastPage = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 1000L,
                firstScreen = false,
                lastScreen = true,
                finished = false,
                anchor = anchor(880L, firstLine = null),
                chapterIndex = 0,
                pageInChapter = 4L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(5L)),
            ),
        )
        assertEquals(1.0, lastPage.tailProgress.fraction ?: Double.NaN, 0.0)
        assertTrue(lastPage.tailProgress.isHundredPercent)
        assertEquals(1000L, lastPage.tailProgress.numerator)
        assertEquals(1000L, lastPage.tailProgress.denominator)
        assertEquals("rev-1", lastPage.tailProgress.textRevision)
        assertEquals(PageConfidence.EXACT, lastPage.tailProgress.confidence)
        assertFalse("reaching the last page is not the explicit finish event", lastPage.isFinished)
        assertEquals(880L, lastPage.resumeAnchor.utf16)
        assertEquals(ProgressDisplay.GLOBAL_RANGE, lastPage.display)

        // A sealed tail that already equals the total is the sealed end even without a flag.
        val sealedEnd = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 1000L,
                lastScreen = false,
                finished = false,
                anchor = anchor(900L, firstLine = null),
                chapterIndex = 0,
                pageInChapter = 3L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(5L)),
            ),
        )
        assertEquals(1.0, sealedEnd.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(1000L, sealedEnd.tailProgress.numerator)
        assertFalse(sealedEnd.isFinished)

        // An explicit finish flag never rewrites the screen-tail percentage.
        val flagged = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 400L,
                lastScreen = false,
                finished = true,
                anchor = anchor(350L, firstLine = null),
                chapterIndex = 0,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(5L)),
            ),
        )
        assertTrue(flagged.isFinished)
        assertEquals(0.4, flagged.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(400L, flagged.tailProgress.numerator)
        assertFalse(flagged.tailProgress.isHundredPercent)
    }

    @Test
    fun emptyBookHasNoPagesAndNoClaimedCompletion() {
        val emptyRequest = request(
            total = 0L,
            tail = null,
            sealed = true,
            finished = false,
            anchor = anchor(0L, firstLine = null),
            chapterIndex = null,
            pageInChapter = null,
            chapterPageCount = null,
            pageIndex = PageProgressIndex(emptyList()),
        )
        val empty = BookPageInfoFactory.create(emptyRequest)
        assertEquals(ProgressDisplay.EMPTY_BOOK, empty.display)
        assertTrue(empty.isSealed)
        assertTrue(empty.layoutValid)
        assertFalse(empty.isFinished)
        assertEquals(0L, empty.tailProgress.numerator)
        assertEquals(0L, empty.tailProgress.denominator)
        assertEquals(0.0, empty.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals("rev-1", empty.tailProgress.textRevision)
        assertEquals(PageConfidence.EXACT, empty.tailProgress.confidence)
        assertFalse(empty.tailProgress.isHundredPercent)
        assertNull(empty.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, empty.chapterConfidence)
        assertNull(empty.globalProgress.page)
        assertEquals(0L, empty.globalProgress.totalPages)
        assertEquals(PageConfidence.UNKNOWN, empty.globalProgress.confidence)
        assertEquals(PageConfidence.EXACT, empty.globalProgress.totalConfidence)
        assertFalse(empty.globalProgress.isReference)
        assertEquals(0L, empty.resumeAnchor.utf16)

        // Even an explicit finish flag on an empty book stays separate from the 0% reading ratio.
        val flagged = BookPageInfoFactory.create(emptyRequest.copy(explicitlyFinished = true))
        assertTrue(flagged.isFinished)
        assertEquals(0.0, flagged.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(ProgressDisplay.EMPTY_BOOK, flagged.display)
        assertEquals(0L, flagged.globalProgress.totalPages)
    }

    @Test
    fun importingNeverDisplaysHundredPercent() {
        val indexed = PageProgressIndex(listOf(3L, null, null))
        val common = request(
            sealed = false,
            anchor = anchor(120L),
            chapterIndex = 0,
            pageInChapter = 0L,
            chapterPageCount = 3L,
            pageIndex = indexed,
        )

        // (a) Total length still unknown: no ratio at all, never 100%.
        val unknownTotal = BookPageInfoFactory.create(common.copy(totalLength = null, tail = point(80L)))
        assertNull(unknownTotal.tailProgress.fraction)
        assertFalse(unknownTotal.tailProgress.isHundredPercent)
        assertEquals(ProgressDisplay.IMPORTING, unknownTotal.display)
        assertFalse(unknownTotal.isSealed)
        assertNull(unknownTotal.tailProgress.numerator)
        assertNull(unknownTotal.tailProgress.denominator)
        assertNull(unknownTotal.tailProgress.textRevision)
        assertEquals(PageConfidence.IMPORTING, unknownTotal.tailProgress.confidence)
        assertNull(unknownTotal.globalProgress.page)
        assertEquals(PageConfidence.IMPORTING, unknownTotal.globalProgress.confidence)
        assertNull(unknownTotal.globalProgress.totalPages)
        assertEquals(PageConfidence.IMPORTING, unknownTotal.globalProgress.totalConfidence)
        assertFalse(unknownTotal.globalProgress.isReference)
        // The already paginated current chapter is still exact within its own scope.
        assertEquals(1L, unknownTotal.chapterProgress?.pageNumber)
        assertEquals(3L, unknownTotal.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, unknownTotal.chapterConfidence)
        assertEquals(120L, unknownTotal.resumeAnchor.utf16)
        assertEquals(PageConfidence.EXACT, unknownTotal.resumeConfidence)

        // (b) Indexed length known, tail reaches the indexed end, not sealed: cannot claim 100%.
        val atIndexedEnd = BookPageInfoFactory.create(common.copy(totalLength = point(80L), tail = point(80L)))
        assertEquals(ProgressDisplay.IMPORTING, atIndexedEnd.display)
        assertNull(atIndexedEnd.tailProgress.fraction)
        assertNull(atIndexedEnd.tailProgress.numerator)
        assertNull(atIndexedEnd.tailProgress.denominator)
        assertNull(atIndexedEnd.tailProgress.textRevision)
        assertEquals(PageConfidence.IMPORTING, atIndexedEnd.tailProgress.confidence)
        assertFalse(atIndexedEnd.tailProgress.isHundredPercent)
        assertNull(atIndexedEnd.percent)
        assertNull(atIndexedEnd.globalProgress.page)
        assertNull(atIndexedEnd.totalPages)

        // (c) Partial percentage is local to the indexed prefix and stays below 100%.
        val partial = BookPageInfoFactory.create(common.copy(totalLength = point(80L), tail = point(40L)))
        assertEquals(ProgressDisplay.IMPORTING, partial.display)
        assertEquals(40L, partial.tailProgress.numerator)
        assertEquals(80L, partial.tailProgress.denominator)
        assertEquals("rev-1", partial.tailProgress.textRevision)
        assertEquals(0.5, partial.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(PageConfidence.LOCAL, partial.tailProgress.confidence)
        assertEquals(ProgressDisplay.IMPORTING, partial.display)
        assertFalse(partial.tailProgress.isHundredPercent)
        assertEquals(PageConfidence.EXACT, partial.chapterConfidence)
        assertEquals(PageConfidence.IMPORTING, partial.globalProgress.confidence)
        assertNull(partial.globalProgress.page)

        // (d) A single page first opened while importing is 0% of the indexed prefix, never 100%.
        val singleImporting = BookPageInfoFactory.create(
            common.copy(
                totalLength = point(80L),
                tail = point(80L),
                firstScreenOfBook = true,
                lastScreenOfBook = true,
            ),
        )
        assertEquals(ProgressDisplay.IMPORTING, singleImporting.display)
        assertEquals(0.0, singleImporting.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(0L, singleImporting.tailProgress.numerator)
        assertEquals(80L, singleImporting.tailProgress.denominator)
        assertEquals("rev-1", singleImporting.tailProgress.textRevision)
        assertEquals(PageConfidence.LOCAL, singleImporting.tailProgress.confidence)
        assertFalse(singleImporting.tailProgress.isHundredPercent)
        assertFalse(singleImporting.isFinished)
    }

    @Test
    fun continuousPreviewKeepsAnchorAndPercentIndependent() {
        // One burst of N07-style previews: same text revision/structure and the same confirmed
        // sentence anchor, but each preview has a new layout key and a different screen tail.
        val captured = anchor(120L, firstLine = ScreenLineReference(lineInPage = 1, offsetInLine = 4))
        val layoutKeys = listOf("layout-a", "layout-b", "layout-c")
        val tails = listOf(300L, 350L, 400L)
        val infos = tails.mapIndexed { i, tail ->
            BookPageInfoFactory.create(
                request(
                    version = PageVersion("book-1", "rev-1", "struct-1", layoutKeys[i]),
                    sealed = true,
                    total = 1000L,
                    tail = tail,
                    anchor = captured,
                    chapterIndex = null,
                    pageInChapter = null,
                    chapterPageCount = null,
                    pageIndex = null,
                ),
            )
        }
        infos.forEachIndexed { i, info ->
            assertEquals("preview must keep the locked resume anchor", captured, info.resumeAnchor)
            assertEquals(120L, info.resumeAnchor.utf16)
            assertEquals(ScreenLineReference(1, 4), info.resumeAnchor.firstLine)
            assertEquals(PageConfidence.EXACT, info.resumeConfidence)
            assertEquals("rev-1", info.version.textRevision)
            assertEquals("struct-1", info.version.structureRevision)
            assertEquals(layoutKeys[i], info.version.layoutKey)
            assertEquals("only percentage is reliable without page counts", ProgressDisplay.PERCENT_ONLY, info.display)
            // The percentage is an independent, same-version reference for the previewed screen.
            assertEquals(tails[i], info.tailProgress.numerator)
            assertEquals(1000L, info.tailProgress.denominator)
            assertEquals("rev-1", info.tailProgress.textRevision)
            assertEquals(tails[i] / 1000.0, info.tailProgress.fraction ?: Double.NaN, 0.0)
            assertEquals(PageConfidence.EXACT, info.tailProgress.confidence)
            assertFalse(info.tailProgress.isHundredPercent)
            assertTrue(info.resumeAnchor.utf16 < info.tailProgress.numerator!!)
            assertNull(info.chapterProgress)
            assertNull(info.globalProgress.page)
            assertFalse(info.globalProgress.isReference)
        }
        assertNotEquals(infos[0].tailProgress.fraction, infos[1].tailProgress.fraction)
        assertNotEquals(infos[1].tailProgress.fraction, infos[2].tailProgress.fraction)
    }

    @Test
    fun unknownTotalNeverDisplaysHundredPercent() {
        // Sealed, tail at the last screen, but the total length is unknown: no 100% claim.
        val noLength = BookPageInfoFactory.create(
            request(
                total = null,
                tail = 500L,
                lastScreen = true,
                anchor = anchor(450L),
                chapterIndex = 0,
                pageInChapter = 2L,
                chapterPageCount = 5L,
                pageIndex = null,
            ),
        )
        assertNull(noLength.tailProgress.fraction)
        assertFalse(noLength.tailProgress.isHundredPercent)
        assertEquals(ProgressDisplay.CHAPTER_ONLY, noLength.display)
        assertTrue(noLength.isSealed)
        assertNull(noLength.percent)
        assertNull(noLength.tailProgress.numerator)
        assertNull(noLength.tailProgress.denominator)
        assertNull(noLength.tailProgress.textRevision)
        assertEquals(PageConfidence.UNKNOWN, noLength.tailProgress.confidence)
        assertNull(noLength.globalProgress.page)
        assertNull(noLength.globalProgress.totalPages)
        assertEquals(PageConfidence.UNKNOWN, noLength.globalProgress.confidence)
        assertEquals(PageConfidence.UNKNOWN, noLength.globalProgress.totalConfidence)
        // Chapter scope is still exact and the resume anchor is untouched.
        assertEquals(3L, noLength.chapterProgress?.pageNumber)
        assertEquals(5L, noLength.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, noLength.chapterConfidence)
        assertEquals(450L, noLength.resumeAnchor.utf16)

        // Sealed with a known length but no valid screen tail (e.g. no viewport yet): unknown, not 100%.
        val noTail = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = null,
                lastScreen = true,
                anchor = anchor(450L),
                chapterIndex = 0,
                pageInChapter = 2L,
                chapterPageCount = 5L,
                pageIndex = null,
            ),
        )
        assertNull(noTail.tailProgress.fraction)
        assertNull(noTail.tailProgress.numerator)
        assertNull(noTail.tailProgress.denominator)
        assertFalse(noTail.tailProgress.isHundredPercent)
        assertEquals(PageConfidence.UNKNOWN, noTail.tailProgress.confidence)
        assertEquals(ProgressDisplay.CHAPTER_ONLY, noTail.display)
    }

    @Test
    fun knownPrefixSeparatesExactPageFromUnknownTotal() {
        // Chapter pages [3, 0, 5, ?]: current page (chapter 2, page 2 of 5) is global page 5, but
        // the total cannot be known while the fourth chapter count is a hole.
        val withHole = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
            ),
        )
        assertEquals(ProgressDisplay.GLOBAL_PAGE, withHole.display)
        assertEquals(5L, withHole.globalProgress.page)
        assertEquals(PageConfidence.EXACT, withHole.globalProgress.confidence)
        assertNull(withHole.globalProgress.totalPages)
        assertEquals(PageConfidence.UNKNOWN, withHole.globalProgress.totalConfidence)
        assertFalse(withHole.globalProgress.isReference)
        assertEquals(2L, withHole.chapterProgress?.pageNumber)
        assertEquals(5L, withHole.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, withHole.chapterConfidence)
        assertEquals(0.4, withHole.chapterProgress?.fraction ?: Double.NaN, 1e-12)
        assertEquals(40.0, withHole.chapterProgress?.percent ?: Double.NaN, 1e-12)
        assertEquals(50.0, withHole.percent ?: Double.NaN, 0.0)
        assertTrue(withHole.versionConsistent)

        // Once the later chapter counts are known the total becomes exact, the current page does not move.
        val complete = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, 7L)),
            ),
        )
        assertEquals(ProgressDisplay.GLOBAL_RANGE, complete.display)
        assertEquals(5L, complete.globalProgress.page)
        assertEquals(15L, complete.globalProgress.totalPages)
        assertEquals(PageConfidence.EXACT, complete.globalProgress.totalConfidence)
        assertEquals(PageConfidence.EXACT, complete.globalProgress.confidence)

        // Known prefix + this layout's chapter count, even before the index records that count.
        val localCountOnly = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, null)),
            ),
        )
        assertEquals(ProgressDisplay.GLOBAL_PAGE, localCountOnly.display)
        assertEquals(5L, localCountOnly.globalProgress.page)
        assertEquals(PageConfidence.EXACT, localCountOnly.globalProgress.confidence)
        assertNull(localCountOnly.globalProgress.totalPages)
        assertTrue(localCountOnly.versionConsistent)

        // A hole BEFORE the current chapter: the chapter page is exact, the global page is not.
        val afterHole = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 4,
                pageInChapter = 1L,
                chapterPageCount = 7L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null, 7L)),
            ),
        )
        assertEquals(ProgressDisplay.CHAPTER_ONLY, afterHole.display)
        assertEquals(2L, afterHole.chapterProgress?.pageNumber)
        assertEquals(7L, afterHole.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, afterHole.chapterConfidence)
        assertNull(afterHole.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, afterHole.globalProgress.confidence)
        assertNull(afterHole.totalPages)
        assertEquals(PageConfidence.UNKNOWN, afterHole.globalProgress.totalConfidence)

        // The page index belongs to another layout state (count 9 vs current layout's 5): the
        // local chapter result stays publishable, but global page and even an otherwise complete
        // index total are withheld rather than mixed across versions.
        val staleIndex = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 9L, 7L)),
            ),
        )
        assertEquals(ProgressDisplay.CHAPTER_ONLY, staleIndex.display)
        assertEquals(2L, staleIndex.chapterProgress?.pageNumber)
        assertEquals(5L, staleIndex.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, staleIndex.chapterConfidence)
        assertNull(staleIndex.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, staleIndex.globalProgress.confidence)
        assertNull(staleIndex.totalPages)
        assertEquals(PageConfidence.UNKNOWN, staleIndex.globalProgress.totalConfidence)
        assertFalse(staleIndex.versionConsistent)

        // Paged mode never treats the scroll reference inputs as its own pages.
        val pagedIgnoresReference = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
                scrollReferencePage = 99L,
                scrollReferenceTotalPages = 200L,
            ),
        )
        assertFalse(pagedIgnoresReference.globalPageIsReference)
        assertEquals(5L, pagedIgnoresReference.globalProgress.page)
        assertEquals(PageConfidence.EXACT, pagedIgnoresReference.globalProgress.confidence)
        assertNull(pagedIgnoresReference.totalPages)
    }

    @Test
    fun holesZeroPageChaptersAndOutOfRangeAreUnknown() {
        // Current chapter is a known zero-page chapter: explicit null, never page 0 of 0.
        val zeroChapter = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 1,
                pageInChapter = 0L,
                chapterPageCount = 0L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
            ),
        )
        assertEquals(ProgressDisplay.PERCENT_ONLY, zeroChapter.display)
        assertNull(zeroChapter.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, zeroChapter.chapterConfidence)
        assertNull(zeroChapter.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, zeroChapter.globalProgress.confidence)
        assertNull(zeroChapter.totalPages)
        assertEquals(50.0, zeroChapter.percent ?: Double.NaN, 0.0)

        // Current chapter count unknown: explicit null state, never a fabricated 0.
        val unknownChapter = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 3,
                pageInChapter = 0L,
                chapterPageCount = null,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
            ),
        )
        assertEquals(ProgressDisplay.PERCENT_ONLY, unknownChapter.display)
        assertNull(unknownChapter.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, unknownChapter.chapterConfidence)
        assertNull(unknownChapter.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, unknownChapter.globalProgress.confidence)
        assertNull(unknownChapter.totalPages)

        // Chapter page index out of range in a complete index: chapter/global page unknown, but
        // the exact total remains available for the "total only" state.
        val outOfRange = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 5L,
                chapterPageCount = 5L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L)),
            ),
        )
        assertEquals(ProgressDisplay.TOTAL_ONLY, outOfRange.display)
        assertNull(outOfRange.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, outOfRange.chapterConfidence)
        assertNull(outOfRange.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, outOfRange.globalProgress.confidence)
        assertEquals(8L, outOfRange.totalPages)
        assertEquals(PageConfidence.EXACT, outOfRange.globalProgress.totalConfidence)
        assertEquals(50.0, outOfRange.percent ?: Double.NaN, 0.0)

        // A chapter index outside the index (or an unknown chapter in the index) publishes no global page.
        val outsideIndex = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 9,
                pageInChapter = 0L,
                chapterPageCount = 4L,
                pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
            ),
        )
        assertEquals(ProgressDisplay.CHAPTER_ONLY, outsideIndex.display)
        assertEquals(1L, outsideIndex.chapterProgress?.pageNumber)
        assertEquals(4L, outsideIndex.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, outsideIndex.chapterConfidence)
        assertNull(outsideIndex.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, outsideIndex.globalProgress.confidence)
        assertNull(outsideIndex.totalPages)
    }

    @Test
    fun overflowPrefixDoesNotWrapGlobalPage() {
        // First chapter already has Long.MAX_VALUE pages; adding the current page must not wrap.
        val overflow = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 1,
                pageInChapter = 0L,
                chapterPageCount = 1L,
                pageIndex = PageProgressIndex(listOf(Long.MAX_VALUE, 1L)),
            ),
        )
        assertEquals(ProgressDisplay.CHAPTER_ONLY, overflow.display)
        assertNull(overflow.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, overflow.globalProgress.confidence)
        assertNull(overflow.globalProgress.totalPages)
        assertEquals(PageConfidence.UNKNOWN, overflow.globalProgress.totalConfidence)
        assertEquals(1L, overflow.chapterProgress?.pageNumber)
        assertEquals(1L, overflow.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, overflow.chapterConfidence)
    }

    @Test
    fun scrollUsesReferencePageAndFallsBackToPercentWithoutViewport() {
        val scroll = BookPageInfoFactory.create(
            request(
                mode = PageReadingMode.SCROLL,
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                layoutValid = true,
                chapterIndex = 0,
                pageInChapter = 0L,
                chapterPageCount = 10L,
                pageIndex = PageProgressIndex(listOf(10L)),
                scrollReferencePage = 7L,
                scrollReferenceTotalPages = 20L,
            ),
        )
        assertEquals(ProgressDisplay.REFERENCE_PAGE, scroll.display)
        assertTrue(scroll.globalPageIsReference)
        assertTrue(scroll.globalProgress.isReference)
        assertEquals(7L, scroll.globalProgress.page)
        assertEquals(20L, scroll.globalProgress.totalPages)
        assertEquals(PageConfidence.REFERENCE, scroll.globalProgress.confidence)
        assertEquals(PageConfidence.REFERENCE, scroll.globalProgress.totalConfidence)
        // Scroll mode has no current physical page in the chapter scope.
        assertNull(scroll.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, scroll.chapterConfidence)
        // The percentage and resume anchor stay independent of the reference page.
        assertEquals(50.0, scroll.percent ?: Double.NaN, 0.0)
        assertEquals(PageConfidence.EXACT, scroll.tailProgress.confidence)
        assertEquals(anchor(450L), scroll.resumeAnchor)
        assertFalse(scroll.fallsBackToPercent)

        // Reference page known but reference total not yet available: still a reference page.
        val referenceWithoutTotal = BookPageInfoFactory.create(
            request(
                mode = PageReadingMode.SCROLL,
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                layoutValid = true,
                chapterIndex = 0,
                pageInChapter = 0L,
                chapterPageCount = 10L,
                pageIndex = PageProgressIndex(listOf(10L)),
                scrollReferencePage = 7L,
                scrollReferenceTotalPages = null,
            ),
        )
        assertEquals(ProgressDisplay.REFERENCE_PAGE, referenceWithoutTotal.display)
        assertEquals(7L, referenceWithoutTotal.globalProgress.page)
        assertNull(referenceWithoutTotal.totalPages)
        assertEquals(PageConfidence.REFERENCE, referenceWithoutTotal.globalProgress.confidence)
        assertEquals(PageConfidence.UNKNOWN, referenceWithoutTotal.globalProgress.totalConfidence)
        assertTrue(referenceWithoutTotal.globalPageIsReference)

        // No valid viewport: page fields are withheld and the UI falls back to the percentage,
        // even if the caller still passed a reference page.
        val invalidViewport = BookPageInfoFactory.create(
            request(
                mode = PageReadingMode.SCROLL,
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                layoutValid = false,
                chapterIndex = 0,
                pageInChapter = 0L,
                chapterPageCount = 10L,
                pageIndex = PageProgressIndex(listOf(10L)),
                scrollReferencePage = 7L,
                scrollReferenceTotalPages = 20L,
            ),
        )
        assertEquals(ProgressDisplay.PERCENT_FALLBACK, invalidViewport.display)
        assertTrue(invalidViewport.fallsBackToPercent)
        assertFalse(invalidViewport.layoutValid)
        assertNull(invalidViewport.globalProgress.page)
        assertNull(invalidViewport.globalProgress.totalPages)
        assertFalse(invalidViewport.globalPageIsReference)
        assertFalse(invalidViewport.globalProgress.isReference)
        assertEquals(PageConfidence.UNKNOWN, invalidViewport.globalProgress.confidence)
        assertEquals(PageConfidence.UNKNOWN, invalidViewport.globalProgress.totalConfidence)
        assertNull(invalidViewport.chapterProgress)
        assertEquals(50.0, invalidViewport.percent ?: Double.NaN, 0.0)
        assertEquals(anchor(450L), invalidViewport.resumeAnchor)

        // A missing layout key also means no valid viewport (layoutValid cannot be faked).
        val blankLayoutKey = BookPageInfoFactory.create(
            request(
                version = PageVersion("book-1", "rev-1", "struct-1", ""),
                mode = PageReadingMode.SCROLL,
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                layoutValid = true,
                chapterIndex = 0,
                pageInChapter = 0L,
                chapterPageCount = 10L,
                pageIndex = PageProgressIndex(listOf(10L)),
                scrollReferencePage = 7L,
                scrollReferenceTotalPages = 20L,
            ),
        )
        assertEquals(ProgressDisplay.PERCENT_FALLBACK, blankLayoutKey.display)
        assertFalse(blankLayoutKey.layoutValid)
        assertNull(blankLayoutKey.globalProgress.page)
        assertFalse(blankLayoutKey.globalPageIsReference)

        // Valid viewport but no reference pagination yet: no fabricated page, percentage only.
        val noReference = BookPageInfoFactory.create(
            request(
                mode = PageReadingMode.SCROLL,
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                layoutValid = true,
                chapterIndex = 0,
                pageInChapter = 0L,
                chapterPageCount = 10L,
                pageIndex = PageProgressIndex(listOf(10L)),
                scrollReferencePage = null,
                scrollReferenceTotalPages = null,
            ),
        )
        assertEquals(ProgressDisplay.PERCENT_ONLY, noReference.display)
        assertFalse(noReference.fallsBackToPercent)
        assertNull(noReference.globalProgress.page)
        assertNull(noReference.totalPages)
        assertFalse(noReference.globalPageIsReference)
        assertEquals(50.0, noReference.percent ?: Double.NaN, 0.0)
    }

    @Test
    fun numeratorAndDenominatorAlwaysShareTextRevision() {
        val sameRevision = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 250L,
                anchor = anchor(200L),
                chapterIndex = null,
                pageInChapter = null,
                chapterPageCount = null,
                pageIndex = null,
            ),
        )
        assertEquals(250L, sameRevision.tailProgress.numerator)
        assertEquals(1000L, sameRevision.tailProgress.denominator)
        assertEquals("rev-1", sameRevision.tailProgress.textRevision)
        assertEquals(sameRevision.version.textRevision, sameRevision.tailProgress.textRevision)
        assertEquals(0.25, sameRevision.tailProgress.fraction ?: Double.NaN, 0.0)
        assertEquals(PageConfidence.EXACT, sameRevision.tailProgress.confidence)
        assertTrue(sameRevision.tailProgress.hasSameRevisionRatio)
        assertTrue(sameRevision.versionConsistent)

        val common = request(
            total = 1000L,
            tail = 250L,
            anchor = anchor(200L),
            chapterIndex = 0,
            pageInChapter = 0L,
            chapterPageCount = 5L,
            pageIndex = PageProgressIndex(listOf(5L)),
        )
        // A stale tail from another text revision must not be divided by the new denominator.
        val staleTail = BookPageInfoFactory.create(common.copy(tail = point(250L, "rev-2")))
        assertNull(staleTail.tailProgress.numerator)
        assertNull(staleTail.tailProgress.denominator)
        assertNull(staleTail.tailProgress.textRevision)
        assertNull(staleTail.tailProgress.fraction)
        assertNull(staleTail.percent)
        assertEquals(PageConfidence.UNKNOWN, staleTail.tailProgress.confidence)
        assertFalse(staleTail.tailProgress.isHundredPercent)
        assertFalse(staleTail.tailProgress.hasSameRevisionRatio)
        assertFalse(staleTail.versionConsistent)
        // Stale progress input never drags the anchor or page scopes to another version.
        assertEquals("rev-1", staleTail.resumeAnchor.textRevision)
        assertEquals(200L, staleTail.resumeAnchor.utf16)
        assertEquals(PageConfidence.EXACT, staleTail.resumeConfidence)
        assertEquals(1L, staleTail.globalProgress.page)
        assertEquals(5L, staleTail.totalPages)

        // A denominator from another text revision is rejected in the same way.
        val staleTotal = BookPageInfoFactory.create(common.copy(totalLength = point(1000L, "rev-2")))
        assertNull(staleTotal.tailProgress.numerator)
        assertNull(staleTotal.tailProgress.denominator)
        assertNull(staleTotal.tailProgress.textRevision)
        assertNull(staleTotal.tailProgress.fraction)
        assertEquals(PageConfidence.UNKNOWN, staleTotal.tailProgress.confidence)
        assertFalse(staleTotal.versionConsistent)

        // Tail and denominator from the same older revision still do not belong to this info.
        val oldRevision = BookPageInfoFactory.create(
            common.copy(
                totalLength = point(1000L, "rev-2"),
                tail = point(250L, "rev-2"),
            ),
        )
        assertNull(oldRevision.tailProgress.numerator)
        assertNull(oldRevision.tailProgress.denominator)
        assertNull(oldRevision.tailProgress.textRevision)
        assertNull(oldRevision.tailProgress.fraction)
        assertEquals(PageConfidence.UNKNOWN, oldRevision.tailProgress.confidence)
        assertFalse(oldRevision.versionConsistent)
        assertEquals(200L, oldRevision.resumeAnchor.utf16)
    }

    @Test
    fun resumeAnchorKeepsFirstLineAndSourceIdentityAcrossStructureChange() {
        val captured = anchor(
            utf16 = 120L,
            firstLine = ScreenLineReference(lineInPage = 2, offsetInLine = 3, verticalOffsetPx = 18),
            affinity = AnchorAffinity.Before,
        )
        val info = BookPageInfoFactory.create(
            request(
                version = PageVersion("book-1", "rev-1", "struct-2", "layout-b"),
                total = 1000L,
                tail = 300L,
                anchor = captured,
                chapterIndex = null,
                pageInChapter = null,
                chapterPageCount = null,
                pageIndex = null,
            ),
        )
        assertEquals(captured, info.resumeAnchor)
        assertEquals(120L, info.resumeAnchor.utf16)
        assertEquals(AnchorAffinity.Before, info.resumeAnchor.affinity)
        assertEquals("rev-1", info.resumeAnchor.textRevision)
        assertEquals(ScreenLineReference(2, 3, 18), info.resumeAnchor.firstLine)
        // Same text revision, different structure: the source anchor stays, chapter resolution is local.
        assertEquals(PageConfidence.LOCAL, info.resumeConfidence)
        assertEquals("struct-2", info.version.structureRevision)
        assertEquals(PageConfidence.EXACT, info.tailProgress.confidence)
        assertEquals(0.3, info.tailProgress.fraction ?: Double.NaN, 0.0)
    }

    @Test
    fun chapterUsesIndexCountWhenLocalCountIsNotSupplied() {
        val index = PageProgressIndex(listOf(3L, 0L, 5L, null))
        val info = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = null,
                pageIndex = index,
            ),
        )
        assertEquals(2L, info.chapterProgress?.pageNumber)
        assertEquals(5L, info.chapterProgress?.pageCount)
        assertEquals(PageConfidence.EXACT, info.chapterConfidence)
        assertEquals(5L, info.globalProgress.page)
        assertEquals(PageConfidence.EXACT, info.globalProgress.confidence)
        assertEquals(ProgressDisplay.GLOBAL_PAGE, info.display)

        // Neither local nor index count known: the chapter page is explicitly unknown.
        val unknown = BookPageInfoFactory.create(
            request(
                total = 1000L,
                tail = 500L,
                anchor = anchor(450L),
                chapterIndex = 2,
                pageInChapter = 1L,
                chapterPageCount = null,
                pageIndex = PageProgressIndex(listOf(3L, 0L, null)),
            ),
        )
        assertNull(unknown.chapterProgress)
        assertEquals(PageConfidence.UNKNOWN, unknown.chapterConfidence)
        assertNull(unknown.globalProgress.page)
        assertEquals(PageConfidence.UNKNOWN, unknown.globalProgress.confidence)
        assertNull(unknown.totalPages)
        assertEquals(ProgressDisplay.PERCENT_ONLY, unknown.display)
    }

    @Test
    fun invalidInputsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { PageVersion("", "rev-1", "struct-1", "layout-a") }
        assertThrows(IllegalArgumentException::class.java) { PageVersion("book-1", " ", "struct-1", "layout-a") }
        assertThrows(IllegalArgumentException::class.java) { PageVersion("book-1", "rev-1", "", "layout-a") }
        assertThrows(IllegalArgumentException::class.java) { PageSourcePoint("rev-1", -1L) }
        assertThrows(IllegalArgumentException::class.java) { ScreenLineReference(-1) }
        assertThrows(IllegalArgumentException::class.java) { anchor(utf16 = -1L) }

        // A resume anchor from another book or text revision cannot share one BookPageInfo.
        assertThrows(IllegalArgumentException::class.java) {
            BookPageInfoFactory.create(
                request(anchor = PageResumeAnchor("book-2", "rev-1", "struct-1", 120L)),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            BookPageInfoFactory.create(request(anchor = anchor(revision = "rev-2")))
        }

        // A tail beyond the known length of the same revision is impossible.
        assertThrows(IllegalArgumentException::class.java) {
            BookPageInfoFactory.create(request(total = 500L, tail = 501L))
        }

        // Negative chapter/page state is rejected; unknown must be null, never a negative sentinel.
        assertThrows(IllegalArgumentException::class.java) { request(chapterIndex = -1) }
        assertThrows(IllegalArgumentException::class.java) { request(pageInChapter = -1L) }
        assertThrows(IllegalArgumentException::class.java) { request(chapterPageCount = -1L) }

        // Reference pages are 1-based and must fit a supplied reference total.
        assertThrows(IllegalArgumentException::class.java) {
            request(mode = PageReadingMode.SCROLL, scrollReferencePage = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(mode = PageReadingMode.SCROLL, scrollReferencePage = 9L, scrollReferenceTotalPages = 8L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(mode = PageReadingMode.SCROLL, scrollReferencePage = 1L, scrollReferenceTotalPages = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            request(mode = PageReadingMode.SCROLL, scrollReferencePage = null, scrollReferenceTotalPages = 20L)
        }
        assertThrows(IllegalArgumentException::class.java) { anchor(firstLine = ScreenLineReference(0, -1)) }

        // A blank layout key is accepted structurally but never counts as a valid viewport.
        val blankKey = BookPageInfoFactory.create(
            request(version = PageVersion("book-1", "rev-1", "struct-1", ""), layoutValid = true),
        )
        assertFalse(blankKey.layoutValid)
    }
}
