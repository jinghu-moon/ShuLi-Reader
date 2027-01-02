package reader.layout

/**
 * H01: how far a single page-information field can be trusted.
 *
 * - [EXACT]: from sealed/current-version facts for the field's own scope (a chapter page, an
 *   exact global page with a known prefix, an exact sealed total, a same-version percentage).
 * - [LOCAL]: only the currently indexed prefix/chapter is known (import in progress, or the
 *   text coordinate is still valid after a structure change but chapter resolution is local).
 * - [REFERENCE]: scroll-mode reference pagination from the same valid viewport; never a physical page.
 * - [UNKNOWN]: counting has not produced a reliable value (hole, out-of-range, no viewport).
 * - [IMPORTING]: the book is not sealed yet, so whole-book facts are withheld.
 */
enum class PageConfidence { EXACT, LOCAL, REFERENCE, UNKNOWN, IMPORTING }

/** Physical page turning versus continuous scrolling; scroll pages are only references. */
enum class PageReadingMode { PAGED, SCROLL }

/**
 * What a header/footer/menu may present as the primary progress state. The fields of
 * [BookPageInfo] remain available with their own confidence; this enum only names the allowed
 * presentation so callers never substitute chapter pages for missing global pages.
 */
enum class ProgressDisplay {
    /** Book not sealed yet; only indexed range is available. */
    IMPORTING,

    /** No usable page numbers: show percentage only. */
    PERCENT_ONLY,

    /** Scroll mode wanted a global page but has no valid viewport: fall back to percentage. */
    PERCENT_FALLBACK,

    /** Only the current chapter's page number/count are exact; global page is unknown. */
    CHAPTER_ONLY,

    /** Only the exact total page count is available; current global page is unknown. */
    TOTAL_ONLY,

    /** Exact current global page, total page count unknown/incomplete. */
    GLOBAL_PAGE,

    /** Exact current global page and exact total page count. */
    GLOBAL_RANGE,

    /** Scroll mode: a reference global page from the same valid viewport; label "参考页". */
    REFERENCE_PAGE,

    /** Sealed empty book: no page and no reading ratio other than 0%. */
    EMPTY_BOOK,
}

/**
 * Version material of one [BookPageInfo]. The resume anchor is tied to book/text revision and
 * structure, while layout-dependent page scopes and the screen-tail ratio belong to [layoutKey].
 * A blank [layoutKey] means no viewport/layout has been established yet.
 */
data class PageVersion(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
) {
    init {
        require(bookId.isNotBlank()) { "Page version requires a book id" }
        require(textRevision.isNotBlank()) { "Page version requires a text revision" }
        require(structureRevision.isNotBlank()) { "Page version requires a structure revision" }
    }
}

/**
 * Optional layout-local hint captured with the resume anchor: which visual line and intra-line
 * position held the anchor when the position was confirmed. It is a hint only; changing font
 * size/layout never rewrites the source anchor from the new screen.
 */
data class ScreenLineReference(
    val lineInPage: Int,
    val offsetInLine: Int = 0,
    val verticalOffsetPx: Int = 0,
) {
    init {
        require(lineInPage >= 0) { "lineInPage must be non-negative: $lineInPage" }
        require(offsetInLine >= 0) { "offsetInLine must be non-negative: $offsetInLine" }
        require(verticalOffsetPx >= 0) { "verticalOffsetPx must be non-negative: $verticalOffsetPx" }
    }
}

/**
 * The reading position to resume: original text revision, structure revision, absolute UTF-16
 * offset and affinity (N01-compatible source coordinates), plus an optional captured line hint.
 * It never contains a page number or a layout key, so re-typography preserves it.
 */
data class PageResumeAnchor(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val utf16: Long,
    val affinity: AnchorAffinity = AnchorAffinity.After,
    val firstLine: ScreenLineReference? = null,
) {
    init {
        require(bookId.isNotBlank()) { "Resume anchor requires a book id" }
        require(textRevision.isNotBlank()) { "Resume anchor requires a text revision" }
        require(structureRevision.isNotBlank()) { "Resume anchor requires a structure revision" }
        require(utf16 >= 0L) { "Resume anchor offset must be non-negative: $utf16" }
    }
}

