package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderNavigationTest {

    @Test
    fun latestSameChapterRequestWins() {
        val gate = ReaderNavigationGate()
        val initial = gate.begin()
        assertTrue(gate.isCurrent(initial))
        val old = gate.begin()
        val latest = gate.begin()
        assertTrue(gate.isCurrent(latest))
        assertFalse(gate.isCurrent(old))
        assertFalse(gate.isCurrent(initial))
        assertEquals(latest, gate.latest())
    }

    @Test
    fun staleRequestCannotPublishAfterCancel() {
        val gate = ReaderNavigationGate()
        val request = gate.begin()
        // A newer absolute jump arrives while the old load is still in flight.
        gate.begin()
        assertFalse("stale load must not commit", gate.isCurrent(request))
    }

    @Test
    fun requestIdsAreMonotonicAndStartAtZero() {
        val gate = ReaderNavigationGate()
        assertEquals(0L, gate.latest())
        val ids = List(50) { gate.begin() }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(gate.isCurrent(ids.last()))
        assertFalse(gate.isCurrent(ids.first()))
    }
}
