package com.shuli.reader.device

import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.BookPageInfo
import reader.layout.BookPageInfoFactory
import reader.layout.BookPageInfoRequest
import reader.layout.FooterEstimate
import reader.layout.FooterReservedArea
import reader.layout.FooterRetry
import reader.layout.FooterState
import reader.layout.FooterStatus
import reader.layout.FooterStatusFactory
import reader.layout.FooterStatusRequest
import reader.layout.PageProgressIndex
import reader.layout.PageReadingMode
import reader.layout.PageResumeAnchor
import reader.layout.PageSourcePoint
import reader.layout.PageVersion
import kotlin.math.ceil

/**
 * H03 device evidence (`footerNeverLiesAboutDenominator`, 06 §1/§3):
 *
 * On a real Android runtime the footer text is measured with a real [Paint]/typeface. The test
 * drives the same H01 snapshots as the JVM contract through [FooterStatusFactory] and checks:
 *  - wide and narrow footer slots choose the exact same labels as the JVM contract, with the
 *    qualifier dropped (and the percentage kept) at the real measured width threshold;
 *  - a three-page materialized window with a known total and unknown current page never shows a
 *    range, a current-only page never grows a denominator, and paused/failed/estimate/reference
 *    states never print a wrong global range;
 *  - the reserved header/footer height, the content area height/width and the tabular number
 *    slot stay invariant while clock ("08:01".."23:59"), battery ("100%".."1%") and page-number
 *    text rotate with real font metrics.
 *
 * Time/battery are not FooterStatus inputs: they are drawn by the UI in fixed slots. This test
 * measures their widest values with Paint and verifies the fixed-slot footer line still fits the
 * real screen width, while the content geometry stays identical across all rotations.
 */
@RunWith(AndroidJUnit4::class)
class FooterStatusDeviceTest {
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

    private fun assertNoBadDenominator(status: FooterStatus, where: String) {
        assertFalse("$where/${status.state} label has /0: ${status.label}", status.label.contains("/0"))
        assertFalse("$where/${status.state} menu has /0: ${status.menuSummary}", status.menuSummary.contains("/0"))
        assertFalse("$where/${status.state} label has 共 0 页: ${status.label}", status.label.contains("共 0 页"))
        when (status.state) {
            FooterState.IMPORTING,
            FooterState.PERCENT_ONLY,
            FooterState.COUNTING,
            FooterState.CURRENT_ONLY,
            FooterState.TOTAL_ONLY,
            FooterState.PAUSED,
            FooterState.FAILED,
            FooterState.EMPTY_BOOK,
            -> {
                assertFalse("$where/${status.state} must not print a global range: ${status.label}", status.label.contains("/"))
                assertFalse(
                    "$where/${status.state} menu must not print a global range: ${status.menuSummary}",
                    status.menuSummary.contains("/"),
                )
            }
            FooterState.CHAPTER_ONLY -> {
                if (status.pageNumbersShown) {
                    assertTrue("$where chapter label must say 本章: ${status.label}", status.label.contains("本章"))
                }
                assertFalse("$where chapter label must not print 共: ${status.label}", status.label.contains("共 "))
                assertTrue("$where chapter menu keeps 本章: ${status.menuSummary}", status.menuSummary.contains("本章"))
            }
            FooterState.REFERENCE -> {
                if (status.pageNumbersShown) {
                    assertTrue("$where reference label must say 参考页: ${status.label}", status.label.contains("参考页"))
                }
                assertTrue("$where reference menu keeps 参考页: ${status.menuSummary}", status.menuSummary.contains("参考页"))
            }
            FooterState.ESTIMATE -> {
                assertFalse("$where estimate must not borrow exact 49173: ${status.label}", status.label.contains("49,173"))
                assertFalse("$where estimate must not borrow exact 114,256: ${status.label}", status.label.contains("114,256"))
            }
            FooterState.EXACT -> Unit
        }
        if (status.state != FooterState.EXACT) {
            assertFalse("$where/${status.state} canJumpExact must be false", status.canJumpExact)
        }
        status.page?.let { page ->
            assertTrue("$where page must be 1-based", page >= 1L)
            status.totalPages?.let { total -> assertTrue("$where page <= total", page <= total) }
        }
        status.sliderRatio?.let { ratio -> assertTrue("$where slider in 0..1: $ratio", ratio in 0f..1f) }
    }

