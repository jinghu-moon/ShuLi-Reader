package com.shuli.reader.ui.reader

import reader.layout.ChapterTextSource
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.ParagraphBreakPlan
import reader.layout.ParagraphLineRange
import reader.layout.ParagraphLineSink
import reader.layout.ParagraphLineStreamSession
import reader.layout.TextLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V03 continuous scrolling core (pure Kotlin, JVM-testable; no Android/Compose types).
 *
 * Design:
 *  - **Finite line groups.** A giant paragraph/chapter is streamed through the L04/L05
 *    [ParagraphLineStreamSession] with `retainLines = false` and `visibleLines = null`; the
 *    session only receives [ParagraphLineRange]s. Ranges are cut into groups of at most
 *    [ContinuousScrollSession.groupSize] lines as they are produced, so a group carries exactly
 *    its own frozen line plan (never a whole-paragraph line array). Groups are discovered
 *    lazily, only as far ahead as two viewports plus the materialisation buffer.
 *  - **Only visible lines materialise glyph data.** A group's [ScrollLineGroup.displayLines]
 *    holds frozen [TextLine]s only while the group is inside the materialisation window around
 *    the viewport; elsewhere it is null and the group is evicted. Display lines are replayed
 *    from the recorded line plan ([ParagraphBreakPlan.materialize] →
 *    `ParagraphLayouter.materializePlannedLines`), so the scroll path never calls the
 *    whole-paragraph `ParagraphLayouter.layout` (`wholeParagraphLayouts == 0`).
 *  - **Stable source anchor, not an index or a bare pixel offset.** The reading anchor is the
 *    first visible line's chapter-relative source start plus how much of that line's box is
 *    above the viewport top, together with the stable group key (layout/version, chapter,
 *    paragraph, paragraph start, line index, source start). Prepending earlier groups, layout
 *    rebuilds and reopen never change the anchor's source position; restore resolves by group
 *    key for the same layout and by source position for a different layout.
 *  - **Paging by real line bottoms and paragraph spacing.** [pageForward] moves to the bottom
 *    of the last fully visible line box; [pageBackward] snaps to a line box top; the paragraph
 *    gap belongs to the first line box of a paragraph.
 *  - **Continuous chapter splice with navigation.** Discovery continues from the last paragraph
 *    of one chapter into the first paragraph of the next (empty chapters are skipped), while
 *    [jumpToChapter] keeps explicit previous/next/TOC navigation available.
 *
 * Memory boundary: the retained *line plan* per group is at most `groupSize` ranges, glyph
 * lines exist only in the viewport window, and paragraph text is kept in a small LRU bounded by
 * [maxRetainedParagraphTexts]. The discovered group directory grows only with content actually
 * reached (one descriptor per `groupSize` lines) — a whole-paragraph array of line ranges or
 * glyph boxes is never built.
 */
class ScrollBook(
    val chapters: List<ChapterTextSource>,
    val textRevision: String = "rev",
    val structureRevision: String = "structure",
)

/** Immutable effective layout description. [stableKey] is the identity of a layout version. */
data class ScrollLayoutSpec(
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
    val lineHeightPx: Float,
    val titleLineHeightPx: Float,
    val paragraphSpacingPx: Float,
    val titleSpacingAfterPx: Float,
) {
    init {
        require(lineHeightPx > 0f) { "lineHeightPx must be positive" }
        require(titleLineHeightPx > 0f) { "titleLineHeightPx must be positive" }
        require(paragraphSpacingPx >= 0f) { "paragraphSpacingPx must not be negative" }
        require(titleSpacingAfterPx >= 0f) { "titleSpacingAfterPx must not be negative" }
    }

    fun stableKey(): String =
        "$textRevision|$structureRevision|$layoutKey|$lineHeightPx|$titleLineHeightPx|" +
            "$paragraphSpacingPx|$titleSpacingAfterPx"
}

/**
 * Stable identity of one line group. It is derived from the source and layout, never from the
 * list position: [layoutKey] is the full [ScrollLayoutSpec.stableKey], [paragraphStartOffset]
 * and [firstLineSourceStart] are chapter-relative UTF-16 offsets.
 */
data class ScrollGroupKey(
    val layoutKey: String,
    val chapterOrder: Int,
    val chapterId: String,
    val paragraphIndex: Int,
    val paragraphStartOffset: Int,
    val isTitle: Boolean,
    val firstLineIndex: Int,
    val firstLineSourceStart: Int,
) {
    fun stableString(): String =
        "$layoutKey|$chapterOrder|$chapterId|$paragraphIndex|$paragraphStartOffset|$isTitle|" +
            "$firstLineIndex|$firstLineSourceStart"
}

/**
 * One finite line group. [ranges] and [displayLines] describe only this group's lines (at most
 * `groupSize`); there is never a whole-paragraph line array. [displayLines] is non-null only
 * while the group is inside the materialisation window around the viewport.
 *
 * Geometry: the paragraph gap [gapBeforePx] is part of the first line's box, so
 * line i's box top in the group is `gapBeforePx + i * lineHeightPx` (i.e. 0 for i = 0) and its
 * box bottom is `gapBeforePx + (i + 1) * lineHeightPx`; the group height is
 * `gapBeforePx + lineCount * lineHeightPx`.
 */
data class ScrollLineGroup(
    val key: ScrollGroupKey,
    val chapterIndex: Int,
    val paragraphIndex: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
    val lineCount: Int,
    val gapBeforePx: Float,
    val lineHeightPx: Float,
    val ranges: List<ParagraphLineRange>,
    val displayLines: List<TextLine>? = null,
    val materialized: Boolean = false,
) {
    val heightPx: Float get() = gapBeforePx + lineHeightPx * lineCount
    val stableKey: String get() = key.stableString()

    /** Top of the line's box (the paragraph gap is part of the first line's box). */
    fun lineBoxTopInGroup(lineInGroup: Int): Float =
        if (lineInGroup == 0) 0f else gapBeforePx + lineInGroup * lineHeightPx

    fun lineBoxHeightInGroup(lineInGroup: Int): Float =
        if (lineInGroup == 0) gapBeforePx + lineHeightPx else lineHeightPx

    /** Top of the line's glyph box (below the paragraph gap for the first line). */
    fun lineTextTopInGroup(lineInGroup: Int): Float = gapBeforePx + lineInGroup * lineHeightPx
}

