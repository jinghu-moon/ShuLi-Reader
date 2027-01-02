package com.shuli.reader.ui.reader

import com.shuli.reader.data.SourceProjectionMap
import reader.layout.SourceRange

enum class SelectionMode { PAGED, SCROLL }
enum class SelectionEdgeDirection { NEXT, PREVIOUS }
enum class SelectionCopyMode { SOURCE, DISPLAY }
enum class SelectionActionKind { COPY, SHARE, CORRECTION }
enum class SelectionHandleKind { START, END }

data class SelectionBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(right >= left && bottom >= top) { "invalid selection bounds" }
    }
}

/** One drawn grapheme box; glyph boxes only serve hit-testing and highlight drawing. */
data class SelectionGlyph(
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(sourceEndExclusive > sourceStart) { "glyph source range must be non-empty" }
    }
    val sourceLength: Long get() = sourceEndExclusive - sourceStart
    val centerX: Float get() = (left + right) / 2f
}

data class SelectionPage(
    val pageId: String,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val bounds: SelectionBounds,
    val glyphs: List<SelectionGlyph>,
) {
    init {
        require(sourceEndExclusive >= sourceStart) { "invalid page source range" }
    }
}

data class SelectionPendingEdge(
    val seq: Long,
    val direction: SelectionEdgeDirection,
    val mode: SelectionMode,
)

data class SelectionHandleBox(
    val kind: SelectionHandleKind,
    val sourceOffset: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val visible: Boolean,
)

sealed interface SelectionCopyResult {
    data class Text(
        val mode: SelectionCopyMode,
        val text: String,
        val sourceStart: Long,
        val sourceEndExclusive: Long,
    ) : SelectionCopyResult

    data class TooLarge(
        val mode: SelectionCopyMode,
        val sourceStart: Long,
        val sourceEndExclusive: Long,
        val chars: Int,
        val message: String,
    ) : SelectionCopyResult

    data object Empty : SelectionCopyResult
}

data class SelectionActionRequest(
    val action: SelectionActionKind,
    val documentKey: String,
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val text: String?,
    val requiresExport: Boolean,
)

data class SelectionDragOutcome(
    val extended: Boolean,
    val edgeRequested: SelectionEdgeDirection?,
    val ignored: Boolean,
)

data class SelectionSnapshot(
    val documentKey: String,
    val mode: SelectionMode,
    val active: Boolean,
    val anchorSource: Long?,
    val focusSource: Long?,
    val sourceStart: Long?,
    val sourceEndExclusive: Long?,
    val handles: List<SelectionHandleBox>,
    val handlesVisible: Boolean,
    val dragging: Boolean,
    val pendingEdge: SelectionPendingEdge?,
    val pageTurnRequests: Int,
    val scrollRequests: Int,
    val ignoredCommits: Int,
    val selectionLengthSource: Long,
    val selectionLengthDisplay: Long,
)

/**
 * Q04 cross-page selection. The authoritative selection is a pair of absolute source offsets
 * ([anchorSource], [focusSource]); glyph boxes are only used to hit-test a drag and to compute
 * where the two handles are drawn for the current layout. Dragging outside the visible page
 * requests one unified page turn (PAGED) or scroll (SCROLL); only the matching commit extends the
 * focus to the new edge. Source copy keeps hidden source chars, display copy maps through F04 and
 * drops them; both are golden exact and never split grapheme clusters because boundaries come
 * from glyph edges. Selections over [maxInlineCopyChars] return [SelectionCopyResult.TooLarge]
 * (and export-only share/correction) without building a String. Layout changes keep the source
 * range and recompute handles (none when no visible glyph owns an endpoint); background hides
 * handles and cancels an in-flight drag; cancel clears the selection and all action entries.
 */
