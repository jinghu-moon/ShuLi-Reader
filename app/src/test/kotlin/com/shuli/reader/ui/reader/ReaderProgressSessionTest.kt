package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderProgressSessionTest {

    private fun anchor(chapter: Int, offset: Int, ratio: Float, scroll: Int = 0) =
        ReadingAnchor(chapterIndex = chapter, charOffset = offset, ratio = ratio, scrollOffset = scroll)

    @Test
    fun lastVisibleWinsAfterRestart() {
        val session = ReaderProgressSession(initialSequence = 0L)
        val firstVisible = session.onVisible(anchor(0, 0, 0f))!!
        val latestVisible = session.onVisible(anchor(1, 1_200, 0.42f))!!
        assertEquals(1L, firstVisible.sequence)
        assertEquals(2L, latestVisible.sequence)
        assertEquals(2L, session.sequence)

        val flushed = session.snapshotForBackground()!!
        assertEquals(latestVisible, flushed)
        assertTrue(session.onSaved(flushed))
        assertNull(session.pendingSnapshot)
        assertEquals(anchor(1, 1_200, 0.42f), session.currentAnchor)

        // Process restart: the new session begins from the persisted sequence. An old save
        // from before the restart is stale, while the latest persisted position is accepted.
        val restarted = ReaderProgressSession(initialSequence = flushed.sequence)
        assertTrue(restarted.isStale(firstVisible))
        assertFalse(restarted.isStale(flushed))
        val next = restarted.onVisible(anchor(1, 1_350, 0.47f))!!
        assertEquals(3L, next.sequence)
        assertEquals(anchor(1, 1_350, 0.47f), restarted.snapshotForBackground()!!.anchor)
    }

    @Test
    fun backgroundFlushReturnsNewestVisibleAnchorNotAnUnfinishedJumpTarget() {
        val session = ReaderProgressSession()
        val shown = session.onVisible(anchor(2, 500, 0.30f))!!
        // A jump to chapter 9 is still loading: no visible anchor callback has happened yet.
        val flush = session.snapshotForBackground()!!
        assertEquals(shown, flush)
        assertEquals(2, flush.anchor.chapterIndex)
        assertEquals(500, flush.anchor.charOffset)
    }

    @Test
    fun olderSaveCompletionCannotClearNewerPendingSnapshot() {
        val session = ReaderProgressSession()
        val older = session.onVisible(anchor(0, 100, 0.1f))!!
        val newer = session.onVisible(anchor(0, 300, 0.3f))!!
        assertEquals(2L, newer.sequence)
        assertFalse("stale save completion must be rejected", session.onSaved(older))
        assertEquals(newer, session.pendingSnapshot)
        assertFalse(session.isStale(newer))
        assertTrue(session.onSaved(newer))
        assertNull(session.pendingSnapshot)
        assertFalse(session.onSaved(older))
    }

    @Test
    fun duplicateVisibleAnchorDoesNotAdvanceSequence() {
        val session = ReaderProgressSession(initialSequence = 7L)
        val first = session.onVisible(anchor(0, 10, 0.1f))!!
        assertEquals(8L, first.sequence)
        assertNull(session.onVisible(anchor(0, 10, 0.1f)))
        assertEquals(8L, session.sequence)
        val scrolled = session.onVisible(anchor(0, 10, 0.1f, scroll = 24))!!
        assertEquals(9L, scrolled.sequence)
    }

    @Test
    fun firstVisibleAnchorIsNotStaleAfterBackground() {
        val session = ReaderProgressSession(initialSequence = 4L)
        val shown = session.onVisible(anchor(0, 0, 0f))!!
        assertEquals(5L, shown.sequence)
        assertFalse(session.isStale(shown))
        assertTrue(session.onSaved(session.snapshotForBackground()!!))
        assertNull(session.snapshotForBackground())
    }

    @Test
    fun noVisibleAnchorMeansNoSnapshotToFlush() {
        val session = ReaderProgressSession()
        assertNull(session.currentAnchor)
        assertNull(session.pendingSnapshot)
        assertNull(session.snapshotForBackground())
        assertEquals(0L, session.sequence)
    }

    @Test
    fun anchorValuesAreNormalizedForPersistence() {
        val session = ReaderProgressSession()
        val snapshot = session.onVisible(anchor(-2, -5, 3.5f, scroll = -8))!!
        assertNotNull(snapshot)
        assertEquals(0, snapshot.anchor.chapterIndex)
        assertEquals(0, snapshot.anchor.charOffset)
        assertEquals(1f, snapshot.anchor.ratio)
        assertEquals(0, snapshot.anchor.scrollOffset)
    }

    @Test
    fun newerSessionSequenceRejectsStaleSameAnchorCompletion() {
        val old = ReaderProgressSession()
        val stale = old.onVisible(anchor(0, 40, 0.2f))!!
        val restarted = ReaderProgressSession(initialSequence = 10L)
        assertTrue(restarted.isStale(stale))
        val fresh = restarted.onVisible(anchor(0, 40, 0.2f))!!
        assertFalse(restarted.isStale(fresh))
        assertTrue(fresh.sequence > stale.sequence)
    }
}