/**
 * Source-based reading anchor: the first visible line and how much of its box is above the
 * viewport top. Never a list index or a bare pixel offset.
 *
 * [intraLineOffsetPx] lies in `[0, lineBoxHeight)`; for a paragraph's first line the box height
 * includes its paragraph gap, so an offset inside the gap is representable and restored exactly.
 */
data class ScrollAnchor(
    val layoutKey: String,
    val chapterOrder: Int,
    val chapterId: String,
    val paragraphIndex: Int,
    val paragraphStartOffset: Int,
    val isTitle: Boolean,
    val lineIndex: Int,
    val lineInGroup: Int,
    val groupKey: ScrollGroupKey?,
    val sourceStart: Int,
    val sourceEnd: Int,
    val intraLineOffsetPx: Float,
)

data class ScrollVisibleLine(
    val chapterOrder: Int,
    val chapterId: String,
    val paragraphIndex: Int,
    val lineIndex: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
    val isTitle: Boolean,
    val groupKey: ScrollGroupKey,
    val lineInGroup: Int,
    val boxTopInViewportPx: Float,
    val boxBottomInViewportPx: Float,
    val textTopInViewportPx: Float,
    val boxHeightPx: Float,
)

data class ScrollStats(
    val openedParagraphs: Int = 0,
    val discoveredGroups: Int = 0,
    val materializedGroups: Int = 0,
    val materializedLines: Int = 0,
    val retainedRangeLines: Int = 0,
    val materializedGroupsPeak: Int = 0,
    val materializedLinesPeak: Int = 0,
    val workingSetLinesPeak: Int = 0,
    val groupBuilds: Long = 0L,
    val paragraphStreams: Long = 0L,
    val wholeParagraphLayouts: Int = 0,
    val evictions: Long = 0L,
    val prepends: Long = 0L,
    val readParagraphCalls: Int = 0,
    val charsRead: Long = 0L,
    val retainedTextChars: Int = 0,
    val layoutRebuilds: Long = 0L,
    val reusedOldLayoutGroups: Int = 0,
)

/**
 * V03 continuous-scroll session. All work is triggered by viewport movement or explicit
 * navigation; the session never builds a chapter-wide or paragraph-wide line array.
 */
