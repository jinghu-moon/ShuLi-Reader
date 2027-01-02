package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * T04 JVM contract (`autoReadWaitsForVisibleCommit`): paged auto-read starts its countdown only
 * from the last visible page commit, waits for slow prefetch without queueing further turns,
 * ignores stale commits, restarts after pause/resume and interactions; scroll auto-read derives
 * displacement from frame time (60 Hz and 120 Hz agree), clamps long stalls and does not move
 * while paused; menu/drag/selection/settings/background and speech following pause it, with
 * speech and auto-read mutually exclusive; waiting at an unsealed book end never loops, and a
 * sealed book end finishes; speed and mode switches never allow more than one viewport driver.
 */
class AutoReadClockTest {
    private class FakeViewport : AutoReadViewport {
        var end: AutoReadEnd = AutoReadEnd.NONE
        var rejectTurns = false
        var consumed: (Float) -> Float = { it }
        val turnRequests = ArrayList<Long>()
        val scrolls = ArrayList<Float>()
        override fun atEnd(): AutoReadEnd = end
        override fun requestPageTurn(seq: Long): Boolean {
            turnRequests += seq
            return !rejectTurns
        }
        override fun scrollBy(seq: Long, deltaPx: Float): Float {
            scrolls += deltaPx
            return consumed(deltaPx)
        }
    }

