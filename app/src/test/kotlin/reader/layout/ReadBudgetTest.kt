package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

/**
 * A04: first-screen reads must be bounded by request, live-window and cancellation
 * budgets. The legacy whole-chapter request is kept as an executable negative control.
 */
class ReadBudgetTest {
    private fun limits(maxRequest: Int = 4096, maxWindows: Int = 4) =
        ReadBudgetLimits(maxRequestChars = maxRequest, maxLiveWindows = maxWindows)

    @Test
    fun readBudgetDetectsFullChapter() {
        val tracker = ReadBudgetTracker(limits(maxRequest = 16_384))
        val source = SyntheticChapterSource(2_000_000L, tracker)
        val legacy = LegacyWholeChapterReader(source)
        assertThrows(ReadBudgetExceeded::class.java) { legacy.firstScreen() }
        val snapshot = tracker.snapshot()
        assertEquals(2_000_000, snapshot.maxRequestChars)
        assertTrue(snapshot.violations.any { it.kind == "request_over_limit" })
        assertEquals(0L, snapshot.totalRead)
    }

    @Test
    fun boundedScreenReadUsesShortReadsAndStaysWithinBudget() {
        val tracker = ReadBudgetTracker(limits(maxRequest = 4096))
        val source = SyntheticChapterSource(
            length = 1_000_000L,
            tracker = tracker,
            shortReadChars = 700,
        )
        val reader = BoundedScreenReader(source, windowChars = 4096, windows = 2)
        val first = reader.firstScreen()
        assertEquals(8192, first.charsRead)
        assertEquals(8192L, first.endOffset)
        val snapshot = tracker.snapshot()
        assertTrue("maxRequest=${snapshot.maxRequestChars}", snapshot.maxRequestChars <= 4096)
        assertTrue("liveWindows=${snapshot.liveWindows}", snapshot.liveWindows == 0)
        assertTrue("peak=${snapshot.peakLiveWindows}", snapshot.peakLiveWindows <= 2)
        assertEquals(8192L, snapshot.totalRead)
        assertTrue("short reads must be counted", snapshot.violations.isEmpty())
        assertTrue(snapshot.materializedLines > 0)
        assertTrue(snapshot.materializedPages > 0)
    }

    @Test
    fun openTailWaitCanResumeAndCancelWithoutLeakingWindows() {
        val tracker = ReadBudgetTracker(limits(maxRequest = 4096, maxWindows = 2))
        val source = SyntheticChapterSource(1_000_000L, tracker, shortReadChars = 500)
        source.pauseAt = 1000L
        val reader = BoundedScreenReader(source, windowChars = 2048, windows = 2)
        val first = reader.firstScreen()
        assertTrue("A paused open tail must wait, not pretend EOF: $first", first.waitReturns > 0)
        val waiting = tracker.snapshot()
        assertTrue(waiting.waitReturns > 0)
        assertEquals(0, waiting.liveWindows)
        assertEquals(1000L, first.endOffset)

        source.pauseAt = null
        val resumed = BoundedScreenReader(source, windowChars = 2048, windows = 1).firstScreen()
        assertTrue("resume must advance from the stable byte", resumed.charsRead > 0)
        source.resume()
        source.pause()
        val token = CancellationToken().also { it.cancel() }
        assertThrows(CancellationException::class.java) {
            source.read(0, CharArray(16), 0, 16, ReadLane.FOREGROUND, token)
        }
        assertTrue(tracker.snapshot().cancellationChecks > 0)
        assertEquals(0, tracker.snapshot().liveWindows)
    }

    @Test
    fun lanesStaySeparateAndWholeBookScanCanCancel() {
        val tracker = ReadBudgetTracker(limits(maxRequest = 4096, maxWindows = 4))
        val source = SyntheticChapterSource(1_000_000L, tracker, shortReadChars = 1500)
        BoundedScreenReader(source, 4096, 1, ReadLane.FOREGROUND).firstScreen()
        BoundedScreenReader(source, 2048, 1, ReadLane.PREFETCH).firstScreen()
        val scanned = WholeBookScanner(source, 4096, ReadLane.WHOLE_BOOK).scan(maxChunks = 5)
        assertEquals(7500L, scanned) // five requests, each advanced by the real short-read amount (1500)
        val token = CancellationToken().also { it.cancel() }
        assertThrows(CancellationException::class.java) {
            WholeBookScanner(source, 4096, ReadLane.WHOLE_BOOK).scan(100, token)
        }
        val snapshot = tracker.snapshot()
        assertTrue(snapshot.bytesByLane.getValue(ReadLane.FOREGROUND) > 0)
        assertTrue(snapshot.bytesByLane.getValue(ReadLane.PREFETCH) > 0)
        assertTrue(snapshot.bytesByLane.getValue(ReadLane.WHOLE_BOOK) > 0)
        assertTrue(snapshot.maxRequestChars <= 4096)
        assertEquals(0, snapshot.liveWindows)
    }

    private fun tool(name: String): File = sequenceOf(
        File("tools/$name"),
        File("../tools/$name"),
    ).first { it.isFile }

    private fun executable(win: String, unix: String): String =
        File(System.getProperty("java.home"), "bin/$win").absolutePath

    private fun run(vararg command: String): Pair<Int, String> {
        val process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        return exit to output
    }

    @Test
    fun limitedHeapSubprocessFailsForWholeChapterReaderAndPassesForBoundedReader() {
        val temp = Files.createTempDirectory("limited-heap-probe").toFile()
        try {
            val javac = executable("javac.exe", "javac")
            val java = executable("java.exe", "java")
            val compile = run(javac, "-d", temp.absolutePath, tool("LimitedHeapReadProbe.java").absolutePath)
            assertEquals("probe compile failed: ${compile.second}", 0, compile.first)

            val old = run(java, "-Xmx32m", "-cp", temp.absolutePath, "LimitedHeapReadProbe", "old")
            assertNotEquals("whole-chapter allocation must fail under the bounded heap", 0, old.first)
            assertTrue("expected OutOfMemoryError, got: ${old.second}", old.second.contains("OutOfMemoryError"))

            val bounded = run(java, "-Xmx32m", "-cp", temp.absolutePath, "LimitedHeapReadProbe", "bounded")
            assertEquals("bounded probe failed: ${bounded.second}", 0, bounded.first)
            assertTrue(bounded.second.contains("bounded status=OK"))
            assertTrue(bounded.second.contains("maxRequest=16384"))
        } finally {
            temp.deleteRecursively()
        }
    }
}