class ContinuousScrollSession(
    private val book: ScrollBook,
    initialLayout: ScrollLayoutSpec,
    private var bodyConfig: LayoutConfig,
    private var titleConfig: LayoutConfig,
    private var metrics: GlyphMetrics,
    viewportHeightPx: Float,
    val groupSize: Int = DEFAULT_GROUP_SIZE,
    private val bufferGroups: Int = DEFAULT_BUFFER_GROUPS,
    private val startChapterOrder: Int? = null,
    private val startParagraphIndex: Int = 0,
    private val windowCodePoints: Int = DEFAULT_WINDOW_CODE_POINTS,
    private val maxRetainedParagraphTexts: Int = 3,
    private var titleMetrics: GlyphMetrics = metrics,
) {
    init {
        require(groupSize in 1..64) { "groupSize must be in 1..64" }
        require(bufferGroups >= 0) { "bufferGroups must not be negative" }
        require(viewportHeightPx > 0f) { "viewportHeightPx must be positive" }
        require(windowCodePoints >= 8) { "windowCodePoints must be at least 8" }
        require(maxRetainedParagraphTexts >= 1) { "maxRetainedParagraphTexts must be positive" }
    }

    var layout: ScrollLayoutSpec = initialLayout
        private set
    var viewportHeightPx: Float = viewportHeightPx
        private set

    private data class ParagraphId(val chapterIndex: Int, val paragraphIndex: Int)
    private data class LinePos(val gi: Int, val li: Int)

    private val ordered = book.chapters.sortedBy { it.order }

    /** Cheap paragraph start metadata, same `len + 1` separator convention as P03. */
    private val paragraphStarts: Array<IntArray> = Array(ordered.size) { ci ->
        val src = ordered[ci]
        IntArray(src.paragraphCount).also { starts ->
            var cursor = 0
            for (i in 0 until src.paragraphCount) {
                starts[i] = cursor
                cursor += src.paragraphLength(i) + 1
            }
        }
    }
    private val chapterContentChars: IntArray = IntArray(ordered.size) { ci ->
        val src = ordered[ci]
        if (src.paragraphCount == 0) 0
        else paragraphStarts[ci][src.paragraphCount - 1] + src.paragraphLength(src.paragraphCount - 1)
    }

    private val groupList = ArrayList<ScrollLineGroup>()
    val groups: List<ScrollLineGroup> get() = groupList

    var anchor: ScrollAnchor? = null
        private set

    private val textCache = LinkedHashMap<ParagraphId, String>(8, 0.75f, true)

    private var currentCursor: ParagraphCursor? = null
    private var opened = false

    /** First discovered paragraph (prepend frontier). */
    private var frontChapterIdx = 0
    private var frontParagraphIdx = 0

    /** Current forward position: the paragraph being scanned, or the next one to scan. */
    private var forwardChapterIdx = 0
    private var forwardParagraphIdx = 0

    // Evidence counters.
    private var groupBuilds = 0L
    private var paragraphStreams = 0L
    private var evictions = 0L
    private var prepends = 0L
    private var readCalls = 0
    private var charsRead = 0L
    private var layoutRebuilds = 0L
    private var materializedGroupsPeak = 0
    private var materializedLinesPeak = 0
    private var workingSetLinesPeak = 0
    private var opLines = 0
    private var wholeParagraphLayouts = 0

    private val firstChapterIndex: Int = (startChapterOrder
        ?: ordered.firstOrNull()?.order ?: 0).let { order ->
        ordered.indexOfFirst { it.order == order }.coerceAtLeast(0)
    }

    // ---------------------------------------------------------------------------------------
    // Public viewport API
    // ---------------------------------------------------------------------------------------

    /** Opens at [anchor] or at the configured start paragraph. Idempotent after the first call. */
    fun open(anchor: ScrollAnchor? = null) {
        if (opened) return
        opened = true
        opLines = 0
        try {
            if (ordered.isEmpty()) {
                this.anchor = null
                return
            }
            if (anchor == null) {
                val startCi = firstChapterIndex.coerceIn(0, ordered.size - 1)
                val startPi = startParagraphIndex.coerceAtLeast(0)
                resetDiscovery(startCi, startPi)
                this.anchor = if (discoverNextGroup()) anchorFor(groupList.first(), 0, 0f) else null
                if (this.anchor != null) refreshWindowInternal()
                return
            }
            val sameLayout = anchor.layoutKey == layout.stableKey()
            val ci = chapterIndexOf(anchor)
            val startCi = if (ci >= 0) ci else ordered.lastIndex
            val src = ordered[startCi]
            if (src.paragraphCount == 0) {
                this.anchor = null
                return
            }
            val startPi = when {
                ci < 0 -> 0
                sameLayout -> anchor.paragraphIndex.coerceIn(0, src.paragraphCount - 1)
                else -> paragraphIndexForSource(startCi, anchor.sourceStart)
            }
            val pStart = paragraphStarts[startCi][startPi]
            val rel = (anchor.sourceStart - pStart).coerceIn(0, max(0, src.paragraphLength(startPi)))
            resetDiscovery(startCi, startPi)
            val resolved = discoverToLine(
                chapterIdx = startCi,
                paragraphIndex = startPi,
                rel = rel,
                intraLineOffsetPx = if (sameLayout) anchor.intraLineOffsetPx else 0f,
                byKey = if (sameLayout) anchor.groupKey else null,
                savedLineInGroup = anchor.lineInGroup,
            )
            this.anchor = resolved ?: groupList.firstOrNull()?.let { anchorFor(it, 0, 0f) }
            if (groupList.isNotEmpty()) refreshWindowInternal()
        } finally {
            finishOp()
        }
    }

    /** Restores a saved anchor on a fresh session. */
    fun restore(anchor: ScrollAnchor) = open(anchor)

    /** Releases every discovered group and glyph line; the reading anchor is retained for [reopen]. */
    fun close() {
        groupList.clear()
        currentCursor = null
        textCache.clear()
        opened = false
    }

    /** A fresh session (no groups/text/materialised lines) restored at the current anchor. */
    fun reopen(): ContinuousScrollSession {
        val saved = anchor
        val next = ContinuousScrollSession(
            book = book,
            initialLayout = layout,
            bodyConfig = bodyConfig,
            titleConfig = titleConfig,
            metrics = metrics,
            viewportHeightPx = viewportHeightPx,
            groupSize = groupSize,
            bufferGroups = bufferGroups,
            startChapterOrder = startChapterOrder,
            startParagraphIndex = startParagraphIndex,
            windowCodePoints = windowCodePoints,
            maxRetainedParagraphTexts = maxRetainedParagraphTexts,
            titleMetrics = titleMetrics,
        )
        if (saved != null) next.open(saved) else next.open()
        return next
    }

    fun setViewportHeight(px: Float) {
        require(px > 0f) { "viewportHeightPx must be positive: $px" }
        viewportHeightPx = px
    }

    /** Recomputes the materialised window around the current viewport. */
    fun refreshWindow() {
        if (!opened) return
        opLines = 0
        try {
            refreshWindowInternal()
        } finally {
            finishOp()
        }
    }

    /** Index of the anchor group in the currently discovered list (by stable key, not cached). */
    fun anchorGroupIndex(): Int {
        val key = anchor?.groupKey ?: return -1
        return groupList.indexOfFirst { it.key == key }
    }

    /** Pixel offset of the viewport top inside the anchor group. */
    fun anchorOffsetInGroupPx(): Float {
        val a = anchor ?: return 0f
        val g = groupList.getOrNull(anchorGroupIndex()) ?: return 0f
        return g.lineBoxTopInGroup(a.lineInGroup.coerceIn(0, g.lineCount - 1)) +
            a.intraLineOffsetPx.coerceIn(0f, g.lineBoxHeightInGroup(a.lineInGroup.coerceIn(0, g.lineCount - 1)))
    }

    /**
     * Continuous scroll by [deltaPx] (positive moves the viewport down). Movement follows the
     * real line boxes; at the end of the book it clamps on the last line instead of inventing
     * content. At the discovery frontier upward movement prepends earlier paragraphs, keeping
     * the same source anchor.
     */
    fun scrollByPx(deltaPx: Float): Boolean {
        if (!opened || anchor == null) return false
        opLines = 0
        try {
            val moved = scrollByPxInternal(deltaPx)
            refreshWindowInternal()
            return moved
        } finally {
            finishOp()
        }
    }

    /**
     * One forward screen: the new viewport top is the bottom of the last line box that was
     * fully visible, so the next screen starts at the very next line box and never cuts/skips
     * a line. Paragraph gaps are part of the first line box of a paragraph.
     */
    fun pageForward(): Boolean {
        if (!opened || anchor == null) return false
        opLines = 0
        try {
            refreshWindowInternal()
            val visible = visibleLinesInternal()
            if (visible.isEmpty()) return false
            // The whole rest of the book is already on screen: there is no next screen to turn to.
            if (visible.last().boxBottomInViewportPx <= viewportHeightPx + 0.001f) return false
            val last = visible.lastOrNull { it.boxBottomInViewportPx <= viewportHeightPx + 0.001f }
                ?: return false
            if (last.boxBottomInViewportPx <= 0.001f) return false
            val moved = scrollByPxInternal(last.boxBottomInViewportPx)
            refreshWindowInternal()
            return moved
        } finally {
            finishOp()
        }
    }

    /**
     * One backward screen: snaps to the earliest line box top at or above one viewport above
     * the current top, so the current first line is not cut off at the bottom edge.
     */
    fun pageBackward(): Boolean {
        if (!opened || anchor == null) return false
        opLines = 0
        try {
            refreshWindowInternal()
            val a = anchor ?: return false
            var gi = anchorGroupIndex()
            if (gi < 0) return false
            var li = a.lineInGroup.coerceIn(0, groupList[gi].lineCount - 1)
            var top = -a.intraLineOffsetPx
            var candidateTop = top
            var guard = 0
            while (guard++ < 1_000_000) {
                val prev = previousLine(gi, li) ?: break
                val prevTop = top - groupList[prev.gi].lineBoxHeightInGroup(prev.li)
                if (prevTop >= -viewportHeightPx - 0.001f) {
                    gi = prev.gi
                    li = prev.li
                    top = prevTop
                    candidateTop = prevTop
                } else {
                    break
                }
            }
            if (candidateTop >= -0.001f) return false
            val moved = scrollByPxInternal(candidateTop)
            refreshWindowInternal()
            return moved
        } finally {
            finishOp()
        }
    }

    fun canScrollForward(): Boolean {
        val a = anchor ?: return false
        val gi = anchorGroupIndex()
        if (gi < 0) return false
        val g = groupList[gi]
        if (a.lineInGroup + 1 < g.lineCount) return true
        if (gi + 1 < groupList.size) return true
        opLines = 0
        try {
            return discoverNextGroup()
        } finally {
            finishOp()
        }
    }

    fun canScrollBackward(): Boolean {
        val a = anchor ?: return false
        if (a.lineInGroup > 0) return true
        if (anchorGroupIndex() > 0) return true
        return hasPrependableContent
    }

    /**
     * Inserts the line groups of the paragraph immediately before the discovered frontier at
     * the front of the list (a forward insertion of earlier groups). The reading anchor is
     * keyed by source and is therefore unchanged; returns the number of inserted groups.
     */
    fun prependPreviousParagraph(): Int {
        if (!opened) return 0
        opLines = 0
        try {
            val added = prependPreviousParagraphInternal()
            if (added > 0) refreshWindowInternal()
            return added
        } finally {
            finishOp()
        }
    }

    val hasPrependableContent: Boolean
        get() = opened && previousNonEmptyParagraph(frontChapterIdx, frontParagraphIdx) != null

    /** Explicit chapter navigation: starts at the first non-empty paragraph of [chapterOrder]. */
    fun jumpToChapter(chapterOrder: Int): Boolean {
        if (!opened) return false
        val ci = ordered.indexOfFirst { it.order == chapterOrder }
        if (ci < 0) return false
        val src = ordered[ci]
        var pi = 0
        while (pi < src.paragraphCount && src.paragraphLength(pi) == 0) pi++
        if (pi >= src.paragraphCount) return false
        opLines = 0
        try {
            resetDiscovery(ci, pi)
            if (!discoverNextGroup()) return false
            anchor = anchorFor(groupList.first(), 0, 0f)
            refreshWindowInternal()
            return true
        } finally {
            finishOp()
        }
    }

    /** Jumps to the line containing [sourceOffset] (chapter-relative) of [chapterOrder]. */
    fun jumpToSource(chapterOrder: Int, sourceOffset: Int): Boolean {
        if (!opened) return false
        val ci = ordered.indexOfFirst { it.order == chapterOrder }
        if (ci < 0) return false
        val src = ordered[ci]
        if (src.paragraphCount == 0) return false
        val pi = paragraphIndexForSource(ci, sourceOffset)
        val pStart = paragraphStarts[ci][pi]
        val rel = (sourceOffset - pStart).coerceIn(0, max(0, src.paragraphLength(pi)))
        opLines = 0
        try {
            resetDiscovery(ci, pi)
            val resolved = discoverToLine(ci, pi, rel, 0f, byKey = null, savedLineInGroup = 0)
            anchor = resolved ?: groupList.firstOrNull()?.let { anchorFor(it, 0, 0f) }
            if (groupList.isNotEmpty()) refreshWindowInternal()
            return resolved != null
        } finally {
            finishOp()
        }
    }

    /**
     * Host bridge: the list's real first visible group and in-group pixel offset become the
     * source anchor (a line index inside the anchor group is derived from the real line boxes).
     */
    fun syncViewport(firstVisibleGroupIndex: Int, offsetInGroupPx: Float) {
        if (!opened || groupList.isEmpty()) return
        opLines = 0
        try {
            val idx = firstVisibleGroupIndex.coerceIn(0, groupList.lastIndex)
            val g = groupList[idx]
            val off = offsetInGroupPx.coerceIn(0f, max(0f, g.heightPx - 0.0001f))
            var li = 0
            var acc = 0f
            for (i in 0 until g.lineCount) {
                val h = g.lineBoxHeightInGroup(i)
                if (off < acc + h || i == g.lineCount - 1) {
                    li = i
                    break
                }
                acc += h
            }
            val boxTop = g.lineBoxTopInGroup(li)
            val intra = (off - boxTop).coerceIn(0f, g.lineBoxHeightInGroup(li))
            anchor = anchorFor(g, li, intra)
            refreshWindowInternal()
        } finally {
            finishOp()
        }
    }

    /** Visible lines in viewport coordinates (box top/bottom, glyph top and source range). */
    fun visibleLines(): List<ScrollVisibleLine> {
        if (!opened || anchor == null) return emptyList()
        opLines = 0
        try {
            refreshWindowInternal()
            return visibleLinesInternal()
        } finally {
            finishOp()
        }
    }

    /**
     * Applies a new layout version. Old line groups are never reused: discovery restarts and
     * the saved source anchor is re-located in the new line breaks. Same layout → exact line +
     * in-line offset; different layout → the restored line contains the saved source start
     * (so the reading position stays within the same line, i.e. at most one line of error).
     */
    fun updateLayout(
        newLayout: ScrollLayoutSpec,
        newBodyConfig: LayoutConfig,
        newTitleConfig: LayoutConfig,
        newMetrics: GlyphMetrics,
        newTitleMetrics: GlyphMetrics = newMetrics,
    ) {
        if (!opened) {
            layout = newLayout
            bodyConfig = newBodyConfig
            titleConfig = newTitleConfig
            metrics = newMetrics
            titleMetrics = newTitleMetrics
            return
        }
        val saved = anchor
        opLines = 0
        try {
            layout = newLayout
            bodyConfig = newBodyConfig
            titleConfig = newTitleConfig
            metrics = newMetrics
            titleMetrics = newTitleMetrics
            layoutRebuilds++
            textCache.clear()
            if (saved == null) {
                if (ordered.isNotEmpty()) resetDiscovery(firstChapterIndex, startParagraphIndex.coerceAtLeast(0))
                return
            }
            if (ordered.isEmpty()) {
                anchor = null
                return
            }
            val ci = chapterIndexOf(saved)
            val startCi = if (ci >= 0) ci else ordered.lastIndex
            val src = ordered[startCi]
            if (src.paragraphCount == 0) {
                anchor = null
                groupList.clear()
                currentCursor = null
                return
            }
            val startPi = if (ci >= 0) paragraphIndexForSource(startCi, saved.sourceStart) else 0
            val pStart = paragraphStarts[startCi][startPi]
            val rel = (saved.sourceStart - pStart).coerceIn(0, max(0, src.paragraphLength(startPi)))
            val sameLayout = saved.layoutKey == layout.stableKey()
            resetDiscovery(startCi, startPi)
            val resolved = discoverToLine(
                chapterIdx = startCi,
                paragraphIndex = startPi,
                rel = rel,
                intraLineOffsetPx = if (sameLayout) saved.intraLineOffsetPx else 0f,
                byKey = if (sameLayout) saved.groupKey else null,
                savedLineInGroup = saved.lineInGroup,
            )
            anchor = resolved ?: groupList.firstOrNull()?.let { anchorFor(it, 0, 0f) }
            if (groupList.isNotEmpty()) refreshWindowInternal()
        } finally {
            finishOp()
        }
    }

    fun stats(): ScrollStats {
        var mg = 0
        var ml = 0
        var rg = 0
        var wrongLayout = 0
        for (g in groupList) {
            rg += g.ranges.size
            if (g.materialized) {
                mg++
                ml += g.lineCount
            }
            if (g.key.layoutKey != layout.stableKey()) wrongLayout++
        }
        return ScrollStats(
            openedParagraphs = paragraphStreams.toInt(),
            discoveredGroups = groupList.size,
            materializedGroups = mg,
            materializedLines = ml,
            retainedRangeLines = rg,
            materializedGroupsPeak = materializedGroupsPeak,
            materializedLinesPeak = materializedLinesPeak,
            workingSetLinesPeak = workingSetLinesPeak,
            groupBuilds = groupBuilds,
            paragraphStreams = paragraphStreams,
            wholeParagraphLayouts = wholeParagraphLayouts,
            evictions = evictions,
            prepends = prepends,
            readParagraphCalls = readCalls,
            charsRead = charsRead,
            retainedTextChars = textCache.values.sumOf { it.length },
            layoutRebuilds = layoutRebuilds,
            reusedOldLayoutGroups = wrongLayout,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Paragraph cursor: streamed line ranges → finite groups
    // ---------------------------------------------------------------------------------------

    private inner class ParagraphCursor(
        val pid: ParagraphId,
        val text: String,
        val cfg: LayoutConfig,
        roleMetrics: GlyphMetrics,
        val isTitle: Boolean,
        val gapBeforePx: Float,
        val lineHeightPx: Float,
    ) {
        private val pending = ArrayList<ParagraphLineRange>()
        private var drain = 0
        private val sink = object : ParagraphLineSink {
            override var lineCount: Int = 0
            override fun onLine(line: ParagraphLineRange) {
                pending += line
                lineCount++
            }
        }
        private val session = ParagraphLineStreamSession(
            cfg = cfg,
            metrics = roleMetrics,
            paragraphId = pid.paragraphIndex,
            isTitle = isTitle,
            sink = sink,
            windowCodePoints = windowCodePoints,
            visibleLines = null, // never materialise glyph boxes while discovering groups
        )
        private var fed = 0
        private var finished = false
        private var firstGroupOfParagraph = true
        private val chunkChars = max(64, windowCodePoints)

        val paragraphDone: Boolean get() = finished && drain >= pending.size

        /** Produces the next finite group of at most [groupSize] ranges, or null when done. */
        fun nextGroup(): ScrollLineGroup? {
            while (pending.size - drain < groupSize && !finished) {
                if (fed >= text.length) {
                    session.finish()
                    finished = true
                    break
                }
                val end = min(text.length, fed + chunkChars)
                session.append(text.subSequence(fed, end))
                fed = end
            }
            val available = pending.size - drain
            if (available <= 0) {
                if (finished) {
                    pending.clear()
                    drain = 0
                }
                return null
            }
            val take = min(groupSize, available)
            val ranges = ArrayList<ParagraphLineRange>(take)
            for (k in 0 until take) ranges += pending[drain + k]
            drain += take
            val gap = if (firstGroupOfParagraph) gapBeforePx else 0f
            firstGroupOfParagraph = false
            if (drain > 0 && (drain == pending.size || drain >= 128)) {
                val rest = pending.subList(drain, pending.size).toList()
                pending.clear()
                pending.addAll(rest)
                drain = 0
            }
            return buildGroup(pid, isTitle, ranges, firstLineIndex = ranges.first().lineIndex, gapBefore = gap, lineHeight = lineHeightPx)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Discovery (forward, prepend, reset)
    // ---------------------------------------------------------------------------------------

    private fun resetDiscovery(ci: Int, pi: Int) {
        groupList.clear()
        currentCursor = null
        frontChapterIdx = ci
        frontParagraphIdx = pi
        forwardChapterIdx = ci
        forwardParagraphIdx = pi
    }

    private fun buildGroup(
        pid: ParagraphId,
        isTitle: Boolean,
        ranges: List<ParagraphLineRange>,
        firstLineIndex: Int,
        gapBefore: Float,
        lineHeight: Float,
    ): ScrollLineGroup {
        val chapter = ordered[pid.chapterIndex]
        val pStart = paragraphStarts[pid.chapterIndex][pid.paragraphIndex]
        val first = ranges.first()
        val last = ranges.last()
        val key = ScrollGroupKey(
            layoutKey = layout.stableKey(),
            chapterOrder = chapter.order,
            chapterId = chapter.chapterId,
            paragraphIndex = pid.paragraphIndex,
            paragraphStartOffset = pStart,
            isTitle = isTitle,
            firstLineIndex = firstLineIndex,
            firstLineSourceStart = pStart + first.startOffset,
        )
        return ScrollLineGroup(
            key = key,
            chapterIndex = pid.chapterIndex,
            paragraphIndex = pid.paragraphIndex,
            sourceStart = pStart + first.startOffset,
            sourceEnd = pStart + last.endOffset,
            lineCount = ranges.size,
            gapBeforePx = gapBefore,
            lineHeightPx = lineHeight,
            ranges = ranges,
            displayLines = null,
            materialized = false,
        )
    }

    private fun startCursor(ci: Int, pi: Int): ParagraphCursor {
        val src = ordered[ci]
        val pid = ParagraphId(ci, pi)
        val text = textFor(pid)
        val isTitle = src.hasTitle && pi == 0
        val cfg = if (isTitle) titleConfig else bodyConfig
        val roleMetrics = if (isTitle) titleMetrics else metrics
        val lh = if (isTitle) layout.titleLineHeightPx else layout.lineHeightPx
        paragraphStreams++
        return ParagraphCursor(
            pid = pid,
            text = text,
            cfg = cfg,
            roleMetrics = roleMetrics,
            isTitle = isTitle,
            gapBeforePx = gapBefore(ci, pi, isTitle),
            lineHeightPx = lh,
        )
    }

    private fun gapBefore(ci: Int, pi: Int, isTitle: Boolean): Float {
        if (pi == 0 || isTitle) return 0f
        val src = ordered[ci]
        var q = pi - 1
        while (q >= 0 && src.paragraphLength(q) == 0) q--
        if (q < 0) return 0f
        return if (src.hasTitle && q == 0) layout.titleSpacingAfterPx else layout.paragraphSpacingPx
    }

    private fun textFor(pid: ParagraphId): String {
        textCache[pid]?.let { return it }
        val text = ordered[pid.chapterIndex].readParagraph(pid.paragraphIndex).toString()
        readCalls++
        charsRead += text.length
        textCache[pid] = text
        while (textCache.size > maxRetainedParagraphTexts) {
            val it = textCache.entries.iterator()
            it.next()
            it.remove()
        }
        return text
    }

    /** Discovers the next group in document order (across paragraphs and chapters). */
    private fun discoverNextGroup(): Boolean {
        var guard = 0
        while (guard++ < 1_000_000) {
            var cursor = currentCursor
            if (cursor == null) {
                val loc = nextNonEmptyParagraph(forwardChapterIdx, forwardParagraphIdx) ?: return false
                forwardChapterIdx = loc.first
                forwardParagraphIdx = loc.second
                cursor = startCursor(loc.first, loc.second)
                currentCursor = cursor
            }
            val group = cursor.nextGroup()
            if (group != null) {
                groupList += group
                groupBuilds++
                opLines += group.lineCount
                if (cursor.paragraphDone) {
                    advanceForwardPast(cursor.pid)
                    currentCursor = null
                }
                return true
            }
            if (cursor.paragraphDone) {
                advanceForwardPast(cursor.pid)
                currentCursor = null
                continue
            }
            return false
        }
        return false
    }

    private fun advanceForwardPast(pid: ParagraphId) {
        val loc = nextNonEmptyParagraph(pid.chapterIndex, pid.paragraphIndex + 1)
        if (loc == null) {
            forwardChapterIdx = ordered.size
            forwardParagraphIdx = 0
        } else {
            forwardChapterIdx = loc.first
            forwardParagraphIdx = loc.second
        }
    }

    private fun nextNonEmptyParagraph(ci0: Int, pi0: Int): Pair<Int, Int>? {
        var ci = ci0
        var pi = pi0
        while (ci < ordered.size) {
            val src = ordered[ci]
            while (pi < src.paragraphCount) {
                if (src.paragraphLength(pi) > 0) return ci to pi
                pi++
            }
            ci++
            pi = 0
        }
        return null
    }

    private fun previousNonEmptyParagraph(ci0: Int, pi0: Int): Pair<Int, Int>? {
        var ci = ci0
        var pi = pi0 - 1
        while (ci >= 0) {
            val src = ordered[ci]
            while (pi >= 0) {
                if (src.paragraphLength(pi) > 0) return ci to pi
                pi--
            }
            ci--
            if (ci >= 0) pi = ordered[ci].paragraphCount - 1
        }
        return null
    }

    private fun prependPreviousParagraphInternal(): Int {
        var cursorCi = frontChapterIdx
        var cursorPi = frontParagraphIdx
        var guard = 0
        while (guard++ < 10_000) {
            val loc = previousNonEmptyParagraph(cursorCi, cursorPi) ?: return 0
            val built = buildParagraphGroups(loc.first, loc.second)
            frontChapterIdx = loc.first
            frontParagraphIdx = loc.second
            if (built.isNotEmpty()) {
                groupList.addAll(0, built)
                groupBuilds += built.size
                opLines += built.sumOf { it.lineCount }
                prepends++
                return built.size
            }
            cursorCi = loc.first
            cursorPi = loc.second
        }
        return 0
    }

    /** Builds every group of one paragraph (used only for prepended earlier paragraphs). */
    private fun buildParagraphGroups(ci: Int, pi: Int): List<ScrollLineGroup> {
        val cursor = startCursor(ci, pi)
        val out = ArrayList<ScrollLineGroup>()
        var guard = 0
        while (guard++ < 1_000_000) {
            val g = cursor.nextGroup() ?: break
            out += g
        }
        return out
    }

    /**
     * Discovers groups in the target paragraph until the line whose half-open range contains
     * [rel] is found (or the saved group key matches for the same layout). Returns the most
     * recent line of the paragraph if the source offset sits exactly at the paragraph end.
     */
    private fun discoverToLine(
        chapterIdx: Int,
        paragraphIndex: Int,
        rel: Int,
        intraLineOffsetPx: Float,
        byKey: ScrollGroupKey?,
        savedLineInGroup: Int,
    ): ScrollAnchor? {
        val targetOrder = ordered[chapterIdx].order
        var lastAnchor: ScrollAnchor? = null
        var guard = 0
        while (guard++ < 1_000_000) {
            if (!discoverNextGroup()) break
            val g = groupList.last()
            if (g.key.chapterOrder == targetOrder && g.paragraphIndex == paragraphIndex) {
                if (byKey != null && g.key == byKey) {
                    return anchorFor(g, savedLineInGroup.coerceIn(0, g.lineCount - 1), intraLineOffsetPx)
                }
                val k = lineInGroupForOffset(g, rel)
                if (k >= 0) return anchorFor(g, k, intraLineOffsetPx)
                lastAnchor = anchorFor(g, g.lineCount - 1, intraLineOffsetPx)
            } else if (g.key.chapterOrder > targetOrder ||
                (g.key.chapterOrder == targetOrder && g.paragraphIndex > paragraphIndex)
            ) {
                break
            }
        }
        return lastAnchor
    }

    /** Half-open containment of a paragraph-relative offset in one group's frozen ranges. */
    private fun lineInGroupForOffset(g: ScrollLineGroup, rel: Int): Int {
        val ranges = g.ranges
        if (ranges.isEmpty() || rel < ranges.first().startOffset) return -1
        for (i in 1 until ranges.size) {
            if (rel < ranges[i].startOffset) return i - 1
        }
        val last = ranges.last()
        return if (rel < last.endOffset) ranges.size - 1 else -1
    }

    // ---------------------------------------------------------------------------------------
    // Materialisation window
    // ---------------------------------------------------------------------------------------

    private fun refreshWindowInternal() {
        val a = anchor
        if (a == null) {
            for (i in groupList.indices) {
                val g = groupList[i]
                if (g.materialized) {
                    groupList[i] = g.copy(displayLines = null, materialized = false)
                    evictions++
                }
            }
            updatePeaks()
            return
        }
        val gi = anchorGroupIndex()
        if (gi < 0) return

        // 1) Discover far enough ahead: two viewports from the viewport top (one full screen of
        //    scroll headroom beyond the visible screen). Nothing beyond that is scanned.
        var covered = groupList[gi].heightPx - anchorOffsetInGroupPx()
        var lastIdx = gi
        // Account for groups that are already discovered after the anchor; only the missing
        // coverage is newly discovered (otherwise every sync would prefetch another two screens).
        while (lastIdx + 1 < groupList.size) {
            lastIdx++
            covered += groupList[lastIdx].heightPx
        }
        while (covered < viewportHeightPx * 2f) {
            if (!discoverNextGroup()) break
            while (lastIdx + 1 < groupList.size) {
                lastIdx++
                covered += groupList[lastIdx].heightPx
            }
        }

        // 2) Last group intersecting the viewport.
        var lastVisible = gi
        var remaining = viewportHeightPx - (groupList[gi].heightPx - anchorOffsetInGroupPx())
        while (remaining > 0f && lastVisible + 1 < groupList.size) {
            lastVisible++
            remaining -= groupList[lastVisible].heightPx
        }

        // 3) Materialise the window [anchor - buffer, lastVisible + buffer]; evict the rest.
        //    Groups outside the window keep only their descriptor (key, source range, line count,
        //    gap/line height); their frozen line plan is dropped and re-derived on demand, so
        //    retained line ranges are bounded by the window, not by the paragraph length or the
        //    distance already scrolled.
        val lo = max(0, gi - bufferGroups)
        val hi = min(groupList.lastIndex, lastVisible + bufferGroups)
        for (i in groupList.indices) {
            var g = groupList[i]
            val want = i in lo..hi
            if (want) {
                if (g.ranges.isEmpty()) g = ensureRanges(g)
                if (g.ranges.isNotEmpty() && !g.materialized) {
                    val lines = materialize(g)
                    g = g.copy(displayLines = lines, materialized = true)
                    opLines += lines.size
                }
                if (groupList[i] !== g) groupList[i] = g
            } else {
                if (g.materialized) evictions++
                // Off-window groups release glyph lines but keep their finite frozen line
                // ranges so the group stays locatable/replayable by its stable key.
                if (g.materialized || g.displayLines != null) {
                    groupList[i] = g.copy(displayLines = null, materialized = false)
                }
            }
        }
        updatePeaks()
    }

    /**
     * Restores the frozen line plan of a descriptor whose ranges were evicted from the window.
     * The paragraph is streamed again from its start only far enough to reproduce the same
     * group (same stable key); nothing is retained except this group's at-most-`groupSize`
     * ranges. Bounded memory, transient work.
     */
    private fun ensureRanges(g: ScrollLineGroup): ScrollLineGroup {
        if (g.ranges.isNotEmpty()) return g
        val cursor = startCursor(g.chapterIndex, g.paragraphIndex)
        var guard = 0
        while (guard++ < 1_000_000) {
            val candidate = cursor.nextGroup() ?: break
            if (candidate.key == g.key) return g.copy(ranges = candidate.ranges)
            if (candidate.key.firstLineIndex > g.key.firstLineIndex) break
        }
        return g
    }

    private fun ensureRangesAt(gi: Int): ScrollLineGroup {
        val g = groupList[gi]
        if (g.ranges.isNotEmpty()) return g
        val restored = ensureRanges(g)
        if (restored.ranges.isNotEmpty()) groupList[gi] = restored
        return restored
    }

    /**
     * Materialises one group's frozen glyph lines by replaying its recorded line plan. This is
     * L05 plan replay (`materializePlannedLines`), not line breaking and not a whole-paragraph
     * `ParagraphLayouter.layout`.
     */
    private fun materialize(g: ScrollLineGroup): List<TextLine> {
        val pid = ParagraphId(g.chapterIndex, g.paragraphIndex)
        val text = textFor(pid)
        val isTitle = g.key.isTitle
        val cfg = if (isTitle) titleConfig else bodyConfig
        val roleMetrics = if (isTitle) titleMetrics else metrics
        val plan = ParagraphBreakPlan(
            paragraphId = g.paragraphIndex,
            isTitle = isTitle,
            lines = g.ranges,
            complete = true,
            exactCount = true,
            longPath = g.ranges.size >= groupSize,
        )
        return plan.materialize(text, cfg, roleMetrics, g.ranges.indices)
    }

    private fun updatePeaks() {
        var mg = 0
        var ml = 0
        for (g in groupList) {
            if (g.materialized) {
                mg++
                ml += g.lineCount
            }
        }
        if (mg > materializedGroupsPeak) materializedGroupsPeak = mg
        if (ml > materializedLinesPeak) materializedLinesPeak = ml
    }

    private fun finishOp() {
        if (opLines > workingSetLinesPeak) workingSetLinesPeak = opLines
    }

    // ---------------------------------------------------------------------------------------
    // Movement
    // ---------------------------------------------------------------------------------------

    private fun scrollByPxInternal(deltaPx: Float): Boolean {
        val a = anchor ?: return false
        if (deltaPx == 0f || abs(deltaPx) < 0.00001f) return false
        var gi = anchorGroupIndex()
        if (gi < 0) return false
        var g = groupList[gi]
        var li = a.lineInGroup.coerceIn(0, g.lineCount - 1)
        var intra = a.intraLineOffsetPx.coerceIn(0f, g.lineBoxHeightInGroup(li))

        if (deltaPx > 0f) {
            var remaining = deltaPx
            var guard = 0
            while (remaining > 0.00001f && guard++ < 1_000_000) {
                g = groupList[gi]
                val boxHeight = g.lineBoxHeightInGroup(li)
                val room = boxHeight - intra
                if (remaining < room - 0.00001f) {
                    intra += remaining
                    remaining = 0f
                    break
                }
                remaining -= room
                intra = boxHeight
                val next = nextLine(gi, li) ?: break // document end: clamp on the last line box
                gi = next.gi
                li = next.li
                intra = 0f
            }
        } else {
            var remaining = -deltaPx
            var guard = 0
            while (remaining > 0.00001f && guard++ < 1_000_000) {
                g = groupList[gi]
                if (intra >= remaining) {
                    intra -= remaining
                    remaining = 0f
                    break
                }
                remaining -= intra
                intra = 0f
                val prev = previousLine(gi, li) ?: break // document start: clamp on the first line
                gi = prev.gi
                li = prev.li
                g = groupList[gi]
                intra = g.lineBoxHeightInGroup(li)
            }
        }
        g = groupList[gi]
        li = li.coerceIn(0, g.lineCount - 1)
        intra = intra.coerceIn(0f, g.lineBoxHeightInGroup(li))
        val next = anchorFor(g, li, intra)
        val changed = next != a
        anchor = next
        return changed
    }

    private fun nextLine(gi: Int, li: Int): LinePos? {
        val g = groupList[gi]
        if (li + 1 < g.lineCount) return LinePos(gi, li + 1)
        var idx = gi + 1
        if (idx >= groupList.size) {
            if (!discoverNextGroup()) return null
        }
        if (idx >= groupList.size) return null
        return LinePos(idx, 0)
    }

    private fun previousLine(gi: Int, li: Int): LinePos? {
        if (li > 0) return LinePos(gi, li - 1)
        if (gi > 0) return LinePos(gi - 1, groupList[gi - 1].lineCount - 1)
        val added = prependPreviousParagraphInternal()
        if (added <= 0) return null
        val prevGi = gi + added - 1
        if (prevGi < 0 || prevGi >= groupList.size) return null
        return LinePos(prevGi, groupList[prevGi].lineCount - 1)
    }

    private fun visibleLinesInternal(): List<ScrollVisibleLine> {
        val a = anchor ?: return emptyList()
        var gi = anchorGroupIndex()
        if (gi < 0) return emptyList()
        var g = groupList[gi]
        var li = a.lineInGroup.coerceIn(0, g.lineCount - 1)
        var top = -a.intraLineOffsetPx.coerceIn(0f, g.lineBoxHeightInGroup(li))
        val out = ArrayList<ScrollVisibleLine>()
        var guard = 0
        while (guard++ < 100_000) {
            val boxHeight = g.lineBoxHeightInGroup(li)
            val bottom = top + boxHeight
            if (top >= viewportHeightPx - 0.001f) break
            if (bottom > 0.001f) {
                val r = g.ranges[li]
                out += ScrollVisibleLine(
                    chapterOrder = g.key.chapterOrder,
                    chapterId = g.key.chapterId,
                    paragraphIndex = g.paragraphIndex,
                    lineIndex = r.lineIndex,
                    sourceStart = g.key.paragraphStartOffset + r.startOffset,
                    sourceEnd = g.key.paragraphStartOffset + r.endOffset,
                    isTitle = g.key.isTitle,
                    groupKey = g.key,
                    lineInGroup = li,
                    boxTopInViewportPx = top,
                    boxBottomInViewportPx = bottom,
                    textTopInViewportPx = top + (if (li == 0) g.gapBeforePx else 0f),
                    boxHeightPx = boxHeight,
                )
            }
            if (li + 1 < g.lineCount) {
                li += 1
                top = bottom
            } else {
                val next = nextLine(gi, li) ?: break
                gi = next.gi
                li = next.li
                g = groupList[gi]
                top = bottom
            }
        }
        return out
    }

    private fun anchorFor(g: ScrollLineGroup, lineInGroup: Int, intraLineOffsetPx: Float): ScrollAnchor {
        val li = lineInGroup.coerceIn(0, g.lineCount - 1)
        val r = g.ranges[li]
        return ScrollAnchor(
            layoutKey = layout.stableKey(),
            chapterOrder = g.key.chapterOrder,
            chapterId = g.key.chapterId,
            paragraphIndex = g.paragraphIndex,
            paragraphStartOffset = g.key.paragraphStartOffset,
            isTitle = g.key.isTitle,
            lineIndex = r.lineIndex,
            lineInGroup = li,
            groupKey = g.key,
            sourceStart = g.key.paragraphStartOffset + r.startOffset,
            sourceEnd = g.key.paragraphStartOffset + r.endOffset,
            intraLineOffsetPx = intraLineOffsetPx.coerceIn(0f, g.lineBoxHeightInGroup(li)),
        )
    }

    // ---------------------------------------------------------------------------------------
    // Source location helpers
    // ---------------------------------------------------------------------------------------

    private fun chapterIndexOf(anchor: ScrollAnchor): Int {
        var ci = ordered.indexOfFirst { it.order == anchor.chapterOrder && it.chapterId == anchor.chapterId }
        if (ci >= 0) return ci
        ci = ordered.indexOfFirst { it.order == anchor.chapterOrder }
        if (ci >= 0) return ci
        return ordered.indexOfFirst { it.chapterId == anchor.chapterId }
    }

    private fun paragraphIndexForSource(chapterIdx: Int, sourceOffset: Int): Int {
        val src = ordered[chapterIdx]
        if (src.paragraphCount == 0) return 0
        val starts = paragraphStarts[chapterIdx]
        val off = sourceOffset.coerceIn(0, chapterContentChars[chapterIdx])
        var lo = 0
        var hi = starts.size - 1
        var answer = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= off) {
                answer = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return answer
    }

    companion object {
        const val DEFAULT_GROUP_SIZE = 8
        const val DEFAULT_BUFFER_GROUPS = 1
        const val DEFAULT_WINDOW_CODE_POINTS = 512
    }
}
