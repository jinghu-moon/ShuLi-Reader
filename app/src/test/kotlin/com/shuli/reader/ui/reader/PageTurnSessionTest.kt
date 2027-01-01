package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTurnSessionTest {

    private fun page(chapter: Int, index: Int) = PageTurnId(
        chapterIndex = chapter,
        pageIndex = index,
        startOffset = index * 100,
        endOffset = index * 100 + 100,
    )

    private fun started(result: PageTurnStart?): PageTurnToken {
        assertTrue("Expected a started turn, got $result", result is PageTurnStart.Started)
        return (result as PageTurnStart.Started).token
    }

    @Test
    fun interruptedTurnNeverCommitsTwice() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        session.bind(p0, previous = null, next = p1)

        val token = started(session.request(PageTurnDirection.Next))
        assertEquals(PageTurnDirection.Next, session.activeToken?.direction)
        val first = session.finish(token)
        assertNotNull("first finish must commit", first)
        assertEquals(p1, first!!.target)
        assertEquals(p0, first.from)

        // A late animation callback for the same turn, plus an explicit stale token, must not
        // move again or create a second commit.
        assertNull(session.finish(token))
        assertEquals(1, session.commits.size)
        assertEquals(p1, session.current)
        assertEquals(listOf(p1), session.commits.map { it.target })
    }

    @Test
    fun rapidTapsDuringAnimationKeepCurrentScreenAndOnePendingDirection() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        val p2 = page(0, 2)
        session.bind(p0, previous = null, next = p1)

        val first = started(session.request(PageTurnDirection.Next))
        assertEquals(PageTurnStart.Queued, session.request(PageTurnDirection.Next))
        assertEquals(PageTurnStart.Queued, session.request(PageTurnDirection.Next))
        assertEquals("at most one pending direction", PageTurnDirection.Next, session.pendingDirection)
        assertEquals("current screen stays until the animation commits", p0, session.current)

        val firstCommit = session.finish(first)!!
        assertEquals(p1, firstCommit.target)
        assertEquals(1, session.commits.size)

        // The UI rebinds the committed page with its newly available neighbor.
        session.bind(p1, previous = p0, next = p2)
        val second = started(session.resumePending())
        assertNull("pending direction is consumed exactly once", session.pendingDirection)
        assertEquals(p2, second.target)
        val secondCommit = session.finish(second)!!
        assertEquals(p2, secondCommit.target)
        assertEquals(2, session.commits.size)
        assertEquals(listOf(p1, p2), session.commits.map { it.target })
        assertNull("two collapsed taps cannot queue a third page", session.resumePending())
    }

    @Test
    fun clicksWhileNeighborNotReadyKeepCurrentAndOnePendingDirection() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        session.bind(p0, previous = null, next = null)

        assertEquals(PageTurnStart.Waiting(PageTurnDirection.Next), session.request(PageTurnDirection.Next))
        assertEquals(PageTurnStart.Waiting(PageTurnDirection.Next), session.request(PageTurnDirection.Next))
        assertEquals(p0, session.current)
        assertEquals(PageTurnDirection.Next, session.pendingDirection)
        assertNull(session.activeToken)
        assertTrue(session.commits.isEmpty())

        // The neighbor arrives later: one turn starts and commits exactly one page.
        session.bind(p0, previous = null, next = p1)
        val token = started(session.resumePending())
        assertEquals(p1, token.target)
        assertEquals(p0, token.from)
        assertNull(session.resumePending())
        assertEquals(p1, session.finish(token)!!.target)
        assertEquals(1, session.commits.size)
        assertEquals(p0, session.commits.single().from)
    }

    @Test
    fun dragPastHalfThenReverseCancelsWithZeroMovement() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        val p2 = page(0, 2)
        session.bind(p1, previous = p0, next = p2)

        session.beginDrag()
        session.dragTo(-0.65f) // finger crossed the commit threshold towards the next page
        session.dragTo(-0.12f) // reversed back under the threshold, slow release
        assertNull(session.endDrag(velocityPxPerSec = 0f, flingThresholdPxPerSec = 1000f))
        assertEquals("reversal keeps the page", p1, session.current)
        assertNull(session.activeToken)
        assertNull(session.pendingDirection)
        assertTrue(session.commits.isEmpty())

        // A real release over the threshold starts one turn from the same committed page.
        session.beginDrag()
        session.dragTo(-0.5f)
        val token = started(session.endDrag(velocityPxPerSec = 0f, flingThresholdPxPerSec = 1000f))
        assertEquals(p2, token.target)
        assertEquals(p1, token.from)
        assertEquals("drag in progress never commits before release", 0, session.commits.size)
    }

    @Test
    fun dragAtBookEdgeRubberBandsWithoutCreatingAPendingTurn() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        session.bind(p0, previous = null, next = null)

        session.beginDrag()
        session.dragTo(-0.12f)
        assertNull(session.endDrag(velocityPxPerSec = -3000f, flingThresholdPxPerSec = 1000f))
        assertEquals(p0, session.current)
        assertNull(session.pendingDirection)
        assertTrue(session.commits.isEmpty())
    }

    @Test
    fun backgroundMidAnimationCancelsWithZeroMovementAndDropsPending() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        val p2 = page(0, 2)
        session.bind(p0, previous = null, next = p1)

        val token = started(session.request(PageTurnDirection.Next))
        assertEquals(PageTurnStart.Queued, session.request(PageTurnDirection.Previous))
        assertEquals(PageTurnDirection.Previous, session.pendingDirection)

        session.onBackground()
        assertNull(session.activeToken)
        assertNull(session.pendingDirection)
        assertEquals("interrupted animation does not move the page", p0, session.current)
        assertTrue(session.commits.isEmpty())

        // The cancelled animation completes late. It must be rejected without any commit.
        assertNull(session.finish(token))
        session.bind(p0, previous = null, next = p1)
        assertNull("pending direction did not survive backgrounding", session.resumePending())
        assertEquals(p0, session.current)
        assertTrue(session.commits.isEmpty())
    }

    @Test
    fun absoluteJumpCancelsPendingRelativeTurn() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        val target = page(2, 4)
        session.bind(p0, previous = null, next = null)

        assertEquals(PageTurnStart.Waiting(PageTurnDirection.Next), session.request(PageTurnDirection.Next))
        session.onAbsoluteJump()
        assertNull(session.current)
        assertNull(session.pendingDirection)
        assertNull(session.activeToken)

        // The absolute target's neighbors arrive; the old pending turn must not fire.
        session.bind(target, previous = page(2, 3), next = page(2, 5))
        assertNull(session.resumePending())
        assertEquals(target, session.current)
        assertTrue(session.commits.isEmpty())
    }

    @Test
    fun committedTurnMovesExactlyOneFrozenNeighbor() {
        val session = PageTurnSession()
        val p0 = page(0, 0)
        val p1 = page(0, 1)
        val p2 = page(0, 2)
        session.bind(p1, previous = p0, next = p2)

        val backwards = started(session.request(PageTurnDirection.Previous))
        assertEquals(p0, backwards.target)
        assertEquals(p1, session.finish(backwards)!!.from)
        assertEquals(p0, session.current)

        // After moving back, freeze the new surroundings and move forward one page exactly.
        session.bind(p0, previous = null, next = p1)
        val forwards = started(session.request(PageTurnDirection.Next))
        assertEquals(p1, forwards.target)
        assertEquals(p0, session.finish(forwards)!!.from)
        assertEquals(p1, session.current)
        assertEquals(listOf(p0, p1), session.commits.map { it.target })
    }

    @Test
    fun chapterBoundaryTurnTargetsNextChapterFirstPageAndDropsWhenStale() {
        val session = PageTurnSession()
        val lastPage = page(0, 12)
        val nextChapterFirst = PageTurnId(1, 0, 0, 100)
        session.bind(lastPage, previous = page(0, 11), next = nextChapterFirst)

        val token = started(session.request(PageTurnDirection.Next))
        assertEquals(nextChapterFirst, token.target)
        assertEquals(1, token.target.chapterIndex)
        assertEquals(0, token.target.pageIndex)

        // A background interruption before completion leaves the old chapter's last page.
        session.onBackground()
        assertNull(session.finish(token))
        assertEquals(lastPage, session.current)
        assertTrue(session.commits.isEmpty())
        assertFalse(session.activeToken != null)
    }
}
