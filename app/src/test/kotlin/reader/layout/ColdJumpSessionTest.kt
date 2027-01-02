package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P06 JVM contract (`localJumpStaysStableWhenExactPagesArrive`):
 * a cold jump shows a temporary local page from legal boundaries immediately, keeps the target
 * highlight and source-based percentage, and stays reversible inside the temporary window.
 * Exact pagination arriving in the background is held pending and does not change one field of
 * the current frame; only the next active navigation applies it. Temporary page ordinals are
 * never persistable, and a hot jump with exact pages already known lands on the same exact
 * frame the cold jump reaches after exact arrival. Stale/incomplete exact results are ignored.
 */
class ColdJumpSessionTest {
    private val key = ColdJumpKey("book", "rev-1", "st-1", "layout-1", "ch-1")
    private val chapterLength = 3000
    private val target = 1700
    private val highlightStart = 1700
    private val highlightEnd = 1712
    private val localStarts = listOf(0, 400, 800, 1200, 1600, 1900, 2200, 2500)
    private val exactStarts = listOf(0, 900, 1800, 2700)
    private val exact = ExactPageResult(key, exactStarts, exactStarts.size)
    private val targetPercent = target.toDouble() / chapterLength * 100.0

    private fun cold() = ColdJumpSession.coldJump(
        key, chapterLength, target, highlightStart, highlightEnd, localStarts,
    )

    private fun hot() = ColdJumpSession.hotJump(
        key, chapterLength, target, highlightStart, highlightEnd, exact,
    )

