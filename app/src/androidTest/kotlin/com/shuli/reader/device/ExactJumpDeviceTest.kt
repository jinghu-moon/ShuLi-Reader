package com.shuli.reader.device

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.AndroidFontMetrics
import reader.layout.BatchCost
import reader.layout.ChapterParagraph
import reader.layout.ChapterReplayPager
import reader.layout.ChapterReplayDocument
import reader.layout.ExactJumpChapterPages
import reader.layout.ExactJumpController
import reader.layout.ExactJumpKey
import reader.layout.ExactJumpOutcome
import reader.layout.ExactJumpPage
import reader.layout.ExactJumpPageSource
import reader.layout.ExactJumpPhase
import reader.layout.ExactJumpRejectReason
import reader.layout.ExactJumpReplayRequest
import reader.layout.ExactJumpReplayResult
import reader.layout.ExactJumpTrigger
import reader.layout.LayoutConfig
import reader.layout.PageCountKey
import reader.layout.PageCountWork
import reader.layout.PageDemandKind
import reader.layout.PageJobState
import reader.layout.PageLocation
import reader.layout.PageMetrics
import reader.layout.PageRequestResult
import reader.layout.ReplayLayoutKey
import reader.layout.TextAlign
import kotlin.math.floor

/**
 * H06 D evidence (`exactJumpWaitsOnlyForMissingPrefix`) on the real Android font/layout stack.
 *
 * The chapter page counts and page starts are measured on the device: real [AndroidFontMetrics]
 * feeds P04 [ChapterReplayPager] (which uses L04/L05 streaming line breaks and the P01
 * PageAssembler), including a real zero-page empty chapter and a long chapter. The H02 prefix
 * index and H04 scheduler are then driven by the controller with a controllable page source whose
 * counts/replay results are those measured page starts. Verified on device:
 *  - an uncounted prefix keeps the measured page/anchor, waits batch-by-batch, can be cancelled,
 *    and never commits before the page replay;
 *  - only the missing prefix chapter is counted;
 *  - the exact last page of the book (whose starts differ from any reverse-fit guess) is located
 *    by binary lookup and committed once after its replay;
 *  - a target beyond the real total is rejected with explicit feedback, keeping the page;
 *  - a drag that starts with an unknown total keeps its locked "no target" preview while
 *    background seal counting makes the total ready mid-drag, writes no history before release,
 *    and release commits exactly one history entry;
 *  - two consecutive jumps in the same chapter, reread, and page <-> source reverse lookup stay
 *    exact with one history entry per successful jump.
 */
class ExactJumpDeviceTest {
    private class MeasuredPageSource(
        private val chapters: List<String>,
        private val counts: List<Int>,
        private val measuredPages: List<ExactJumpChapterPages>,
        private val batchCount: Int = 3,
    ) : ExactJumpPageSource {
        val countWorkRequests = ArrayList<String>()
        val replayRequests = ArrayList<ExactJumpReplayRequest>()
        val replayCallbacks = LinkedHashMap<Long, (ExactJumpReplayResult) -> Unit>()
        val cancelledReplays = ArrayList<Long>()
        val cachedChapters = HashSet<Int>()

        override fun countWork(key: PageCountKey): PageCountWork {
            countWorkRequests += key.chapterId
            return object : PageCountWork {
                override val totalBatches: Int = batchCount
                override fun cost(batchIndex: Int): BatchCost = BatchCost(1, 1)
            }
        }

        override fun countedChapterPageCount(key: PageCountKey): Long? {
            val index = chapters.indexOf(key.chapterId)
            return if (index < 0) null else counts[index].toLong()
        }

        override fun cachedPageStarts(chapterIndex: Int): ExactJumpChapterPages? =
            if (chapterIndex in cachedChapters) measuredPages[chapterIndex] else null

        override fun requestPageStarts(
            request: ExactJumpReplayRequest,
            key: ExactJumpKey,
            callback: (ExactJumpReplayResult) -> Unit,
        ) {
            replayRequests += request
            replayCallbacks[request.token] = callback
        }

        override fun cancelPageStarts(token: Long) {
            cancelledReplays += token
        }

        fun cache(chapterIndex: Int) {
            cachedChapters += chapterIndex
        }

        fun completeReplay(token: Long) {
            val request = replayRequests.lastOrNull { it.token == token }
                ?: error("no replay request for token $token")
            val callback = replayCallbacks[token] ?: error("no replay callback for token $token")
            callback(ExactJumpReplayResult(token, request.chapterIndex, measuredPages[request.chapterIndex]))
        }
    }

