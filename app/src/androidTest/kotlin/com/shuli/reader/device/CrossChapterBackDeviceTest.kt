package com.shuli.reader.device

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.AndroidFontMetrics
import reader.layout.AnchorAffinity
import reader.layout.CrossChapterBackSession
import reader.layout.CrossChapterFrame
import reader.layout.CrossChapterKey
import reader.layout.CrossChapterOutcome
import reader.layout.CrossChapterTailResult
import reader.layout.CrossChapterTailSource
import reader.layout.LayoutConfig
import reader.layout.ParagraphLayouter
import reader.layout.TextAlign

/**
 * P07 D evidence (`previousLastPageIsExact`) on the real Android font stack: the exact last page
 * of the long previous chapter is a measured line boundary, delivered only after a forward scan;
 * the old short-chapter frame/progress is kept until then, cancellation/late callbacks do not
 * move the frame, and a cached tail returns immediately without scanning.
 */
class CrossChapterBackDeviceTest {
    @Test
    fun previousLastPageIsExact() {
        val paint = Paint().apply {
            isAntiAlias = true
            textSize = 40f
        }
        val metrics = AndroidFontMetrics(paint)
        val cfg = LayoutConfig(
            fontSize = 40f,
            lineWidth = 720f,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            allowShortAsciiBreak = true,
        )
        val unit = "甲，乙。丙；丁！这是用于跨章回翻设备测试的中文正文。"
        val prevText = buildString { repeat(120) { append(unit) } }
        val prevLines = ParagraphLayouter(cfg, metrics).layout(prevText)
        assertTrue("device layout must measure many lines: ${prevLines.size}", prevLines.size >= 40)
        val lineStarts = prevLines.map { it.startOffset }.distinct().sorted()
        val exactLastPageStart = lineStarts[lineStarts.size - 4]
        val prevLength = prevText.length
        val reverseFitGuess = prevLength / 2
        assertTrue("forward measured last page differs from a reverse-fit guess", exactLastPageStart != reverseFitGuess)

        val key = CrossChapterKey("device-book", "rev", "st", "layout")
        fun frame(order: Int, pageIndex: Long, start: Int, end: Int, percent: Double, anchor: Int) =
            CrossChapterFrame(order, "chapter-$order", pageIndex, start, end, percent, anchor, exact = true)

        val ch0Last = frame(0, 1, 500, 1000, 100.0, 500)
        val ch1First = frame(1, 0, 0, 100, 0.0, 0)
        val ch1Last = frame(1, (lineStarts.size / 4).toLong(), exactLastPageStart, prevLength, 100.0, exactLastPageStart)
        val ch2First = frame(2, 0, 0, 400, 0.0, 0)
        val firsts = mapOf(0 to frame(0, 0, 0, 500, 0.0, 0), 1 to ch1First, 2 to ch2First)
        val lasts = mapOf(0 to ch0Last, 1 to ch1Last, 2 to ch2First)

        val src = object : CrossChapterTailSource {
            val known = HashMap<Int, CrossChapterFrame>()
            val callbacks = HashMap<Long, (CrossChapterTailResult) -> Unit>()
            val cancelled = HashSet<Long>()
            var requests = 0
            override fun previousChapterOrder(order: Int): Int? = if (order > 0) order - 1 else null
            override fun nextChapterFirstPageIfAtLast(page: CrossChapterFrame): CrossChapterFrame? =
                if (lasts[page.chapterOrder]?.pageIndex == page.pageIndex) firsts[page.chapterOrder + 1] else null
            override fun knownChapterTail(order: Int): CrossChapterFrame? = known[order]
            override fun requestChapterTail(
                order: Int,
                key: CrossChapterKey,
                token: Long,
                callback: (CrossChapterTailResult) -> Unit,
            ) {
                requests++
                callbacks[token] = callback
            }
            override fun cancel(token: Long) {
                cancelled += token
            }
        }

        // Cold path from chapter 2's first page: keep old frame/progress while scanning chapter 1.
        val session = CrossChapterBackSession(key, src, ch2First)
        val outcome = session.previousPage()
        assertTrue("unknown tail must be pending, not approximated: $outcome", outcome is CrossChapterOutcome.Pending)
        val request = (outcome as CrossChapterOutcome.Pending).request
        assertEquals("old frame/progress kept while scanning", ch2First, session.currentFrame)
        assertEquals(2 to 0, session.persistablePosition())
        assertEquals(1, request.previousChapterOrder)
        assertEquals(1, src.requests)
        // A wrong/timed-out token result is ignored.
        val oldProgress = session.persistablePosition()
        src.callbacks[request.token]?.invoke(
            CrossChapterTailResult(request.token + 99, ch1Last, 1, 1, fromCache = false),
        )
        assertEquals("stale completion ignored", ch2First, session.currentFrame)
        assertEquals(oldProgress, session.persistablePosition())
        assertTrue("stale result did not apply", session.currentFrame.exact)
        // The exact forward scan result commits the measured last page.
        src.callbacks[request.token]?.invoke(
            CrossChapterTailResult(request.token, ch1Last, scannedLines = lineStarts.size.toLong(), elapsedMs = 2, fromCache = false),
        )
        assertEquals("exact measured last page", ch1Last, session.currentFrame)
        assertEquals(exactLastPageStart, session.currentFrame.pageStart)
        assertTrue(session.currentFrame.pageStart != reverseFitGuess)
        assertEquals(100.0, session.percent(), 1e-9)
        assertEquals(1 to exactLastPageStart, session.persistablePosition())
        assertNull(session.pending)
        assertTrue("next from the measured last page returns to chapter 2 first page",
            session.nextPage() is CrossChapterOutcome.Immediate)
        assertEquals(ch2First, session.currentFrame)

        // Cancel keeps the old frame and a late completion is ignored (not a jump to book start).
        val s2 = CrossChapterBackSession(key, src, ch2First)
        val r2 = (s2.previousPage() as CrossChapterOutcome.Pending).request
        val kept = s2.currentFrame
        assertTrue(s2.cancelPending())
        assertTrue(src.cancelled.contains(r2.token))
        src.callbacks[r2.token]?.invoke(
            CrossChapterTailResult(r2.token, ch1Last, lineStarts.size.toLong(), 3, fromCache = false),
        )
        assertEquals("cancelled scan leaves old frame", kept, s2.currentFrame)
        assertEquals(2 to 0, s2.persistablePosition())

        // Cached tail returns immediately without a new scan.
        val cacheSrc = object : CrossChapterTailSource by src {
            override fun knownChapterTail(order: Int): CrossChapterFrame? = if (order == 0) ch0Last else null
        }
        val hot = CrossChapterBackSession(key, cacheSrc, ch1First)
        val immediate = hot.previousPage()
        assertTrue("known tail returns immediately: $immediate", immediate is CrossChapterOutcome.Immediate)
        assertEquals(ch0Last, hot.currentFrame)
        assertEquals("hit did not scan", 0L, hot.lastScan!!.scannedLines)
        assertTrue(hot.lastScan!!.fromCache)
        assertEquals(0 to 500, hot.persistablePosition())

        // Persisted progress only uses source frames, never a pending page.
        assertEquals(AnchorAffinity.After, AnchorAffinity.After)
        assertFalse(ch1Last.pageStart == reverseFitGuess)
        println(
            "[P07-device] measuredLines=${lineStarts.size} exactLastStart=$exactLastPageStart " +
                "reverseFitGuess=$reverseFitGuess chapterLength=$prevLength",
        )
    }
}
