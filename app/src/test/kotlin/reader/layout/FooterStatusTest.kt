package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H03 JVM contract (`footerNeverLiesAboutDenominator`, 06 §1/§3, 01 §6.1–6.2):
 *
 * Header/footer, progress menu and slider consume one immutable [FooterStatus] built from one
 * H01 [BookPageInfo]. The status must never invent a denominator:
 *  - importing: only "正在建库 · 已识别 N 章", no page numbers;
 *  - percent counting: percentage plus "计页中" only when it fits;
 *  - current-only exact: "第 N 页", never "N / N" or a chapter count posing as the total;
 *  - total-only exact: "共 M 页" as a labelled qualifier, never "0 / M" or a page the window
 *    happened to materialize;
 *  - exact: "N / M" only when current and total are both exact in the same sealed snapshot;
 *  - paused/failed: percentage plus a retryable state, never an exact range;
 *  - M06 estimate: "≈" entry only, never H01 exact values masquerading as estimates;
 *  - scroll: "参考页" from a valid viewport, otherwise a percentage fallback;
 *  - width: qualifiers that do not fit (or that leave less than the caller's minimum qualifier
 *    width) fall back to the percentage; the reserved height and number slot stay stable while
 *    page digits rotate.
 */
class FooterStatusTest {
    private val version = PageVersion(
        bookId = "book-1",
        textRevision = "rev-1",
        structureRevision = "struct-1",
        layoutKey = "layout-a",
    )
    private val anchor = PageResumeAnchor(
        bookId = "book-1",
        textRevision = "rev-1",
        structureRevision = "struct-1",
        utf16 = 120L,
    )
    private val wide = 400f
    private val narrow = 60f
    private val charWidth = 10f
    private val measure: (String) -> Float = { text -> text.length * charWidth }
    private val reserved = FooterReservedArea(headerHeightPx = 24f, footerHeightPx = 20f)

    private fun grouped(value: Long): String = String.format(java.util.Locale.ROOT, "%,d", value)

    private fun buildInfo(
        sealed: Boolean = true,
        layoutValid: Boolean = true,
        mode: PageReadingMode = PageReadingMode.PAGED,
        total: Long? = 1000L,
        tail: Long? = 430L,
        chapterIndex: Int? = null,
        pageInChapter: Long? = null,
        chapterPageCount: Long? = null,
        pageIndex: PageProgressIndex? = null,
        scrollReferencePage: Long? = null,
        scrollReferenceTotalPages: Long? = null,
    ): BookPageInfo = BookPageInfoFactory.create(
        BookPageInfoRequest(
            version = version,
            mode = mode,
            resumeAnchor = anchor,
            layoutValid = layoutValid,
            sealed = sealed,
            totalLength = total?.let { PageSourcePoint("rev-1", it) },
            tail = tail?.let { PageSourcePoint("rev-1", it) },
            chapterIndex = chapterIndex,
            pageInChapter = pageInChapter,
            chapterPageCount = chapterPageCount,
            pageIndex = pageIndex,
            scrollReferencePage = scrollReferencePage,
            scrollReferenceTotalPages = scrollReferenceTotalPages,
        ),
    )

    /** 43.0% for the same revision, no page numbers available. */
    private val percentOnlyInfo: BookPageInfo = buildInfo()

    /** Sealed, current chapter page known, index has [3, 0, 5, ?]: global page 5, total unknown. */
    private val currentOnlyInfo: BookPageInfo = buildInfo(
        chapterIndex = 2,
        pageInChapter = 1L,
        chapterPageCount = 5L,
        pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
    )

    /** Only a three-page window was materialized; total 114,256 is known, current page is not. */
    private val totalOnlyInfo: BookPageInfo = buildInfo(
        chapterIndex = 0,
        pageInChapter = null,
        chapterPageCount = null,
        pageIndex = PageProgressIndex(listOf(114_256L)),
    )

    /** Exact global 49,173 / 114,256 in the same sealed layout snapshot. */
    private val exactInfo: BookPageInfo = buildInfo(
        chapterIndex = 0,
        pageInChapter = 49_172L,
        chapterPageCount = 114_256L,
        pageIndex = PageProgressIndex(listOf(114_256L)),
    )

    private val referenceInfo: BookPageInfo = buildInfo(
        mode = PageReadingMode.SCROLL,
        scrollReferencePage = 12L,
        scrollReferenceTotalPages = 34L,
    )

    private fun request(
        info: BookPageInfo,
        width: Float = wide,
        chapterCount: Int? = null,
        counting: Boolean = false,
        paused: Boolean = false,
        failed: Boolean = false,
        estimated: Boolean = false,
        estimate: FooterEstimate? = null,
        area: FooterReservedArea = reserved,
        reserveHeight: Boolean = true,
        minimumQualifierWidthPx: Float = 0f,
        digitGlyphWidthPx: Float? = null,
        minimumNumberSlotDigits: Int = 1,
    ): FooterStatusRequest = FooterStatusRequest(
        pageInfo = info,
        availableWidthPx = width,
        measureText = measure,
        chapterCount = chapterCount,
        counting = counting,
        paused = paused,
        failed = failed,
        estimated = estimated,
        estimate = estimate,
        reservedArea = area,
        reserveHeight = reserveHeight,
        minimumQualifierWidthPx = minimumQualifierWidthPx,
        digitGlyphWidthPx = digitGlyphWidthPx,
        minimumNumberSlotDigits = minimumNumberSlotDigits,
    )

