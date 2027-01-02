package reader.layout

/** Identity of a cold/hot jump; stale exact pagination for another key must never move the view. */
data class ColdJumpKey(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
    val chapterId: String,
)

/** Local window of legal page-start boundaries around the jump target (temporary layout). */
data class LocalPageWindow(val pageStarts: List<Int>)

/** Exact chapter pagination delivered asynchronously by background counting. */
data class ExactPageResult(
    val key: ColdJumpKey,
    val pageStarts: List<Int>,
    val totalPages: Int,
    val complete: Boolean = true,
)

/** What the reader shows now. Temporary frames never carry a global/temporary page number. */
data class ColdJumpFrame(
    val pageStart: Int,
    val pageEnd: Int,
    val targetUtf16: Int,
    val highlightStart: Int,
    val highlightEnd: Int,
    val temporary: Boolean,
    /** Index inside the temporary local window, or null once exact pages are active. */
    val localPageOrdinal: Int?,
    val globalPage: Long?,
    val totalPages: Int?,
    val percent: Double,
    val exactApplied: Boolean,
)

/** Persisted jump position: source coordinates only, never a temporary or global page number. */
data class PersistedJumpPosition(
    val bookId: String,
    val textRevision: String,
    val structureRevision: String,
    val utf16: Int,
    val affinity: AnchorAffinity,
)

/**
 * P06 cold-jump session.
 *
 * - A cold jump immediately shows a temporary page from legal local boundaries around the
 *   target, keeps the target highlight and the percentage (source-based) first.
 * - Local next/previous stay inside the temporary window and are reversible; consumed
 *   boundaries are retained and temporary page ordinals are never persistable.
 * - Exact pages arriving in the background are held pending and do not change the current
 *   frame. Only the next active navigation (rebase/next/previous) switches to exact pages; a
 *   hot jump with exact pages already known lands directly on the same exact page/frame.
 */