    @Test
    fun autoReadWaitsForVisibleCommit() {
        // ---- 1. Paged clock: first frame starts the countdown; slow prefetch does not queue.
        val viewport1 = FakeViewport()
        val s1 = AutoReadClockSession(viewport1, pageIntervalMs = 8_000L, scrollPxPerSecond = 100f)
        s1.start()
        var snap = s1.snapshot()
        assertEquals(AutoReadState.RUNNING, snap.state)
        assertEquals(AutoReadMode.PAGED, snap.mode)
        s1.onFrame(0L)
        var t = 16L
        while (t < 8_000L) {
            s1.onFrame(t)
            t += 16L
        }
        assertTrue("no page turn before the interval elapses", viewport1.turnRequests.isEmpty())
        s1.onFrame(8_000L)
        snap = s1.snapshot()
        assertEquals(1, viewport1.turnRequests.size)
        assertEquals(1L, viewport1.turnRequests.single())
        assertEquals(AutoReadState.WAITING_COMMIT, snap.state)
        assertEquals(1L, snap.outstandingTurn)
        assertEquals(1, snap.turnRequests)

        // Slow prefetch: many intervals pass while the queued turn waits for a visible commit.
        s1.onFrame(16_000L)
        s1.onFrame(24_000L)
        s1.onFrame(32_000L)
        assertEquals("slow prefetch never queues extra turns", 1, viewport1.turnRequests.size)
        assertEquals(AutoReadState.WAITING_COMMIT, s1.snapshot().state)
        assertEquals(0, s1.snapshot().totalTurns)
        assertFalse("stale commit sequence is ignored", s1.onPageCommitted(2L, 33_000L))
        assertEquals(1, s1.snapshot().lateCallbacksIgnored)
        assertEquals(AutoReadState.WAITING_COMMIT, s1.snapshot().state)
        assertTrue("matching commit is accepted", s1.onPageCommitted(1L, 33_001L))
        snap = s1.snapshot()
        assertEquals(AutoReadState.RUNNING, snap.state)
        assertEquals(1, snap.totalTurns)
        assertEquals(null, snap.outstandingTurn)

        // 120 Hz frames: the countdown restarts at the commit timestamp (33,001 + 8,000).
        var frame = 33_001L + 8L
        while (frame <= 41_000L) {
            s1.onFrame(frame)
            if (frame == 41_000L) break
            frame += 8L
        }
        s1.onFrame(41_000L)
        assertEquals("one millisecond before the committed interval no turn", 1, viewport1.turnRequests.size)
        s1.onFrame(41_001L)
        assertEquals("turn at commit + interval regardless of refresh rate", listOf(1L, 2L), viewport1.turnRequests.toList())
        assertEquals(AutoReadState.WAITING_COMMIT, s1.snapshot().state)
        assertTrue(s1.onPageCommitted(2L, 41_001L))
        assertEquals(2, s1.snapshot().totalTurns)

        // Speed change scales the paged interval: 8,000 ms / 2 = 4,000 ms after the commit.
        s1.setSpeed(2f)
        s1.onFrame(44_999L)
        assertEquals(2, viewport1.turnRequests.size)
        s1.onFrame(45_001L)
        assertEquals(listOf(1L, 2L, 3L), viewport1.turnRequests.toList())
        assertTrue(s1.onPageCommitted(3L, 45_001L))
        assertEquals(3, s1.snapshot().totalTurns)

        // User pause: frames never turn; resume restarts from a fresh frame, not the old commit.
        s1.pause()
        assertEquals(AutoReadState.PAUSED_BY_USER, s1.snapshot().state)
        for (x in 46_000L..70_000L step 1_000L) s1.onFrame(x)
        assertEquals(3, viewport1.turnRequests.size)
        s1.resume()
        assertEquals(AutoReadState.RUNNING, s1.snapshot().state)
        s1.onFrame(70_000L)
        s1.onFrame(73_999L)
        assertEquals("resume waits a fresh interval instead of using the old commit", 3, viewport1.turnRequests.size)
        s1.onFrame(74_000L)
        assertEquals(4, viewport1.turnRequests.size)
        assertEquals(AutoReadState.WAITING_COMMIT, s1.snapshot().state)

        // Dragging cancels the pending auto turn: its late commit must not move or count.
        s1.beginInteraction(AutoReadPauseReason.DRAG)
        assertEquals(AutoReadState.PAUSED_BY_INTERACTION, s1.snapshot().state)
        assertEquals(null, s1.snapshot().outstandingTurn)
        assertFalse("late commit after a drag starts is ignored", s1.onPageCommitted(4L, 74_500L))
        assertEquals(3, s1.snapshot().totalTurns)
        s1.onFrame(80_000L)
        assertEquals(4, viewport1.turnRequests.size)
        s1.endInteraction(AutoReadPauseReason.DRAG)
        s1.onFrame(80_000L)
        s1.onFrame(83_999L)
        assertEquals(4, viewport1.turnRequests.size)
        s1.onFrame(84_000L)
        assertEquals(5, viewport1.turnRequests.size)
        assertTrue(s1.onPageCommitted(5L, 84_000L))
        assertEquals(4, s1.snapshot().totalTurns)

        // ---- 2. Menu/settings/selection/background and speech: mutually exclusive drivers.
        s1.beginInteraction(AutoReadPauseReason.MENU)
        s1.beginInteraction(AutoReadPauseReason.SETTINGS)
        s1.onFrame(90_000L)
        assertEquals(AutoReadState.PAUSED_BY_INTERACTION, s1.snapshot().state)
        s1.endInteraction(AutoReadPauseReason.MENU)
        s1.onFrame(91_000L)
        assertEquals("settings still open keeps auto-read paused", 5, viewport1.turnRequests.size)
        s1.setSpeechActive(true)
        assertEquals("speech following takes priority over interactions", AutoReadState.PAUSED_BY_SPEECH, s1.snapshot().state)
        s1.onFrame(92_000L)
        assertEquals(5, viewport1.turnRequests.size)
        s1.setSpeechActive(false)
        assertEquals(AutoReadState.PAUSED_BY_INTERACTION, s1.snapshot().state)
        s1.endInteraction(AutoReadPauseReason.SETTINGS)
        assertEquals(AutoReadState.RUNNING, s1.snapshot().state)
        s1.onFrame(95_000L)
        s1.onFrame(99_000L)
        assertEquals(6, viewport1.turnRequests.size)
        assertTrue(s1.onPageCommitted(6L, 99_000L))
        assertEquals(5, s1.snapshot().totalTurns)

        s1.beginInteraction(AutoReadPauseReason.BACKGROUND)
        s1.onFrame(150_000L)
        assertEquals("background pauses auto-read", 6, viewport1.turnRequests.size)
        s1.endInteraction(AutoReadPauseReason.BACKGROUND)
        s1.onFrame(160_000L)
        s1.onFrame(164_000L)
        assertEquals(7, viewport1.turnRequests.size)
        assertTrue(s1.onPageCommitted(7L, 164_000L))
        assertEquals(6, s1.snapshot().totalTurns)

        // ---- 3. Mode switch cancels the outstanding paged turn and re-times the scroll clock.
        s1.onFrame(168_000L)
        assertEquals(8, viewport1.turnRequests.size)
        assertEquals(AutoReadState.WAITING_COMMIT, s1.snapshot().state)
        s1.setMode(AutoReadMode.SCROLL)
        snap = s1.snapshot()
        assertEquals(AutoReadMode.SCROLL, snap.mode)
        assertEquals(AutoReadState.RUNNING, snap.state)
        assertEquals(null, snap.outstandingTurn)
        assertFalse("cancelled paged commit cannot resume after a mode switch", s1.onPageCommitted(8L, 168_500L))
        assertEquals(8, viewport1.turnRequests.size)
        val scrollsBefore = viewport1.scrolls.size
        s1.onFrame(170_000L)
        assertEquals("first scroll frame only establishes the frame time", scrollsBefore, viewport1.scrolls.size)
        s1.onFrame(170_016L)
        assertEquals(scrollsBefore + 1, viewport1.scrolls.size)
        assertTrue("scroll displacement uses speed and frame time", viewport1.scrolls.last() > 0f)
        assertEquals(8, viewport1.turnRequests.size)
        assertTrue(s1.snapshot().totalScrolledPx > 0f)
        assertEquals(1, s1.snapshot().scrollRequests)

        // ---- 4. Speech active before start: no driver at all until speech stops.
        val viewport2 = FakeViewport()
        val s2 = AutoReadClockSession(viewport2, pageIntervalMs = 4_000L, scrollPxPerSecond = 100f)
        s2.setSpeechActive(true)
        s2.start()
        assertEquals(AutoReadState.PAUSED_BY_SPEECH, s2.snapshot().state)
        s2.onFrame(0L)
        s2.onFrame(4_000L)
        s2.onFrame(8_000L)
        assertTrue("auto-read never turns while speech following is active", viewport2.turnRequests.isEmpty())
        s2.setSpeechActive(false)
        assertEquals(AutoReadState.RUNNING, s2.snapshot().state)
        s2.onFrame(8_000L)
        s2.onFrame(11_999L)
        assertTrue(viewport2.turnRequests.isEmpty())
        s2.onFrame(12_000L)
        assertEquals(listOf(1L), viewport2.turnRequests.toList())
        assertTrue(s2.onPageCommitted(1L, 12_000L))

        // ---- 5. Scroll: frame-delta displacement at 60 Hz and 120 Hz agrees within 1 px.
        val viewport3 = FakeViewport()
        val s3 = AutoReadClockSession(
            viewport3, pageIntervalMs = 8_000L, scrollPxPerSecond = 100f,
            initialMode = AutoReadMode.SCROLL,
        )
        s3.start()
        s3.onFrame(0L)
        var f60 = 16L
        while (f60 <= 976L) {
            s3.onFrame(f60)
            f60 += 16L
        }
        val total60 = s3.snapshot().totalScrolledPx
        assertEquals(97f, total60, 0.001f)
        val requests60 = s3.snapshot().scrollRequests
        assertEquals(61, requests60)
        assertEquals(0, s3.snapshot().totalTurns)

        val viewport4 = FakeViewport()
        val s4 = AutoReadClockSession(
            viewport4, pageIntervalMs = 8_000L, scrollPxPerSecond = 100f,
            initialMode = AutoReadMode.SCROLL,
        )
        s4.start()
        s4.onFrame(0L)
        var f120 = 8L
        while (f120 <= 976L) {
            s4.onFrame(f120)
            f120 += 8L
        }
        val total120 = s4.snapshot().totalScrolledPx
        assertEquals(97f, total120, 0.001f)
        assertEquals("every whole pixel emitted by sub-pixel accumulation", 97, s4.snapshot().scrollRequests)
        assertTrue("60 Hz and 120 Hz agree within one pixel: $total60 vs $total120", abs(total60 - total120) <= 1f)

        // Selection pauses scroll: no scroll calls at all; after release the first frame re-times.
        val requestsBeforeSelection = viewport3.scrolls.size
        val totalBeforeSelection = s3.snapshot().totalScrolledPx
        s3.beginInteraction(AutoReadPauseReason.SELECTION)
        assertEquals(AutoReadState.PAUSED_BY_INTERACTION, s3.snapshot().state)
        s3.onFrame(1_000L)
        s3.onFrame(2_000L)
        s3.onFrame(3_000L)
        assertEquals("selection pauses scrolling", requestsBeforeSelection, viewport3.scrolls.size)
        s3.endInteraction(AutoReadPauseReason.SELECTION)
        s3.onFrame(4_000L)
        assertEquals("first frame after release only re-times", requestsBeforeSelection, viewport3.scrolls.size)
        s3.onFrame(4_016L)
        assertEquals(requestsBeforeSelection + 1, viewport3.scrolls.size)
        assertEquals(totalBeforeSelection + 1f, s3.snapshot().totalScrolledPx, 0.001f)

        // A long stall is clamped to maxFrameGapMs so it cannot jump dozens of pages.
        val totalBeforeStall = s3.snapshot().totalScrolledPx
        s3.onFrame(5_016L)
        assertEquals("100 ms clamp => 10 px at 100 px/s", totalBeforeStall + 10f, s3.snapshot().totalScrolledPx, 0.001f)

        // Speed change scales scroll displacement from the next frame.
        val totalBeforeSpeed = s3.snapshot().totalScrolledPx
        s3.setSpeed(2f)
        s3.onFrame(5_024L)
        assertEquals("8 ms at 2x => 2 px (residual 0.6 + 1.6)", totalBeforeSpeed + 2f, s3.snapshot().totalScrolledPx, 0.001f)
        s3.setSpeed(1f)

        // Unsealed scroll end waits without looping; new content resumes; sealed end finishes.
        viewport3.end = AutoReadEnd.END_UNSEALED
        viewport3.consumed = { 0f }
        s3.onFrame(5_040L)
        assertEquals(AutoReadState.WAITING_FOR_END, s3.snapshot().state)
        val scrollsAtEnd = viewport3.scrolls.size
        s3.onFrame(6_000L)
        s3.onFrame(7_000L)
        assertEquals("waiting at an unsealed end never loops", scrollsAtEnd, viewport3.scrolls.size)
        s3.onContentAvailable()
        assertEquals(AutoReadState.RUNNING, s3.snapshot().state)
        s3.onFrame(8_000L)
        viewport3.consumed = { it }
        s3.onFrame(8_016L)
        s3.onFrame(8_032L)
        assertTrue("scroll resumes after new content arrives", viewport3.scrolls.size > scrollsAtEnd)
        viewport3.end = AutoReadEnd.END_SEALED
        viewport3.consumed = { 0f }
        s3.onFrame(8_048L)
        assertEquals(AutoReadState.FINISHED, s3.snapshot().state)
        val scrollsAtFinish = viewport3.scrolls.size
        s3.onFrame(9_000L)
        assertEquals("finished scroll clock never drives the viewport again", scrollsAtFinish, viewport3.scrolls.size)

        // ---- 6. Paged book end: sealed finishes without a turn; unsealed waits and resumes.
        val viewport5 = FakeViewport().apply { end = AutoReadEnd.END_SEALED }
        val s5 = AutoReadClockSession(viewport5, pageIntervalMs = 4_000L, scrollPxPerSecond = 100f)
        s5.start()
        s5.onFrame(0L)
        s5.onFrame(4_000L)
        assertEquals(AutoReadState.FINISHED, s5.snapshot().state)
        assertTrue("sealed end does not request another page turn", viewport5.turnRequests.isEmpty())
        assertEquals(0, s5.snapshot().totalTurns)
        s5.onFrame(8_000L)
        assertTrue(viewport5.turnRequests.isEmpty())

        val viewport6 = FakeViewport().apply { end = AutoReadEnd.END_UNSEALED }
        val s6 = AutoReadClockSession(viewport6, pageIntervalMs = 4_000L, scrollPxPerSecond = 100f)
        s6.start()
        s6.onFrame(0L)
        s6.onFrame(4_000L)
        assertEquals(AutoReadState.WAITING_FOR_END, s6.snapshot().state)
        assertFalse("unsealed book end is not a real finish", s6.snapshot().state == AutoReadState.FINISHED)
        s6.onFrame(8_000L)
        s6.onFrame(12_000L)
        assertTrue("unsealed end never requests turns while waiting", viewport6.turnRequests.isEmpty())
        s6.onContentAvailable()
        viewport6.end = AutoReadEnd.NONE
        assertEquals(AutoReadState.RUNNING, s6.snapshot().state)
        s6.onFrame(16_000L)
        s6.onFrame(20_000L)
        assertEquals(listOf(1L), viewport6.turnRequests.toList())
        assertTrue(s6.onPageCommitted(1L, 20_000L))
        assertEquals(1, s6.snapshot().totalTurns)
        assertEquals(AutoReadState.RUNNING, s6.snapshot().state)

        println(
            "[T04] pagedTurns=${s1.snapshot().totalTurns} pagedRequests=${viewport1.turnRequests} " +
                "scroll60=$total60 scroll120=$total120 scrollCalls60=$requests60 scrollCalls120=${s4.snapshot().scrollRequests} " +
                "finalPagedState=${s6.snapshot().state} finishedScroll=${s3.snapshot().state}",
        )
    }
}