    private fun status(
        info: BookPageInfo,
        width: Float = wide,
        chapterCount: Int? = null,
        counting: Boolean = false,
        paused: Boolean = false,
        failed: Boolean = false,
        estimated: Boolean = false,
        estimate: FooterEstimate? = null,
        area: FooterReservedArea = reserved,
        reserveHeight: Boolean = true,
        minimumQualifierWidthPx: Float = 0f,
        digitGlyphWidthPx: Float? = null,
        minimumNumberSlotDigits: Int = 1,
    ): FooterStatus = FooterStatusFactory.create(
        request(
            info = info,
            width = width,
            chapterCount = chapterCount,
            counting = counting,
            paused = paused,
            failed = failed,
            estimated = estimated,
            estimate = estimate,
            area = area,
            reserveHeight = reserveHeight,
            minimumQualifierWidthPx = minimumQualifierWidthPx,
            digitGlyphWidthPx = digitGlyphWidthPx,
            minimumNumberSlotDigits = minimumNumberSlotDigits,
        ),
    )

    @Test
    fun footerNeverLiesAboutDenominator() {
        // --- Importing: H01 says sealed=false. Only the recognized chapter count may be attached.
        val importing = status(buildInfo(sealed = false, total = 1000L, tail = 430L), chapterCount = 630)
        assertEquals(FooterState.IMPORTING, importing.state)
        assertEquals("正在建库 · 已识别 630 章", importing.label)
        assertEquals("正在建库", importing.primaryText)
        assertEquals("已识别 630 章", importing.secondaryText)
        assertEquals("正在建库 · 已识别 630 章", importing.menuSummary)
        assertFalse("importing shows no page numbers: ${importing.label}", importing.pageNumbersShown)
        assertFalse(importing.label.contains("页"))
        assertFalse(importing.label.contains("/"))
        assertFalse(importing.menuSummary.contains("页"))
        assertNull(importing.page)
        assertNull(importing.totalPages)
        assertNull(importing.retry)
        assertFalse(importing.canJumpExact)
        assertEquals("only the LOCAL indexed-range ratio may move the slider", 0.43f, importing.sliderRatio!!, 1e-6f)
        assertNull(importing.sliderTargetPage(0.5f))
        // Without a known chapter count the label stays plain.
        assertEquals("正在建库", status(buildInfo(sealed = false, total = 1000L, tail = 430L)).label)

        // --- Waiting for counting: same-revision percentage plus a fit-checked "计页中".
        val counting = status(percentOnlyInfo, counting = true)
        assertEquals(FooterState.COUNTING, counting.state)
        assertEquals("43.0% · 计页中", counting.label)
        assertEquals("43.0%", counting.primaryText)
        assertEquals("计页中", counting.secondaryText)
        assertEquals("全书 43.0% · 计页中", counting.menuSummary)
        assertFalse(counting.pageNumbersShown)
        assertFalse(counting.fallbackToPercent)
        assertNull(counting.page)
        assertNull(counting.totalPages)
        assertNull(counting.retry)
        assertFalse(counting.canJumpExact)
        assertEquals(0.43f, counting.sliderRatio!!, 1e-6f)
        assertNull(counting.sliderTargetPage(0.5f))
        val plainPercent = status(percentOnlyInfo)
        assertEquals(FooterState.PERCENT_ONLY, plainPercent.state)
        assertEquals("43.0%", plainPercent.label)
        assertEquals("全书 43.0%", plainPercent.menuSummary)
        assertFalse("a plain percent state is not a fallback", plainPercent.fallbackToPercent)

        // --- Current-only exact: "第 5 页" must never grow a made-up denominator.
        val currentOnly = status(currentOnlyInfo)
        assertEquals(FooterState.CURRENT_ONLY, currentOnly.state)
        assertEquals("第 5 页", currentOnly.label)
        assertNull(currentOnly.secondaryText)
        assertEquals("第 5 页 · 43.0%", currentOnly.menuSummary)
        assertEquals(5L, currentOnly.page)
        assertNull("the unknown total stays null", currentOnly.totalPages)
        assertTrue(currentOnly.pageNumbersShown)
        assertFalse(currentOnly.fallbackToPercent)
        assertFalse(currentOnly.canJumpExact)
        assertFalse("no fabricated denominator: ${currentOnly.label}", currentOnly.label.contains("/"))
        assertFalse(currentOnly.label.contains("共 "))
        assertFalse(currentOnly.menuSummary.contains("共 "))
        assertFalse(currentOnly.menuSummary.contains("114"))
        assertEquals(0.43f, currentOnly.sliderRatio!!, 1e-6f)
        assertNull(currentOnly.sliderTargetPage(0.5f))
        val currentCounting = status(currentOnlyInfo, counting = true)
        assertEquals(FooterState.CURRENT_ONLY, currentCounting.state)
        assertEquals("第 5 页 · 计页中", currentCounting.label)
        assertEquals("计页中", currentCounting.secondaryText)
        assertEquals("第 5 页 · 43.0% · 计页中", currentCounting.menuSummary)
        assertEquals(5L, currentCounting.page)
        assertNull(currentCounting.totalPages)

        // --- Total-only exact: a three-page window exists, total 114,256 is known, current page is not.
        val totalOnly = status(totalOnlyInfo)
        assertEquals(FooterState.TOTAL_ONLY, totalOnly.state)
        assertEquals("43.0% · 共 114,256 页", totalOnly.label)
        assertEquals("43.0%", totalOnly.primaryText)
        assertEquals("共 114,256 页", totalOnly.secondaryText)
        assertEquals("全书 43.0% · 共 114,256 页", totalOnly.menuSummary)
        assertNull("current page is unknown, never the materialized window size", totalOnly.page)
        assertEquals(114_256L, totalOnly.totalPages)
        assertTrue(totalOnly.pageNumbersShown)
        assertFalse(totalOnly.fallbackToPercent)
        assertFalse(totalOnly.canJumpExact)
        assertFalse("total-only must not form a range: ${totalOnly.label}", totalOnly.label.contains("/"))
        assertFalse(totalOnly.label.contains("3 /"))
        assertFalse(totalOnly.menuSummary.contains("3 /"))
        assertEquals(0.43f, totalOnly.sliderRatio!!, 1e-6f)
        assertNull(totalOnly.sliderTargetPage(0.5f))
        // Percent unavailable (no valid screen tail) but total exact: only "共 N 页", still no range.
        val totalOnlyNoPercent = status(
            buildInfo(
                tail = null,
                chapterIndex = 0,
                pageInChapter = null,
                chapterPageCount = null,
                pageIndex = PageProgressIndex(listOf(114_256L)),
            ),
        )
        assertEquals(FooterState.TOTAL_ONLY, totalOnlyNoPercent.state)
        assertEquals("共 114,256 页", totalOnlyNoPercent.label)
        assertNull(totalOnlyNoPercent.secondaryText)
        assertEquals("共 114,256 页", totalOnlyNoPercent.menuSummary)
        assertFalse(totalOnlyNoPercent.label.contains("/"))
        assertNull(totalOnlyNoPercent.sliderRatio)
        assertEquals(114_256L, totalOnlyNoPercent.totalPages)

        // --- All exact: only here may an "N / M" range and an exact jump be offered.
        val exact = status(exactInfo)
        assertEquals(FooterState.EXACT, exact.state)
        assertEquals("49,173 / 114,256", exact.label)
        assertNull(exact.secondaryText)
        assertEquals("全书 49,173 / 114,256 页 · 43.0%", exact.menuSummary)
        assertEquals(49_173L, exact.page)
        assertEquals(114_256L, exact.totalPages)
        assertTrue(exact.canJumpExact)
        assertTrue(exact.pageNumbersShown)
        assertFalse(exact.fallbackToPercent)
        assertEquals(49_172f / 114_255f, exact.sliderRatio!!, 1e-7f)
        assertEquals(1L, exact.sliderTargetPage(0f))
        assertEquals(114_256L, exact.sliderTargetPage(1f))
        assertEquals(49_173L, exact.sliderTargetPage(exact.sliderRatio))
        assertNull("non-finite slider input is rejected", exact.sliderTargetPage(Float.NaN))

        // --- Paused / failed: percentage plus retry state. Even a snapshot that still carries exact
        // numbers is withheld while the current-version task is paused/failed; never EXACT.
        val pausedTotal = status(totalOnlyInfo, paused = true)
        assertEquals(FooterState.PAUSED, pausedTotal.state)
        assertEquals("43.0% · 已暂停", pausedTotal.label)
        assertEquals("已暂停", pausedTotal.secondaryText)
        assertEquals("全书 43.0% · 已暂停，可继续", pausedTotal.menuSummary)
        assertEquals(FooterRetry.RESUME, pausedTotal.retry)
        assertFalse(pausedTotal.pageNumbersShown)
        assertNull(pausedTotal.page)
        assertNull(pausedTotal.totalPages)
        assertFalse(pausedTotal.canJumpExact)
        assertFalse(pausedTotal.label.contains("/"))
        assertEquals(0.43f, pausedTotal.sliderRatio!!, 1e-6f)
        val pausedExact = status(exactInfo, paused = true)
        assertEquals(FooterState.PAUSED, pausedExact.state)
        assertEquals("43.0% · 已暂停", pausedExact.label)
        assertNull(pausedExact.page)
        assertNull(pausedExact.totalPages)
        assertFalse(pausedExact.canJumpExact)
        assertFalse("paused must not print the exact range", pausedExact.label.contains("/"))
        assertFalse(pausedExact.menuSummary.contains("49,173"))
        val pausedNoPercent = status(buildInfo(tail = null), paused = true)
        assertEquals(FooterState.PAUSED, pausedNoPercent.state)
        assertEquals("计页已暂停", pausedNoPercent.label)
        assertEquals("计页已暂停，可继续", pausedNoPercent.menuSummary)
        assertNull(pausedNoPercent.sliderRatio)

        val failedTotal = status(totalOnlyInfo, failed = true)
        assertEquals(FooterState.FAILED, failedTotal.state)
        assertEquals("43.0% · 计页失败", failedTotal.label)
        assertEquals("计页失败", failedTotal.secondaryText)
        assertEquals("全书 43.0% · 计页失败，可重试", failedTotal.menuSummary)
        assertEquals(FooterRetry.RETRY, failedTotal.retry)
        assertFalse(failedTotal.pageNumbersShown)
        assertNull(failedTotal.page)
        assertNull(failedTotal.totalPages)
        assertFalse(failedTotal.canJumpExact)
        assertFalse(failedTotal.label.contains("/"))
        val failedExact = status(exactInfo, failed = true)
        assertEquals(FooterState.FAILED, failedExact.state)
        assertEquals("43.0% · 计页失败", failedExact.label)
        assertNull(failedExact.page)
        assertNull(failedExact.totalPages)
        assertFalse(failedExact.canJumpExact)
        assertFalse(failedExact.label.contains("/"))

        // --- Estimate (M06 entry, disabled in H03 production): never impersonates exact pages.
        val estimated = status(exactInfo, estimated = true)
        assertEquals(FooterState.ESTIMATE, estimated.state)
        assertEquals("43.0% · 估算", estimated.label)
        assertEquals("全书 43.0% · 估算", estimated.menuSummary)
        assertTrue(estimated.approximate)
        assertFalse(estimated.pageNumbersShown)
        assertFalse(estimated.canJumpExact)
        assertNull("exact current page is not published as an estimate", estimated.page)
        assertNull(estimated.totalPages)
        assertFalse(estimated.label.contains("49,173"))
        assertFalse(estimated.label.contains("/"))
        assertEquals(0.43f, estimated.sliderRatio!!, 1e-6f)
        assertNull(estimated.sliderTargetPage(0.5f))
        val estimatedValues = status(exactInfo, estimated = true, estimate = FooterEstimate(49_120L, 114_000L))
        assertEquals(FooterState.ESTIMATE, estimatedValues.state)
        assertEquals("≈49,120 / ≈114,000", estimatedValues.label)
        assertEquals("估算 ≈49,120 / ≈114,000 · 43.0%", estimatedValues.menuSummary)
        assertTrue("estimate values carry the approximation mark", estimatedValues.label.startsWith("≈"))
        assertTrue(estimatedValues.approximate)
        assertFalse(estimatedValues.canJumpExact)
        assertNull(estimatedValues.page)
        assertNull(estimatedValues.totalPages)
        assertFalse("estimate values never borrow H01 exact numbers", estimatedValues.label.contains("49,173"))
        assertFalse(estimatedValues.label.contains("114,256"))
        assertEquals(49_120f / 114_000f, estimatedValues.sliderRatio!!, 1e-6f)
        assertNull(estimatedValues.sliderTargetPage(0.5f))

        // --- Scroll reference: a reference page is still labelled "参考页", and the slider keeps
        // percentage semantics even though reference numbers exist.
        val reference = status(referenceInfo)
        assertEquals(FooterState.REFERENCE, reference.state)
        assertEquals("43.0% · 参考页 12 / 34", reference.label)
        assertEquals("参考页 12 / 34", reference.secondaryText)
        assertEquals("全书 43.0% · 参考页 12 / 34", reference.menuSummary)
        assertEquals(12L, reference.referencePage)
        assertEquals(34L, reference.referenceTotalPages)
        assertNull("reference pages are not exact global pages", reference.page)
        assertNull(reference.totalPages)
        assertTrue(reference.pageNumbersShown)
        assertFalse(reference.canJumpExact)
        assertFalse(reference.approximate)
        assertFalse(reference.fallbackToPercent)
        assertEquals(0.43f, reference.sliderRatio!!, 1e-6f)
        assertNull(reference.sliderTargetPage(0.5f))
        assertTrue(reference.label.contains("参考页"))

        // --- Scroll without a valid viewport: percentage only, never reference numbers.
        val scrollNoViewport = status(
            buildInfo(
                mode = PageReadingMode.SCROLL,
                layoutValid = false,
                scrollReferencePage = null,
                scrollReferenceTotalPages = null,
            ),
        )
        assertEquals(FooterState.PERCENT_ONLY, scrollNoViewport.state)
        assertEquals("43.0%", scrollNoViewport.label)
        assertEquals("全书 43.0%", scrollNoViewport.menuSummary)
        assertTrue("no valid viewport is a percentage fallback", scrollNoViewport.fallbackToPercent)
        assertFalse(scrollNoViewport.pageNumbersShown)
        assertNull(scrollNoViewport.referencePage)
        assertNull(scrollNoViewport.referenceTotalPages)
        assertFalse(scrollNoViewport.canJumpExact)
        assertNull(scrollNoViewport.sliderTargetPage(0.5f))
        val scrollNoReference = status(
            buildInfo(mode = PageReadingMode.SCROLL, scrollReferencePage = null, scrollReferenceTotalPages = null),
        )
        assertEquals(FooterState.PERCENT_ONLY, scrollNoReference.state)
        assertEquals("43.0%", scrollNoReference.label)
        assertFalse("valid viewport without a reference page is not a fallback", scrollNoReference.fallbackToPercent)

        // --- Chapter-only: must say "本章" and never pose as the whole book or form a global range.
        val chapterOnly = status(
            buildInfo(chapterIndex = 0, pageInChapter = 1L, chapterPageCount = 5L),
        )
        assertEquals(FooterState.CHAPTER_ONLY, chapterOnly.state)
        assertEquals("43.0% · 本章 2 / 5", chapterOnly.label)
        assertEquals("全书 43.0% · 本章 2 / 5", chapterOnly.menuSummary)
        assertNull(chapterOnly.page)
        assertNull(chapterOnly.totalPages)
        assertFalse(chapterOnly.canJumpExact)
        assertTrue(chapterOnly.label.contains("本章"))
        assertFalse(chapterOnly.label.contains("共 "))

        // --- Sealed empty book: "空书", no "/0".
        val empty = status(
            buildInfo(
                total = 0L,
                tail = 0L,
                pageIndex = PageProgressIndex(emptyList()),
            ),
        )
        assertEquals(FooterState.EMPTY_BOOK, empty.state)
        assertEquals("空书", empty.label)
        assertEquals("空书 · 0.0%", empty.menuSummary)
        assertFalse(empty.label.contains("/"))
        assertFalse(empty.label.contains("0 页"))
        assertNull(empty.page)
        assertNull(empty.totalPages)
        assertEquals(0f, empty.sliderRatio!!, 0f)
    }

