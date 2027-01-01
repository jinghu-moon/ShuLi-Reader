package com.shuli.reader.ui.reader

import kotlin.math.floor

/**
 * N04: drag preview and one-step return history for absolute jumps.
 *
 * A drag locks its ratio mode and start location when it begins. Preview updates never touch
 * the official reading progress or history; only [JumpPreviewSession.commit] records one
 * history entry. [ReaderJumpHistory.backTarget] re-resolves the stored source offset through
 * the caller's current chapter mapping, so re-chaptering does not strand the reader.
 */
internal enum class JumpRatioMode { CharacterRatio, ExactBookPages }

internal data class ReaderJumpTarget(
    val chapterIndex: Int,
    val charOffset: Int,
    val globalOffset: Long,
    val pageInChapter: Int? = null,
    val chapterTitle: String = "",
    val context: String = "",
)

internal data class ReaderJumpPreview(
    val ratio: Double,
    val mode: JumpRatioMode,
    val target: ReaderJumpTarget,
)

internal data class ReaderJumpRecord(
    val from: ReaderJumpTarget,
    val to: ReaderJumpTarget,
    val mode: JumpRatioMode,
)

internal class ReaderJumpHistory(private val maxEntries: Int = 32) {
    private val entries = ArrayDeque<ReaderJumpRecord>()

    val size: Int get() = entries.size
    val canGoBack: Boolean get() = entries.isNotEmpty()

    fun record(from: ReaderJumpTarget, to: ReaderJumpTarget, mode: JumpRatioMode): Boolean {
        if (sameLocation(from, to)) return false
        entries.addLast(ReaderJumpRecord(from, to, mode))
        if (maxEntries > 0) {
            while (entries.size > maxEntries) entries.removeFirst()
        } else {
            entries.clear()
        }
        return true
    }

    /**
     * Pops one jump and returns its origin re-resolved by [resolve] against the current book;
     * a null resolution skips that entry. Returns null when there is nothing to return to.
     */
    fun backTarget(resolve: (ReaderJumpTarget) -> ReaderJumpTarget?): ReaderJumpTarget? {
        while (entries.isNotEmpty()) {
            val record = entries.removeLast()
            val resolved = resolve(record.from)
            if (resolved != null) return resolved
        }
        return null
    }

    fun clear() {
        entries.clear()
    }

    private fun sameLocation(from: ReaderJumpTarget, to: ReaderJumpTarget): Boolean =
        when {
            from.chapterIndex != to.chapterIndex -> false
            // Character-precise target (TOC/bookmark/slider in source ratio mode).
            to.pageInChapter == null ->
                from.charOffset == to.charOffset && from.globalOffset == to.globalOffset
            // Page-precise target (exact book pages); its globalOffset is only the chapter start.
            from.pageInChapter != null -> from.pageInChapter == to.pageInChapter
            else -> from.charOffset == to.charOffset
        }
}

internal class JumpPreviewSession(private val history: ReaderJumpHistory) {
    private var lockedMode: JumpRatioMode? = null
    private var start: ReaderJumpTarget? = null
    private var resolver: ((Double) -> ReaderJumpTarget?)? = null
    private var preview: ReaderJumpPreview? = null

    val mode: JumpRatioMode? get() = lockedMode
    val currentPreview: ReaderJumpPreview? get() = preview
    val isActive: Boolean get() = lockedMode != null

    fun begin(
        mode: JumpRatioMode,
        from: ReaderJumpTarget,
        resolver: (Double) -> ReaderJumpTarget?,
    ) {
        lockedMode = mode
        start = from
        this.resolver = resolver
        preview = null
    }

    fun update(ratio: Double): ReaderJumpPreview? {
        val mode = lockedMode ?: return null
        val clamped = sanitizeRatio(ratio)
        val target = resolver?.invoke(clamped) ?: return null
        return ReaderJumpPreview(clamped, mode, target).also { preview = it }
    }

    /** Atomically finalizes the last preview and pushes at most one history entry. */
    fun commit(ratio: Double): ReaderJumpPreview? {
        if (lockedMode == null) return null
        val committed = update(ratio) ?: run {
            cancel()
            return null
        }
        start?.let { history.record(it, committed.target, committed.mode) }
        reset()
        return committed
    }

    fun cancel() {
        reset()
    }

    private fun reset() {
        lockedMode = null
        start = null
        resolver = null
        preview = null
    }
}

internal fun jumpGlobalOffsetForRatio(ratio: Double, totalChars: Long): Long {
    if (totalChars <= 0L) return 0L
    val clamped = sanitizeRatio(ratio)
    return floor(clamped * totalChars.toDouble())
        .toLong()
        .coerceIn(0L, totalChars - 1L)
}

internal fun jumpPageForRatio(ratio: Double, totalPages: Int): Int {
    if (totalPages <= 0) return 1
    val clamped = sanitizeRatio(ratio)
    return floor(clamped * totalPages.toDouble()).toInt().coerceIn(1, totalPages)
}

/** Largest chapter start <= [globalOffset], plus the chapter-local offset. */
internal fun locateJumpOffset(chapterOffsets: LongArray, globalOffset: Long): Pair<Int, Int>? {
    if (chapterOffsets.isEmpty() || globalOffset < chapterOffsets[0]) return null
    var low = 0
    var high = chapterOffsets.lastIndex
    var found = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (chapterOffsets[mid] <= globalOffset) {
            found = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    if (found < 0) return null
    val local = (globalOffset - chapterOffsets[found]).coerceAtLeast(0L).toInt()
    return found to local
}

private fun sanitizeRatio(ratio: Double): Double =
    if (ratio.isFinite()) ratio.coerceIn(0.0, 1.0) else 0.0