    @Test
    fun exactJumpWaitsOnlyForMissingPrefix() {
        // ---- 1) Real Android font/layout: measure chapter page counts and page starts on the device. ----
        val paint = Paint().apply {
            isAntiAlias = true
            textSize = 40f
        }
        val fontMetrics = AndroidFontMetrics(paint)
        val bodyConfig = LayoutConfig(
            fontSize = 40f,
            lineWidth = 720f,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            allowShortAsciiBreak = true,
        )
        val titleConfig = bodyConfig.copy(firstLineIndentEm = 0f, align = TextAlign.START)
        val pageMetrics = PageMetrics(
            pageHeight = 150f,
            lineHeight = 52f,
            paragraphSpacing = 12f,
            titleLineHeight = 56f,
            titleSpacingAfter = 16f,
            widowOrphanControl = true,
        )
        val chapters = listOf("device-ch-0", "device-ch-1", "device-ch-2", "device-ch-3")
        val unit = "甲，乙。丙；丁！这是用于精确跳页设备测试的中文正文。"
        val replayKey = ReplayLayoutKey("rev-device", "st-device", "layout-device")
        fun doc(id: String, paragraphs: List<ChapterParagraph>) =
            ChapterReplayDocument(chapterId = id, key = replayKey, paragraphs = paragraphs)
        val documents = listOf(
            doc(chapters[0], listOf(ChapterParagraph("第一章 起程", isTitle = true), ChapterParagraph(unit.repeat(3)))),
            doc(chapters[1], emptyList()), // zero-page chapter
            doc(chapters[2], listOf(ChapterParagraph("第二章 长篇", isTitle = true), ChapterParagraph(unit.repeat(18)))),
            doc(chapters[3], listOf(ChapterParagraph("第三章 回读", isTitle = true), ChapterParagraph(unit.repeat(2)))),
        )
        val pager = ChapterReplayPager(
            bodyConfig = bodyConfig,
            titleConfig = titleConfig,
            metrics = pageMetrics,
            metricsSource = fontMetrics,
        )
        val results = documents.map { pager.paginate(it) }
        val measuredPages = results.mapIndexed { index, result ->
            val pageStarts = result.pages.map { it.sourceStart }
            val end = result.pages.lastOrNull()?.sourceEnd ?: 0
            ExactJumpChapterPages(index, pageStarts, end)
        }
        val starts = measuredPages.map { it.pageStarts }
        val counts = starts.map { it.size }
        val chapterEnds = measuredPages.map { it.chapterEnd }
        assertTrue("real Android layout must produce several pages in ch-0: $counts", counts[0] >= 2)
        assertEquals("an empty chapter must be a real zero-page chapter: $counts", 0, counts[1])
        assertTrue("real Android layout must produce many pages in ch-2: $counts", counts[2] >= 6)
        assertTrue("real Android layout must produce pages in ch-3: $counts", counts[3] >= 1)
        assertTrue("the long chapter must be larger than the short one: $counts", counts[2] > counts[3])
        for (i in measuredPages.indices) {
            assertTrue(
                "real page starts of ch-$i must be strictly ascending: ${starts[i]}",
                starts[i].zipWithNext().all { (a, b) -> a < b },
            )
            for (p in 0 until counts[i]) {
                val pageStart = measuredPages[i].pageStart(p.toLong())!!
                val pageEnd = measuredPages[i].pageEnd(p.toLong())!!
                assertTrue("real page $p of ch-$i must own a non-empty range [$pageStart, $pageEnd)",
                    pageStart < pageEnd)
            }
        }
        val total = counts.sum().toLong()
        assertTrue("fixture must have a meaningful total page count: $total", total >= 9L)

        val key = ExactJumpKey("device-book", "rev-device", "st-device", "layout-device")
        val initialPage = ExactJumpPage(
            chapterIndex = 0,
            chapterId = chapters[0],
            pageInChapter = 0L,
            pageStart = starts[0][0],
            pageEnd = measuredPages[0].pageEnd(0L)!!,
            chapterPageCount = counts[0].toLong(),
            globalPage = 1L,
            totalPages = null,
            anchorUtf16 = starts[0][0],
        )
        fun newController(source: MeasuredPageSource) = ExactJumpController(
            initialKey = key,
            chapterIds = chapters,
            initialCounts = listOf(counts[0].toLong(), 0L, null, null),
            initialPage = initialPage,
            pageSource = source,
            cpuBudgetPerTick = 1,
            ioBudgetPerTick = 1,
        )

        // ---- 2) Uncounted prefix: keep the measured page/anchor, wait per batch, cancel, late results stale. ----
        val source = MeasuredPageSource(chapters, counts, measuredPages)
        val controller = newController(source)
        val lastCh2Target = (counts[0] + counts[2]).toLong() // global last page of ch-2
        val before = controller.currentPage
        val out = controller.jumpToGlobalPage(lastCh2Target)
        assertTrue("uncounted prefix must wait for its prefix, not estimate: $out", out is ExactJumpOutcome.Pending)
        assertEquals("waiting jump keeps the measured page", before, controller.currentPage)
        assertEquals("waiting jump keeps the measured anchor", before.anchorUtf16, controller.currentAnchorUtf16)
        assertEquals(0, controller.historyCount)
        val request = controller.pendingRequest!!
        assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, request.phase)
        assertEquals("binary/prefix planning starts at the first uncounted chapter", 2, request.countingChapterIndex)
        assertEquals("only the missing prefix chapter is scheduled", listOf(chapters[2]), source.countWorkRequests)
        val firstJob = controller.pendingJob()!!
        assertEquals(PageDemandKind.TARGET_PREFIX, firstJob.kind)
        assertEquals(key.pageCountKey(chapters[2]), firstJob.key)
        assertNull("the total is unknown and must not be invented", controller.totalPages)

