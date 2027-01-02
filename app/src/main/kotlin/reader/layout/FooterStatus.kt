package reader.layout

import kotlin.math.roundToLong
import java.util.Locale

/**
 * H03: the single normalized presentation state shared by the header, the footer, the progress
 * menu and the slider. It is derived once from an immutable [BookPageInfo] (H01) plus the
 * counting/task flags and the available footer geometry, so no consumer ever computes its own
 * denominator.
 *
 * Each state names exactly which numbers may be shown:
 *  - [IMPORTING]: the book is not sealed; no page numbers at all, only "正在建库 · 已识别 N 章".
 *  - [PERCENT_ONLY]: only the same-revision tail percentage is trustworthy.
 *  - [COUNTING]: percentage plus "计页中" when there is room.
 *  - [CHAPTER_ONLY]: percentage plus the current chapter's pages, always labelled "本章".
 *  - [CURRENT_ONLY]: the exact global current page is known, the total is not (never "x / x").
 *  - [TOTAL_ONLY]: the exact global total is known, the current page is not ("共 N 页" only).
 *  - [EXACT]: exact global current page and exact global total from the same snapshot.
 *  - [ESTIMATE]: M06 entry only (not enabled in the reader yet); never impersonates exact pages.
 *  - [PAUSED]/[FAILED]: counting stopped; percentage plus a retryable state, never exact.
 *  - [REFERENCE]: scroll-mode reference pagination from the same valid viewport ("参考页").
 *  - [EMPTY_BOOK]: sealed book without readable pages; no "/0".
 */
enum class FooterState {
    IMPORTING,
    PERCENT_ONLY,
    COUNTING,
    CHAPTER_ONLY,
    CURRENT_ONLY,
    TOTAL_ONLY,
    EXACT,
    ESTIMATE,
    PAUSED,
    FAILED,
    REFERENCE,
    EMPTY_BOOK,
}

/** The retry affordance of a paused/failed whole-book count. */
enum class FooterRetry(val actionLabel: String) {
    RESUME("继续"),
    RETRY("重试"),
}

/**
 * M06 placeholder for estimated numbers. H03 accepts it only through [FooterStatusRequest.estimate]
 * and never turns H01 exact values into estimates (or the reverse). The estimate is rendered with
 * a leading "≈" and can never enable exact jumping.
 */
data class FooterEstimate(
    val currentPage: Long? = null,
    val totalPages: Long? = null,
) {
    init {
        require(currentPage == null || currentPage >= 1L) { "Estimated page must be 1-based: $currentPage" }
        require(totalPages == null || totalPages >= 1L) { "Estimated total must be positive: $totalPages" }
        require(currentPage == null || totalPages == null || currentPage <= totalPages) {
            "Estimated page $currentPage exceeds estimated total $totalPages"
        }
    }
}

/** Heights (px) the reading layout has already reserved for the header and footer. */
data class FooterReservedArea(
    val headerHeightPx: Float = 0f,
    val footerHeightPx: Float = 0f,
) {
    init {
        require(headerHeightPx.isFinite() && headerHeightPx >= 0f) { "Header height must be finite and non-negative" }
        require(footerHeightPx.isFinite() && footerHeightPx >= 0f) { "Footer height must be finite and non-negative" }
    }

    val totalHeightPx: Float get() = headerHeightPx + footerHeightPx
}

/**
 * Geometry of the chosen footer presentation. [reservedHeightPx] is copied from the layout's
 * reserved area and does not depend on any text, so rotating clock/battery/page text can never
 * change the content area height. [numberSlotWidthPx] is the stable width of this state's page
 * number slot (built from tabular digit cells), so page-number digit changes do not move the
 * rest of the footer line either.
 */
data class FooterLayoutHints(
    val availableWidthPx: Float,
    val primaryWidthPx: Float,
    val labelWidthPx: Float,
    val headerReservedHeightPx: Float,
    val footerReservedHeightPx: Float,
    val reservedHeightPx: Float,
    val qualifierShown: Boolean,
    val qualifierWidthBudgetPx: Float,
    val minimumQualifierWidthPx: Float,
    val numberSlotDigits: Int,
    val numberSlotWidthPx: Float,
    val tabularDigitWidthPx: Float,
)