/** A position in one text revision, used for the percentage numerator and denominator. */
data class PageSourcePoint(val textRevision: String, val utf16: Long) {
    init {
        require(textRevision.isNotBlank()) { "Source point requires a text revision" }
        require(utf16 >= 0L) { "Source point offset must be non-negative: $utf16" }
    }
}

/**
 * Screen-tail percentage (06 §1/§3, 01 §6.1). Whenever [numerator]/[denominator] are present
 * they share [textRevision], which equals the [BookPageInfo.version]'s text revision. The
 * fraction already reflects the display rules: single-page first open is 0%, a sealed last
 * page may be 100%, and an importing/unknown book never claims 100%. The explicit finish flag
 * is not an input to this ratio (N06 keeps it separate).
 */
data class TailProgress(
    /** Text revision shared by [numerator] and [denominator]; null when no ratio is available. */
    val textRevision: String?,
    val numerator: Long?,
    val denominator: Long?,
    /** Display ratio in 0.0..1.0 after the N06 rules, or null when unknown/not displayable. */
    val fraction: Double?,
    val confidence: PageConfidence,
    /** Whether the whole content is sealed; while false no 100% claim is possible. */
    val sealed: Boolean,
) {
    init {
        require(numerator == null || numerator >= 0L) { "Tail numerator must be non-negative" }
        require(denominator == null || denominator >= 0L) { "Tail denominator must be non-negative" }
        require(fraction == null || fraction in 0.0..1.0) { "Tail fraction must be in 0.0..1.0: $fraction" }
        if (textRevision == null) {
            require(numerator == null && denominator == null) {
                "A tail ratio without a text revision cannot carry a numerator/denominator"
            }
        } else {
            require(numerator != null && denominator != null) {
                "A tail ratio with a text revision must carry both numerator and denominator"
            }
        }
        require(fraction != null || textRevision == null) { "A tail fraction requires a text revision" }
        require(fraction != 1.0 || sealed) { "100% requires sealed content" }
        if (numerator != null && denominator != null && denominator > 0L && fraction != null) {
            val expected = numerator.toDouble() / denominator.toDouble()
            require(kotlin.math.abs(fraction - expected) <= 1e-12) {
                "Tail fraction $fraction must equal $numerator/$denominator in $textRevision"
            }
        }
    }

    /** True only when numerator and denominator are present and share [textRevision]. */
    val hasSameRevisionRatio: Boolean
        get() = textRevision != null && numerator != null && denominator != null

    /** 0.0..100.0, or null when no percentage can be displayed. */
    val percent: Double? get() = fraction?.times(100.0)

    /** True only for a legitimately sealed 100% (never importing, unknown, or first screen). */
    val isHundredPercent: Boolean get() = fraction == 1.0
}

/**
 * Current chapter's page information for the current layout only. A zero-page chapter or an
 * unknown count is represented by the absence of this object plus an explicit confidence on
 * [BookPageInfo.chapterConfidence], never by a fabricated page 0 of 0.
 */
data class ChapterPageProgress(
    val chapterIndex: Int,
    /** 0-based page index within the chapter. */
    val pageInChapter: Long,
    /** 1-based page number within the chapter. */
    val pageNumber: Long,
    val pageCount: Long,
) {
    init {
        require(chapterIndex >= 0) { "Chapter index must be non-negative: $chapterIndex" }
        require(pageInChapter >= 0L) { "Chapter page index must be non-negative: $pageInChapter" }
        require(pageCount >= 1L) { "Chapter page count must be positive: $pageCount" }
        require(pageNumber == pageInChapter + 1L) { "Chapter page number must be 1-based" }
        require(pageNumber in 1L..pageCount) { "Chapter page $pageNumber out of 1..$pageCount" }
    }

    /** 0.0..1.0 page progress within the current chapter. */
    val fraction: Double get() = pageNumber.toDouble() / pageCount.toDouble()

    /** 0.0..100.0 page progress within the current chapter. */
    val percent: Double get() = fraction * 100.0
    val isFirstPage: Boolean get() = pageInChapter == 0L
    val isLastPage: Boolean get() = pageNumber == pageCount
}

/**
 * Whole-book page information. [page] is exact only when the current chapter's page and all
 * preceding chapter counts are known in this layout; [totalPages] is exact only for a sealed,
 * complete index. In scroll mode both are reference values from the same valid viewport.
 */