        // One H04 batch arrives: the job is still running, nothing is committed and no replay is requested.
        val firstTick = controller.onSchedulerTick()
        assertEquals(1, firstTick.executed.size)
        assertEquals(PageJobState.RUNNING, controller.pendingJob()!!.state)
        assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, controller.pendingRequest!!.phase)
        assertEquals(before, controller.currentPage)
        assertEquals(0, controller.historyCount)
        assertTrue(source.replayRequests.isEmpty())

        // Cancel: page/anchor unchanged, job cancelled, late completion ignored, no history.
        assertTrue(controller.cancel())
        assertNull(controller.pendingRequest)
        assertEquals("cancel keeps the measured page", before, controller.currentPage)
        assertEquals("cancel keeps the measured anchor", before.anchorUtf16, controller.currentAnchorUtf16)
        assertEquals("cancel must not write history", 0, controller.historyCount)
        assertEquals(PageJobState.CANCELLED, controller.schedulerJobs().first { it.id == firstJob.id }.state)
        assertFalse("a late completion of the cancelled prefix job is stale", controller.onJobCompleted(firstJob.id))
        assertTrue("the cancelled job never executes another batch", controller.onSchedulerTick().executed.isEmpty())
        assertEquals(before, controller.currentPage)
        assertEquals(0, controller.historyCount)

        // ---- 3) Retry: the missing prefix arrives in batches; only then the measured page is replayed once. ----
        val retry = controller.jumpToGlobalPage(lastCh2Target)
        assertTrue(retry is ExactJumpOutcome.Pending)
        val retryRequest = controller.pendingRequest!!
        assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, retryRequest.phase)
        assertEquals(2, retryRequest.countingChapterIndex)
        val retryJob = controller.pendingJob()!!
        assertNotEquals("the retry must not reuse the cancelled job", firstJob.id, retryJob.id)
        assertEquals("the retry only allocates work for the missing ch-2 again",
            listOf(chapters[2], chapters[2]), source.countWorkRequests)
        controller.onSchedulerTick() // batch 0
        controller.onSchedulerTick() // batch 1
        assertEquals("prefix batches alone must not move the jump to page replay",
            ExactJumpPhase.WAITING_FOR_PREFIX, controller.pendingRequest!!.phase)
        assertEquals("prefix batches must not request a replay", 0, source.replayRequests.size)
        assertEquals("prefix batches must not write history", 0, controller.historyCount)
        assertEquals(before, controller.currentPage)
        controller.onSchedulerTick() // batch 2: ch-2 count complete -> binary lookup -> replay request
        val replayRequest = controller.pendingRequest!!
        assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, replayRequest.phase)
        assertEquals(2, replayRequest.chapterIndex)
        assertEquals("the located chapter page is the real last page of ch-2", counts[2] - 1L, replayRequest.pageInChapter)
        assertEquals(1, source.replayRequests.size)
        assertEquals("both jump jobs only counted ch-2; ch-3 is not traversed",
            listOf(chapters[2], chapters[2]), source.countWorkRequests)
        assertEquals("prefix completion alone must not write history", 0, controller.historyCount)
        assertEquals(before, controller.currentPage)
        assertNull("ch-3 is still uncounted, so the total is still unknown", controller.totalPages)

        // Replaying the real measured page starts commits exactly once.
        source.completeReplay(replayRequest.replayToken!!)
        assertNull(controller.pendingRequest)
        assertEquals(lastCh2Target, controller.currentGlobalPage)
        assertEquals(2, controller.currentPage.chapterIndex)
        assertEquals(counts[2] - 1L, controller.currentChapterPage)
        assertEquals("committed page start equals the real measured abnormally-long-chapter page start",
            starts[2].last(), controller.currentPage.pageStart)
        assertEquals("committed page end equals the real measured chapter end",
            chapterEnds[2], controller.currentPage.pageEnd)
        assertEquals(counts[2].toLong(), controller.currentPage.chapterPageCount)
        assertEquals(1, controller.historyCount)
        assertEquals(lastCh2Target, controller.history.single().targetGlobalPage)
        assertEquals(ExactJumpTrigger.DIRECT, controller.history.single().trigger)
        assertEquals(starts[2].last(), controller.history.single().pageStart)
        assertEquals("total is still unknown after a jump that only needed ch-2's prefix",
            null, controller.currentPage.totalPages)

        // ---- 4) Exactly the last page of the book: needs bisection (zero-page ch-1) + ch-3 + real replay. ----
        val lastOutcome = controller.jumpToGlobalPage(total)
        assertTrue("the exact real last page must wait for ch-3, not be rejected: $lastOutcome",
            lastOutcome is ExactJumpOutcome.Pending)
        val thisRequest = controller.pendingRequest!!
        assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, thisRequest.phase)
        assertEquals("the only missing chapter for the total is ch-3", 3, thisRequest.countingChapterIndex)
        assertEquals(chapters[3], controller.pendingJob()!!.key.chapterId)
        assertNull("total is unknown until ch-3's count completes", controller.totalPages)
        assertEquals(1, controller.historyCount)
        repeat(3) { controller.onSchedulerTick() } // ch-3 count arrives in 3 batches
        assertEquals(total, controller.totalPages)
        val lastReplay = controller.pendingRequest!!
        assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, lastReplay.phase)
        assertEquals(3, lastReplay.chapterIndex)
        assertEquals("the last real page of ch-3", counts[3] - 1L, lastReplay.pageInChapter)
        assertEquals(total, lastReplay.targetGlobalPage)
        assertEquals("even the exact last page commits only after its replay", 1, controller.historyCount)
        assertEquals(2, source.replayRequests.size)
        source.completeReplay(lastReplay.replayToken!!)
        assertEquals(total, controller.currentGlobalPage)
        assertEquals(3, controller.currentPage.chapterIndex)
        assertEquals(counts[3] - 1L, controller.currentChapterPage)
        assertEquals("last page start equals the real measured ch-3 page start",
            starts[3].last(), controller.currentPage.pageStart)
        assertEquals("last page end equals the real measured chapter end",
            chapterEnds[3], controller.currentPage.pageEnd)
        assertEquals(starts[3].last(), controller.currentPage.anchorUtf16)
        assertEquals(counts[3].toLong(), controller.currentPage.chapterPageCount)
        assertEquals(total, controller.currentPage.totalPages)
        assertEquals("the exact last page is one commit, one history entry", 2, controller.historyCount)
        assertEquals(total, controller.history.last().targetGlobalPage)
        assertEquals("the last-page jump counts only ch-3 after the two ch-2-only jobs",
            listOf(chapters[2], chapters[2], chapters[3]), source.countWorkRequests)

        // ---- 5) Beyond the real total (and invalid targets): explicit feedback, page/history kept. ----
        val beforeOver = controller.currentPage
        val over = controller.jumpToGlobalPage(total + 1L)
        assertTrue("beyond the real total must be rejected, never clamped: $over", over is ExactJumpOutcome.Rejected)
        val overRejected = over as ExactJumpOutcome.Rejected
        assertEquals(ExactJumpRejectReason.OUT_OF_RANGE, overRejected.reason)
        assertEquals(total + 1L, overRejected.targetGlobalPage)
        assertEquals("rejection keeps the last committed measured page", beforeOver, controller.currentPage)
        assertEquals(2, controller.historyCount)
        assertNull(controller.pendingRequest)
        assertFalse("nothing pending after a rejection", controller.cancel())
        val zero = controller.jumpToGlobalPage(0L)
        assertTrue(zero is ExactJumpOutcome.Rejected)
        assertEquals(ExactJumpRejectReason.INVALID_TARGET, (zero as ExactJumpOutcome.Rejected).reason)
        assertEquals(beforeOver, controller.currentPage)
        assertEquals(2, controller.historyCount)
        assertEquals(2, source.replayRequests.size)

        // ---- 6) Drag starts with an unknown total: seal counting makes it ready mid-drag. ----
        val dragSource = MeasuredPageSource(chapters, counts, measuredPages)
        val dragController = newController(dragSource)
        val dragBefore = dragController.currentPage
        assertNull(dragController.totalPages)
        val startPreview = dragController.dragStart(0.5)
        assertNull("total was unknown at dragStart", startPreview.lockedTotalPages)
        assertNull("without a total the dragged target must stay unresolved", startPreview.targetGlobalPage)
        assertFalse(startPreview.hasExactTarget)
        assertEquals("dragging keeps the measured page", dragBefore, dragController.currentPage)
        assertEquals(0, dragController.historyCount)
        assertNull(dragController.pendingRequest)

        // H04 import-seal background counting of the remaining chapters while the finger is down.
        val seal = dragController.scheduleRemainingAfterSeal()
        assertEquals("remaining chapters ch-2 and ch-3 are scheduled as background work", 2, seal.size)
        assertTrue(seal.all { it is PageRequestResult.Created })
        assertEquals(listOf(chapters[2], chapters[3]), dragSource.countWorkRequests)
        assertTrue(dragController.schedulerJobs().all { it.kind == PageDemandKind.REMAINING_CHAPTERS })
        var dragTicks = 0
        while (dragController.totalPages == null && dragTicks < 50) {
            dragController.onSchedulerTick()
            dragTicks++
            assertTrue("the drag survives background counting", dragController.dragging)
            assertEquals("background counting must not move the visible page", dragBefore, dragController.currentPage)
            assertEquals("background counting must not write history", 0, dragController.historyCount)
            assertNull("background counting must not schedule a jump", dragController.pendingRequest)
            val locked = dragController.dragUpdate(0.5)
            assertEquals("same drag session", startPreview.dragId, locked.dragId)
            assertNull("total becoming ready mid-drag must not move the locked target", locked.targetGlobalPage)
            assertNull(locked.lockedTotalPages)
        }
        assertEquals("2 chapters x 3 batches = 6 ticks", 6, dragTicks)
        assertEquals(total, dragController.totalPages)
        assertEquals("background seal counting alone writes no history", 0, dragController.historyCount)
        assertEquals(dragBefore, dragController.currentPage)
        assertNull("preview stays locked even after the total arrives", dragController.dragUpdate(0.5).targetGlobalPage)

        // Release resolves from the total known at release; the real measured page starts are replayed once.
        val expectedDragTarget = 1L + floor(0.5 * (total - 1L).toDouble() + 0.5).toLong()
        val release = dragController.dragRelease(0.5)
        assertFalse("release ends the drag", dragController.dragging)
        assertTrue("release resolves to a pending replay of the real page: $release", release is ExactJumpOutcome.Pending)
        val releaseRequest = dragController.pendingRequest!!
        assertEquals(ExactJumpTrigger.DRAG_RELEASE, releaseRequest.trigger)
        assertEquals(expectedDragTarget, releaseRequest.targetGlobalPage)
        assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, releaseRequest.phase)
        val locatedAfterRelease = dragController.locateGlobalPage(expectedDragTarget)
        assertNotNull("the release target is locatable once the total is exact", locatedAfterRelease)
        val expectedLocation = locatedAfterRelease!!
        assertEquals(expectedLocation.chapterIndex, releaseRequest.chapterIndex)
        assertEquals(expectedLocation.pageInChapter, releaseRequest.pageInChapter)
        assertEquals("release before the page replay writes no history", 0, dragController.historyCount)
        assertEquals("release before the page replay keeps the visible page", dragBefore, dragController.currentPage)
        assertNull("release does not reuse the locked-unknown preview",
            dragSource.cachedPageStarts(releaseRequest.chapterIndex!!))
        assertEquals("the real page is not cached before its replay", 1, dragSource.replayRequests.size)
        dragSource.completeReplay(releaseRequest.replayToken!!)
        assertEquals(expectedDragTarget, dragController.currentGlobalPage)
        assertEquals(expectedLocation.chapterIndex, dragController.currentPage.chapterIndex)
        assertEquals(expectedLocation.pageInChapter, dragController.currentChapterPage)
        assertEquals(starts[expectedLocation.chapterIndex][expectedLocation.pageInChapter.toInt()],
            dragController.currentPage.pageStart)
        assertEquals(measuredPages[expectedLocation.chapterIndex].pageEnd(expectedLocation.pageInChapter)!!,
            dragController.currentPage.pageEnd)
        assertEquals(total, dragController.currentPage.totalPages)
        assertEquals("release commits exactly one history entry", 1, dragController.historyCount)
        assertEquals(ExactJumpTrigger.DRAG_RELEASE, dragController.history.single().trigger)
        assertEquals(expectedDragTarget, dragController.history.single().targetGlobalPage)
        assertEquals(1, dragController.history.single().sequence)
        assertTrue("all chapters are known now, seal schedules nothing", dragController.scheduleRemainingAfterSeal().isEmpty())
        assertTrue(dragController.onSchedulerTick().executed.isEmpty())
        assertEquals("later ticks add no history", 1, dragController.historyCount)

        // ---- 7) Two consecutive jumps in the same chapter, reread, and page <-> source reverse lookup. ----
        val historyBefore = dragController.historyCount
        val replayCountBefore = dragSource.replayRequests.size
        dragSource.cache(2) // now the real measured ch-2 page starts are known from cache
        val firstTarget = (counts[0] + 1).toLong()  // ch-2 page 0 (ch-1 has zero pages)
        val secondTarget = (counts[0] + 2).toLong() // ch-2 page 1
        assertEquals(PageLocation(2, 0), dragController.locateGlobalPage(firstTarget))
        assertEquals(PageLocation(2, 1), dragController.locateGlobalPage(secondTarget))
        assertNull("zero-page ch-1 has no global page", dragController.globalPageOf(1, 0L))
        assertNull("no source offset maps into the zero-page chapter", dragController.globalPageAtSource(1, 0))

        val jump1 = dragController.jumpToGlobalPage(firstTarget)
        assertTrue("cached real page starts commit immediately: $jump1", jump1 is ExactJumpOutcome.Committed)
        val page1 = (jump1 as ExactJumpOutcome.Committed).page
        assertEquals(2, page1.chapterIndex)
        assertEquals(0L, page1.pageInChapter)
        assertEquals("page-0 start equals the real measured start", starts[2][0], page1.pageStart)
        assertEquals("page-0 end equals the real measured next page start", measuredPages[2].pageEnd(0L)!!, page1.pageEnd)
        assertEquals(historyBefore + 1, dragController.historyCount)
        assertEquals(firstTarget, dragController.history.last().targetGlobalPage)
        assertNull(dragController.pendingRequest)
        assertEquals("cached jump starts no new replay", replayCountBefore, dragSource.replayRequests.size)

        val jump2 = dragController.jumpToGlobalPage(secondTarget)
        assertTrue("second jump in the same chapter commits immediately: $jump2", jump2 is ExactJumpOutcome.Committed)
        val page2 = (jump2 as ExactJumpOutcome.Committed).page
        assertEquals(2, page2.chapterIndex)
        assertEquals(1L, page2.pageInChapter)
        assertEquals(starts[2][1], page2.pageStart)
        assertEquals(measuredPages[2].pageEnd(1L)!!, page2.pageEnd)
        assertEquals("each successful jump adds exactly one history entry", historyBefore + 2, dragController.historyCount)
        assertEquals("two jumps in the same chapter, different pages",
            listOf(firstTarget, secondTarget), dragController.history.takeLast(2).map { it.targetGlobalPage })
        assertEquals("the two history entries differ only by their page within the same chapter",
            listOf(0L, 1L), dragController.history.takeLast(2).map { it.pageInChapter })
        assertEquals(listOf(2, 2), dragController.history.takeLast(2).map { it.chapterIndex })
        assertEquals("each jump has its own request token",
            2, dragController.history.takeLast(2).map { it.requestId }.toSet().size)
        assertEquals("history sequences are append-only",
            listOf(historyBefore + 1, historyBefore + 2),
            dragController.history.takeLast(2).map { it.sequence })
        assertEquals("cached jumps still made no new replay requests", replayCountBefore, dragSource.replayRequests.size)

        // Reread the previously visited page: a normal successful jump with exactly one more entry.
        val reread = dragController.jumpToGlobalPage(firstTarget)
        assertTrue("rereading a cached page commits immediately: $reread", reread is ExactJumpOutcome.Committed)
        assertEquals(firstTarget, dragController.currentGlobalPage)
        assertEquals(0L, dragController.currentChapterPage)
        assertEquals(starts[2][0], dragController.currentPage.pageStart)
        assertEquals("reread appends one entry, no duplicates", historyBefore + 3, dragController.historyCount)
        assertEquals(firstTarget, dragController.history.last().targetGlobalPage)
        assertEquals(replayCountBefore, dragSource.replayRequests.size)
        assertEquals(2, dragController.currentPage.chapterIndex)

        // Reverse lookup: known page <-> real measured chapter-local source positions.
        val sourceLocation = dragController.sourceLocationOf(secondTarget)
        assertNotNull("known page 2 must resolve to its measured source range", sourceLocation)
        sourceLocation!!
        assertEquals(2, sourceLocation.chapterIndex)
        assertEquals(1L, sourceLocation.pageInChapter)
        assertEquals(starts[2][1], sourceLocation.pageStart)
        assertEquals(measuredPages[2].pageEnd(1L)!!, sourceLocation.pageEnd)
        assertEquals(secondTarget, sourceLocation.globalPage)
        assertEquals(firstTarget, dragController.globalPageAtSource(2, starts[2][0]))
        assertEquals(secondTarget, dragController.globalPageAtSource(2, starts[2][1]))
        assertEquals(firstTarget, dragController.globalPageAtSource(2, starts[2][1] - 1))
        assertNull("chapter end belongs to no page", dragController.globalPageAtSource(2, chapterEnds[2]))
        assertNull(dragController.globalPageAtSource(2, -1))

        println(
            "[H06-device] counts=$counts total=$total ch2Starts=${starts[2].take(3)} ch3Starts=${starts[3].take(3)} " +
                "dragTicks=$dragTicks dragTarget=$expectedDragTarget history=${dragController.historyCount} " +
                "replayed=${dragSource.replayRequests.size}",
        )
    }
}