/**
 * Inputs of one [FooterStatus] build.
 *
 * @param pageInfo H01 snapshot; its sealed flag, confidence fields, layout validity and mode are
 *   authoritative. A stale/partial list of materialized pages is not an input at all.
 * @param availableWidthPx width available to the footer/header text itself.
 * @param measureText pure measurement callback (Android: `Paint::measureText`); used only during
 *   [FooterStatusFactory.create], never retained in the resulting status.
 * @param chapterCount recognized chapter count for the importing label, if already known.
 * @param counting whole-book counting is running for this version and pages are not ready.
 * @param paused / [failed] the whole-book counting task is paused/failed; the footer may only
 *   present a percentage plus a retry affordance, never an exact "x / y" range.
 * @param estimated M06 entry; false in H03. True selects [FooterState.ESTIMATE] and can never
 *   publish H01 exact pages as exact.
 * @param estimate optional M06 estimate values (rendered with "≈"); only accepted when [estimated].
 * @param reservedArea header/footer heights already reserved by the reading layout.
 * @param reserveHeight false means the caller overlays the chrome without reserving space.
 * @param minimumQualifierWidthPx the minimum remaining width the caller wants for a qualifier;
 *   a qualifier is shown only when it fits AND at least this width remains.
 * @param digitGlyphWidthPx width of one tabular digit cell; null measures "0".
 * @param minimumNumberSlotDigits caller-provided floor (e.g. the digit count of the last known
 *   total) so a current-only page slot stays stable while the page number grows.
 */
data class FooterStatusRequest(
    val pageInfo: BookPageInfo,
    val availableWidthPx: Float,
    val measureText: (String) -> Float,
    val chapterCount: Int? = null,
    val counting: Boolean = false,
    val paused: Boolean = false,
    val failed: Boolean = false,
    val estimated: Boolean = false,
    val estimate: FooterEstimate? = null,
    val reservedArea: FooterReservedArea = FooterReservedArea(),
    val reserveHeight: Boolean = true,
    val minimumQualifierWidthPx: Float = 0f,
    val digitGlyphWidthPx: Float? = null,
    val minimumNumberSlotDigits: Int = 1,
) {
    init {
        require(availableWidthPx.isFinite() && availableWidthPx > 0f) {
            "Available width must be finite and positive: $availableWidthPx"
        }
        require(chapterCount == null || chapterCount >= 0) { "Chapter count must be non-negative: $chapterCount" }
        require(minimumQualifierWidthPx.isFinite() && minimumQualifierWidthPx >= 0f) {
            "Minimum qualifier width must be finite and non-negative"
        }
        require(digitGlyphWidthPx == null || (digitGlyphWidthPx.isFinite() && digitGlyphWidthPx > 0f)) {
            "Digit glyph width must be positive when supplied"
        }
        require(minimumNumberSlotDigits >= 1) { "At least one number slot digit is required" }
        require(estimate == null || estimated) { "Estimate values require the estimated flag (M06 entry)" }
    }
}

/**
 * Immutable result of [FooterStatusFactory.create]. Consumers read text, retry and slider data
 * only from this object:
 *  - header/footer: [footerText]/[headerText] (the width-fitted [label]);
 *  - progress menu: [menuSummary], [retry], [canJumpExact];
 *  - slider: [sliderRatio] and [sliderTargetPage];
 *  - layout: [reservedHeightPx] and [layoutHints].
 *
 * [page]/[totalPages] hold only trusted exact global numbers for the states that may publish
 * them; [referencePage]/[referenceTotalPages] hold scroll-mode reference values. Untrusted or
 * partial numbers stay null.
 */
