package com.shuli.reader.ui.reader

import reader.layout.SourceRange

/**
 * N06: reading-amount and completion ledger.
 *
 * Characters are credited only for visibly drawn source ranges; the union of covered ranges
 * means a jump never credits the skipped gap and re-reading never inflates the total. Reading
 * completion is an explicit event, separate from the displayed progress percent.
 */
internal class ReadingSessionLedger {
    private data class Span(val start: Long, val endExclusive: Long)

    private val covered = ArrayList<Span>()

    var visibleRange: SourceRange? = null
        private set
    var readChars: Long = 0L
        private set
    var isFinished: Boolean = false
        private set
    private var unreportedChars: Long = 0L

    /** Records a visibly drawn range. Overlapping or repeated ranges add no extra characters. */
    fun onVisibleRange(range: SourceRange): Long {
        visibleRange = range
        if (range.isEmpty) return 0L
        var newlyRead = range.length
        val merged = ArrayList<Span>(covered.size + 1)
        var newStart = range.start
        var newEnd = range.endExclusive
        var inserted = false
        for (span in covered) {
            when {
                span.endExclusive < newStart -> merged += span
                newEnd < span.start -> {
                    if (!inserted) {
                        merged += Span(newStart, newEnd)
                        inserted = true
                    }
                    merged += span
                }
                else -> {
                    newlyRead -= overlap(range, span)
                    newStart = minOf(newStart, span.start)
                    newEnd = maxOf(newEnd, span.endExclusive)
                }
            }
        }
        if (!inserted) merged += Span(newStart, newEnd)
        covered.clear()
        covered.addAll(merged)
        readChars += newlyRead
        unreportedChars += newlyRead
        return newlyRead
    }

    /** A jump cuts the accounting interval; the skipped gap is never credited. */
    fun onJumpStarted() {
        // No interval is opened for the skipped gap. The next visible range is credited on its own.
    }

    /** Turning past the last page (or an explicit finish action) marks the book finished. */
    fun onEndOfBookAttempt() {
        isFinished = true
    }

    fun explicitFinish() {
        isFinished = true
    }

    /** Newly read characters since the previous report; resets only this delta. */
    fun takeUnreportedChars(): Long {
        val delta = unreportedChars
        unreportedChars = 0L
        return delta
    }

    private fun overlap(a: SourceRange, b: Span): Long {
        val left = maxOf(a.start, b.start)
        val right = minOf(a.endExclusive, b.endExclusive)
        return (right - left).coerceAtLeast(0L)
    }
}