class ReaderSelectionSession(
    val documentKey: String,
    private val source: String,
    private val map: SourceProjectionMap? = null,
    initialMode: SelectionMode = SelectionMode.PAGED,
    val maxInlineCopyChars: Int = 8_000,
) {
    init {
        require(maxInlineCopyChars >= 1) { "maxInlineCopyChars must be positive" }
        require(map == null || map.sourceStart == 0L) { "selection projection must start at source offset 0" }
    }

    var mode: SelectionMode = initialMode
        private set

    private var pages: List<SelectionPage> = emptyList()
    private var visiblePage: SelectionPage? = null
    private var active = false
    private var anchorSource: Long? = null
    private var focusSource: Long? = null
    private var dragging = false
    private var inBackground = false
    private var pendingEdge: SelectionPendingEdge? = null
    private var seqCounter = 0L
    private var pageTurnRequests = 0
    private var scrollRequests = 0
    private var ignoredCommits = 0

    /** Replace the laid-out visible pages (initial layout or a page/viewport commit). */
    fun setPages(pages: List<SelectionPage>, visiblePageId: String? = null) {
        this.pages = pages.toList()
        visiblePage = when {
            visiblePageId != null -> this.pages.firstOrNull { it.pageId == visiblePageId } ?: this.pages.firstOrNull()
            else -> this.pages.firstOrNull { it.pageId == visiblePage?.pageId } ?: this.pages.firstOrNull()
        }
        pendingEdge = null
    }

    fun setMode(mode: SelectionMode) {
        if (this.mode == mode) return
        this.mode = mode
        pendingEdge = null
    }

    /** Start a selection at the grapheme boundary nearest to the tapped glyph box. */
    fun beginAt(page: SelectionPage, x: Float, y: Float): Boolean {
        if (inBackground) return false
        val boundary = hitBoundary(page, x, y, requireInside = true) ?: return false
        visiblePage = page
        anchorSource = boundary
        focusSource = boundary
        active = true
        dragging = true
        pendingEdge = null
        return true
    }

    /**
     * Move the focus handle: inside the page hit-test a glyph boundary; outside the page bounds
     * request one edge page turn / scroll (superseding any earlier pending request).
     */
    fun moveFocusHandle(page: SelectionPage, x: Float, y: Float): SelectionDragOutcome {
        if (!active || anchorSource == null || inBackground) {
            return SelectionDragOutcome(extended = false, edgeRequested = null, ignored = true)
        }
        visiblePage = page
        val edge = edgeDirection(page, x, y)
        if (edge != null) {
            pendingEdge = SelectionPendingEdge(++seqCounter, edge, mode)
            if (mode == SelectionMode.PAGED) pageTurnRequests++ else scrollRequests++
            return SelectionDragOutcome(extended = false, edgeRequested = edge, ignored = false)
        }
        val boundary = hitBoundary(page, x, y, requireInside = true)
            ?: return SelectionDragOutcome(extended = false, edgeRequested = null, ignored = true)
        focusSource = boundary
        pendingEdge = null
        return SelectionDragOutcome(extended = true, edgeRequested = null, ignored = false)
    }

    fun endDrag() {
        dragging = false
    }

    /**
     * Commit of the unified page turn / scroll. Only a commit matching the pending direction and
     * mode extends the focus to the new edge; anything else is ignored.
     */
    fun onPageCommitted(page: SelectionPage, direction: SelectionEdgeDirection): Boolean {
        val pending = pendingEdge
        if (pending == null || pending.direction != direction || pending.mode != mode || !active) {
            ignoredCommits++
            return false
        }
        pendingEdge = null
        visiblePage = page
        focusSource = if (direction == SelectionEdgeDirection.NEXT) page.sourceEndExclusive else page.sourceStart
        return true
    }

    /**
     * Rotation / font / layout change: source endpoints stay; handle boxes are recomputed from the
     * new glyph layout and a pending edge request is invalidated.
     */
    fun onLayoutChanged(pages: List<SelectionPage>, visiblePageId: String? = null) {
        this.pages = pages.toList()
        visiblePage = visiblePageId?.let { id -> this.pages.firstOrNull { it.pageId == id } }
            ?: this.pages.firstOrNull { it.pageId == visiblePage?.pageId }
            ?: this.pages.firstOrNull()
        pendingEdge = null
        dragging = false
    }

    /** Background hides handles and cancels an in-flight drag; the source range survives. */
    fun onBackground() {
        inBackground = true
        dragging = false
        pendingEdge = null
    }

    fun onForeground() {
        inBackground = false
    }

    /** Cancel clears the selection and therefore every handle and action entry. */
    fun cancel() {
        active = false
        anchorSource = null
        focusSource = null
        dragging = false
        pendingEdge = null
    }

    fun copy(mode: SelectionCopyMode): SelectionCopyResult {
        if (!active) return SelectionCopyResult.Empty
        val (start, end) = rangeOrNull() ?: return SelectionCopyResult.Empty
        if (end <= start) return SelectionCopyResult.Empty
        val chars = when (mode) {
            SelectionCopyMode.SOURCE -> end - start
            SelectionCopyMode.DISPLAY -> displayLength(start, end)
        }
        if (chars > maxInlineCopyChars) {
            val shown = chars.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            return SelectionCopyResult.TooLarge(
                mode = mode,
                sourceStart = start,
                sourceEndExclusive = end,
                chars = shown,
                message = "选区过大（约 $shown 字符），请使用导出入口复制",
            )
        }
        val text = when (mode) {
            SelectionCopyMode.SOURCE -> source.substring(start.toInt(), end.toInt())
            SelectionCopyMode.DISPLAY -> {
                val projection = map
                if (projection == null) {
                    source.substring(start.toInt(), end.toInt())
                } else {
                    val projected = projection.projectedRangeFor(SourceRange(start, end))
                    projection.projectedText.substring(projected.start, projected.endExclusive)
                }
            }
        }
        return SelectionCopyResult.Text(mode, text, start, end)
    }

    fun shareRequest(mode: SelectionCopyMode): SelectionActionRequest? =
        actionRequest(SelectionActionKind.SHARE, mode)

    fun correctionRequest(mode: SelectionCopyMode): SelectionActionRequest? =
        actionRequest(SelectionActionKind.CORRECTION, mode)

    fun snapshot(): SelectionSnapshot {
        val range = if (active) rangeOrNull() else null
        val start = range?.first
        val end = range?.second
        val handles = if (active && start != null && end != null && end > start) computeHandles(start, end) else emptyList()
        return SelectionSnapshot(
            documentKey = documentKey,
            mode = mode,
            active = active,
            anchorSource = if (active) anchorSource else null,
            focusSource = if (active) focusSource else null,
            sourceStart = start,
            sourceEndExclusive = end,
            handles = handles,
            handlesVisible = !inBackground && handles.isNotEmpty(),
            dragging = dragging,
            pendingEdge = if (active) pendingEdge else null,
            pageTurnRequests = pageTurnRequests,
            scrollRequests = scrollRequests,
            ignoredCommits = ignoredCommits,
            selectionLengthSource = if (start != null && end != null) (end - start).coerceAtLeast(0L) else 0L,
            selectionLengthDisplay = if (start != null && end != null) displayLength(start, end).coerceAtLeast(0L) else 0L,
        )
    }

    private fun actionRequest(action: SelectionActionKind, mode: SelectionCopyMode): SelectionActionRequest? {
        if (!active) return null
        val (start, end) = rangeOrNull() ?: return null
        if (end <= start) return null
        return when (val result = copy(mode)) {
            is SelectionCopyResult.Text -> SelectionActionRequest(action, documentKey, start, end, result.text, false)
            is SelectionCopyResult.TooLarge -> SelectionActionRequest(action, documentKey, start, end, null, true)
            SelectionCopyResult.Empty -> null
        }
    }

    private fun rangeOrNull(): Pair<Long, Long>? {
        val a = anchorSource ?: return null
        val f = focusSource ?: return null
        return if (a <= f) a to f else f to a
    }

    private fun displayLength(start: Long, end: Long): Long {
        val projection = map ?: return end - start
        return projection.projectedRangeFor(SourceRange(start, end)).length.toLong()
    }

    private fun computeHandles(start: Long, end: Long): List<SelectionHandleBox> {
        val out = ArrayList<SelectionHandleBox>(2)
        val startGlyph = pages.asSequence().flatMap { it.glyphs.asSequence() }.firstOrNull { it.sourceStart == start }
        if (startGlyph != null) {
            out += SelectionHandleBox(
                SelectionHandleKind.START, start,
                startGlyph.left, startGlyph.top, startGlyph.right, startGlyph.bottom, true,
            )
        }
        val endGlyph = pages.asSequence().flatMap { it.glyphs.asSequence() }.firstOrNull { it.sourceEndExclusive == end }
        if (endGlyph != null) {
            out += SelectionHandleBox(
                SelectionHandleKind.END, end,
                endGlyph.left, endGlyph.top, endGlyph.right, endGlyph.bottom, true,
            )
        }
        return out
    }

    private fun edgeDirection(page: SelectionPage, x: Float, y: Float): SelectionEdgeDirection? {
        val b = page.bounds
        return when {
            y < b.top || x < b.left -> SelectionEdgeDirection.PREVIOUS
            y > b.bottom || x > b.right -> SelectionEdgeDirection.NEXT
            else -> null
        }
    }

    private fun hitBoundary(page: SelectionPage, x: Float, y: Float, requireInside: Boolean): Long? {
        if (requireInside) {
            val b = page.bounds
            if (x < b.left || x > b.right || y < b.top || y > b.bottom) return null
        }
        val glyphs = page.glyphs
        if (glyphs.isEmpty()) return null
        val onLine = glyphs.filter { y >= it.top && y <= it.bottom }
        val pool = if (onLine.isNotEmpty()) onLine else glyphs
        val chosen = pool.minWithOrNull(
            compareBy<SelectionGlyph> { g ->
                when {
                    x < g.left -> g.left - x
                    x > g.right -> x - g.right
                    else -> 0f
                }
            }.thenBy { kotlin.math.abs(y - (it.top + it.bottom) / 2f) }.thenBy { it.left },
        ) ?: return null
        return if (x < chosen.centerX) chosen.sourceStart else chosen.sourceEndExclusive
    }
}