data class FooterStatus(
    val state: FooterState,
    val primaryText: String,
    val secondaryText: String?,
    val label: String,
    val menuSummary: String,
    val sliderRatio: Float?,
    val retry: FooterRetry?,
    val canJumpExact: Boolean,
    /** The chosen footer/header label shows real (or scroll reference) page numbers. */
    val pageNumbersShown: Boolean,
    /**
     * The status shows only a percentage because page numbers/reference/chapter pages or a
     * state qualifier ("计页中", "已暂停", "估算", ...) did not fit, or because page claims were
     * invalid (wrong mode, stale version, invalid layout).
     */
    val fallbackToPercent: Boolean,
    /** True only for [FooterState.ESTIMATE]; numbers, if any, are shown with a leading "≈". */
    val approximate: Boolean,
    val page: Long?,
    val totalPages: Long?,
    val referencePage: Long?,
    val referenceTotalPages: Long?,
    val version: PageVersion,
    val mode: PageReadingMode,
    val layoutHints: FooterLayoutHints,
) {
    val footerText: String get() = label
    val headerText: String get() = label
    val reservedHeightPx: Float get() = layoutHints.reservedHeightPx

    /**
     * Maps a normalized 0..1 slider position to an exact global page when (and only when) both
     * ends of the range are exact in this same status. Otherwise the slider keeps percentage
     * semantics and this returns null, so no consumer divides by an unknown total.
     */
    fun sliderTargetPage(ratio: Float): Long? {
        if (state != FooterState.EXACT) return null
        val pageValue = page ?: return null
        val total = totalPages ?: return null
        if (total <= 1L) return 1L
        if (!ratio.isFinite()) return null
        val clamped = ratio.coerceIn(0f, 1f).toDouble()
        return (1.0 + clamped * (total - 1L).toDouble()).roundToLong().coerceIn(1L, total)
    }
}

/**
 * Normalizes one [FooterStatusRequest] into one [FooterStatus].
 *
 * Trust rules: exact global page/total numbers are read only from a sealed, valid, version-
 * consistent paged snapshot whose own confidence says EXACT; the total must be positive. Scroll
 * reference pages are read only from a sealed, valid, version-consistent scroll snapshot with
 * REFERENCE confidence. A chapter count is never used as the global total. H01's `display` enum
 * is not trusted to conjure numbers; the fields below decide and the enum only marks "pages were
 * claimed" for the percentage-fallback flag.
 *
 * Precedence: importing (unsealed) > empty book > scroll mode > paused/failed > estimate > exact
 * page/total > total-only > current-only > counting > chapter-only > percentage. A paused or
 * failed current-version count withholds page numbers even when the snapshot still carries exact
 * ones, so it can never be mistaken for an all-exact range; exactness is republished only after
 * the task actually completes. Importing, paused and failed are never EXACT.
 *
 * Size-constrained presentation: the percentage is always the short primary fallback. A page
 * label that does not fit, a missing qualifier ("计页中", "共 N 页", "参考页", "本章", "估算"),
 * or a qualifier narrower than [FooterStatusRequest.minimumQualifierWidthPx] drops the qualifier
 * and shows the percentage only when one is available. The menu is not width-constrained and
 * always keeps the full truth from the same normalized numbers. Time/battery strings are not
 * inputs here; the UI draws them in fixed slots beside [reservedHeightPx] and the number slot.
 */
object FooterStatusFactory {
    private const val SEPARATOR = " · "
    private const val NONE = "—"
    private const val FIT_EPSILON = 0.001f