    @Test
    fun narrowWidthDropsQualifiersAndKeepsPercent() {
        // Every char is 10px: "43.0%" = 50px, "43.0% · 共 114,256 页" = 190px.
        val narrowTotal = status(totalOnlyInfo, width = narrow)
        assertEquals(FooterState.TOTAL_ONLY, narrowTotal.state)
        assertEquals("43.0%", narrowTotal.label)
        assertNull(narrowTotal.secondaryText)
        assertFalse(narrowTotal.layoutHints.qualifierShown)
        assertTrue("the dropped total qualifier falls back to percentage", narrowTotal.fallbackToPercent)
        assertFalse(narrowTotal.pageNumbersShown)
        assertEquals("the total stays known for the menu", 114_256L, narrowTotal.totalPages)
        assertEquals("the menu is not width-constrained", "全书 43.0% · 共 114,256 页", narrowTotal.menuSummary)
        assertNull("menu-only total never becomes a footer range", narrowTotal.page)
        assertEquals(50f, narrowTotal.layoutHints.labelWidthPx, 0f)
        assertEquals(50f, narrowTotal.layoutHints.primaryWidthPx, 0f)
        assertEquals(narrow, narrowTotal.layoutHints.availableWidthPx, 0f)
        assertFalse(narrowTotal.label.contains("共"))
        assertFalse(narrowTotal.label.contains("/"))

        // Counting qualifier: dropped on a narrow footer.
        val narrowCounting = status(percentOnlyInfo, width = narrow, counting = true)
        assertEquals(FooterState.COUNTING, narrowCounting.state)
        assertEquals("43.0%", narrowCounting.label)
        assertNull(narrowCounting.secondaryText)
        assertTrue(narrowCounting.fallbackToPercent)
        assertEquals("全书 43.0% · 计页中", narrowCounting.menuSummary)

        // Scroll reference qualifier: dropped -> percentage, but reference values remain known.
        val narrowReference = status(referenceInfo, width = narrow)
        assertEquals(FooterState.REFERENCE, narrowReference.state)
        assertEquals("43.0%", narrowReference.label)
        assertNull(narrowReference.secondaryText)
        assertTrue(narrowReference.fallbackToPercent)
        assertFalse(narrowReference.pageNumbersShown)
        assertEquals(12L, narrowReference.referencePage)
        assertEquals(34L, narrowReference.referenceTotalPages)
        assertEquals("全书 43.0% · 参考页 12 / 34", narrowReference.menuSummary)

        // Chapter qualifier: dropped -> percentage, never a global range.
        val narrowChapter = status(
            buildInfo(chapterIndex = 0, pageInChapter = 1L, chapterPageCount = 5L),
            width = narrow,
        )
        assertEquals(FooterState.CHAPTER_ONLY, narrowChapter.state)
        assertEquals("43.0%", narrowChapter.label)
        assertTrue(narrowChapter.fallbackToPercent)
        assertEquals("全书 43.0% · 本章 2 / 5", narrowChapter.menuSummary)

        // Current-only: "第 5 页" = 50px still fits at 60px; "计页中" qualifier is dropped.
        val narrowCurrent = status(currentOnlyInfo, width = narrow)
        assertEquals("第 5 页", narrowCurrent.label)
        assertTrue(narrowCurrent.pageNumbersShown)
        assertNull(narrowCurrent.secondaryText)
        val narrowCurrentCounting = status(currentOnlyInfo, width = narrow, counting = true)
        assertEquals("第 5 页", narrowCurrentCounting.label)
        assertTrue("the page label is still shown", narrowCurrentCounting.pageNumbersShown)
        assertFalse("the page label did not fall back to percent", narrowCurrentCounting.fallbackToPercent)
        assertEquals("第 5 页 · 43.0% · 计页中", narrowCurrentCounting.menuSummary)

        // Exact range: 160px does not fit in 100px -> percentage; the menu keeps the exact range.
        val exactNarrow = status(exactInfo, width = 100f)
        assertEquals(FooterState.EXACT, exactNarrow.state)
        assertEquals("43.0%", exactNarrow.label)
        assertTrue(exactNarrow.fallbackToPercent)
        assertFalse(exactNarrow.pageNumbersShown)
        assertTrue("exact jump is still allowed by the menu", exactNarrow.canJumpExact)
        assertEquals(49_173L, exactNarrow.page)
        assertEquals(114_256L, exactNarrow.totalPages)
        assertEquals("全书 49,173 / 114,256 页 · 43.0%", exactNarrow.menuSummary)
        assertEquals("the menu can still map a slider position to the exact page", 57_129L, exactNarrow.sliderTargetPage(0.5f))

        // Minimum qualifier width: at 200px there is 120px left for the 110px qualifier; the
        // caller can refuse to show it below 130px.
        val wideEnough = status(totalOnlyInfo, width = 200f, minimumQualifierWidthPx = 120f)
        assertEquals("43.0% · 共 114,256 页", wideEnough.label)
        assertTrue(wideEnough.layoutHints.qualifierShown)
        assertEquals(120f, wideEnough.layoutHints.qualifierWidthBudgetPx, 0f)
        val tooLittleQualifierRoom = status(totalOnlyInfo, width = 200f, minimumQualifierWidthPx = 130f)
        assertEquals("43.0%", tooLittleQualifierRoom.label)
        assertNull(tooLittleQualifierRoom.secondaryText)
        assertTrue(tooLittleQualifierRoom.fallbackToPercent)
        // Exact threshold: full label is 190px.
        assertEquals("43.0% · 共 114,256 页", status(totalOnlyInfo, width = 190f).label)
        assertEquals("43.0%", status(totalOnlyInfo, width = 189f).label)

        // Importing on a narrow footer: chapter count drops, never page numbers.
        val narrowImporting = status(buildInfo(sealed = false, total = 1000L, tail = 430L), width = narrow, chapterCount = 630)
        assertEquals(FooterState.IMPORTING, narrowImporting.state)
        assertEquals("正在建库", narrowImporting.label)
        assertNull(narrowImporting.secondaryText)
        assertFalse(narrowImporting.pageNumbersShown)
        assertEquals("正在建库 · 已识别 630 章", narrowImporting.menuSummary)

        // Estimate values that do not fit: percent (plus a fit-checked "估算" tag), never exact.
        val narrowEstimate = status(
            exactInfo,
            width = 100f,
            estimated = true,
            estimate = FooterEstimate(49_120L, 114_000L),
        )
        assertEquals(FooterState.ESTIMATE, narrowEstimate.state)
        assertEquals("43.0% · 估算", narrowEstimate.label)
        assertTrue("the dropped estimate values are a fallback", narrowEstimate.fallbackToPercent)
        assertFalse(narrowEstimate.label.contains("≈"))
        assertEquals("the menu keeps the estimate values with ≈", "估算 ≈49,120 / ≈114,000 · 43.0%", narrowEstimate.menuSummary)
        assertEquals(FooterState.ESTIMATE, status(exactInfo, width = narrow, estimated = true, estimate = FooterEstimate(49_120L, 114_000L)).state)
        assertEquals("43.0%", status(exactInfo, width = narrow, estimated = true, estimate = FooterEstimate(49_120L, 114_000L)).label)
    }

