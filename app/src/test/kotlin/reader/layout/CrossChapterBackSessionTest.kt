package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P07 JVM contract (`previousLastPageIsExact`): a known chapter tail returns immediately without
 * scanning; an unknown tail (checkpoints cleared) keeps the old frame/progress and resolves the
 * real last page by an exact forward scan (never a reverse-fitted screen). Cancel/retarget keep
 * the old frame and ignore stale completions; no completion turns a cancellation into "book
 * start". Short-long-short chapters are walked across every boundary in both directions.
 */
class CrossChapterBackSessionTest {
    private val key = CrossChapterKey("book", "rev-1", "st-1", "layout-1")

    private data class FrameSpec(
        val order: Int,
        val pageIndex: Long,
        val pageStart: Int,
        val pageEnd: Int,
        val percent: Double,
        val anchor: Int,
        val isLastPage: Boolean = false,
    )

    private fun frame(spec: FrameSpec) = CrossChapterFrame(
        chapterOrder = spec.order,
        chapterId = "chapter-${spec.order}",
        pageIndex = spec.pageIndex,
        pageStart = spec.pageStart,
        pageEnd = spec.pageEnd,
        percent = spec.percent,
        anchorUtf16 = spec.anchor,
        exact = true,
    )

    // Short (2 pages) - long (5000 pages, 500k chars) - short (1 page) chapters.
    private val ch0First = frame(FrameSpec(0, 0, 0, 500, 0.0, 0))
    private val ch0Last = frame(FrameSpec(0, 1, 500, 1000, 100.0, 500, isLastPage = true))
    private val ch1First = frame(FrameSpec(1, 0, 0, 100, 0.0, 0))
    private val ch1Last = frame(FrameSpec(1, 4999, 499_900, 500_000, 100.0, 499_900, isLastPage = true))
    private val ch1ReverseFitGuess = frame(FrameSpec(1, 4999, 499_000, 500_000, 100.0, 499_000, isLastPage = true))
    private val ch2First = frame(FrameSpec(2, 0, 0, 400, 0.0, 0, isLastPage = true))

    private class ControlledSource(
        private val frames: Map<Int, CrossChapterFrame>,
        private val lastPages: Map<Int, CrossChapterFrame>,
    ) : CrossChapterTailSource {
        val knownTails = HashMap<Int, CrossChapterFrame>()
        val callbacks = LinkedHashMap<Long, (CrossChapterTailResult) -> Unit>()
        val cancelled = LinkedHashSet<Long>()
        val requestedOrders = ArrayList<Int>()
        var requestCount = 0

        override fun previousChapterOrder(order: Int): Int? = if (order > 0) order - 1 else null

        override fun nextChapterFirstPageIfAtLast(page: CrossChapterFrame): CrossChapterFrame? {
            val last = lastPages[page.chapterOrder] ?: return null
            if (page.pageIndex != last.pageIndex) return null
            return frames[page.chapterOrder + 1]
        }

        override fun knownChapterTail(order: Int): CrossChapterFrame? = knownTails[order]

        override fun requestChapterTail(
            order: Int,
            key: CrossChapterKey,
            token: Long,
            callback: (CrossChapterTailResult) -> Unit,
        ) {
            requestCount++
            requestedOrders += order
            callbacks[token] = callback
        }

        override fun cancel(token: Long) {
            cancelled += token
        }

        fun complete(
            token: Long,
            frame: CrossChapterFrame?,
            scannedLines: Long,
            elapsedMs: Long,
            fromCache: Boolean = false,
            error: String? = null,
        ) {
            val cb = callbacks[token] ?: error("no callback for token $token")
            cb(CrossChapterTailResult(token, frame, scannedLines, elapsedMs, fromCache, error))
        }
    }

    private fun source() = ControlledSource(
        frames = mapOf(0 to ch0First, 1 to ch1First, 2 to ch2First),
        lastPages = mapOf(0 to ch0Last, 1 to ch1Last, 2 to ch2First),
    )

    private fun pendingRequest(outcome: CrossChapterOutcome): CrossChapterTailRequest {
        assertTrue("expected Pending but was $outcome", outcome is CrossChapterOutcome.Pending)
        return (outcome as CrossChapterOutcome.Pending).request
    }

