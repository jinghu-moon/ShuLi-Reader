package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * I04 contract: a physical line emits start, bounded fixed-range fragments and an end event.
 * Oversized lines (2M unpunctuated or all-space) flush fragments before their newline; only
 * one bounded fragment and a bounded title prefix are retained. Whitespace is counts+ranges.
 */
class PhysicalLineScannerTest {
    private class Recorder {
        var startedEvents = 0
        var fragmentEvents = 0
        var endedEvents = 0
        var fragmentChars = 0L
        var maxFragmentChars = 0
        val starts = ArrayList<Long>()
        val fragmentRanges = ArrayList<SourceRange>()
        val fragmentLineIds = ArrayList<Long>()
        val ended = ArrayList<LineEndedEvent>()

        fun onEvent(event: PhysicalLineEvent) {
            when (event) {
                is LineStartedEvent -> {
                    startedEvents += 1
                    starts += event.startOffset
                }
                is LineFragmentEvent -> {
                    fragmentEvents += 1
                    fragmentRanges += event.sourceRange
                    fragmentLineIds += event.lineId
                    fragmentChars += event.text.length.toLong()
                    maxFragmentChars = maxOf(maxFragmentChars, event.text.length)
                }
                is LineEndedEvent -> {
                    endedEvents += 1
                    ended += event
                }
            }
        }
    }

    @Test
    fun oversizedLinesFlushBeforeNewline() {
        val t0 = System.nanoTime()

        // 2,000,000 unpunctuated full-width characters on one line.
        val scanner = PhysicalLineScanner()
        val rec = Recorder()
        val big = "甲".repeat(2_000_000)
        var i = 0
        while (i < big.length) {
            val j = minOf(big.length, i + 8192)
            scanner.accept(big.substring(i, j), rec::onEvent)
            assertTrue("no LineEnded before the newline", rec.ended.isEmpty())
            assertTrue(
                "fragment buffer must stay bounded: ${scanner.bufferedFragmentChars}",
                scanner.bufferedFragmentChars <= PhysicalLineScanner.DEFAULT_FRAGMENT_CHARS,
            )
            assertTrue(
                "title evidence must stay bounded: ${scanner.currentTitleEvidenceChars}",
                scanner.currentTitleEvidenceChars <= PhysicalLineScanner.DEFAULT_TITLE_EVIDENCE_CHARS,
            )
            i = j
        }
        assertTrue("fragments must flush before the newline", rec.fragmentEvents > 0)
        assertEquals(big.length / 4096, rec.fragmentEvents)
        assertEquals((big.length / 4096) * 4096L, rec.fragmentChars)
        assertEquals(big.length % 4096, scanner.bufferedFragmentChars)
        assertEquals(1, rec.startedEvents)
        assertEquals(0L, rec.starts.single())
        assertTrue(rec.maxFragmentChars <= 4096)
        assertTrue(rec.fragmentRanges.all { it.start >= 0L && it.endExclusive <= big.length.toLong() })
        assertTrue(rec.fragmentRanges.zipWithNext().all { (a, b) -> a.endExclusive == b.start })
        assertTrue("all fragments belong to line 0", rec.fragmentLineIds.all { it == 0L })

        scanner.accept("\n", rec::onEvent)
        scanner.finish(rec::onEvent)
        assertEquals(1, rec.endedEvents)
        val end = rec.ended.single()
        assertEquals(0L, end.lineId)
        assertEquals(SourceRange(0L, 2_000_000L), end.sourceRange)
        assertTrue(end.terminatedByNewline)
        assertFalse(end.isBlank)
        assertEquals(4_000_000, end.width) // 2M full-width characters
        assertEquals(0, end.whitespace.totalCount)
        assertEquals(0, end.whitespace.leadingCount)
        assertNull(end.whitespace.leadingRange)
        assertEquals(0, end.whitespace.trailingCount)
        assertNull(end.whitespace.trailingRange)
        assertEquals(64, end.titleEvidence.length)
        assertEquals("甲".repeat(64), end.titleEvidence)
        assertFalse(end.titleCandidate)
        assertEquals(2_000_000L, rec.fragmentChars)
        assertEquals(489, rec.fragmentEvents) // 488 full fragments + the final 1,152-char fragment
        assertEquals(2_000_001L, scanner.consumedUtf16)
        assertEquals(0, scanner.bufferedFragmentChars)

        // 2,000,000 spaces on one line: also flushed before the newline, tracked as counts/ranges.
        val spaceScanner = PhysicalLineScanner()
        val spaceRec = Recorder()
        val spaces = " ".repeat(2_000_000)
        i = 0
        while (i < spaces.length) {
            val j = minOf(spaces.length, i + 8192)
            spaceScanner.accept(spaces.substring(i, j), spaceRec::onEvent)
            assertTrue("no LineEnded for the space line before newline", spaceRec.ended.isEmpty())
            assertTrue(spaceScanner.bufferedFragmentChars <= 4096)
            assertTrue(spaceScanner.currentTitleEvidenceChars <= 64)
            i = j
        }
        assertTrue("space fragments must flush before the newline", spaceRec.fragmentEvents > 0)
        assertTrue(spaceRec.fragmentRanges.zipWithNext().all { (a, b) -> a.endExclusive == b.start })
        assertEquals(0, spaceScanner.currentTitleEvidenceChars)
        spaceScanner.accept("\n", spaceRec::onEvent)
        spaceScanner.finish(spaceRec::onEvent)
        val spaceEnd = spaceRec.ended.single()
        assertEquals(SourceRange(0L, 2_000_000L), spaceEnd.sourceRange)
        assertTrue(spaceEnd.isBlank)
        assertEquals(2_000_000, spaceEnd.width)
        assertEquals(2_000_000, spaceEnd.whitespace.totalCount)
        assertEquals(2_000_000, spaceEnd.whitespace.leadingCount)
        assertEquals(SourceRange(0L, 2_000_000L), spaceEnd.whitespace.leadingRange)
        assertEquals(0, spaceEnd.whitespace.trailingCount)
        assertNull(spaceEnd.whitespace.trailingRange)
        assertEquals("", spaceEnd.titleEvidence)
        assertFalse(spaceEnd.titleCandidate)
        assertEquals(2_000_000L, spaceRec.fragmentChars)
        assertTrue(spaceRec.maxFragmentChars <= 4096)
        assertEquals(2_000_001L, spaceScanner.consumedUtf16)
        assertEquals(0, spaceScanner.bufferedFragmentChars)

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        println(
            "I04 perf oversized-lines elapsedMs=$elapsedMs chars=4000000 " +
                "fragments=${rec.fragmentEvents + spaceRec.fragmentEvents}",
        )
        assertTrue("2M+2M characters must stay linear (elapsedMs=$elapsedMs)", elapsedMs < 15_000)
    }

