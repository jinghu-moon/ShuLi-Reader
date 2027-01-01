package reader.layout

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SnapshotLeaseManagerTest {
    private class FakeSnapshot(val name: String, private val onClose: () -> Unit) : Closeable {
        var closed = false
        override fun close() {
            if (!closed) {
                closed = true
                onClose()
            }
        }
    }

    @Test
    fun leasedReadersSurviveEviction() {
        val closes = AtomicInteger(0)
        val manager = SnapshotLeaseManager<String, FakeSnapshot>(maxIdleEntries = 2) { it.close() }
        val first = manager.acquire("rev1") { FakeSnapshot("old") { closes.incrementAndGet() } }
        val second = manager.acquire("rev1") { throw AssertionError("must reuse the live snapshot") }
        val newRoot = manager.acquire("rev2") { FakeSnapshot("new") { closes.incrementAndGet() } }

        // The root changed and LRU pressure arrives: the old leased handle must stay readable.
        val idle1 = manager.acquire("rev3") { FakeSnapshot("r3") { closes.incrementAndGet() } }
        idle1.close()
        val idle2 = manager.acquire("rev4") { FakeSnapshot("r4") { closes.incrementAndGet() } }
        idle2.close()
        assertEquals(2, manager.activeCount("rev1"))
        assertFalse(manager.delete("rev1"))
        assertFalse(first.value.closed)

        // Releasing one duplicate lease is not enough; releasing twice is idempotent.
        second.close()
        second.close()
        assertEquals(1, manager.activeCount("rev1"))
        assertFalse(manager.delete("rev1"))
        assertFalse("old reader still sees its frozen snapshot", first.value.closed)
        assertEquals("old", first.value.name)

        // New readers see the new root's snapshot; old lease release allows delete to close once.
        assertEquals("new", newRoot.value.name)
        first.close()
        first.close()
        assertEquals(0, manager.activeCount("rev1"))
        assertTrue(manager.delete("rev1"))
        assertTrue(first.value.closed)
        // delete is idempotent and never double-closes.
        assertTrue(manager.delete("rev1"))
        assertEquals(3, closes.get())
    }

    @Test
    fun lruEvictsOnlyIdleEntriesAndOpenerExceptionLeavesNoEntry() {
        val manager = SnapshotLeaseManager<String, FakeSnapshot>(maxIdleEntries = 1) { it.close() }
        val pinned = manager.acquire("pinned") { FakeSnapshot("pinned") { } }
        val idleA = manager.acquire("a") { FakeSnapshot("a") { } }
        idleA.close()
        val idleB = manager.acquire("b") { FakeSnapshot("b") { } }
        idleB.close()
        assertTrue("pinned entry must survive", manager.liveCount() >= 1)
        assertEquals(1, manager.activeCount("pinned"))
        assertFalse(pinned.value.closed)
        assertTrue("idle entries are trimmed to capacity", manager.idleCount() <= 1)

        assertThrows(IllegalStateException::class.java) {
            manager.acquire("broken") { throw IllegalStateException("open failed") }
        }
        assertEquals(0, manager.activeCount("broken"))
        pinned.close()
        manager.close()
    }

    @Test
    fun releasingAfterManagerCloseIsSafeAndIdempotent() {
        val closes = AtomicInteger(0)
        val manager = SnapshotLeaseManager<String, FakeSnapshot> { it.close() }
        val lease = manager.acquire("r") { FakeSnapshot("r") { closes.incrementAndGet() } }
        manager.close()
        manager.close()
        lease.close()
        lease.close()
        assertEquals(1, closes.get())
        assertThrows(IllegalStateException::class.java) {
            manager.acquire("late") { FakeSnapshot("late") { } }
        }
    }

    @Test
    fun sameBookWritesSerializeWhileDifferentBooksOverlap() = runBlocking {
        val gate = PerBookSerialGate()
        val sameActive = AtomicInteger(0)
        val sameMax = AtomicInteger(0)
        val start = CountDownLatch(1)
        val jobs = (0 until 3).map {
            async(Dispatchers.Default) {
                gate.run("book-a") {
                    start.await()
                    val now = sameActive.incrementAndGet()
                    sameMax.updateAndGet { maxOf(it, now) }
                    Thread.sleep(40)
                    sameActive.decrementAndGet()
                }
            }
        }
        start.countDown()
        withTimeout(5_000) { jobs.awaitAll() }
        assertEquals("same-book writers must not overlap", 1, sameMax.get())

        val overlap = AtomicInteger(0)
        val barrier = CountDownLatch(2)
        val different = listOf("book-b", "book-c").map { book ->
            async(Dispatchers.Default) {
                gate.run(book) {
                    overlap.incrementAndGet()
                    barrier.countDown()
                    assertTrue(barrier.await(2, TimeUnit.SECONDS))
                }
            }
        }
        withTimeout(5_000) { different.awaitAll() }
        assertEquals("different books may prepare files independently", 2, overlap.get())
    }
}
