package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.TocEntry
import com.shuli.reader.data.TocFilter
import com.shuli.reader.data.TocListController
import com.shuli.reader.data.TocTitleBackfill
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import reader.layout.TextSnapshot
import java.io.File

/**
 * C07 real-device evidence: a 12,000-entry TOC keeps selection by stable chapter id across
 * filtering, jumping to the bottom and background title backfill; backfill reads at most one
 * bounded first-body window per blank title and can be cancelled; batch rename is previewed,
 * cancellable, undoable and never deletes entries; diagnostics report missing/duplicate/
 * out-of-order/empty/suspected chapters.
 */
@RunWith(AndroidJUnit4::class)
class TocListDeviceTest {
    private lateinit var dir: File
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "c07-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private class CountingSnapshot(private val delegate: TextSnapshot) : TextSnapshot {
        var reads = 0
        var chars = 0L
        override val revisionId: String get() = delegate.revisionId
        override val readableEnd: Long get() = delegate.readableEnd
        override val sealed: Boolean get() = delegate.sealed
        override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
            reads += 1
            val n = delegate.readInto(start, dest, offset, count)
            if (n > 0) chars += n.toLong()
            return n
        }
        override fun close() = delegate.close()
    }

    private fun buildEntries(count: Int, fragmentStride: Int): List<TocEntry> = (0 until count).map { i ->
        val title = if (i % 500 == 0) "" else "第${i + 1}章 标题${i + 1}"
        val start = i * 10L
        val end = if (i == 100) start + 30_000L else if (i == count - 2) start else start + 10L
        TocEntry(
            chapterId = "ch-$i",
            title = title,
            start = start,
            end = end,
            bodyStart = (i % fragmentStride) * 8L,
            headingPresent = true,
            modified = i % 10 == 0,
            bookmarked = i == 123 || i == 5000,
        )
    }

    @Test
    fun filteredTocKeepsStableSelection() = runBlocking {
        val text = "补名正文内容。\n".repeat(200)
        val file = File(dir, "toc.slb3")
        TextContentFiles.write(file, text, ByteArray(32) { 3 })
        val snapshot = TextContentFiles.open(file, "r1")
        val counting = CountingSnapshot(snapshot)
        val t0 = System.nanoTime()
        val controller = TocListController(buildEntries(12_000, 200))
        try {
            assertEquals(12_000, controller.visibleCount())
            assertTrue(controller.select("ch-7777"))
            assertEquals(7777, controller.visibleSelectionIndex())
            assertEquals(listOf("ch-123"), listOf(controller.bookmarkedEntry()!!.chapterId))
            // Only the requested slice is materialized for the visible rows.
            val slice = controller.visibleRows(11990, 20)
            assertEquals(10, slice.size)
            assertEquals("ch-11990", slice.first().chapterId)
            assertEquals("ch-11999", slice.last().chapterId)

            // Filtering never changes the selected stable id, even when it becomes invisible.
            controller.setFilter(TocFilter.Modified)
            assertEquals(1200, controller.visibleCount())
            assertEquals("ch-7777", controller.selectedChapterId)
            assertNull(controller.visibleSelectionIndex())
            val visibleModified = controller.visibleEntries()
            assertTrue(visibleModified.all { it.modified })

            controller.setFilter(TocFilter.Bookmarked)
            assertEquals(2, controller.visibleCount())
            assertEquals("ch-5000", controller.visibleEntries()[1].chapterId)
            assertTrue(controller.select("ch-5000"))
            assertEquals(1, controller.visibleSelectionIndex())
            assertEquals("ch-5000", controller.selectedChapterId)

            controller.setFilter(TocFilter.MissingTitle)
            assertEquals(24, controller.visibleCount())
            assertEquals("ch-5000", controller.selectedChapterId)

            // Jump to bottom does not move the selection; scroll survives background work.
            controller.setFilter(TocFilter.All)
            assertTrue(controller.select("ch-7777"))
            assertEquals(11_999, controller.jumpToBottom())
            assertEquals(11_999, controller.scrollIndex)
            assertEquals("ch-7777", controller.selectedChapterId)

            // Fill missing titles: one bounded read per blank title, first body fragment only.
            val selectionBefore = controller.selectedChapterId
            val scrollBefore = controller.scrollIndex
            val backfill = TocTitleBackfill(counting, maxTitleChars = 12, maxWindowChars = 32)
            val filled = backfill.backfill(controller)
            assertEquals(24, filled)
            assertEquals(24, counting.reads)
            assertEquals(24, backfill.readCalls)
            assertTrue(counting.chars <= 24L * 32L)
            assertEquals(controller.selectedChapterId, selectionBefore)
            assertEquals(controller.scrollIndex, scrollBefore)
            assertEquals("ch-7777", controller.selectedChapterId)
            assertEquals("补名正文内容。", controller.entries.first { it.chapterId == "ch-0" }.title)
            assertEquals("第2章 标题2", controller.entries.first { it.chapterId == "ch-1" }.title)
            assertEquals(12_000, controller.visibleCount())

            // Cancelled backfill stops between entries and leaves selection/scroll intact.
            val cancelController = TocListController(buildEntries(10_000, 200))
            cancelController.select("ch-8888")
            cancelController.scrollTo(4321)
            val cancelBackfill = TocTitleBackfill(CountingSnapshot(snapshot), maxTitleChars = 12, maxWindowChars = 32)
            var cancel = false
            val cancelledFilled = cancelBackfill.backfill(
                cancelController,
                isCancelled = { cancel },
                onTitleFilled = { _, _ -> cancel = true },
            )
            assertEquals(1, cancelledFilled)
            assertEquals(1, cancelBackfill.readCalls)
            assertEquals("ch-8888", cancelController.selectedChapterId)
            assertEquals(4321, cancelController.scrollIndex)
            assertEquals("", cancelController.entries.first { it.chapterId == "ch-500" }.title)

            // Batch rename: preview, cancel, apply, undo — never deletes or reorders entries.
            val renameIds = listOf("ch-1", "ch-2", "ch-3")
            controller.select("ch-2")
            val preview = controller.previewBatchRename(renameIds) { entry -> "改名-${entry.chapterId}" }
            assertEquals(3, preview.items.size)
            controller.cancelBatchRename()
            assertNull(controller.pendingRename)
            assertEquals("第3章 标题3", controller.entries.first { it.chapterId == "ch-2" }.title)
            val preview2 = controller.previewBatchRename(renameIds) { entry -> "改名-${entry.chapterId}" }
            assertEquals(3, preview2.items.size)
            assertTrue(controller.applyPendingBatchRename())
            assertEquals(12_000, controller.entries.size)
            assertEquals("改名-ch-2", controller.entries.first { it.chapterId == "ch-2" }.title)
            assertEquals("ch-2", controller.selectedChapterId)
            assertTrue(controller.undoBatchRename())
            assertEquals("第3章 标题3", controller.entries.first { it.chapterId == "ch-2" }.title)
            assertEquals(12_000, controller.entries.size)
            assertFalse(controller.undoBatchRename())

            // Diagnostics: missing number 5, duplicate 4, out-of-order 3 after 4, empty + suspected.
            val diagnosticEntries = listOf(
                TocEntry("ch-a", "第1章 A", 0L, 10L),
                TocEntry("ch-b", "第2章 B", 10L, 20L),
                TocEntry("ch-c", "第4章 C", 20L, 30L),
                TocEntry("ch-d", "第4章 D", 30L, 40L),
                TocEntry("ch-e", "第3章 E", 40L, 40L),
                TocEntry("ch-f", "第6章 F", 40L, 40_000L),
            )
            val diagnostics = TocListController(diagnosticEntries).diagnostics()
            assertEquals(listOf(5), diagnostics.missingNumbers)
            assertEquals(listOf("ch-e"), diagnostics.outOfOrder)
            assertEquals(listOf("ch-c", "ch-d"), diagnostics.duplicateNumbers.getValue(4))
            assertEquals(listOf("ch-e"), diagnostics.emptyChapters)
            assertEquals(listOf("ch-f"), diagnostics.suspectedMissingHeadings)

            // Performance/counting evidence over 12,000 entries.
            val perfStart = System.nanoTime()
            val perf = TocListController(buildEntries(12_000, 200))
            repeat(100) {
                perf.setFilter(TocFilter.Modified)
                perf.visibleRows(0, 50)
                perf.setFilter(TocFilter.All)
                perf.jumpToBottom()
            }
            val diag = perf.diagnostics()
            assertEquals(12_000, perf.visibleCount())
            assertEquals(listOf(1), diag.missingNumbers.take(1))
            assertTrue(diag.duplicateNumbers.isEmpty())
            val elapsedMs = (System.nanoTime() - perfStart) / 1_000_000
            val totalMs = (System.nanoTime() - t0) / 1_000_000
            println("C07 perf entries=12000 filters=100 elapsedMs=$elapsedMs totalMs=$totalMs reads=${counting.reads}")
            assertTrue("12,000-entry operations must stay fast (elapsedMs=$elapsedMs)", elapsedMs < 5_000)
        } finally {
            counting.close()
            snapshot.close()
        }
    }
}