    @Test
    fun consecutiveHardWrappedLinesKeepFixedRangesAndBoundedTitleEvidence() {
        val lines = 2000
        val text = "  硬折行\n".repeat(lines) // 2 spaces + 3 full-width chars + LF = 6 code units
        val scanner = PhysicalLineScanner()
        val rec = Recorder()
        var i = 0
        while (i < text.length) {
            val j = minOf(text.length, i + 7)
            scanner.accept(text.substring(i, j), rec::onEvent)
            i = j
        }
        scanner.finish(rec::onEvent)

        assertEquals(lines, rec.startedEvents)
        assertEquals(lines, rec.fragmentEvents)
        assertEquals(lines, rec.endedEvents)
        for (index in 0 until lines) {
            val start = index * 6L
            val end = rec.ended[index]
            assertEquals(start, rec.starts[index])
            assertEquals(SourceRange(start, start + 5L), end.sourceRange)
            assertEquals(SourceRange(start, start + 5L), rec.fragmentRanges[index])
            assertEquals(index.toLong(), end.lineId)
            assertTrue(end.terminatedByNewline)
            assertFalse(end.isBlank)
            assertEquals(8, end.width) // 2 spaces + 3 full-width chars * 2
            assertEquals(2, end.whitespace.totalCount)
            assertEquals(2, end.whitespace.leadingCount)
            assertEquals(SourceRange(start, start + 2L), end.whitespace.leadingRange)
            assertEquals(0, end.whitespace.trailingCount)
            assertNull(end.whitespace.trailingRange)
            assertEquals("硬折行", end.titleEvidence)
            assertTrue(end.titleCandidate)
        }
        assertEquals(text.length.toLong(), scanner.consumedUtf16)
        assertEquals(0, scanner.bufferedFragmentChars)
        assertTrue(rec.maxFragmentChars <= 4096)
        assertEquals(0, scanner.currentTitleEvidenceChars)
    }

    @Test
    fun titleEvidenceTruncatesAndWhitespaceUsesCountsAndRanges() {
        val longLine = "  " + "标".repeat(100) + "\n" // 102 content units + LF
        val normal = "\u3000\t标题内容  \n   \n"
        val scanner = PhysicalLineScanner()
        val rec = Recorder()
        scanner.accept(longLine + normal, rec::onEvent)
        scanner.finish(rec::onEvent)
        assertEquals(3, rec.endedEvents)

        val first = rec.ended[0]
        assertEquals(SourceRange(0L, 102L), first.sourceRange)
        assertTrue(first.terminatedByNewline)
        assertFalse(first.isBlank)
        assertEquals(64, first.titleEvidence.length)
        assertEquals("标".repeat(64), first.titleEvidence)
        assertFalse(first.titleCandidate)
        assertEquals(2, first.whitespace.leadingCount)
        assertEquals(SourceRange(0L, 2L), first.whitespace.leadingRange)
        assertEquals(2, first.whitespace.totalCount)
        assertEquals(0, first.whitespace.trailingCount)
        assertEquals(202, first.width)

        val secondStart = 103L
        val second = rec.ended[1]
        assertEquals(SourceRange(secondStart, secondStart + 8L), second.sourceRange)
        assertTrue(second.terminatedByNewline)
        assertFalse(second.isBlank)
        assertEquals(13, second.width) // U+3000(2) + tab(1) + 4 full-width(8) + 2 spaces
        assertEquals(2, second.whitespace.leadingCount)
        assertEquals(SourceRange(secondStart, secondStart + 2L), second.whitespace.leadingRange)
        assertEquals(2, second.whitespace.trailingCount)
        assertEquals(SourceRange(secondStart + 6L, secondStart + 8L), second.whitespace.trailingRange)
        assertEquals(4, second.whitespace.totalCount)
        assertEquals("标题内容", second.titleEvidence)
        assertTrue(second.titleCandidate)

        val thirdStart = 112L
        val third = rec.ended[2]
        assertEquals(SourceRange(thirdStart, thirdStart + 3L), third.sourceRange)
        assertTrue(third.terminatedByNewline)
        assertTrue(third.isBlank)
        assertEquals(3, third.width)
        assertEquals(3, third.whitespace.leadingCount)
        assertEquals(SourceRange(thirdStart, thirdStart + 3L), third.whitespace.leadingRange)
        assertEquals(3, third.whitespace.totalCount)
        assertEquals(0, third.whitespace.trailingCount)
        assertNull(third.whitespace.trailingRange)
        assertEquals("", third.titleEvidence)
        assertFalse(third.titleCandidate)
    }
}