data class GlobalPageProgress(
    /** 1-based global page, or null when unknown/withheld. */
    val page: Long?,
    /** Exact/reference total pages, or null when unknown/withheld. */
    val totalPages: Long?,
    val confidence: PageConfidence,
    val totalConfidence: PageConfidence,
    /** True only for scroll-mode reference pagination (must be labelled "参考页"). */
    val isReference: Boolean,
) {
    init {
        require(page == null || page >= 1L) { "Global page must be 1-based: $page" }
        require(totalPages == null || totalPages >= 0L) { "Total pages must be non-negative: $totalPages" }
        if (page != null && totalPages != null) {
            require(page <= totalPages) { "Global page $page exceeds total $totalPages" }
        }
        if (isReference) {
            require(page != null && confidence == PageConfidence.REFERENCE) {
                "A reference global page requires a page and REFERENCE confidence"
            }
        }
    }

    val pageIsExact: Boolean get() = page != null && confidence == PageConfidence.EXACT && !isReference
    val totalIsExact: Boolean get() = totalPages != null && totalConfidence == PageConfidence.EXACT && !isReference
}

/**
 * One immutable snapshot shared by header, footer, menu and drag preview (06 §3). The resume
 * anchor, screen-tail ratio, chapter page scope and global page scope are separate fields with
 * their own confidence; [display] names the allowed primary presentation.
 */
data class BookPageInfo(
    val version: PageVersion,
    val mode: PageReadingMode,
    /** True only when the layout is marked valid and [PageVersion.layoutKey] is present. */
    val layoutValid: Boolean,
    /** True when the book's content is sealed (no more text is being imported). */
    val isSealed: Boolean,
    /** Position to resume: never derived from the current screen's tail. */
    val resumeAnchor: PageResumeAnchor,
    val resumeConfidence: PageConfidence,
    val tailProgress: TailProgress,
    /** Current chapter page scope for this layout; null unless page and count are known. */
    val chapterProgress: ChapterPageProgress?,
    /** Confidence for the chapter scope; carries UNKNOWN/IMPORTING even when the object is null. */
    val chapterConfidence: PageConfidence,
    val globalProgress: GlobalPageProgress,
    /** Explicit N06 finish event; independent from the percentage. */
    val isFinished: Boolean,
    val display: ProgressDisplay,
    /** True when supplied source points and the page index agree with [version]. */
    val versionConsistent: Boolean,
) {
    val percent: Double? get() = tailProgress.percent
    val globalPage: Long? get() = globalProgress.page
    val totalPages: Long? get() = globalProgress.totalPages
    val globalPageIsReference: Boolean get() = globalProgress.isReference
    val fallsBackToPercent: Boolean get() = display == ProgressDisplay.PERCENT_FALLBACK
}

/**
 * Inputs to [BookPageInfoFactory] for one snapshot. All positions are original-text UTF-16
 * coordinates for [version]'s text revision. [pageIndex] must describe the same layout key as
 * [version]; if its current-chapter count disagrees with [chapterPageCount], global page/total
 * are withheld and [BookPageInfo.versionConsistent] is false.
 */