    @Test
    fun reservedHeightAndNumberSlotAreStableAcrossRotatingText() {
        // Same sealed total 114,256, different current pages (1..114,256). Header/footer reserves
        // stay 44px and the number slot stays 170px for every page, so rotating the page text
        // cannot move the content area or the rest of the footer line.
        val pages = listOf(1L, 9L, 10L, 99L, 100L, 999L, 49_173L, 114_256L)
        val statuses = pages.map { page ->
            status(
                buildInfo(
                    chapterIndex = 0,
                    pageInChapter = page - 1L,
                    chapterPageCount = 114_256L,
                    pageIndex = PageProgressIndex(listOf(114_256L)),
                ),
            )
        }
        assertEquals(pages.size, statuses.size)
        for ((index, current) in statuses.withIndex()) {
            assertEquals("page ${pages[index]} is exact", FooterState.EXACT, current.state)
            assertEquals("page ${pages[index]} keeps the reserved height", 44f, current.reservedHeightPx, 0f)
            assertEquals(44f, current.layoutHints.reservedHeightPx, 0f)
            assertEquals(24f, current.layoutHints.headerReservedHeightPx, 0f)
            assertEquals(20f, current.layoutHints.footerReservedHeightPx, 0f)
            assertEquals(wide, current.layoutHints.availableWidthPx, 0f)
            assertEquals(6, current.layoutHints.numberSlotDigits)
            assertEquals("page ${pages[index]} keeps the number slot", 170f, current.layoutHints.numberSlotWidthPx, 0f)
            assertEquals(10f, current.layoutHints.tabularDigitWidthPx, 0f)
            assertTrue(
                "page ${pages[index]} label fits its number slot",
                current.layoutHints.labelWidthPx <= current.layoutHints.numberSlotWidthPx,
            )
            assertTrue(
                "page ${pages[index]} label fits the footer",
                current.layoutHints.labelWidthPx <= current.layoutHints.availableWidthPx,
            )
            assertEquals(pages[index], current.page)
            assertEquals(114_256L, current.totalPages)
        }
        val exactLabels = statuses.map { it.label }
        assertTrue(exactLabels.contains("1 / 114,256"))
        assertTrue(exactLabels.contains("10 / 114,256"))
        assertTrue(exactLabels.contains("114,256 / 114,256"))

        // Caller-supplied tabular digit width (Android: measured with Paint) drives the slot.
        val wideDigitSlot = status(
            buildInfo(
                chapterIndex = 0,
                pageInChapter = 9_999L,
                chapterPageCount = 114_256L,
                pageIndex = PageProgressIndex(listOf(114_256L)),
            ),
            digitGlyphWidthPx = 12f,
        )
        assertEquals(6, wideDigitSlot.layoutHints.numberSlotDigits)
        // two groups of "000,000": each is 6 digits * 12 + one comma (measured 10).
        assertEquals(2f * (6f * 12f + 10f) + 30f, wideDigitSlot.layoutHints.numberSlotWidthPx, 0f)
        assertEquals(12f, wideDigitSlot.layoutHints.tabularDigitWidthPx, 0f)
        assertEquals(44f, wideDigitSlot.reservedHeightPx, 0f)

        // Narrow width does not change the reserved height; reserveHeight=false yields zero
        // reserved height while the slot hint remains available.
        val narrowExact = status(exactInfo, width = 100f)
        assertEquals(44f, narrowExact.reservedHeightPx, 0f)
        assertEquals(170f, narrowExact.layoutHints.numberSlotWidthPx, 0f)
        val unreserved = status(exactInfo, reserveHeight = false)
        assertEquals(0f, unreserved.reservedHeightPx, 0f)
        assertEquals(0f, unreserved.layoutHints.headerReservedHeightPx, 0f)
        assertEquals(0f, unreserved.layoutHints.footerReservedHeightPx, 0f)
        assertEquals(170f, unreserved.layoutHints.numberSlotWidthPx, 0f)

        // Current-only: the total is unknown, so the caller supplies the digit floor; the slot
        // then stays fixed while the current page grows from 5 to 49,173.
        val currentPages = listOf(5L, 9L, 10L, 999L, 49_173L)
        val currentSlots = currentPages.map { page ->
            status(
                buildInfo(
                    chapterIndex = 0,
                    pageInChapter = page - 1L,
                    chapterPageCount = 100_000L,
                    // Chapter 0 is fully known, chapter 1 is still unknown: exact current page,
                    // no exact total.
                    pageIndex = PageProgressIndex(listOf(100_000L, null)),
                ),
                minimumNumberSlotDigits = 6,
            )
        }
        for ((index, current) in currentSlots.withIndex()) {
            assertEquals(FooterState.CURRENT_ONLY, current.state)
            assertEquals(currentPages[index], current.page)
            assertEquals(6, current.layoutHints.numberSlotDigits)
            assertEquals("第 ${grouped(currentPages[index])} 页", current.label)
            assertEquals(110f, current.layoutHints.numberSlotWidthPx, 0f)
            assertEquals(44f, current.reservedHeightPx, 0f)
            assertNull(current.totalPages)
            assertTrue("page ${currentPages[index]} fits its fixed slot", measure(current.label) <= current.layoutHints.numberSlotWidthPx)
            assertFalse(current.label.contains("/"))
        }

        // Time/battery are not FooterStatus inputs; they are caller-owned fixed slots. The same
        // reserved geometry must therefore hold regardless of which chrome text is drawn beside it.
        val chromeVariants = listOf("08:01", "23:59", "00:00") to listOf("100%", "99%", "8%", "1%")
        val contentHeightPx = 800f
        val contentWidthPx = 480f
        val heights = HashSet<Float>()
        val widths = HashSet<Float>()
        for (time in chromeVariants.first) {
            for (battery in chromeVariants.second) {
                val current = statuses[6]
                // A fixed footer line height is one line of chrome; drawing more text never
                // changes it. The line's fixed slots must stay inside the reserved footer width.
                val line = "$time · ${current.label} · $battery"
                heights += contentHeightPx - current.reservedHeightPx
                widths += contentWidthPx - current.layoutHints.availableWidthPx
                assertEquals(44f, current.reservedHeightPx, 0f)
                assertTrue(
                    "$time / $battery chrome fits the fixed footer width",
                    measure(line) <= current.layoutHints.availableWidthPx,
                )
            }
        }
        assertEquals(setOf(contentHeightPx - 44f), heights)
        assertEquals(setOf(contentWidthPx - 400f), widths)
    }

