package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayoutFocusSessionTest {

    private val original = RelayoutAnchor(chapterIndex = 2, charOffset = 1_000)

    @Test
    fun relayoutKeepsOriginalFocus() {
        val session = RelayoutFocusSession()
        assertFalse(session.active)
        assertNull(session.currentFocus)

        val firstGeneration = session.begin(original)
        assertEquals(1L, firstGeneration)
        assertTrue(session.active)
        assertEquals(original, session.currentFocus)

        // Ten consecutive settings changes: later calls carry a drifted page start, but the
        // burst must keep the focus captured by the first change.
        var latestGeneration = firstGeneration
        repeat(10) { index ->
            latestGeneration = session.begin(RelayoutAnchor(2, 1_000 - (index + 1) * 37))
            assertEquals("focus must not drift on change ${index + 2}", original, session.currentFocus)
        }
        assertEquals(11L, latestGeneration)
        assertEquals(11L, session.generation)
        assertFalse("an old relayout frame must be stale", session.isCurrent(firstGeneration))
        assertFalse(session.isCurrent(latestGeneration - 1))
        assertTrue(session.isCurrent(latestGeneration))

        assertEquals("final burst must confirm the original focus", original, session.finish())
        assertFalse(session.active)
        assertNull(session.currentFocus)
    }

    @Test
    fun cancelledPreviewRestoresOriginalFocus() {
        val session = RelayoutFocusSession()
        session.begin(original)
        session.begin(RelayoutAnchor(2, 960))
        val restored = session.cancel()
        assertEquals(original, restored)
        assertFalse(session.active)
        assertNull(session.currentFocus)
        assertFalse("no frame from a cancelled burst may commit", session.isCurrent(session.generation))
    }

    @Test
    fun newBurstAfterFinishCapturesTheNewFocus() {
        val session = RelayoutFocusSession()
        val first = session.begin(original)
        assertTrue(session.isCurrent(first))
        session.finish()
        val nextFocus = RelayoutAnchor(chapterIndex = 3, charOffset = 250)
        val second = session.begin(nextFocus)
        assertEquals(nextFocus, session.currentFocus)
        assertTrue(second > first)
        assertTrue(session.isCurrent(second))
        assertFalse(session.isCurrent(first))
        assertEquals(nextFocus, session.finish())
    }

    @Test
    fun focusAtStartOfChapterAndZeroOffsetAreValid() {
        val session = RelayoutFocusSession()
        val anchor = RelayoutAnchor(0, 0)
        session.begin(anchor)
        assertEquals(anchor, session.currentFocus)
        assertEquals(anchor, session.finish())
    }

    @Test
    fun finishWithoutBurstReturnsNullAndStaysInactive() {
        val session = RelayoutFocusSession()
        assertNull(session.finish())
        assertNull(session.cancel())
        assertFalse(session.active)
        assertFalse(session.isCurrent(0L))
    }

    @Test
    fun staleFrameFromPreviousBurstIsRejectedByNewBurst() {
        val session = RelayoutFocusSession()
        val previous = session.begin(original)
        session.finish()
        val next = session.begin(RelayoutAnchor(2, 700))
        assertFalse(session.isCurrent(previous))
        assertTrue(session.isCurrent(next))
        assertNotNull(session.currentFocus)
    }
}