data class BookPageInfoRequest(
    val version: PageVersion,
    val mode: PageReadingMode,
    val resumeAnchor: PageResumeAnchor,
    val layoutValid: Boolean,
    val sealed: Boolean,
    /** Known effective total length of the text revision, or null while unknown. */
    val totalLength: PageSourcePoint?,
    /** Visible screen tail boundary, or null when no valid screen exists. */
    val tail: PageSourcePoint?,
    val firstScreenOfBook: Boolean = false,
    val lastScreenOfBook: Boolean = false,
    /** Explicit finish event, separate from percentage. */
    val explicitlyFinished: Boolean = false,
    val chapterIndex: Int? = null,
    val pageInChapter: Long? = null,
    /** Current layout's chapter page count; null means unknown (0 is valid for a zero-page chapter). */
    val chapterPageCount: Long? = null,
    /** H02 prefix index for the same layout; null means no global page knowledge. */
    val pageIndex: PageProgressIndex? = null,
    /** Scroll-mode reference global page (1-based) from the same valid viewport, if any. */
    val scrollReferencePage: Long? = null,
    val scrollReferenceTotalPages: Long? = null,
) {
    init {
        require(chapterIndex == null || chapterIndex >= 0) { "Chapter index must be non-negative: $chapterIndex" }
        require(pageInChapter == null || pageInChapter >= 0L) { "Page-in-chapter must be non-negative: $pageInChapter" }
        require(chapterPageCount == null || chapterPageCount >= 0L) {
            "Chapter page count must be non-negative or unknown: $chapterPageCount"
        }
        require(scrollReferencePage == null || scrollReferencePage >= 1L) {
            "Scroll reference page must be 1-based: $scrollReferencePage"
        }
        require(scrollReferenceTotalPages == null || scrollReferenceTotalPages >= 0L) {
            "Scroll reference total must be non-negative: $scrollReferenceTotalPages"
        }
        require(scrollReferencePage != null || scrollReferenceTotalPages == null) {
            "Scroll reference total requires a reference page"
        }
        if (scrollReferencePage != null && scrollReferenceTotalPages != null) {
            require(scrollReferencePage <= scrollReferenceTotalPages) {
                "Scroll reference page $scrollReferencePage exceeds total $scrollReferenceTotalPages"
            }
        }
        if (totalLength != null && tail != null && totalLength.textRevision == tail.textRevision) {
            require(tail.utf16 <= totalLength.utf16) {
                "Tail ${tail.utf16} exceeds total length ${totalLength.utf16} in ${totalLength.textRevision}"
            }
        }
    }
}

/**
 * Builds one immutable [BookPageInfo] from per-scope inputs. Pure JVM: it never looks at UI,
 * fonts or chapter text. The rules follow 06 §1/§3, 01 §6.1 and N05/N06:
 *  - the resume anchor is validated against book/text revision and copied unchanged (never
 *    recomputed from the screen tail); a structure revision change downgrades only its confidence
 *    to [PageConfidence.LOCAL] and keeps the source coordinate;
 *  - the percentage uses only same-revision numerator/denominator and the first-screen/last-
 *    screen/import rules. 100% requires sealed content whose tail reaches the sealed end; the
 *    explicit finish flag is separate and never rewrites the ratio;
 *  - chapter pages use the current layout's count (or the index's same-layout count when the
 *    local count is absent); zero-page/out-of-range/unknown chapters yield null + confidence;
 *  - the global page needs the same layout's known prefix and current page; the total needs a
 *    sealed, complete, agreeing index. Holes, overflow and index disagreements are withheld;
 *  - scroll mode pitches only a reference page for a valid viewport and otherwise falls back to
 *    the percentage.
 */