    @Test
    fun inconsistentInputsNeverPublishBadDenominators() {
        // H01 fields claim exact pages, but the snapshot is not sealed -> importing wins.
        val unsealed = status(exactInfo.copy(isSealed = false))
        assertEquals(FooterState.IMPORTING, unsealed.state)
        assertEquals("正在建库", unsealed.label)
        assertFalse(unsealed.label.contains("49,173"))
        assertFalse(unsealed.label.contains("114,256"))
        assertFalse(unsealed.label.contains("/"))
        assertNull(unsealed.page)
        assertNull(unsealed.totalPages)

        // Version inconsistency withholds page numbers completely.
        val stale = status(exactInfo.copy(versionConsistent = false))
        assertEquals(FooterState.PERCENT_ONLY, stale.state)
        assertEquals("43.0%", stale.label)
        assertTrue(stale.fallbackToPercent)
        assertNull(stale.page)
        assertNull(stale.totalPages)
        assertFalse(stale.label.contains("49,173"))
        assertFalse(stale.label.contains("114,256"))
        assertFalse(stale.canJumpExact)

        // Invalid layout withholds page numbers even if fields still carry them.
        val noLayout = status(exactInfo.copy(layoutValid = false))
        assertEquals(FooterState.PERCENT_ONLY, noLayout.state)
        assertEquals("43.0%", noLayout.label)
        assertTrue(noLayout.fallbackToPercent)
        assertNull(noLayout.page)
        assertNull(noLayout.totalPages)
        assertFalse(noLayout.label.contains("/"))
        assertFalse(noLayout.canJumpExact)

        // Scroll mode may only show scroll reference pagination, never paged exact fields copied
        // from another mode.
        val scrollWithExactFields = status(exactInfo.copy(mode = PageReadingMode.SCROLL))
        assertEquals(FooterState.PERCENT_ONLY, scrollWithExactFields.state)
        assertEquals("43.0%", scrollWithExactFields.label)
        assertNull(scrollWithExactFields.page)
        assertNull(scrollWithExactFields.totalPages)
        assertNull(scrollWithExactFields.referencePage)
        assertFalse(scrollWithExactFields.label.contains("/"))
        assertFalse(scrollWithExactFields.canJumpExact)

        // A lying display enum with no backing fields must not produce a range from nothing.
        val lyingDisplay = status(percentOnlyInfo.copy(display = ProgressDisplay.GLOBAL_RANGE))
        assertEquals(FooterState.PERCENT_ONLY, lyingDisplay.state)
        assertEquals("43.0%", lyingDisplay.label)
        assertTrue(lyingDisplay.fallbackToPercent)
        assertFalse(lyingDisplay.label.contains("/"))
        assertNull(lyingDisplay.page)
        assertNull(lyingDisplay.totalPages)

        // Page is exact, total is present but its confidence is not exact -> current-only.
        val untrustedTotal = status(
            exactInfo.copy(
                globalProgress = exactInfo.globalProgress.copy(totalConfidence = PageConfidence.UNKNOWN),
            ),
        )
        assertEquals(FooterState.CURRENT_ONLY, untrustedTotal.state)
        assertEquals("第 49,173 页", untrustedTotal.label)
        assertEquals(49_173L, untrustedTotal.page)
        assertNull(untrustedTotal.totalPages)
        assertFalse(untrustedTotal.label.contains("/"))
        assertFalse(untrustedTotal.menuSummary.contains("114,256"))
        assertFalse(untrustedTotal.canJumpExact)

        // A complete index of zero chapters reports total 0; never "共 0 页" or "/0".
        val zeroTotal = status(
            buildInfo(
                chapterIndex = null,
                pageInChapter = null,
                chapterPageCount = null,
                pageIndex = PageProgressIndex(emptyList()),
            ),
        )
        assertEquals(FooterState.PERCENT_ONLY, zeroTotal.state)
        assertEquals("43.0%", zeroTotal.label)
        assertTrue(zeroTotal.fallbackToPercent)
        assertNull(zeroTotal.totalPages)
        assertNull(zeroTotal.page)
        assertFalse(zeroTotal.label.contains("/0"))
        assertFalse(zeroTotal.label.contains("0 页"))
        assertFalse(zeroTotal.menuSummary.contains("0 页"))
        assertFalse(zeroTotal.label.contains("共"))

        // Invalid inputs are rejected at the boundary instead of producing a bad denominator.
        assertThrows(IllegalArgumentException::class.java) {
            FooterStatusRequest(pageInfo = percentOnlyInfo, availableWidthPx = 0f, measureText = measure)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FooterStatusRequest(pageInfo = percentOnlyInfo, availableWidthPx = Float.NaN, measureText = measure)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FooterStatusRequest(
                pageInfo = percentOnlyInfo,
                availableWidthPx = wide,
                measureText = measure,
                estimate = FooterEstimate(1L, 2L),
            )
        }
        assertThrows(IllegalArgumentException::class.java) { FooterEstimate(currentPage = 5L, totalPages = 4L) }
        assertThrows(IllegalArgumentException::class.java) { FooterEstimate(currentPage = 0L) }
        assertThrows(IllegalArgumentException::class.java) {
            GlobalPageProgress(
                page = 10L,
                totalPages = 5L,
                confidence = PageConfidence.EXACT,
                totalConfidence = PageConfidence.EXACT,
                isReference = false,
            )
        }
        assertThrows(IllegalArgumentException::class.java) { FooterReservedArea(headerHeightPx = -1f) }
    }