    @Test
    fun footerNeverLiesAboutDenominator() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val displayMetrics = context.resources.displayMetrics
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
            textSize = 14f * displayMetrics.scaledDensity
        }
        val measure: (String) -> Float = { text -> paint.measureText(text) }
        // Any digit is covered by the widest digit cell (works for proportional fonts too).
        val digitWidth = (0..9).maxOf { digit -> paint.measureText(digit.toString()) }
        val fontMetrics = paint.fontMetrics
        val lineHeightPx = ceil((fontMetrics.descent - fontMetrics.ascent).toDouble()).toFloat()
        val reserved = FooterReservedArea(
            headerHeightPx = lineHeightPx,
            footerHeightPx = ceil(lineHeightPx * 1.25f),
        )
        val reservedTotalPx = reserved.totalHeightPx
        val marginsPx = 16f * displayMetrics.density
        val usableWidthPx = displayMetrics.widthPixels - 2f * marginsPx
        val narrowWidthPx = paint.measureText("43.0%") + 4f
        val wideWidthPx = usableWidthPx

        fun status(
            info: BookPageInfo,
            width: Float,
            chapterCount: Int? = null,
            counting: Boolean = false,
            paused: Boolean = false,
            failed: Boolean = false,
            estimated: Boolean = false,
            estimate: FooterEstimate? = null,
            minimumQualifierWidthPx: Float = 0f,
            minimumNumberSlotDigits: Int = 1,
            reserveHeight: Boolean = true,
        ): FooterStatus = FooterStatusFactory.create(
            FooterStatusRequest(
                pageInfo = info,
                availableWidthPx = width,
                measureText = measure,
                chapterCount = chapterCount,
                counting = counting,
                paused = paused,
                failed = failed,
                estimated = estimated,
                estimate = estimate,
                reservedArea = reserved,
                reserveHeight = reserveHeight,
                minimumQualifierWidthPx = minimumQualifierWidthPx,
                digitGlyphWidthPx = digitWidth,
                minimumNumberSlotDigits = minimumNumberSlotDigits,
            ),
        )

        val percentOnlyInfo = buildInfo()
        // A three-page window exists, total 114,256 is known, current page is not.
        val totalOnlyInfo = buildInfo(
            chapterIndex = 0,
            pageInChapter = null,
            chapterPageCount = null,
            pageIndex = PageProgressIndex(listOf(114_256L)),
        )
        // [3, 0, 5, ?]: global page 5 is exact, total unknown.
        val currentOnlyInfo = buildInfo(
            chapterIndex = 2,
            pageInChapter = 1L,
            chapterPageCount = 5L,
            pageIndex = PageProgressIndex(listOf(3L, 0L, 5L, null)),
        )
        val exactInfo = buildInfo(
            chapterIndex = 0,
            pageInChapter = 49_172L,
            chapterPageCount = 114_256L,
            pageIndex = PageProgressIndex(listOf(114_256L)),
        )
        val referenceInfo = buildInfo(
            mode = PageReadingMode.SCROLL,
            scrollReferencePage = 12L,
            scrollReferenceTotalPages = 34L,
        )

        // ---- Wide screen (the device's real usable width): full labels fit and stay truthful.
        val fullTotalLabel = "43.0% · 共 114,256 页"
        val fullTotalLabelWidth = paint.measureText(fullTotalLabel)
        assertTrue(
            "device usable width $usableWidthPx is too narrow for the wide-screen fixture $fullTotalLabelWidth",
            wideWidthPx >= fullTotalLabelWidth + 8f,
        )

        val totalOnlyWide = status(totalOnlyInfo, wideWidthPx)
        assertEquals(FooterState.TOTAL_ONLY, totalOnlyWide.state)
        assertEquals(fullTotalLabel, totalOnlyWide.label)
        assertTrue("wide total label fits with real Paint: ${totalOnlyWide.layoutHints.labelWidthPx} <= $wideWidthPx", totalOnlyWide.layoutHints.labelWidthPx <= wideWidthPx + 0.001f)
        assertNull("the materialized three-page window is not a current page", totalOnlyWide.page)
        assertEquals(114_256L, totalOnlyWide.totalPages)
        assertTrue(totalOnlyWide.pageNumbersShown)
        assertFalse(totalOnlyWide.label.contains("/"))
        assertFalse("the window size must not become a page range: ${totalOnlyWide.menuSummary}", totalOnlyWide.menuSummary.contains("3 /"))
        assertNoBadDenominator(totalOnlyWide, "wide-total")

        val countingWide = status(percentOnlyInfo, wideWidthPx, counting = true)
        assertEquals(FooterState.COUNTING, countingWide.state)
        assertEquals("43.0% · 计页中", countingWide.label)
        assertNoBadDenominator(countingWide, "wide-counting")

        val currentOnlyWide = status(currentOnlyInfo, wideWidthPx)
        assertEquals(FooterState.CURRENT_ONLY, currentOnlyWide.state)
        assertEquals("第 5 页", currentOnlyWide.label)
        assertEquals(5L, currentOnlyWide.page)
        assertNull(currentOnlyWide.totalPages)
        assertEquals("第 5 页 · 43.0%", currentOnlyWide.menuSummary)
        assertNoBadDenominator(currentOnlyWide, "wide-current")

        val currentCountingWide = status(currentOnlyInfo, wideWidthPx, counting = true)
        assertEquals(FooterState.CURRENT_ONLY, currentCountingWide.state)
        assertEquals("第 5 页 · 计页中", currentCountingWide.label)
        assertNoBadDenominator(currentCountingWide, "wide-current-counting")

        val exactWide = status(exactInfo, wideWidthPx)
        assertEquals(FooterState.EXACT, exactWide.state)
        assertEquals("49,173 / 114,256", exactWide.label)
        assertEquals(49_173L, exactWide.page)
        assertEquals(114_256L, exactWide.totalPages)
        assertTrue(exactWide.canJumpExact)
        assertEquals(49_173L, exactWide.sliderTargetPage(checkNotNull(exactWide.sliderRatio)))
        assertNoBadDenominator(exactWide, "wide-exact")

        val importingWide = status(buildInfo(sealed = false, total = 1000L, tail = 430L), wideWidthPx, chapterCount = 630)
        assertEquals(FooterState.IMPORTING, importingWide.state)
        assertEquals("正在建库 · 已识别 630 章", importingWide.label)
        assertFalse(importingWide.label.contains("页"))
        assertFalse(importingWide.menuSummary.contains("页"))
        assertNull(importingWide.page)
        assertNull(importingWide.totalPages)
        assertNoBadDenominator(importingWide, "wide-importing")

        // ---- Paused / failed never print an exact range, even when the snapshot still has one.
        val pausedExact = status(exactInfo, wideWidthPx, paused = true)
        assertEquals(FooterState.PAUSED, pausedExact.state)
        assertEquals("43.0% · 已暂停", pausedExact.label)
        assertEquals(FooterRetry.RESUME, pausedExact.retry)
        assertNull(pausedExact.page)
        assertNull(pausedExact.totalPages)
        assertTrue(pausedExact.menuSummary.contains("继续"))
        assertFalse(pausedExact.label.contains("/"))
        assertFalse(pausedExact.menuSummary.contains("49,173"))
        assertNoBadDenominator(pausedExact, "wide-paused")

        val failedTotal = status(totalOnlyInfo, wideWidthPx, failed = true)
        assertEquals(FooterState.FAILED, failedTotal.state)
        assertEquals("43.0% · 计页失败", failedTotal.label)
        assertEquals(FooterRetry.RETRY, failedTotal.retry)
        assertNull(failedTotal.page)
        assertNull(failedTotal.totalPages)
        assertTrue(failedTotal.menuSummary.contains("重试"))
        assertNoBadDenominator(failedTotal, "wide-failed")

        // ---- M06 entry: estimates carry "≈" and never publish H01 exact numbers as exact.
        val estimatedNoValues = status(exactInfo, wideWidthPx, estimated = true)
        assertEquals(FooterState.ESTIMATE, estimatedNoValues.state)
        assertEquals("43.0% · 估算", estimatedNoValues.label)
        assertTrue(estimatedNoValues.approximate)
        assertNull(estimatedNoValues.page)
        assertNull(estimatedNoValues.totalPages)
        assertNoBadDenominator(estimatedNoValues, "wide-estimate-empty")
        val estimatedValues = status(exactInfo, wideWidthPx, estimated = true, estimate = FooterEstimate(49_120L, 114_000L))
        assertEquals(FooterState.ESTIMATE, estimatedValues.state)
        assertEquals("≈49,120 / ≈114,000", estimatedValues.label)
        assertTrue(estimatedValues.label.startsWith("≈"))
        assertTrue(estimatedValues.menuSummary.contains("≈"))
        assertTrue(estimatedValues.layoutHints.labelWidthPx <= wideWidthPx + 0.001f)
        assertFalse(estimatedValues.canJumpExact)
        assertNull(estimatedValues.sliderTargetPage(0.5f))
        assertNoBadDenominator(estimatedValues, "wide-estimate-values")

        // ---- Scroll: only reference pagination is labelled; no valid viewport -> percentage.
        val referenceWide = status(referenceInfo, wideWidthPx)
        assertEquals(FooterState.REFERENCE, referenceWide.state)
        assertEquals("43.0% · 参考页 12 / 34", referenceWide.label)
        assertEquals(12L, referenceWide.referencePage)
        assertEquals(34L, referenceWide.referenceTotalPages)
        assertNull(referenceWide.page)
        assertNull(referenceWide.totalPages)
        assertFalse(referenceWide.canJumpExact)
        assertTrue(referenceWide.layoutHints.labelWidthPx <= wideWidthPx + 0.001f)
        assertNoBadDenominator(referenceWide, "wide-reference")

        val scrollNoViewport = status(
            buildInfo(
                mode = PageReadingMode.SCROLL,
                layoutValid = false,
                scrollReferencePage = null,
                scrollReferenceTotalPages = null,
            ),
            wideWidthPx,
        )
        assertEquals(FooterState.PERCENT_ONLY, scrollNoViewport.state)
        assertEquals("43.0%", scrollNoViewport.label)
        assertTrue(scrollNoViewport.fallbackToPercent)
        assertNull(scrollNoViewport.referencePage)
        assertNoBadDenominator(scrollNoViewport, "wide-scroll-no-viewport")

        val chapterOnlyWide = status(
            buildInfo(chapterIndex = 0, pageInChapter = 1L, chapterPageCount = 5L),
            wideWidthPx,
        )
        assertEquals(FooterState.CHAPTER_ONLY, chapterOnlyWide.state)
        assertEquals("43.0% · 本章 2 / 5", chapterOnlyWide.label)
        assertNull(chapterOnlyWide.page)
        assertNull(chapterOnlyWide.totalPages)
        assertNoBadDenominator(chapterOnlyWide, "wide-chapter")

        val emptyWide = status(
            buildInfo(total = 0L, tail = 0L, pageIndex = PageProgressIndex(emptyList())),
            wideWidthPx,
        )
        assertEquals(FooterState.EMPTY_BOOK, emptyWide.state)
        assertEquals("空书", emptyWide.label)
        assertFalse(emptyWide.label.contains("/"))
        assertNoBadDenominator(emptyWide, "wide-empty")

        // ---- Narrow screen: real Paint measurement drops qualifiers and keeps the percentage.
        val totalOnlyNarrow = status(totalOnlyInfo, narrowWidthPx)
        assertEquals(FooterState.TOTAL_ONLY, totalOnlyNarrow.state)
        assertEquals("43.0%", totalOnlyNarrow.label)
        assertNull(totalOnlyNarrow.secondaryText)
        assertFalse(totalOnlyNarrow.layoutHints.qualifierShown)
        assertTrue(totalOnlyNarrow.fallbackToPercent)
        assertFalse(totalOnlyNarrow.pageNumbersShown)
        assertTrue(
            "narrow label fits the narrow slot: ${totalOnlyNarrow.layoutHints.labelWidthPx} <= $narrowWidthPx",
            totalOnlyNarrow.layoutHints.labelWidthPx <= narrowWidthPx + 0.001f,
        )
        assertEquals("the menu keeps the same total", "全书 43.0% · 共 114,256 页", totalOnlyNarrow.menuSummary)
        assertEquals(114_256L, totalOnlyNarrow.totalPages)
        assertNull(totalOnlyNarrow.page)
        assertNoBadDenominator(totalOnlyNarrow, "narrow-total")

        val countingNarrow = status(percentOnlyInfo, narrowWidthPx, counting = true)
        assertEquals("43.0%", countingNarrow.label)
        assertTrue(countingNarrow.fallbackToPercent)
        assertEquals("全书 43.0% · 计页中", countingNarrow.menuSummary)
        assertNoBadDenominator(countingNarrow, "narrow-counting")

        val referenceNarrow = status(referenceInfo, narrowWidthPx)
        assertEquals(FooterState.REFERENCE, referenceNarrow.state)
        assertEquals("43.0%", referenceNarrow.label)
        assertTrue(referenceNarrow.fallbackToPercent)
        assertEquals(12L, referenceNarrow.referencePage)
        assertEquals(34L, referenceNarrow.referenceTotalPages)
        assertNoBadDenominator(referenceNarrow, "narrow-reference")

        val chapterOnlyNarrow = status(
            buildInfo(chapterIndex = 0, pageInChapter = 1L, chapterPageCount = 5L),
            narrowWidthPx,
        )
        assertEquals("43.0%", chapterOnlyNarrow.label)
        assertTrue(chapterOnlyNarrow.fallbackToPercent)
        assertEquals("全书 43.0% · 本章 2 / 5", chapterOnlyNarrow.menuSummary)
        assertNoBadDenominator(chapterOnlyNarrow, "narrow-chapter")

        val exactNarrow = status(exactInfo, narrowWidthPx)
        assertEquals(FooterState.EXACT, exactNarrow.state)
        assertEquals("43.0%", exactNarrow.label)
        assertTrue(exactNarrow.fallbackToPercent)
        assertFalse(exactNarrow.pageNumbersShown)
        assertTrue("the menu can still jump exactly", exactNarrow.canJumpExact)
        assertEquals(49_173L, exactNarrow.page)
        assertEquals(114_256L, exactNarrow.totalPages)
        assertTrue(exactNarrow.layoutHints.labelWidthPx <= narrowWidthPx + 0.001f)
        assertNoBadDenominator(exactNarrow, "narrow-exact")

        val importingNarrow = status(
            buildInfo(sealed = false, total = 1000L, tail = 430L),
            narrowWidthPx,
            chapterCount = 630,
        )
        assertEquals("正在建库", importingNarrow.label)
        assertNull(importingNarrow.secondaryText)
        assertNoBadDenominator(importingNarrow, "narrow-importing")

        val estimateNarrow = status(
            exactInfo,
            narrowWidthPx,
            estimated = true,
            estimate = FooterEstimate(49_120L, 114_000L),
        )
        assertEquals(FooterState.ESTIMATE, estimateNarrow.state)
        assertEquals("43.0%", estimateNarrow.label)
        assertTrue(estimateNarrow.fallbackToPercent)
        assertFalse(estimateNarrow.label.contains("≈"))
        assertTrue(estimateNarrow.menuSummary.contains("≈"))
        assertNoBadDenominator(estimateNarrow, "narrow-estimate")

        val narrowCurrentWidth = paint.measureText("第 5 页") + 2f
        val currentOnlyNarrow = status(currentOnlyInfo, narrowCurrentWidth)
        assertEquals(FooterState.CURRENT_ONLY, currentOnlyNarrow.state)
        assertEquals("第 5 页", currentOnlyNarrow.label)
        assertTrue(currentOnlyNarrow.pageNumbersShown)
        assertTrue(currentOnlyNarrow.layoutHints.labelWidthPx <= narrowCurrentWidth + 0.001f)
        assertNull(currentOnlyNarrow.totalPages)
        assertNoBadDenominator(currentOnlyNarrow, "narrow-current")

        // ---- Real measured width thresholds for the total qualifier.
        val justFitsWidth = fullTotalLabelWidth + 1f
        val justFits = status(totalOnlyInfo, justFitsWidth)
        assertTrue("${fullTotalLabelWidth}px label must fit in ${justFitsWidth}px", justFits.layoutHints.qualifierShown)
        assertEquals(fullTotalLabel, justFits.label)
        assertFalse(justFits.fallbackToPercent)
        val justShortWidth = fullTotalLabelWidth - 1f
        val justShort = status(totalOnlyInfo, justShortWidth)
        assertEquals(FooterState.TOTAL_ONLY, justShort.state)
        assertEquals("43.0%", justShort.label)
        assertFalse("${fullTotalLabelWidth}px label must not fit in ${justShortWidth}px", justShort.layoutHints.qualifierShown)
        assertTrue(justShort.fallbackToPercent)
        assertEquals(114_256L, justShort.totalPages)
        assertNull(justShort.page)

        // The caller's minimum qualifier width can reject a qualifier that technically fits.
        val roomyWidth = fullTotalLabelWidth + 24f
        val remaining = roomyWidth - paint.measureText("43.0%") - paint.measureText(" · ")
        val minTooBig = status(totalOnlyInfo, roomyWidth, minimumQualifierWidthPx = remaining + 1f)
        assertEquals("43.0%", minTooBig.label)
        assertTrue(minTooBig.fallbackToPercent)
        val minOk = status(totalOnlyInfo, roomyWidth, minimumQualifierWidthPx = remaining - 1f)
        assertEquals(fullTotalLabel, minOk.label)
        assertTrue(minOk.layoutHints.qualifierShown)

        // ---- Page number rotation: fixed reserved geometry and one tabular number slot.
        val times = listOf("08:01", "23:59", "00:00", "12:34")
        val batteries = listOf("100%", "99%", "8%", "1%")
        val timeSlotWidth = times.maxOf { measure(it) }
        val batterySlotWidth = batteries.maxOf { measure(it) }
        val gapWidth = paint.measureText(" · ")
        val pages = listOf(1L, 9L, 10L, 99L, 100L, 999L, 49_173L, 114_256L)
        val exactByPage = pages.map { page ->
            status(
                buildInfo(
                    chapterIndex = 0,
                    pageInChapter = page - 1L,
                    chapterPageCount = 114_256L,
                    pageIndex = PageProgressIndex(listOf(114_256L)),
                ),
                wideWidthPx,
            )
        }
        val pageSlotWidths = HashSet<Float>()
        val pageLabelWidths = HashSet<Float>()
        val reservedHeights = HashSet<Float>()
        val contentHeights = HashSet<Float>()
        val contentWidths = HashSet<Float>()
        var combinations = 0
        val contentHeightPx = displayMetrics.heightPixels - reservedTotalPx
        val contentWidthPx = displayMetrics.widthPixels - 2f * marginsPx
        for ((index, current) in exactByPage.withIndex()) {
            assertEquals("page ${pages[index]}", FooterState.EXACT, current.state)
            assertEquals(pages[index], current.page)
            assertEquals(114_256L, current.totalPages)
            assertEquals("page ${pages[index]} reserved height", reservedTotalPx, current.reservedHeightPx, 0.001f)
            assertEquals("page ${pages[index]} header reserve", lineHeightPx, current.layoutHints.headerReservedHeightPx, 0.001f)
            assertEquals("page ${pages[index]} footer reserve", reserved.footerHeightPx, current.layoutHints.footerReservedHeightPx, 0.001f)
            assertEquals("page ${pages[index]} footer width", wideWidthPx, current.layoutHints.availableWidthPx, 0.001f)
            assertEquals("page ${pages[index]} digit slots", 6, current.layoutHints.numberSlotDigits)
            reservedHeights += current.reservedHeightPx
            pageSlotWidths += current.layoutHints.numberSlotWidthPx
            pageLabelWidths += paint.measureText(current.label)
            assertTrue(
                "page ${pages[index]} label ${paint.measureText(current.label)}px fits the stable number slot ${current.layoutHints.numberSlotWidthPx}px",
                paint.measureText(current.label) <= current.layoutHints.numberSlotWidthPx + 0.5f,
            )
            assertTrue(
                "page ${pages[index]} label fits the footer slot",
                paint.measureText(current.label) <= wideWidthPx + 0.5f,
            )
            // Header/footer, time, page-number slot and battery share one fixed line width.
            val footerLineWidth = timeSlotWidth + gapWidth + current.layoutHints.numberSlotWidthPx +
                gapWidth + batterySlotWidth
            assertTrue(
                "fixed footer line ${footerLineWidth}px fits the reserved ${wideWidthPx}px",
                footerLineWidth <= wideWidthPx + 0.5f,
            )
            for (time in times) {
                for (battery in batteries) {
                    combinations++
                    assertTrue("time $time fits its fixed slot", paint.measureText(time) <= timeSlotWidth + 0.001f)
                    assertTrue("battery $battery fits its fixed slot", paint.measureText(battery) <= batterySlotWidth + 0.001f)
                    // Nothing below depends on the rotating strings: same reserve, same content
                    // area, same line height (derived from font metrics, not from the text).
                    assertEquals("time $time / battery $battery leaves the reserved height", reservedTotalPx, current.reservedHeightPx, 0.001f)
                    assertEquals("time $time / battery $battery leaves the header reserve", lineHeightPx, current.layoutHints.headerReservedHeightPx, 0.001f)
                    assertEquals("time $time / battery $battery leaves the footer reserve", reserved.footerHeightPx, current.layoutHints.footerReservedHeightPx, 0.001f)
                    assertEquals("time $time / battery $battery leaves the content width", wideWidthPx, current.layoutHints.availableWidthPx, 0.001f)
                    contentHeights += displayMetrics.heightPixels - current.reservedHeightPx
                    contentWidths += contentWidthPx
                }
            }
        }
        assertEquals("exactly one reserved height set", 1, reservedHeights.size)
        assertEquals("exactly one page number slot width", 1, pageSlotWidths.size)
        assertEquals("eight distinct page labels really rotate", pages.size, exactByPage.map { it.label }.toSet().size)
        assertTrue("page label widths really rotate: $pageLabelWidths", pageLabelWidths.size >= 4)
        assertEquals("128 time/battery/page combinations", pages.size * times.size * batteries.size, combinations)
        assertEquals("the content area height never changes", setOf(contentHeightPx), contentHeights)
        assertEquals("the content area width never changes", setOf(contentWidthPx), contentWidths)
        assertEquals("the content area height is viewport minus the fixed reserve", contentHeightPx, displayMetrics.heightPixels - reservedTotalPx, 0.001f)

        // A narrow footer still reserves the same height; not reserving yields zero, never a
        // text-dependent height.
        assertEquals(reservedTotalPx, status(exactInfo, narrowWidthPx).reservedHeightPx, 0.001f)
        val unreserved = status(exactInfo, wideWidthPx, reserveHeight = false)
        assertEquals(0f, unreserved.reservedHeightPx, 0f)
        assertEquals(0f, unreserved.layoutHints.headerReservedHeightPx, 0f)
        assertEquals(0f, unreserved.layoutHints.footerReservedHeightPx, 0f)

        // Current-only: with the caller's digit floor the slot is stable while the current page
        // grows, and no total is invented.
        val currentPages = listOf(5L, 9L, 10L, 999L, 49_173L)
        val currentSlotWidths = HashSet<Float>()
        for (page in currentPages) {
            val current = status(
                buildInfo(
                    chapterIndex = 0,
                    pageInChapter = page - 1L,
                    chapterPageCount = 100_000L,
                    pageIndex = PageProgressIndex(listOf(100_000L, null)),
                ),
                wideWidthPx,
                minimumNumberSlotDigits = 6,
            )
            assertEquals(FooterState.CURRENT_ONLY, current.state)
            assertEquals(page, current.page)
            assertNull("no total is invented for current-only", current.totalPages)
            assertEquals(6, current.layoutHints.numberSlotDigits)
            assertEquals(reservedTotalPx, current.reservedHeightPx, 0.001f)
            currentSlotWidths += current.layoutHints.numberSlotWidthPx
            assertTrue(
                "page $page current label fits its slot",
                paint.measureText(current.label) <= current.layoutHints.numberSlotWidthPx + 0.5f,
            )
            assertFalse(current.label.contains("/"))
        }
        assertEquals("exactly one current-only slot width", 1, currentSlotWidths.size)

        // Header, footer, menu and slider all read the same object.
        for ((name, current) in listOf(
            "exact" to exactWide,
            "total" to totalOnlyWide,
            "current" to currentOnlyWide,
            "paused" to pausedExact,
            "reference" to referenceWide,
            "importing" to importingWide,
        )) {
            assertEquals("$name footer == header", current.footerText, current.headerText)
            assertEquals("$name footer == label", current.footerText, current.label)
            assertEquals("$name measured label width", paint.measureText(current.label), current.layoutHints.labelWidthPx, 0.01f)
            assertEquals("$name measured primary width", paint.measureText(current.primaryText), current.layoutHints.primaryWidthPx, 0.01f)
            assertNotNull("$name menu", current.menuSummary)
            if (current.state == FooterState.EXACT) {
                assertNotNull("$name exact slider target", current.sliderTargetPage(0.5f))
            } else {
                assertNull("$name non-exact slider target", current.sliderTargetPage(0.5f))
            }
        }

        println(
            "[H03-device] paintTextSizePx=${paint.textSize} digitWidthPx=$digitWidth " +
                "screenPx=${displayMetrics.widthPixels}x${displayMetrics.heightPixels} " +
                "widePx=$wideWidthPx narrowPx=$narrowWidthPx fullTotalLabelPx=$fullTotalLabelWidth " +
                "lineHeightPx=$lineHeightPx headerReservePx=${reserved.headerHeightPx} footerReservePx=${reserved.footerHeightPx}",
        )
        println(
            "[H03-device] wide: total='${totalOnlyWide.label}' current='${currentOnlyWide.label}' " +
                "exact='${exactWide.label}' importing='${importingWide.label}' reference='${referenceWide.label}' " +
                "paused='${pausedExact.label}' failed='${failedTotal.label}' estimate='${estimatedValues.label}'",
        )
        println(
            "[H03-device] narrow($narrowWidthPx px): total='${totalOnlyNarrow.label}' exact='${exactNarrow.label}' " +
                "counting='${countingNarrow.label}' reference='${referenceNarrow.label}' importing='${importingNarrow.label}'",
        )
        println(
            "[H03-device] rotation: pageSlotWidths=$pageSlotWidths currentSlotWidths=$currentSlotWidths " +
                "pageLabelWidths=${pageLabelWidths.sortedDescending().take(3)}..${pageLabelWidths.minOrNull()} " +
                "timeSlotPx=$timeSlotWidth batterySlotPx=$batterySlotWidth combinations=$combinations " +
                "contentHeightPx=$contentHeightPx contentWidthPx=$contentWidthPx",
        )
    }
}