object BookPageInfoFactory {
    fun create(request: BookPageInfoRequest): BookPageInfo {
        val version = request.version
        val anchor = request.resumeAnchor
        require(anchor.bookId == version.bookId) {
            "Resume anchor book ${anchor.bookId} does not match ${version.bookId}"
        }
        require(anchor.textRevision == version.textRevision) {
            "Resume anchor revision ${anchor.textRevision} does not match ${version.textRevision}"
        }

        val layoutValid = request.layoutValid && version.layoutKey.isNotBlank()
        val sourcePointsConsistent =
            (request.totalLength == null || request.totalLength.textRevision == version.textRevision) &&
                (request.tail == null || request.tail.textRevision == version.textRevision)
        val tailProgress = buildTailProgress(request)
        val resumeConfidence = if (anchor.structureRevision == version.structureRevision) {
            PageConfidence.EXACT
        } else {
            PageConfidence.LOCAL
        }

        val index = request.pageIndex
        val chapterIndex = request.chapterIndex
        val explicitCount = request.chapterPageCount
        val indexCount = if (index != null && chapterIndex != null && chapterIndex in 0 until index.chapterCount) {
            index.chapterCount(chapterIndex)
        } else {
            null
        }
        // An index that omits the current chapter or disagrees with the current layout's count
        // must not publish global page/total facts, even when its own prefix looks complete.
        val indexAgrees = when {
            index == null -> true
            chapterIndex == null -> true
            chapterIndex >= index.chapterCount -> false
            else -> explicitCount == null || indexCount == null || indexCount == explicitCount
        }

        val chapter = buildChapterProgress(request, layoutValid, indexCount, explicitCount)
        val chapterConfidence = chapterConfidenceOf(request, layoutValid, chapter, explicitCount, indexCount)
        val global = buildGlobalProgress(request, layoutValid, chapter, indexAgrees, indexCount)

        val totalLength = request.totalLength
        val emptyBook = request.sealed &&
            totalLength != null &&
            totalLength.textRevision == version.textRevision &&
            totalLength.utf16 == 0L

        val display = when {
            emptyBook -> ProgressDisplay.EMPTY_BOOK
            !request.sealed -> ProgressDisplay.IMPORTING
            request.mode == PageReadingMode.SCROLL -> when {
                !layoutValid -> ProgressDisplay.PERCENT_FALLBACK
                global.isReference -> ProgressDisplay.REFERENCE_PAGE
                else -> ProgressDisplay.PERCENT_ONLY
            }
            !layoutValid -> ProgressDisplay.PERCENT_ONLY
            global.page != null && global.totalPages != null -> ProgressDisplay.GLOBAL_RANGE
            global.page != null -> ProgressDisplay.GLOBAL_PAGE
            global.totalPages != null -> ProgressDisplay.TOTAL_ONLY
            chapter != null -> ProgressDisplay.CHAPTER_ONLY
            else -> ProgressDisplay.PERCENT_ONLY
        }

        return BookPageInfo(
            version = version,
            mode = request.mode,
            layoutValid = layoutValid,
            isSealed = request.sealed,
            resumeAnchor = anchor,
            resumeConfidence = resumeConfidence,
            tailProgress = tailProgress,
            chapterProgress = chapter,
            chapterConfidence = chapterConfidence,
            globalProgress = global,
            isFinished = request.explicitlyFinished,
            display = display,
            versionConsistent = sourcePointsConsistent && indexAgrees,
        )
    }

    private fun buildTailProgress(request: BookPageInfoRequest): TailProgress {
        val revision = request.version.textRevision
        val total = request.totalLength
        val tail = request.tail
        val sealed = request.sealed
        val totalSame = total != null && total.textRevision == revision
        val tailSame = tail != null && tail.textRevision == revision

        // Sealed empty book: denominator zero, no readable progress. It is 0% (finish is a
        // separate flag), never an automatic 100%.
        if (sealed && totalSame && total.utf16 == 0L) {
            return TailProgress(
                textRevision = revision,
                numerator = 0L,
                denominator = 0L,
                fraction = 0.0,
                confidence = PageConfidence.EXACT,
                sealed = true,
            )
        }

        if (totalSame && tailSame) {
            val denominator = total.utf16
            val tailOffset = tail.utf16
            if (sealed) {
                val (numerator, fraction) = when {
                    // Single-page first open (even if it is also the last page) stays at 0%.
                    request.firstScreenOfBook -> 0L to 0.0
                    // Sealed and the tail reached the sealed end: a legitimate 100%.
                    request.lastScreenOfBook || tailOffset >= denominator -> denominator to 1.0
                    else -> tailOffset to tailOffset.toDouble() / denominator.toDouble()
                }
                return TailProgress(revision, numerator, denominator, fraction, PageConfidence.EXACT, true)
            }
            return when {
                // First screen of an importing book: 0% of the indexed prefix.
                request.firstScreenOfBook ->
                    TailProgress(revision, 0L, denominator, 0.0, PageConfidence.LOCAL, false)
                // At the indexed end, but the text is not sealed: never claim 100%.
                tailOffset >= denominator ->
                    TailProgress(null, null, null, null, PageConfidence.IMPORTING, false)
                else -> TailProgress(
                    textRevision = revision,
                    numerator = tailOffset,
                    denominator = denominator,
                    fraction = tailOffset.toDouble() / denominator.toDouble(),
                    confidence = PageConfidence.LOCAL,
                    sealed = false,
                )
            }
        }

        val mismatched = (total != null && !totalSame) || (tail != null && !tailSame)
        val confidence = when {
            mismatched -> PageConfidence.UNKNOWN
            !sealed -> PageConfidence.IMPORTING
            else -> PageConfidence.UNKNOWN
        }
        return TailProgress(
            textRevision = null,
            numerator = null,
            denominator = null,
            fraction = null,
            confidence = confidence,
            sealed = sealed,
        )
    }