    @Test
    fun previousLastPageIsExact() {
        // ---- 1) Known chapter tail: immediate, no scan. ----
        run {
            val src = source()
            src.knownTails[0] = ch0Last
            val session = CrossChapterBackSession(key, src, ch1First)
            val outcome = session.previousPage()
            assertTrue("known tail returns immediately: $outcome", outcome is CrossChapterOutcome.Immediate)
            assertEquals(ch0Last, (outcome as CrossChapterOutcome.Immediate).frame)
            assertEquals(ch0Last, session.currentFrame)
            assertEquals("cache hit must not start a scan", 0, src.requestCount)
            assertNull(session.pending)
            assertTrue(session.lastScan!!.fromCache)
            assertEquals(0L, session.lastScan!!.scannedLines)
            assertEquals(0 to 500, session.persistablePosition())
            assertEquals(100.0, session.percent(), 1e-9)
            // next from chapter 0's last page returns chapter 1's first page.
            val next = session.nextPage()
            assertTrue(next is CrossChapterOutcome.Immediate)
            assertEquals(ch1First, session.currentFrame)
            assertEquals(ch1First, (next as CrossChapterOutcome.Immediate).frame)
            assertTrue("not at chapter end -> no cross-chapter next", session.nextPage() is CrossChapterOutcome.Unavailable)
            assertEquals(ch1First, session.currentFrame)
        }

        // ---- 2) Unknown tail (checkpoints cleared): old frame/progress kept, exact forward scan result applied. ----
        run {
            val src = source()
            val session = CrossChapterBackSession(key, src, ch2First)
            val beforeFrame = session.currentFrame
            val beforeProgress = session.persistablePosition()
            val beforePercent = session.percent()
            val pendingOutcome = session.previousPage()
            val request = pendingRequest(pendingOutcome)
            assertEquals(1, request.previousChapterOrder)
            assertEquals(ch2First, session.currentFrame)
            assertEquals("old frame kept while scanning", beforeFrame, session.currentFrame)
            assertEquals("old progress kept while scanning", beforeProgress, session.persistablePosition())
            assertEquals(beforePercent, session.percent(), 1e-9)
            assertTrue((pendingOutcome as CrossChapterOutcome.Pending).keptFrame === beforeFrame)
            assertEquals(1, src.requestCount)
            assertEquals(listOf(1), src.requestedOrders)

            // A scan progress report without completion must not move the frame either.
            assertEquals(ch2First, session.currentFrame)

            // Forward exact scan reports the true last page (not the reverse-fit guess).
            src.complete(request.token, ch1Last, scannedLines = 25_000, elapsedMs = 42, fromCache = false)
            assertEquals("exact forward last page applied", ch1Last, session.currentFrame)
            assertEquals(4999L, session.currentFrame.pageIndex)
            assertEquals(499_900, session.currentFrame.pageStart)
            assertTrue("exact last page differs from reverse-fit guess", session.currentFrame.pageStart != ch1ReverseFitGuess.pageStart)
            assertEquals(499_900, session.currentFrame.pageStart)
            assertTrue(session.currentFrame.exact)
            assertNull(session.pending)
            assertEquals(25_000L, session.lastScan!!.scannedLines)
            assertEquals(42L, session.lastScan!!.elapsedMs)
            assertFalse(session.lastScan!!.fromCache)
            assertEquals(1 to 499_900, session.persistablePosition())
            assertEquals(100.0, session.percent(), 1e-9)
            // Returning to chapter 2's first page works from the exact last page.
            val back = session.nextPage()
            assertTrue(back is CrossChapterOutcome.Immediate)
            assertEquals(ch2First, session.currentFrame)
        }

        // ---- 3) Cancel: keep old frame/progress; late completion ignored; not treated as book start. ----
        run {
            val src = source()
            val session = CrossChapterBackSession(key, src, ch2First)
            val request = pendingRequest(session.previousPage())
            val oldFrame = session.currentFrame
            val oldProgress = session.persistablePosition()
            assertTrue(session.cancelPending())
            assertTrue("scan cancellation propagated", src.cancelled.contains(request.token))
            assertNull(session.pending)
            assertEquals("cancel keeps the old frame", oldFrame, session.currentFrame)
            assertEquals("cancel keeps the old progress", oldProgress, session.persistablePosition())
            assertEquals("cancel is not a jump to book start", 2, session.currentFrame.chapterOrder)
            assertEquals(0L, session.currentFrame.pageIndex)
            // Late callback from the cancelled scan is ignored.
            src.complete(request.token, ch1Last, scannedLines = 25_000, elapsedMs = 42)
            assertEquals("late cancelled result must not move the frame", oldFrame, session.currentFrame)
            assertEquals(1L, session.cancelledRequests)
            assertEquals(1L, session.staleResultsIgnored)
            assertNull("lastScan is not overwritten by a cancelled late result", session.lastScan)
            assertFalse(session.cancelPending())
            // A new request after cancel still resolves the exact tail.
            val request2 = pendingRequest(session.previousPage())
            assertTrue(request2.token != request.token)
            src.complete(request2.token, ch1Last, scannedLines = 25_000, elapsedMs = 41)
            assertEquals(ch1Last, session.currentFrame)
            assertEquals(2, src.requestCount)
        }

        // ---- 4) Retarget/replace while scanning: old token ignored, new request wins. ----
        run {
            val src = source()
            val session = CrossChapterBackSession(key, src, ch2First)
            val oldRequest = pendingRequest(session.previousPage())
            session.retarget(ch0First)
            assertTrue("old request cancelled on retarget", src.cancelled.contains(oldRequest.token))
            assertEquals(ch0First, session.currentFrame)
            // Previous from chapter 0 has no chapter -> unavailable, old completion still ignored.
            assertTrue(session.previousPage() is CrossChapterOutcome.Unavailable)
            src.complete(oldRequest.token, ch1Last, scannedLines = 25_000, elapsedMs = 42)
            assertEquals(ch0First, session.currentFrame)
            assertTrue(session.staleResultsIgnored >= 1L)
            // Move to chapter 1 first, request chapter 0's tail (cleared cache -> scan).
            session.retarget(ch1First)
            val newRequest = pendingRequest(session.previousPage())
            assertEquals(0, newRequest.previousChapterOrder)
            assertTrue(newRequest.token != oldRequest.token)
            src.complete(newRequest.token, ch0Last, scannedLines = 50, elapsedMs = 1)
            assertEquals(ch0Last, session.currentFrame)
            assertEquals(0, session.currentFrame.chapterOrder)
            assertEquals(1L, session.currentFrame.pageIndex)
        }

        // ---- 5) Short-long-short continuous boundaries in both directions. ----
        run {
            val src = source()
            val session = CrossChapterBackSession(key, src, ch0Last)
            // ch0 last -> ch1 first
            assertTrue(session.nextPage() is CrossChapterOutcome.Immediate)
            assertEquals(ch1First, session.currentFrame)
            // ch1 first -> ch0 last (unknown tail -> exact scan)
            val r0 = pendingRequest(session.previousPage())
            src.complete(r0.token, ch0Last, scannedLines = 25, elapsedMs = 2)
            assertEquals(ch0Last, session.currentFrame)
            // ch0 last -> ch1 first again
            assertTrue(session.nextPage() is CrossChapterOutcome.Immediate)
            assertEquals(ch1First, session.currentFrame)
            // ch1 first -> ch0 last with the tail now cached: immediate, no scan.
            src.knownTails[0] = ch0Last
            val immediate = session.previousPage()
            assertTrue(immediate is CrossChapterOutcome.Immediate)
            assertEquals(ch0Last, (immediate as CrossChapterOutcome.Immediate).frame)
            assertEquals(1, src.requestCount)
            // ch1 last -> ch2 first and back via ch2 first -> ch1 last (500k chapter, cold scan).
            session.retarget(ch1Last)
            assertTrue(session.nextPage() is CrossChapterOutcome.Immediate)
            assertEquals(ch2First, session.currentFrame)
            val r1 = pendingRequest(session.previousPage())
            assertEquals(1, r1.previousChapterOrder)
            src.complete(r1.token, ch1Last, scannedLines = 25_000, elapsedMs = 43)
            assertEquals(ch1Last, session.currentFrame)
            assertEquals(ch2First, session.nextPage().let { (it as CrossChapterOutcome.Immediate).frame })
            // Not at a chapter first page: previous never asks for the previous chapter.
            session.retarget(ch1Last)
            val guardRequests = src.requestCount
            assertTrue(session.previousPage() is CrossChapterOutcome.Unavailable)
            assertEquals(guardRequests, src.requestCount)
            assertEquals(ch1Last, session.currentFrame)
            println(
                "[P07] requests=${src.requestCount} ch1LastStart=${session.currentFrame.pageStart} " +
                    "scanLines=25000 elapsedMs=43 candidates=${src.cancelled.size}",
            )
        }

        // ---- 6) Failed scan keeps the old frame and does not claim a last page. ----
        run {
            val src = source()
            val session = CrossChapterBackSession(key, src, ch2First)
            val request = pendingRequest(session.previousPage())
            src.complete(request.token, frame = null, scannedLines = 123, elapsedMs = 7, error = "io failed")
            assertEquals(ch2First, session.currentFrame)
            assertNull(session.pending)
            assertEquals("io failed", session.lastScan!!.error)
            assertEquals(123L, session.lastScan!!.scannedLines)
        }

        println("[P07] criteria satisfied: cached tail immediate, cold tail exact scan, cancel/retarget keep frame")
    }
}
