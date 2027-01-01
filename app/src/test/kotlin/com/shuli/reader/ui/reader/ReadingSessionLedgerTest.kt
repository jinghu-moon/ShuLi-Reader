package com.shuli.reader.ui.reader

import com.shuli.reader.data.ReadingSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

class ReadingSessionLedgerTest {

    @Test
    fun jumpsDoNotInflateReading() {
        val ledger = ReadingSessionLedger()
        // First visible page: 1,000 chars.
        ledger.onVisibleRange(SourceRange(0, 1_000))
        assertEquals(1_000L, ledger.readChars)
        assertEquals(1_000L, ledger.takeUnreportedChars())
        assertEquals(0L, ledger.takeUnreportedChars())

        // Jump to the last chapter: only the newly visible 1,000-char page is credited, never
        // the 89,000-char gap that was not drawn.
        ledger.onJumpStarted()
        ledger.onVisibleRange(SourceRange(90_000, 91_000))
        assertEquals(2_000L, ledger.readChars)
        assertEquals(1_000L, ledger.takeUnreportedChars())
        assertFalse("a jump must not mark the book finished", ledger.isFinished)

        // Jump back and re-read the first page: nothing new. A partially overlapping range only
        // credits the extension.
        ledger.onJumpStarted()
        ledger.onVisibleRange(SourceRange(0, 1_000))
        assertEquals(0L, ledger.takeUnreportedChars())
        ledger.onVisibleRange(SourceRange(500, 1_500))
        assertEquals(500L, ledger.takeUnreportedChars())
        assertEquals(2_500L, ledger.readChars)
        assertFalse(ledger.isFinished)
    }

    @Test
    fun singlePageBookDoesNotAutoFinishOnFirstDisplay() {
        val ledger = ReadingSessionLedger()
        ledger.onVisibleRange(SourceRange(0, 420))
        assertEquals(420L, ledger.readChars)
        assertEquals(420L, ledger.takeUnreportedChars())
        assertFalse("first display of a single-page book is 0% and not finished", ledger.isFinished)

        // Another passive redraw of the same page is not an explicit finish either.
        ledger.onVisibleRange(SourceRange(0, 420))
        assertFalse(ledger.isFinished)
        assertEquals(0L, ledger.takeUnreportedChars())

        // Turning beyond the last page is the explicit completion event.
        ledger.onEndOfBookAttempt()
        assertTrue(ledger.isFinished)
        // Finished state is sticky even if the reader scrolls back to re-read.
        ledger.onVisibleRange(SourceRange(0, 200))
        assertTrue(ledger.isFinished)
    }

    @Test
    fun explicitFinishIsSeparateFromVisibleProgress() {
        val ledger = ReadingSessionLedger()
        ledger.onVisibleRange(SourceRange(10, 60))
        assertFalse(ledger.isFinished)
        ledger.explicitFinish()
        assertTrue(ledger.isFinished)
    }

    @Test
    fun adjacentAndOverlappingRangesAreUnionedExactlyOnce() {
        val ledger = ReadingSessionLedger()
        assertEquals(100L, ledger.onVisibleRange(SourceRange(0, 100)))
        assertEquals(100L, ledger.onVisibleRange(SourceRange(100, 200)))
        assertEquals(0L, ledger.onVisibleRange(SourceRange(50, 150)))
        assertEquals(0L, ledger.onVisibleRange(SourceRange(150, 200)))
        assertEquals(50L, ledger.onVisibleRange(SourceRange(200, 250)))
        assertEquals(250L, ledger.readChars)
        assertEquals(250L, ledger.takeUnreportedChars())
        assertEquals(0L, ledger.takeUnreportedChars())
    }

    @Test
    fun emptyRangesAddNothingAndNeverFinish() {
        val ledger = ReadingSessionLedger()
        ledger.onVisibleRange(SourceRange(5, 5))
        ledger.onVisibleRange(SourceRange(0, 0))
        assertEquals(0L, ledger.readChars)
        assertFalse(ledger.isFinished)
        assertEquals(0L, ledger.takeUnreportedChars())
    }

    @Test
    fun foregroundPauseDoesNotInflateReadingTime() {
        // Existing active-interval tracker: background time between pause and resume is excluded
        // even when the app is away for an hour.
        val tracker = ReadingSessionTracker(idleTimeoutMs = 90_000L, startTimeMs = 1_000L)
        tracker.onPause(nowMs = 5_000L) // 4 seconds foreground
        tracker.onResume(nowMs = 3_600_000L)
        val total = tracker.drainActiveSeconds(nowMs = 3_601_000L) // 1 second after resume
        assertEquals("background hour must not be counted: 4s before + 1s after", 5L, total)
    }

    @Test
    fun idleGapIsCappedByExistingTracker() {
        val tracker = ReadingSessionTracker(idleTimeoutMs = 90_000L, startTimeMs = 0L)
        // Activity at 10s, then nothing for an hour; only up to idle timeout after last activity.
        tracker.onActivity(nowMs = 10_000L)
        val seconds = tracker.drainActiveSeconds(nowMs = 3_600_000L)
        assertEquals(100L, seconds)
    }

    @Test
    fun endOfBookAttemptIsIdempotent() {
        val ledger = ReadingSessionLedger()
        ledger.onEndOfBookAttempt()
        ledger.onEndOfBookAttempt()
        ledger.explicitFinish()
        assertTrue(ledger.isFinished)
        assertEquals(0L, ledger.readChars)
    }
}