    private fun buildChapterProgress(
        request: BookPageInfoRequest,
        layoutValid: Boolean,
        indexCount: Long?,
        explicitCount: Long?,
    ): ChapterPageProgress? {
        if (request.mode != PageReadingMode.PAGED || !layoutValid) return null
        val chapterIndex = request.chapterIndex ?: return null
        val pageInChapter = request.pageInChapter ?: return null
        val count = explicitCount ?: indexCount ?: return null
        if (count <= 0L || pageInChapter >= count) return null
        return ChapterPageProgress(
            chapterIndex = chapterIndex,
            pageInChapter = pageInChapter,
            pageNumber = pageInChapter + 1L,
            pageCount = count,
        )
    }

    private fun chapterConfidenceOf(
        request: BookPageInfoRequest,
        layoutValid: Boolean,
        chapter: ChapterPageProgress?,
        explicitCount: Long?,
        indexCount: Long?,
    ): PageConfidence {
        if (chapter != null) return PageConfidence.EXACT
        if (request.mode != PageReadingMode.PAGED || !layoutValid) return PageConfidence.UNKNOWN
        if (request.chapterIndex == null || request.pageInChapter == null) {
            return if (request.sealed) PageConfidence.UNKNOWN else PageConfidence.IMPORTING
        }
        val count = explicitCount ?: indexCount
        if (count == null) {
            // The chapter page count is not resolved yet: while importing that is an import state.
            return if (request.sealed) PageConfidence.UNKNOWN else PageConfidence.IMPORTING
        }
        // A known count with zero pages or an out-of-range page is an invalid/unknown current page.
        return PageConfidence.UNKNOWN
    }

    private fun buildGlobalProgress(
        request: BookPageInfoRequest,
        layoutValid: Boolean,
        chapter: ChapterPageProgress?,
        indexAgrees: Boolean,
        indexCount: Long?,
    ): GlobalPageProgress {
        if (request.mode == PageReadingMode.SCROLL) {
            if (!layoutValid || request.scrollReferencePage == null) {
                val confidence = if (request.sealed) PageConfidence.UNKNOWN else PageConfidence.IMPORTING
                return GlobalPageProgress(null, null, confidence, confidence, isReference = false)
            }
            return GlobalPageProgress(
                page = request.scrollReferencePage,
                totalPages = request.scrollReferenceTotalPages,
                confidence = PageConfidence.REFERENCE,
                totalConfidence = if (request.scrollReferenceTotalPages != null) {
                    PageConfidence.REFERENCE
                } else {
                    PageConfidence.UNKNOWN
                },
                isReference = true,
            )
        }

        if (!layoutValid || !request.sealed) {
            val confidence = if (request.sealed) PageConfidence.UNKNOWN else PageConfidence.IMPORTING
            return GlobalPageProgress(null, null, confidence, confidence, isReference = false)
        }

        val index = request.pageIndex
        val chapterIndex = request.chapterIndex
        val page: Long? = if (
            indexAgrees && chapter != null && index != null && chapterIndex != null &&
            chapterIndex in 0 until index.chapterCount
        ) {
            if (indexCount != null) {
                index.globalPageOf(chapterIndex, chapter.pageInChapter)
            } else {
                // The index has not recorded this chapter yet, but its known prefix plus this
                // layout's chapter count and page are enough for an exact current global page.
                val prefix = index.prefixBefore(chapterIndex)
                if (prefix == null) {
                    null
                } else {
                    try {
                        Math.addExact(prefix, Math.addExact(chapter.pageInChapter, 1L))
                    } catch (_: ArithmeticException) {
                        null
                    }
                }
            }
        } else {
            null
        }
        val totalPages: Long? = if (indexAgrees && index != null && index.isComplete) index.totalPages else null
        return GlobalPageProgress(
            page = page,
            totalPages = totalPages,
            confidence = if (page != null) PageConfidence.EXACT else PageConfidence.UNKNOWN,
            totalConfidence = if (totalPages != null) PageConfidence.EXACT else PageConfidence.UNKNOWN,
            isReference = false,
        )
    }
}