    fun create(request: FooterStatusRequest): FooterStatus {
        val info = request.pageInfo
        val mode = info.mode
        val layoutValid = info.layoutValid && info.version.layoutKey.isNotBlank()
        val sealed = info.isSealed
        val global = info.globalProgress
        val measure = request.measureText
        val available = request.availableWidthPx
        val pct = info.percent?.coerceIn(0.0, 100.0)?.let(::percentText)

        // Only numbers this snapshot's own truth fields justify. A materialized window size is
        // never a substitute for a missing current page or total.
        val pageTrusted: Long? = if (
            sealed && layoutValid && info.versionConsistent &&
            mode == PageReadingMode.PAGED && global.pageIsExact
        ) {
            global.page
        } else {
            null
        }
        val totalTrusted: Long? = if (
            sealed && layoutValid && info.versionConsistent &&
            mode == PageReadingMode.PAGED && global.totalIsExact
        ) {
            global.totalPages?.takeIf { it >= 1L }
        } else {
            null
        }
        val referencePage: Long? = if (
            sealed && layoutValid && info.versionConsistent &&
            mode == PageReadingMode.SCROLL && global.isReference &&
            global.confidence == PageConfidence.REFERENCE
        ) {
            global.page
        } else {
            null
        }
        val referenceTotal: Long? = if (
            referencePage != null && global.totalPages != null &&
            global.totalConfidence == PageConfidence.REFERENCE
        ) {
            global.totalPages.takeIf { it >= referencePage }
        } else {
            null
        }
        val chapter: ChapterPageProgress? = if (
            sealed && layoutValid && info.versionConsistent &&
            mode == PageReadingMode.PAGED && info.chapterConfidence == PageConfidence.EXACT
        ) {
            info.chapterProgress
        } else {
            null
        }

        fun fits(text: String): Boolean = measure(text) <= available + FIT_EPSILON

        /** Returns the qualifier only when it fits after the primary and respects the caller's floor. */
        fun qualifierFor(primaryText: String, candidate: String?): String? {
            if (candidate == null) return null
            val remaining = available - measure(primaryText) - measure(SEPARATOR)
            if (remaining + FIT_EPSILON < request.minimumQualifierWidthPx) return null
            if (measure(candidate) > remaining + FIT_EPSILON) return null
            if (!fits(primaryText + SEPARATOR + candidate)) return null
            return candidate
        }

        var state = FooterState.PERCENT_ONLY
        var primary = NONE
        var candidate: String? = null
        var menu = NONE
        var slider: Float? = null
        var retry: FooterRetry? = null
        var canJump = false
        var pagesShown = false
        var fallback = false
        var approximate = false
        var qualifierCarriesPages = false
        var exactPage: Long? = null
        var exactTotal: Long? = null
        var refPage: Long? = null
        var refTotal: Long? = null

        if (!sealed) {
            // Importing: no page numbers at all. The recognized chapter count is optional and
            // only a qualifier.
            state = FooterState.IMPORTING
            primary = "正在建库"
            candidate = request.chapterCount?.takeIf { it > 0 }?.let { "已识别 ${formatCount(it.toLong())} 章" }
            menu = if (candidate != null) "$primary$SEPARATOR$candidate" else primary
            slider = fraction(info)
        } else if (isEmptyBook(info)) {
            state = FooterState.EMPTY_BOOK
            primary = "空书"
            menu = "空书$SEPARATOR${pct ?: "0.0%"}"
            slider = 0f
        } else if (mode == PageReadingMode.SCROLL) {
            // Scroll has no physical pages. Only a same-viewport reference may be labelled.
            if (referencePage != null) {
                state = FooterState.REFERENCE
                refPage = referencePage
                refTotal = referenceTotal
                val refLabel = if (referenceTotal != null) {
                    "参考页 ${formatCount(referencePage)} / ${formatCount(referenceTotal)}"
                } else {
                    "参考页 ${formatCount(referencePage)}"
                }
                if (pct != null) {
                    primary = pct
                    candidate = refLabel
                    qualifierCarriesPages = true
                    menu = "全书 $pct$SEPARATOR$refLabel"
                } else {
                    primary = refLabel
                    pagesShown = true
                    menu = refLabel
                }
                slider = fraction(info)
            } else {
                // No valid viewport/reference: percentage only.
                state = FooterState.PERCENT_ONLY
                primary = pct ?: NONE
                menu = "全书 ${pct ?: NONE}"
                slider = fraction(info)
                fallback = info.fallsBackToPercent || !layoutValid || claimsPageNumbers(info)
            }
        } else if (request.failed || request.paused) {
            // Pause/failure of the current-version count withholds page ranges: percent + retry.
            val failed = request.failed
            val retryAction = if (failed) FooterRetry.RETRY else FooterRetry.RESUME
            state = if (failed) FooterState.FAILED else FooterState.PAUSED
            retry = retryAction
            val word = if (failed) "计页失败" else "已暂停"
            if (pct != null) {
                primary = pct
                candidate = word
                menu = "全书 $pct$SEPARATOR$word，可${retryAction.actionLabel}"
            } else {
                primary = if (failed) "计页失败" else "计页已暂停"
                menu = "$primary，可${retryAction.actionLabel}"
            }
            slider = fraction(info)
        } else if (request.estimated) {
            // M06 entry only: H01 numbers are never borrowed as estimates; estimated numbers
            // always carry "≈" and never enable an exact jump.
            state = FooterState.ESTIMATE
            approximate = true
            val estimate = request.estimate
            val approxLabel = when {
                estimate != null && estimate.currentPage != null && estimate.totalPages != null ->
                    "≈${formatCount(estimate.currentPage)} / ≈${formatCount(estimate.totalPages)}"
                estimate != null && estimate.currentPage != null -> "≈${formatCount(estimate.currentPage)} 页"
                estimate != null && estimate.totalPages != null -> "共 ≈${formatCount(estimate.totalPages)} 页"
                else -> null
            }
            if (approxLabel != null && fits(approxLabel)) {
                primary = approxLabel
            } else if (pct != null) {
                primary = pct
                candidate = "估算"
                fallback = approxLabel != null
            } else {
                primary = approxLabel ?: "估算未就绪"
            }
            menu = when {
                approxLabel != null && pct != null -> "估算 $approxLabel$SEPARATOR$pct"
                approxLabel != null -> "估算 $approxLabel"
                pct != null -> "全书 $pct${SEPARATOR}估算"
                else -> "估算未就绪"
            }
            slider = if (estimate != null && estimate.currentPage != null && estimate.totalPages != null) {
                (estimate.currentPage.toDouble() / estimate.totalPages.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                fraction(info)
            }
        } else if (pageTrusted != null && totalTrusted != null) {
            // All exact: the only state that may print "N / M" or offer an exact page jump.
            state = FooterState.EXACT
            canJump = true
            exactPage = pageTrusted
            exactTotal = totalTrusted
            val pageLabel = "${formatCount(pageTrusted)} / ${formatCount(totalTrusted)}"
            if (fits(pageLabel) || pct == null) {
                primary = pageLabel
                pagesShown = true
            } else {
                primary = pct
                fallback = true
            }
            menu = "全书 $pageLabel 页" + (pct?.let { "$SEPARATOR$it" } ?: "")
            slider = pageSlider(pageTrusted, totalTrusted)
        } else if (pageTrusted != null) {
            // Only the current global page is exact. Never grow a denominator; "计页中" may be
            // attached while the total is still being counted and there is room.
            state = FooterState.CURRENT_ONLY
            exactPage = pageTrusted
            val pageLabel = "第 ${formatCount(pageTrusted)} 页"
            if (fits(pageLabel) || pct == null) {
                primary = pageLabel
                pagesShown = true
                if (request.counting) candidate = "计页中"
            } else {
                primary = pct
                fallback = true
            }
            menu = buildString {
                append(pageLabel)
                pct?.let { append(SEPARATOR).append(it) }
                if (request.counting) append(SEPARATOR).append("计页中")
            }
            slider = fraction(info)
        } else if (totalTrusted != null) {
            // Only the total is exact: "共 N 页" is a labelled qualifier, never "0 / M".
            state = FooterState.TOTAL_ONLY
            exactTotal = totalTrusted
            val totalLabel = "共 ${formatCount(totalTrusted)} 页"
            if (pct != null) {
                primary = pct
                candidate = totalLabel
                qualifierCarriesPages = true
                menu = "全书 $pct$SEPARATOR$totalLabel"
            } else {
                primary = totalLabel
                pagesShown = true
                menu = totalLabel
            }
            slider = fraction(info)
        } else if (request.counting) {
            // Waiting for whole-book counting: same-revision percentage plus "计页中" if it fits.
            state = FooterState.COUNTING
            if (pct != null) {
                primary = pct
                candidate = "计页中"
                menu = "全书 $pct${SEPARATOR}计页中"
            } else {
                primary = "计页中"
                menu = "计页中"
            }
            slider = fraction(info)
        } else if (chapter != null) {
            // Current chapter only: always labelled "本章", never posing as the whole book.
            state = FooterState.CHAPTER_ONLY
            val chapterLabel = "本章 ${formatCount(chapter.pageNumber)} / ${formatCount(chapter.pageCount)}"
            if (pct != null) {
                primary = pct
                candidate = chapterLabel
                qualifierCarriesPages = true
                menu = "全书 $pct$SEPARATOR$chapterLabel"
            } else {
                primary = chapterLabel
                pagesShown = true
                menu = chapterLabel
            }
            slider = fraction(info)
        } else {
            // Only the same-revision percentage is available (or a placeholder when even that is
            // unknown). Invalid/inconsistent page claims are withheld and flagged as a fallback.
            state = FooterState.PERCENT_ONLY
            primary = pct ?: NONE
            menu = "全书 ${pct ?: NONE}"
            slider = fraction(info)
            fallback = info.fallsBackToPercent || !layoutValid || claimsPageNumbers(info)
        }

        val secondary = qualifierFor(primary, candidate)
        if (qualifierCarriesPages) pagesShown = secondary != null
        val label = if (secondary != null) primary + SEPARATOR + secondary else primary
        // A dropped qualifier on a percentage primary means the footer is showing the percentage
        // because the page/reference/count qualifier did not fit.
        val fallbackToPercent = if (
            candidate != null && secondary == null && pct != null && primary == pct
        ) {
            true
        } else {
            fallback
        }

        // Number slot: stable width from tabular digit cells. The digit count is the largest this
        // state's page expression can reach (the known total, or the caller's floor when the
        // total is still unknown), so rotating page numbers never widens the slot.
        val digitWidth = request.digitGlyphWidthPx ?: measure("0")
        val commaWidth = measure(",")
        val digitFloor = request.minimumNumberSlotDigits
        fun slotNumberWidth(digitCount: Int): Float =
            digitWidth * digitCount.toFloat() + commaWidth * ((digitCount - 1) / 3).toFloat()

        val slot: Pair<Int, Float> = when (state) {
            FooterState.EXACT -> {
                val digits = maxOf(digitsOf(totalTrusted ?: 0L), digitFloor)
                digits to (2f * slotNumberWidth(digits) + measure(" / "))
            }
            FooterState.CURRENT_ONLY -> {
                val digits = maxOf(digitsOf(pageTrusted ?: 0L), digitFloor)
                digits to (measure("第 ") + slotNumberWidth(digits) + measure(" 页"))
            }
            FooterState.TOTAL_ONLY -> {
                val digits = maxOf(digitsOf(totalTrusted ?: 0L), digitFloor)
                digits to (measure("共 ") + slotNumberWidth(digits) + measure(" 页"))
            }
            FooterState.REFERENCE -> {
                val page = referencePage ?: 0L
                val total = referenceTotal
                if (total != null) {
                    val digits = maxOf(digitsOf(page), digitsOf(total), digitFloor)
                    digits to (measure("参考页 ") + 2f * slotNumberWidth(digits) + measure(" / "))
                } else {
                    val digits = maxOf(digitsOf(page), digitFloor)
                    digits to (measure("参考页 ") + slotNumberWidth(digits))
                }
            }
            FooterState.CHAPTER_ONLY -> {
                val digits = maxOf(digitsOf(chapter?.pageCount ?: 0L), digitFloor)
                digits to (measure("本章 ") + 2f * slotNumberWidth(digits) + measure(" / "))
            }
            FooterState.ESTIMATE -> {
                val estimate = request.estimate
                when {
                    estimate != null && estimate.totalPages != null -> {
                        val digits = maxOf(digitsOf(estimate.totalPages), digitFloor)
                        digits to (2f * measure("≈") + 2f * slotNumberWidth(digits) + measure(" / "))
                    }
                    estimate != null && estimate.currentPage != null -> {
                        val digits = maxOf(digitsOf(estimate.currentPage), digitFloor)
                        digits to (measure("≈") + slotNumberWidth(digits) + measure(" 页"))
                    }
                    else -> 0 to 0f
                }
            }
            else -> 0 to 0f
        }

        val primaryWidth = measure(primary)
        val labelWidth = measure(label)
        val remaining = available - primaryWidth - measure(SEPARATOR)
        val reservedHeader = if (request.reserveHeight) request.reservedArea.headerHeightPx else 0f
        val reservedFooter = if (request.reserveHeight) request.reservedArea.footerHeightPx else 0f
        val hints = FooterLayoutHints(
            availableWidthPx = available,
            primaryWidthPx = primaryWidth,
            labelWidthPx = labelWidth,
            headerReservedHeightPx = reservedHeader,
            footerReservedHeightPx = reservedFooter,
            reservedHeightPx = reservedHeader + reservedFooter,
            qualifierShown = secondary != null,
            qualifierWidthBudgetPx = if (remaining > 0f) remaining else 0f,
            minimumQualifierWidthPx = request.minimumQualifierWidthPx,
            numberSlotDigits = slot.first,
            numberSlotWidthPx = slot.second,
            tabularDigitWidthPx = digitWidth,
        )
        return FooterStatus(
            state = state,
            primaryText = primary,
            secondaryText = secondary,
            label = label,
            menuSummary = menu,
            sliderRatio = slider,
            retry = retry,
            canJumpExact = canJump,
            pageNumbersShown = pagesShown,
            fallbackToPercent = fallbackToPercent,
            approximate = approximate,
            page = exactPage,
            totalPages = exactTotal,
            referencePage = refPage,
            referenceTotalPages = refTotal,
            version = info.version,
            mode = mode,
            layoutHints = hints,
        )
    }

    /** Same-revision tail ratio used for slider positions without an exact page range. */
    private fun fraction(info: BookPageInfo): Float? =
        info.tailProgress.fraction?.toFloat()?.coerceIn(0f, 1f)

    /** Exact page range slider mapping: 0 -> first page, 1 -> last page. */
    private fun pageSlider(page: Long, total: Long): Float {
        if (total <= 1L) return 0f
        return ((page - 1L).toDouble() / (total - 1L).toDouble()).toFloat().coerceIn(0f, 1f)
    }

    private fun isEmptyBook(info: BookPageInfo): Boolean =
        info.isSealed && info.tailProgress.denominator == 0L

    /**
     * Whether H01's presentation claims page numbers (even if this status must withhold them
     * because of an invalid layout, version mismatch, wrong mode or dishonest display enum).
     */
    private fun claimsPageNumbers(info: BookPageInfo): Boolean {
        val global = info.globalProgress
        return global.page != null || global.totalPages != null || global.isReference ||
            info.display == ProgressDisplay.GLOBAL_PAGE ||
            info.display == ProgressDisplay.GLOBAL_RANGE ||
            info.display == ProgressDisplay.TOTAL_ONLY ||
            info.display == ProgressDisplay.REFERENCE_PAGE ||
            info.display == ProgressDisplay.CHAPTER_ONLY ||
            info.display == ProgressDisplay.PERCENT_FALLBACK
    }

    private fun percentText(percent: Double): String = String.format(Locale.ROOT, "%.1f%%", percent)

    /** Thousands-separated non-negative Long, locale-independent (pure JVM). */
    private fun formatCount(value: Long): String {
        val raw = value.toString()
        if (raw.length <= 3) return raw
        val builder = StringBuilder(raw.length + (raw.length - 1) / 3)
        val firstGroup = raw.length % 3
        if (firstGroup > 0) {
            builder.append(raw, 0, firstGroup)
            builder.append(',')
        }
        var index = firstGroup
        while (index < raw.length) {
            builder.append(raw, index, index + 3)
            index += 3
            if (index < raw.length) builder.append(',')
        }
        return builder.toString()
    }

    private fun digitsOf(value: Long): Int = if (value <= 0L) 1 else value.toString().length
}
