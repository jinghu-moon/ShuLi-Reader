package com.shuli.reader.ui.reader

/**
 * N07: one continuous preview burst of typography/viewport changes keeps the focus captured
 * by its first change. Every relayout request gets a new generation; a frame carrying an old
 * generation can never replace the current one, and cancel restores the original focus.
 */
internal data class RelayoutAnchor(
    val chapterIndex: Int,
    val charOffset: Int,
)

internal class RelayoutFocusSession {
    private var lockedFocus: RelayoutAnchor? = null
    private var generationCounter: Long = 0L

    val currentFocus: RelayoutAnchor? get() = lockedFocus
    val active: Boolean get() = lockedFocus != null
    val generation: Long get() = generationCounter

    /** Starts or extends a preview burst; the very first focus of the burst is kept. */
    fun begin(anchor: RelayoutAnchor): Long {
        if (lockedFocus == null) {
            lockedFocus = RelayoutAnchor(
                chapterIndex = anchor.chapterIndex.coerceAtLeast(0),
                charOffset = anchor.charOffset.coerceAtLeast(0),
            )
        }
        generationCounter += 1L
        return generationCounter
    }

    /** Returns true only for the newest relayout generation; old frames are stale. */
    fun isCurrent(requestedGeneration: Long): Boolean =
        lockedFocus != null && requestedGeneration == generationCounter

    /** Cancels the burst and returns the original focus that must be restored. */
    fun cancel(): RelayoutAnchor? {
        val restored = lockedFocus
        lockedFocus = null
        generationCounter += 1L
        return restored
    }

    /** Ends the burst after its final frame was confirmed and returns the kept focus. */
    fun finish(): RelayoutAnchor? {
        val kept = lockedFocus
        lockedFocus = null
        generationCounter += 1L
        return kept
    }
}