    @Test
    fun headerFooterMenuAndSliderShareOneNormalizedStatus() {
        val cases = listOf(
            "exact" to status(exactInfo),
            "total" to status(totalOnlyInfo),
            "current" to status(currentOnlyInfo),
            "counting" to status(percentOnlyInfo, counting = true),
            "paused" to status(exactInfo, paused = true),
            "failed" to status(exactInfo, failed = true),
            "reference" to status(referenceInfo),
            "importing" to status(buildInfo(sealed = false, total = 1000L, tail = 430L), chapterCount = 630),
        )
        for ((name, current) in cases) {
            // Header, footer and the label are the same width-fitted text from the same object.
            assertEquals(name, current.footerText, current.label)
            assertEquals(name, current.headerText, current.label)
            val composed = if (current.secondaryText != null) {
                current.primaryText + " · " + current.secondaryText
            } else {
                current.primaryText
            }
            assertEquals(name, composed, current.label)
            assertEquals(name, measure(current.label), current.layoutHints.labelWidthPx, 0f)
            assertEquals(name, measure(current.primaryText), current.layoutHints.primaryWidthPx, 0f)
            assertTrue(name, current.layoutHints.labelWidthPx <= current.layoutHints.availableWidthPx + 0.001f)
            assertEquals(name, current.layoutHints.qualifierShown, current.secondaryText != null)
            assertEquals(name, 44f, current.reservedHeightPx, 0f)
            assertEquals(name, version, current.version)
            assertNotNull(name, current.menuSummary)

            // Slider only maps to a global page when both ends are exact.
            val ratio = current.sliderRatio
            if (ratio != null) {
                assertTrue("$name slider in 0..1", ratio in 0f..1f)
            }
            if (current.state == FooterState.EXACT) {
                assertNotNull(name, current.sliderTargetPage(0.5f))
            } else {
                assertNull("$name must not map slider position to a page", current.sliderTargetPage(0.5f))
            }
            val invalidRatio = current.sliderTargetPage(Float.NaN)
            assertNull(name, invalidRatio)
        }

        val exact = cases.first { it.first == "exact" }.second
        assertEquals(1L, exact.sliderTargetPage(0f))
        assertEquals(114_256L, exact.sliderTargetPage(1f))
        assertEquals(114_256L, exact.sliderTargetPage(2f))
        assertEquals(1L, exact.sliderTargetPage(-1f))
        // 0.5 -> 1 + round(0.5 * 114255) = 1 + 57128.
        assertEquals(57_129L, exact.sliderTargetPage(0.5f))

        // The menu exposes the retry affordance and the exact-jump permission without recomputing
        // any denominator.
        assertEquals("全书 43.0% · 已暂停，可继续", cases.first { it.first == "paused" }.second.menuSummary)
        assertEquals(FooterRetry.RESUME, cases.first { it.first == "paused" }.second.retry)
        assertEquals("全书 43.0% · 计页失败，可重试", cases.first { it.first == "failed" }.second.menuSummary)
        assertEquals(FooterRetry.RETRY, cases.first { it.first == "failed" }.second.retry)
        assertTrue(exact.canJumpExact)
        assertFalse(cases.first { it.first == "paused" }.second.canJumpExact)
        assertFalse(cases.first { it.first == "total" }.second.canJumpExact)
        assertTrue(cases.first { it.first == "importing" }.second.menuSummary.startsWith("正在建库"))
        assertTrue(cases.first { it.first == "reference" }.second.menuSummary.contains("参考页"))
    }
}