class ColdJumpSession private constructor(
    val key: ColdJumpKey,
    private val chapterLength: Int,
    private val targetUtf16: Int,
    private val highlightStart: Int,
    private val highlightEnd: Int,
    localPageStarts: List<Int>,
    initialExact: ExactPageResult?,
    applyExactImmediately: Boolean,
) {
    private val localStarts: List<Int> = localPageStarts.distinct().sorted()
    private var localIdx: Int
    private var exactStarts: List<Int>? = null
    private var exactTotal: Int? = null
    private var exactIdx: Int = -1
    private val consumed = LinkedHashSet<Int>()

    var pendingExact: ExactPageResult? = null
        private set
    var exactApplied: Boolean = false
        private set
    var currentFrame: ColdJumpFrame
        private set

    init {
        require(key.bookId.isNotBlank() && key.chapterId.isNotBlank() && key.layoutKey.isNotBlank()) {
            "jump key must identify a book, chapter and layout"
        }
        require(chapterLength > 0) { "chapterLength must be positive" }
        require(targetUtf16 in 0 until chapterLength) { "target outside chapter" }
        require(highlightStart in 0..highlightEnd && highlightEnd <= chapterLength) { "invalid highlight range" }
        require(localStarts.isNotEmpty() && localStarts.all { it in 0 until chapterLength }) {
            "local page starts must be legal chapter offsets"
        }
        require(localStarts.first() <= targetUtf16) { "local window must cover the jump target" }
        localIdx = pageIndexContaining(localStarts, targetUtf16)
        if (initialExact != null) {
            require(validateExact(initialExact)) { "exact pagination is invalid or incomplete" }
            if (applyExactImmediately) {
                exactStarts = initialExact.pageStarts
                exactTotal = initialExact.totalPages
                exactApplied = true
                exactIdx = pageIndexContaining(initialExact.pageStarts, targetUtf16)
                currentFrame = exactFrame(exactIdx)
                consumed += initialExact.pageStarts[exactIdx]
            } else {
                pendingExact = initialExact
                currentFrame = localFrame(localIdx)
                consumed += currentFrame.pageStart
            }
        } else {
            currentFrame = localFrame(localIdx)
            consumed += currentFrame.pageStart
        }
    }

    /** Temporary page ordinal (within the supplied window) when temporary, else null. */
    val temporaryPageOrdinal: Int?
        get() = currentFrame.localPageOrdinal

    /** Global page is persistable only when it is exact, never while the frame is temporary. */
    val persistableGlobalPage: Long?
        get() = if (currentFrame.exactApplied && !currentFrame.temporary) currentFrame.globalPage else null

    fun persistablePosition(): PersistedJumpPosition = PersistedJumpPosition(
        bookId = key.bookId,
        textRevision = key.textRevision,
        structureRevision = key.structureRevision,
        utf16 = targetUtf16,
        affinity = AnchorAffinity.After,
    )

    fun consumedBoundaries(): List<Int> = consumed.toList()

    /**
     * Background exact pages arrived. For a matching key the result is held pending and the
     * current frame is left byte-for-byte unchanged; wrong key/version/incomplete results are
     * rejected. After exact pages have been applied, later/duplicate results are ignored.
     */
    fun onExactArrived(result: ExactPageResult): Boolean {
        if (exactApplied) return false
        if (result.key != key) return false
        if (!validateExact(result)) return false
        pendingExact = result
        return true
    }

    /** Active navigation without a page step (e.g. menu/slider confirmation). */
    fun rebaseToExactOnNextNavigation(): ColdJumpFrame {
        if (!exactApplied && pendingExact != null) applyPendingExact()
        return currentFrame
    }

    fun next(): ColdJumpFrame {
        if (!exactApplied && pendingExact != null) {
            applyPendingExact()
            val targetIdx = exactIdx + 1
            if (targetIdx < exactStarts!!.size) setExactFrame(targetIdx)
            return currentFrame
        }
        if (exactApplied) {
            if (exactIdx + 1 < exactStarts!!.size) setExactFrame(exactIdx + 1)
            return currentFrame
        }
        if (localIdx + 1 < localStarts.size) {
            localIdx++
            currentFrame = localFrame(localIdx)
            consumed += currentFrame.pageStart
        }
        return currentFrame
    }

    fun previous(): ColdJumpFrame {
        if (!exactApplied && pendingExact != null) {
            applyPendingExact()
            val targetIdx = exactIdx - 1
            if (targetIdx >= 0) setExactFrame(targetIdx)
            return currentFrame
        }
        if (exactApplied) {
            if (exactIdx > 0) setExactFrame(exactIdx - 1)
            return currentFrame
        }
        if (localIdx > 0) {
            localIdx--
            currentFrame = localFrame(localIdx)
            consumed += currentFrame.pageStart
        }
        return currentFrame
    }

    private fun applyPendingExact() {
        val pending = pendingExact ?: return
        exactStarts = pending.pageStarts
        exactTotal = pending.totalPages
        exactApplied = true
        pendingExact = null
        exactIdx = pageIndexContaining(pending.pageStarts, targetUtf16)
        currentFrame = exactFrame(exactIdx)
        consumed += pending.pageStarts[exactIdx]
    }

    private fun setExactFrame(index: Int) {
        exactIdx = index
        currentFrame = exactFrame(index)
        consumed += exactStarts!![index]
    }

    private fun localFrame(index: Int): ColdJumpFrame {
        val start = localStarts[index]
        val end = if (index + 1 < localStarts.size) localStarts[index + 1] else chapterLength
        return ColdJumpFrame(
            pageStart = start,
            pageEnd = end,
            targetUtf16 = targetUtf16,
            highlightStart = highlightStart,
            highlightEnd = highlightEnd,
            temporary = true,
            localPageOrdinal = index,
            globalPage = null,
            totalPages = null,
            percent = percentFor(start, end),
            exactApplied = false,
        )
    }

    private fun exactFrame(index: Int): ColdJumpFrame {
        val starts = requireNotNull(exactStarts)
        val start = starts[index]
        val end = if (index + 1 < starts.size) starts[index + 1] else chapterLength
        return ColdJumpFrame(
            pageStart = start,
            pageEnd = end,
            targetUtf16 = targetUtf16,
            highlightStart = highlightStart,
            highlightEnd = highlightEnd,
            temporary = false,
            localPageOrdinal = null,
            globalPage = index + 1L,
            totalPages = exactTotal,
            percent = percentFor(start, end),
            exactApplied = true,
        )
    }

    private fun percentFor(pageStart: Int, pageEnd: Int): Double {
        val anchor = if (targetUtf16 in pageStart until pageEnd) targetUtf16 else pageStart
        return anchor.toDouble() / chapterLength.toDouble() * 100.0
    }

    private fun pageIndexContaining(starts: List<Int>, offset: Int): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun validateExact(result: ExactPageResult): Boolean {
        if (!result.complete) return false
        if (result.pageStarts.isEmpty()) return false
        if (result.totalPages != result.pageStarts.size) return false
        var previous = -1
        for (start in result.pageStarts) {
            if (start < 0 || start >= chapterLength || start <= previous) return false
            previous = start
        }
        return result.pageStarts.first() == 0
    }

    companion object {
        /** Cold jump: immediate temporary window from [localPageStarts]; exact pages may arrive later. */
        fun coldJump(
            key: ColdJumpKey,
            chapterLength: Int,
            targetUtf16: Int,
            highlightStart: Int = targetUtf16,
            highlightEnd: Int = (targetUtf16 + 1).coerceAtMost(chapterLength),
            localPageStarts: List<Int>,
        ): ColdJumpSession = ColdJumpSession(
            key = key,
            chapterLength = chapterLength,
            targetUtf16 = targetUtf16,
            highlightStart = highlightStart,
            highlightEnd = highlightEnd,
            localPageStarts = localPageStarts,
            initialExact = null,
            applyExactImmediately = false,
        )

        /** Hot jump: exact pages already known, so the jump lands directly on the exact frame. */
        fun hotJump(
            key: ColdJumpKey,
            chapterLength: Int,
            targetUtf16: Int,
            highlightStart: Int = targetUtf16,
            highlightEnd: Int = (targetUtf16 + 1).coerceAtMost(chapterLength),
            exact: ExactPageResult,
        ): ColdJumpSession = ColdJumpSession(
            key = key,
            chapterLength = chapterLength,
            targetUtf16 = targetUtf16,
            highlightStart = highlightStart,
            highlightEnd = highlightEnd,
            localPageStarts = exact.pageStarts,
            initialExact = exact,
            applyExactImmediately = true,
        )
    }
}