    @Test
    fun localJumpStaysStableWhenExactPagesArrive() {
        val cold = cold()
        val temp0 = cold.currentFrame
        assertEquals("cold jump starts on the local page containing the target", 1600, temp0.pageStart)
        assertEquals(1900, temp0.pageEnd)
        assertEquals(target, temp0.targetUtf16)
        assertEquals(highlightStart, temp0.highlightStart)
        assertEquals(highlightEnd, temp0.highlightEnd)
        assertTrue("cold page is temporary", temp0.temporary)
        assertFalse(temp0.exactApplied)
        assertNull("temporary frame claims no global page", temp0.globalPage)
        assertNull("temporary frame claims no total pages", temp0.totalPages)
        assertEquals(4, temp0.localPageOrdinal)
        assertEquals("percentage comes from the source position first", targetPercent, temp0.percent, 1e-9)
        assertEquals(4, cold.temporaryPageOrdinal)
        assertNull("temporary page ordinal must not be persistable", cold.persistableGlobalPage)
        assertEquals(
            PersistedJumpPosition("book", "rev-1", "st-1", target, AnchorAffinity.After),
            cold.persistablePosition(),
        )

        // Temporary window navigation is reversible and retains consumed boundaries.
        val next1 = cold.next()
        assertEquals(1900, next1.pageStart)
        assertEquals(2200, next1.pageEnd)
        assertTrue(next1.temporary)
        assertEquals(5, next1.localPageOrdinal)
        assertEquals(1900.0 / chapterLength * 100.0, next1.percent, 1e-9)
        assertEquals(highlightStart, next1.highlightStart)
        val next2 = cold.next()
        assertEquals(2200, next2.pageStart)
        assertEquals("previous returns to the exact same temporary frame", next1, cold.previous())
        assertEquals("previous twice returns to the initial temporary frame", temp0, cold.previous())
        val left = cold.previous()
        assertEquals(1200, left.pageStart)
        assertEquals(1600, left.pageEnd)
        assertEquals("next returns to the initial temporary frame", temp0, cold.next())
        val consumedAfterLocal = cold.consumedBoundaries()
        assertTrue(consumedAfterLocal.containsAll(listOf(1600, 1900, 2200, 1200)))

        // Exact pagination arriving in the background must not reflow/change the current frame.
        val frameBeforeArrival = cold.currentFrame
        assertTrue("matching exact result is accepted as pending", cold.onExactArrived(exact))
        assertEquals("exact arrival must not change the current frame", frameBeforeArrival, cold.currentFrame)
        assertFalse("exact result is not applied on arrival", cold.exactApplied)
        assertNotNull(cold.pendingExact)
        assertTrue(cold.currentFrame.temporary)
        assertNull(cold.persistableGlobalPage)
        assertEquals("arrival does not invent a total page count", null, cold.currentFrame.totalPages)

        // A hot jump with exact pages already known lands directly on the exact frame.
        val hot = hot()
        val hotFrame = hot.currentFrame
        assertEquals("hot jump uses the exact page start", 900, hotFrame.pageStart)
        assertEquals(1800, hotFrame.pageEnd)
        assertFalse(hotFrame.temporary)
        assertTrue(hotFrame.exactApplied)
        assertNull(hotFrame.localPageOrdinal)
        assertEquals(2L, hotFrame.globalPage)
        assertEquals(4, hotFrame.totalPages)
        assertEquals(targetPercent, hotFrame.percent, 1e-9)
        assertEquals(highlightStart, hotFrame.highlightStart)
        assertEquals(highlightEnd, hotFrame.highlightEnd)
        assertEquals("hot exact page is persistable", 2L, hot.persistableGlobalPage)
        assertEquals(hotFrame, hot.rebaseToExactOnNextNavigation())

        // The next active navigation applies pending exact pages and lands on the same frame as
        // the hot jump (same target, highlight, exact page and percentage).
        val rebased = cold.rebaseToExactOnNextNavigation()
        assertEquals("cold after exact + active navigation equals hot jump", hotFrame, rebased)
        assertTrue(clientExactApplied(cold))
        assertNull("pending exact is consumed when applied", cold.pendingExact)
        assertFalse(cold.currentFrame.temporary)
        assertEquals(2L, cold.persistableGlobalPage)
        assertEquals("temporary page ordinals are never persisted", null, cold.currentFrame.localPageOrdinal)
        assertTrue("consumed boundaries are retained across exact switch",
            cold.consumedBoundaries().containsAll(listOf(1600, 1900, 2200, 1200, 900)))

        // Exact next/previous agree between the hot and cold sessions.
        val hotNext = hot.next()
        val coldNext = cold.next()
        assertEquals(hotNext, coldNext)
        assertEquals(1800, coldNext.pageStart)
        assertEquals(2700, coldNext.pageEnd)
        assertEquals(3L, coldNext.globalPage)
        val hotPrev = hot.previous()
        val coldPrev = cold.previous()
        assertEquals(hotPrev, coldPrev)
        assertEquals(hotFrame, coldPrev)
        val hotPrev2 = hot.previous()
        val coldPrev2 = cold.previous()
        assertEquals(hotPrev2, coldPrev2)
        assertEquals(0, coldPrev2.pageStart)
        assertEquals(1L, coldPrev2.globalPage)
        assertEquals(highlightStart, coldPrev2.highlightStart)
        assertEquals("the remembered target position is unchanged by page navigation", target, coldPrev2.targetUtf16)
        assertEquals(
            PersistedJumpPosition("book", "rev-1", "st-1", target, AnchorAffinity.After),
            cold.persistablePosition(),
        )

        // If the exact result arrives while the user is on a different temporary page, the next
        // active navigation still rebases onto the exact page containing the target and moves
        // from there; nothing moves on arrival alone.
        run {
            val s = cold()
            val local = s.next() // 1900
            assertEquals(1900, local.pageStart)
            assertTrue(s.onExactArrived(exact))
            assertEquals("arrival after local navigation also leaves the frame alone", local, s.currentFrame)
            val afterNext = s.next()
            assertEquals("rebase to exact target page (900) then one exact next page", 1800, afterNext.pageStart)
            assertEquals(3L, afterNext.globalPage)
            assertEquals(highlightStart, afterNext.highlightStart)
        }

        // Wrong key, incomplete or malformed exact results are ignored and never touch the frame.
        run {
            val s = cold()
            val original = s.currentFrame
            assertFalse(s.onExactArrived(exact.copy(key = key.copy(layoutKey = "other-layout"))))
            assertFalse(s.onExactArrived(exact.copy(key = key.copy(chapterId = "other-chapter"))))
            assertFalse(s.onExactArrived(exact.copy(complete = false)))
            assertFalse(s.onExactArrived(exact.copy(pageStarts = listOf(0, 900, 800), totalPages = 3)))
            assertFalse(s.onExactArrived(exact.copy(pageStarts = emptyList(), totalPages = 0)))
            assertFalse(s.onExactArrived(exact.copy(totalPages = 99)))
            assertEquals("rejected results do not alter the current frame", original, s.currentFrame)
            assertNull(s.pendingExact)
            assertFalse(s.exactApplied)
            assertEquals("rejected results do not consume/alter the local frame", original, s.next().let { s.previous() })
            // After exact is applied, later/duplicate results are ignored.
            assertTrue(s.onExactArrived(exact))
            assertEquals(hotFrame, s.rebaseToExactOnNextNavigation())
            assertFalse(s.onExactArrived(exact))
            assertEquals(hotFrame, s.currentFrame)
        }

        // Local boundaries are legal page starts and the temporary frame never crosses a chapter edge.
        run {
            val edge = target
            val s = ColdJumpSession.coldJump(key, chapterLength, edge, edge, edge + 1, localStarts)
            var f = s.currentFrame
            repeat(10) { f = s.next() }
            assertEquals(2500, f.pageStart)
            assertEquals(chapterLength, f.pageEnd)
            assertEquals("next at the last local page is a no-op", chapterLength, s.next().pageEnd)
            repeat(10) { f = s.previous() }
            assertEquals(0, f.pageStart)
            assertEquals(400, f.pageEnd)
            assertEquals("previous at the first local page is a no-op", 0, s.previous().pageStart)
        }

        println(
            "[P06] tempStart=${temp0.pageStart} exactStart=${hotFrame.pageStart} target=$target " +
                "percent=${temp0.percent} localSteps=${cold.consumedBoundaries().size} " +
                "exactGlobal=${hotFrame.globalPage}/${hotFrame.totalPages}",
        )
    }

    private fun clientExactApplied(session: ColdJumpSession): Boolean = session.exactApplied
}
