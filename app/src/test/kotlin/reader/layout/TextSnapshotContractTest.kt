package reader.layout

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSnapshotContractTest {

    private class FakeSource(
        private val text: String,
        private val maxPerRead: Int = Int.MAX_VALUE,
        private val failWith: Throwable? = null,
    ) : TextRangeSource {
        val starts = mutableListOf<Long>()
        var closeCount = 0

        override suspend fun read(start: Long, dest: CharArray, offset: Int, count: Int): Int {
            starts += start
            failWith?.let { throw it }
            val from = start.toInt().coerceAtLeast(0)
            if (from >= text.length) return 0
            val windowRemaining = if (maxPerRead == Int.MAX_VALUE) {
                Int.MAX_VALUE
            } else {
                maxPerRead - (from % maxPerRead)
            }
            val n = minOf(count, windowRemaining, text.length - from)
            for (i in 0 until n) dest[offset + i] = text[from + i]
            return n
        }
    }

    private fun snapshot(
        textLength: Int,
        readableEnd: Long,
        sealed: Boolean,
        source: TextRangeSource,
        onClose: () -> Unit = {},
    ) = BoundedTextSnapshot("rev-1", readableEnd, sealed, source, onClose)

    @Test
    fun boundedReadsDistinguishWaitAndEof() = runBlocking {
        val source = FakeSource("0123456789", maxPerRead = 4)
        val open = snapshot(10, readableEnd = 6, sealed = false, source = source)
        val dest = CharArray(16)

        // Half-block short read: only 4 of the requested 8 code units are written.
        assertEquals(4, open.readInto(0, dest, 0, 8))
        assertArrayEquals("0123".toCharArray(), dest.copyOfRange(0, 4))
        assertEquals(listOf(0L), source.starts)

        // Open tail: a request that spans past readableEnd is clamped, then returns 0 to wait.
        assertEquals(2, open.readInto(4, dest, 0, 8))
        assertArrayEquals("45".toCharArray(), dest.copyOfRange(0, 2))
        assertEquals(0, open.readInto(6, dest, 0, 8))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(7, dest, 0, 1) }
        }

        // Sealed tail: at or beyond readableEnd is EOF (-1); before it still returns the tail.
        val sealed = snapshot(10, readableEnd = 6, sealed = true, source = source)
        assertEquals(-1, sealed.readInto(6, dest, 0, 8))
        assertEquals(2, sealed.readInto(4, dest, 0, 8))
        assertEquals(-1, sealed.readInto(6, dest, 0, 8))
        assertEquals("zero-length request never touches the source", 0, sealed.readInto(6, dest, 0, 0))
    }

    @Test
    fun invalidIndicesAndOversizedRequestsAreRejectedBeforeSource() = runBlocking {
        val source = FakeSource("0123456789")
        val open = snapshot(10, readableEnd = 6, sealed = false, source = source)
        val dest = CharArray(8)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(-1, dest, 0, 1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(0, dest, 0, -1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(0, dest, -1, 1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(0, dest, 7, 2) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { open.readInto(0, dest, 0, 9) }
        }
        assertTrue("invalid requests must not call the source", source.starts.isEmpty())
    }

    @Test
    fun longOverflowAdditionAndNonZeroDestinationOffsetAreSafe() = runBlocking {
        val source = FakeSource("abcdefghij")
        val snapshot = snapshot(10, readableEnd = Long.MAX_VALUE, sealed = true, source = source)
        val dest = CharArray(200) { '.' }

        // start + count would overflow Long; the implementation clamps by available bytes
        // instead of computing a wrapping end.
        val n = snapshot.readInto(Long.MAX_VALUE - 10, dest, 12, 100)
        assertEquals(10, n)
        assertEquals('.', dest[11])
        assertArrayEquals("abcdefghij".toCharArray(), dest.copyOfRange(12, 22))
        assertEquals("write must stop at offset+actual", '.', dest[22])
    }

    @Test
    fun truncatedSourceRaisesDistinctErrorInsteadOfWaitOrEof() {
        val source = FakeSource("x", failWith = TextSnapshotTruncatedException("physical file shorter than committed"))
        val sealed = snapshot(10, readableEnd = 6, sealed = true, source = source)
        val dest = CharArray(8)
        val error = assertThrows(TextSnapshotTruncatedException::class.java) {
            runBlocking { sealed.readInto(0, dest, 0, 4) }
        }
        assertTrue(error.message!!.contains("shorter"))
    }

    @Test
    fun cursorAdvancesOnlyByActualReadAcrossWindowBoundaries() = runBlocking {
        val source = FakeSource("0123456789", maxPerRead = 4)
        val snapshot = snapshot(10, readableEnd = 10, sealed = true, source = source)
        val cursor = TextSnapshotCursor(snapshot, start = 2L)
        val dest = CharArray(6)

        // Starts at 2, hits the aligned 4-char window boundary at 4, then 8.
        assertEquals(2L, cursor.position)
        assertEquals(2, cursor.read(dest, 0, 6))
        assertArrayEquals("23".toCharArray(), dest.copyOfRange(0, 2))
        assertEquals(4L, cursor.position)

        assertEquals(4, cursor.read(dest, 0, 6))
        assertArrayEquals("4567".toCharArray(), dest.copyOfRange(0, 4))
        assertEquals(8L, cursor.position)
        assertEquals(2, cursor.read(dest, 0, 6))
        assertEquals(10L, cursor.position)
        assertEquals(-1, cursor.read(dest, 0, 6))
        assertEquals("EOF must not move the cursor", 10L, cursor.position)
    }

    @Test
    fun zeroLengthReadAndCloseAreIdempotent() = runBlocking {
        var closed = 0
        val source = FakeSource("0123")
        val snapshot = snapshot(4, readableEnd = 4, sealed = true, source = source) { closed++ }
        val dest = CharArray(4)
        assertEquals(0, snapshot.readInto(0, dest, 0, 0))
        assertEquals(0, snapshot.readInto(4, dest, 0, 0))
        snapshot.close()
        snapshot.close()
        assertEquals(1, closed)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { snapshot.readInto(0, dest, 0, 1) }
        }
        Unit
    }

    @Test
    fun singleCodeUnitReadReturnsOneAndAdvancesOne() = runBlocking {
        val source = FakeSource("甲乙丙", maxPerRead = 1)
        val snapshot = snapshot(3, readableEnd = 3, sealed = true, source = source)
        val cursor = TextSnapshotCursor(snapshot)
        val dest = CharArray(1)
        assertEquals(1, cursor.read(dest, 0, 1))
        assertEquals('甲', dest[0])
        assertEquals(1L, cursor.position)
        assertEquals(1, cursor.read(dest, 0, 1))
        assertEquals('乙', dest[0])
        assertEquals(2L, cursor.position)
    }
}
