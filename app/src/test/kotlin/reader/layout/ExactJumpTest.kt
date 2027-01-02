package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H06 JVM contract (`exactJumpWaitsOnlyForMissingPrefix`):
 * an exact whole-book jump first binary-searches the already exact prefix. A target inside an
 * uncounted prefix or unknown chapter keeps the current visible page and schedules only the
 * missing prefix chapters (TARGET_PREFIX, same-key merged, batch progress never commits); once
 * the prefix is exact the located chapter page is replayed/fetched and committed exactly once.
 * Only the latest request token may commit; cancel/key changes keep the old page/anchor and make
 * late job/replay callbacks stale. A target that is the exact last page commits, a target beyond
 * the real total is rejected explicitly. A drag locks the total/ratio semantics at dragStart so
 * background counting cannot move the gesture target, never writes history before release, and a
 * release (or a cached jump) appends exactly one history entry. Reread and reverse lookup of exact
 * pages (including zero-page chapters and a hole in the prefix) stay exact; Long overflow never
 * fabricates a total.
 */
class ExactJumpTest {
    private val chapters = listOf("ch-0", "ch-1", "ch-2", "ch-3", "ch-4", "ch-5")
    private val key = ExactJumpKey("book-1", "rev-1", "st-1", "layout-1")

    /** Ground-truth page counts of the fixture; ch-1 is a zero-page chapter, real total is 21. */
    private val realCounts = listOf(3, 0, 5, 7, 2, 4)
    private val initialPage = page(0, 0L, 3L, 1L, null)

    private fun pagesFor(chapterIndex: Int, count: Int): ExactJumpChapterPages {
        val starts = (0 until count).map { it * 100 }
        return ExactJumpChapterPages(chapterIndex, starts, chapterEnd = count * 100 + 50)
    }

    private fun page(
        chapterIndex: Int,
        pageInChapter: Long,
        chapterPageCount: Long,
        globalPage: Long?,
        totalPages: Long?,
    ): ExactJumpPage {
        val start = (pageInChapter * 100L).toInt()
        return ExactJumpPage(
            chapterIndex = chapterIndex,
            chapterId = chapters[chapterIndex],
            pageInChapter = pageInChapter,
            pageStart = start,
            pageEnd = start + 100,
            chapterPageCount = maxOf(chapterPageCount, pageInChapter + 1),
            globalPage = globalPage,
            totalPages = totalPages,
            anchorUtf16 = start,
        )
    }

    /** Deterministic page source: counts come from batch work, page starts from a controllable replay. */
    private inner class ControlledPageSource(
        private val pageCounts: List<Int> = realCounts,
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
            val chapterIndex = chapters.indexOf(key.chapterId)
            return pageCounts.getOrNull(chapterIndex)?.toLong()
        }

        override fun cachedPageStarts(chapterIndex: Int): ExactJumpChapterPages? =
            if (chapterIndex in cachedChapters) pagesFor(chapterIndex, pageCounts[chapterIndex]) else null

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

        /** Mark a chapter's page starts as already known from cache/summary. */
        fun cache(chapterIndex: Int) {
            cachedChapters += chapterIndex
        }

        fun deliver(token: Long, pages: ExactJumpChapterPages?, error: String? = null) {
            val request = replayRequests.lastOrNull { it.token == token }
                ?: error("no replay request for token $token")
            val callback = replayCallbacks[token] ?: error("no replay callback for token $token")
            callback(ExactJumpReplayResult(token, request.chapterIndex, pages, error))
        }

        /** Deliver the real measured page starts for the chapter requested under [token]. */
        fun completeReplay(token: Long) {
            val request = replayRequests.lastOrNull { it.token == token }
                ?: error("no replay request for token $token")
            deliver(token, pagesFor(request.chapterIndex, pageCounts[request.chapterIndex]))
        }
    }

    private fun newController(
        counts: List<Long?>,
        source: ControlledPageSource,
        cpu: Int = 8,
        io: Int = 8,
        current: ExactJumpPage = initialPage,
        jumpKey: ExactJumpKey = key,
    ): ExactJumpController = ExactJumpController(
        initialKey = jumpKey,
        chapterIds = chapters,
        initialCounts = counts,
        initialPage = current,
        pageSource = source,
        cpuBudgetPerTick = cpu,
        ioBudgetPerTick = io,
    )

    private fun assertPending(out: ExactJumpOutcome, kept: ExactJumpPage = initialPage): ExactJumpRequest {
        assertTrue("expected Pending but was $out", out is ExactJumpOutcome.Pending)
        assertEquals("pending must keep the visible page", kept, (out as ExactJumpOutcome.Pending).keptPage)
        return out.request
    }

    @Test
    fun exactJumpWaitsOnlyForMissingPrefix() {
        // ---- 1) Uncounted prefix: keep the page, count only the needed prefix chapter, replay, commit once. ----
        run {
            val source = ControlledPageSource()
            // Prefix [3,0] is exact (pages 1..3); ch-2..ch-5 are uncounted even though ch-2's real count is known.
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 1, io = 1)
            assertEquals(1L, c.currentGlobalPage)
            assertEquals(0L, c.currentChapterPage)
            assertEquals(1L, c.currentChapterPageNumber)
            val before = c.currentPage
            val anchorBefore = c.currentAnchorUtf16

            val out = c.jumpToGlobalPage(6L)
            assertTrue("uncounted prefix must wait, not estimate: $out", out is ExactJumpOutcome.Pending)
            assertEquals("waiting jump must not move the page", before, c.currentPage)
            assertEquals("waiting jump must not move the visible anchor", anchorBefore, c.currentAnchorUtf16)
            assertEquals("waiting jump must not write history", 0, c.historyCount)
            assertEquals("old habit of estimating must not create a pending replay", 0, source.replayRequests.size)

            val request = c.pendingRequest!!
            assertEquals(1L, request.requestId)
            assertEquals(6L, request.targetGlobalPage)
            assertEquals(ExactJumpTrigger.DIRECT, request.trigger)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, request.phase)
            assertEquals("must wait for the first missing prefix chapter", 2, request.countingChapterIndex)
            assertEquals("only the missing prefix chapter is scheduled, never the rest of the book",
                listOf("ch-2"), source.countWorkRequests)
            val job = c.pendingJob()
            assertNotNull("the missing prefix must be submitted to H04", job)
            job!!
            assertEquals(PageDemandKind.TARGET_PREFIX, job.kind)
            assertEquals(key.pageCountKey("ch-2"), job.key)
            assertEquals(1, c.schedulerJobs().size)

            // Prefix arrives in three H04 batches (one per tick): intermediate batches must not commit or replay.
            val tick1 = c.onSchedulerTick()
            assertEquals(listOf(0), tick1.executed.map { it.batchIndex })
            assertEquals(PageJobState.RUNNING, c.pendingJob()!!.state)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(before, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals(0, source.replayRequests.size)

            val tick2 = c.onSchedulerTick()
            assertEquals(listOf(1), tick2.executed.map { it.batchIndex })
            assertEquals(PageJobState.RUNNING, c.pendingJob()!!.state)
            assertEquals(before, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals(0, source.replayRequests.size)

            val tick3 = c.onSchedulerTick()
            assertEquals(listOf(2), tick3.executed.map { it.batchIndex })
            assertEquals(listOf(job.id), tick3.completedJobIds)
            // Prefix now exact: binary lookup put page 6 at ch-2 page 2; page starts are not cached yet.
            val replayRequest = c.pendingRequest!!
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, replayRequest.phase)
            assertEquals(1L, replayRequest.requestId)
            assertEquals(6L, replayRequest.targetGlobalPage)
            assertEquals(2, replayRequest.chapterIndex)
            assertEquals(2L, replayRequest.pageInChapter)
            assertEquals(1L, replayRequest.replayToken)
            assertNull(replayRequest.countingJobId)
            assertEquals(listOf(ExactJumpReplayRequest(1L, 2, "ch-2", 2L)), source.replayRequests)
            assertEquals("only the missing prefix chapter was ever counted", listOf("ch-2"), source.countWorkRequests)
            assertEquals("the exact total is still unknown and must not be invented", null, c.totalPages)
            assertFalse(c.isTotalExact)
            assertEquals("replay pending must not move the page", before, c.currentPage)
            assertEquals("prefix completion/replay request must not write history", 0, c.historyCount)

            // Replay delivers ch-2's measured page starts: one commit, one history entry.
            source.completeReplay(1L)
            assertNull("commit clears the pending request", c.pendingRequest)
            assertEquals(6L, c.currentGlobalPage)
            assertEquals(2, c.currentPage.chapterIndex)
            assertEquals(2L, c.currentChapterPage)
            assertEquals(2L, c.currentPage.pageInChapter)
            assertEquals(200, c.currentPage.pageStart)
            assertEquals(300, c.currentPage.pageEnd)
            assertEquals(5L, c.currentPage.chapterPageCount)
            assertEquals(6L, c.currentPage.globalPage)
            assertEquals("the chapter-local anchor is the replayed page start", 200, c.currentAnchorUtf16)
            assertEquals(1, c.historyCount)
            assertEquals(1L, c.committedJumps)
            val history = c.history.single()
            assertEquals(1, history.sequence)
            assertEquals(1L, history.requestId)
            assertEquals(ExactJumpTrigger.DIRECT, history.trigger)
            assertEquals(6L, history.targetGlobalPage)
            assertEquals(2, history.chapterIndex)
            assertEquals("ch-2", history.chapterId)
            assertEquals(2L, history.pageInChapter)
            assertEquals(200, history.pageStart)
            assertEquals(200, history.anchorUtf16)
            assertEquals(3L, history.logicalTick)
            assertEquals("commit must not claim an unknown total", null, c.currentPage.totalPages)
            assertEquals("an exact page with unknown total is still a valid exact jump",
                ExactJumpOutcome.Committed(c.currentPage, 1L, 1), c.lastOutcome)

            // A late/duplicate replay for the already committed token is ignored.
            val committedPage6 = c.currentPage
            source.completeReplay(1L)
            assertEquals("late replay must not replace the committed page", committedPage6, c.currentPage)
            assertEquals(6L, c.currentGlobalPage)
            assertEquals(1, c.historyCount)
            assertEquals(1L, c.staleReplayResultsIgnored)

            // ---- 2) Second jump in the same chapter, different page: exactly one more history entry. ----
            val out5 = c.jumpToGlobalPage(5L)
            assertPending(out5, c.currentPage)
            assertEquals(2L, c.pendingRequest!!.requestId)
            assertEquals(5L, c.pendingRequest!!.targetGlobalPage)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals(2, c.pendingRequest!!.chapterIndex)
            assertEquals(1L, c.pendingRequest!!.pageInChapter)
            assertEquals("same-chapter second jump must wait for its own replay token", 2L, c.pendingRequest!!.replayToken)
            assertEquals("a pending jump must not change the previous page", 6L, c.currentGlobalPage)
            assertEquals(1, c.historyCount)
            // A scheduler/progress tick while the replay is pending must not add history.
            val idleTick = c.onSchedulerTick()
            assertTrue(idleTick.executed.isEmpty())
            assertEquals(1, c.historyCount)
            assertEquals(6L, c.currentGlobalPage)

            source.completeReplay(2L)
            assertEquals(5L, c.currentGlobalPage)
            assertEquals(2, c.currentPage.chapterIndex)
            assertEquals(1L, c.currentChapterPage)
            assertEquals(100, c.currentPage.pageStart)
            assertEquals(200, c.currentPage.pageEnd)
            assertEquals("two successful same-chapter jumps must be exactly two history entries", 2, c.historyCount)
            assertEquals(listOf(6L, 5L), c.history.map { it.targetGlobalPage })
            assertEquals(listOf(1L, 2L), c.history.map { it.requestId })
            assertEquals("both history entries belong to the same chapter", listOf(2, 2), c.history.map { it.chapterIndex })
            assertEquals("but to different pages", listOf(2L, 1L), c.history.map { it.pageInChapter })
            assertEquals("history sequences are append-only 1,2", listOf(1, 2), c.history.map { it.sequence })

            // ---- Reread the previously visited page 6 through a fresh replay: one more entry, no duplicates. ----
            val reread6 = c.jumpToGlobalPage(6L)
            assertPending(reread6, c.currentPage)
            assertEquals(3L, c.pendingRequest!!.requestId)
            source.completeReplay(3L)
            assertEquals(6L, c.currentGlobalPage)
            assertEquals(2L, c.currentChapterPage)
            assertEquals(200, c.currentPage.pageStart)
            assertEquals(3, c.historyCount)
            assertEquals(listOf(6L, 5L, 6L), c.history.map { it.targetGlobalPage })
            assertEquals("replay/progress callbacks in between never created extra entries", listOf(1, 2, 3), c.history.map { it.sequence })

            // Reread through the cached page starts: immediate commit without a new replay request.
            source.cache(2)
            val cachedReread = c.jumpToGlobalPage(4L)
            assertTrue("cached page starts commit immediately: $cachedReread", cachedReread is ExactJumpOutcome.Committed)
            val cachedCommit = cachedReread as ExactJumpOutcome.Committed
            assertEquals(4L, cachedCommit.page.globalPage)
            assertEquals(4L, cachedCommit.requestId)
            assertEquals("cache hit must not start another replay", 3, source.replayRequests.size)
            assertEquals(4L, c.currentGlobalPage)
            assertEquals(2, c.currentPage.chapterIndex)
            assertEquals(0L, c.currentChapterPage)
            assertEquals(0, c.currentPage.pageStart)
            assertEquals(100, c.currentPage.pageEnd)
            assertEquals(4, c.historyCount)
            assertEquals(listOf(6L, 5L, 6L, 4L), c.history.map { it.targetGlobalPage })
            assertEquals("one history entry per successful jump (including reread)", 4, c.history.size)
            assertNull(c.pendingRequest)

            // ---- Reverse lookup: known global page <-> chapter-local source position. ----
            assertEquals(PageLocation(0, 2), c.locateGlobalPage(3L))
            assertEquals("zero-page ch-1 is never a jump target; page 4 belongs to ch-2 page 0",
                PageLocation(2, 0), c.locateGlobalPage(4L))
            assertEquals(PageLocation(2, 1), c.locateGlobalPage(5L))
            assertEquals(PageLocation(2, 2), c.locateGlobalPage(6L))
            assertEquals(PageLocation(2, 4), c.locateGlobalPage(8L))
            assertNull("page 9 is beyond the exact prefix", c.locateGlobalPage(9L))
            assertEquals(4L, c.globalPageOf(2, 0L))
            assertEquals(8L, c.globalPageOf(2, 4L))
            assertNull("a zero-page chapter has no global page", c.globalPageOf(1, 0L))
            assertNull("the chapter after the prefix is not yet locatable", c.globalPageOf(3, 0L))

            source.cache(0)
            source.cache(1)
            assertEquals(ExactJumpSourceLocation(2, "ch-2", 1L, 100, 200, 5L), c.sourceLocationOf(5L))
            assertEquals(ExactJumpSourceLocation(2, "ch-2", 2L, 200, 300, 6L), c.sourceLocationOf(6L))
            assertEquals(ExactJumpSourceLocation(2, "ch-2", 4L, 400, 550, 8L), c.sourceLocationOf(8L))
            assertEquals(ExactJumpSourceLocation(0, "ch-0", 0L, 0, 100, 1L), c.sourceLocationOf(1L))
            assertEquals(ExactJumpSourceLocation(0, "ch-0", 2L, 200, 350, 3L), c.sourceLocationOf(3L))
            assertNull("page 9 is beyond the exact prefix", c.sourceLocationOf(9L))
            assertNull(c.sourceLocationOf(0L))
            assertEquals(4L, c.globalPageAtSource(2, 0))
            assertEquals(4L, c.globalPageAtSource(2, 99))
            assertEquals(5L, c.globalPageAtSource(2, 100))
            assertEquals(5L, c.globalPageAtSource(2, 199))
            assertEquals(6L, c.globalPageAtSource(2, 200))
            assertEquals(8L, c.globalPageAtSource(2, 549))
            assertNull("chapter end belongs to no page", c.globalPageAtSource(2, 550))
            assertNull(c.globalPageAtSource(2, -1))
            assertEquals(3L, c.globalPageAtSource(0, 349))
            assertNull(c.globalPageAtSource(0, 350))
            assertNull("a zero-page chapter maps no source offset", c.globalPageAtSource(1, 0))
            assertEquals("the reread committed page 4 of ch-2", 4L, c.currentGlobalPage)
            assertEquals(0L, c.currentChapterPage)
            assertEquals(4, c.historyCount)
            val tickAfterCommit = c.onSchedulerTick()
            assertTrue(tickAfterCommit.executed.isEmpty())
            assertEquals("ticks after a commit add no history", 4, c.historyCount)
        }

        // ---- 3) Prefix batches + new request needing the same missing chapter: merge, latest request wins. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 1, io = 1)
            val out12 = c.jumpToGlobalPage(12L)
            assertPending(out12)
            assertEquals(1L, c.pendingRequest!!.requestId)
            assertEquals(2, c.pendingRequest!!.countingChapterIndex)
            val jobCh2 = c.pendingJob()!!
            assertEquals("ch-2", jobCh2.key.chapterId)

            // ch-2 finishes after 3 batches; page 12 still needs ch-3 (prefix 8 < 12), so a second job starts.
            repeat(3) { c.onSchedulerTick() }
            val afterCh2 = c.pendingRequest!!
            assertEquals(1L, afterCh2.requestId)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, afterCh2.phase)
            assertEquals(3, afterCh2.countingChapterIndex)
            val jobCh3 = c.pendingJob()!!
            assertNotEquals(jobCh2.id, jobCh3.id)
            assertEquals("ch-3", jobCh3.key.chapterId)
            assertEquals(listOf("ch-2", "ch-3"), source.countWorkRequests)
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)

            // One batch of ch-3 arrives: still waiting, no history, no replay.
            assertEquals(1, c.onSchedulerTick().executed.size)
            assertEquals(1, c.pendingJob()!!.executedBatches)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(0, c.historyCount)
            assertEquals(0, source.replayRequests.size)

            // Latest request also needs the same missing chapter: it merges into the running job (no new work).
            val out13 = c.jumpToGlobalPage(13L)
            assertPending(out13)
            val latest = c.pendingRequest!!
            assertEquals(2L, latest.requestId)
            assertEquals(13L, latest.targetGlobalPage)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, latest.phase)
            assertEquals(jobCh3.id, latest.countingJobId)
            assertEquals("same-key demand must merge instead of creating duplicate work",
                listOf("ch-2", "ch-3"), source.countWorkRequests)
            val merged = c.pendingJob()!!
            assertEquals(jobCh3.id, merged.id)
            assertEquals(PageDemandKind.TARGET_PREFIX, merged.kind)
            assertEquals("merge must preserve the batch already executed", 1, merged.executedBatches)
            assertEquals(1, merged.waiterCount)
            val jobsAfterMerge = c.schedulerJobs()
            assertEquals(2, jobsAfterMerge.size)
            assertEquals(1, jobsAfterMerge.count { it.state == PageJobState.COMPLETED })
            assertEquals(1, jobsAfterMerge.count {
                it.id == jobCh3.id && it.state == PageJobState.RUNNING && it.executedBatches == 1
            })

            // Finish ch-3: prefix 15 covers both 12 and 13, but only the latest request may resolve/commit.
            c.onSchedulerTick()
            c.onSchedulerTick()
            val waitingPage = c.pendingRequest!!
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, waitingPage.phase)
            assertEquals("only the latest request (13) resolves its target", 2L, waitingPage.requestId)
            assertEquals(13L, waitingPage.targetGlobalPage)
            assertEquals(3, waitingPage.chapterIndex)
            assertEquals(4L, waitingPage.pageInChapter)
            assertEquals("only the latest token reaches replay", listOf(2L), source.replayRequests.map { it.token })
            assertEquals(0, c.historyCount)
            assertEquals("page 12 of the superseded request must never be committed", initialPage, c.currentPage)

            source.completeReplay(2L)
            assertEquals(13L, c.currentGlobalPage)
            assertEquals(3, c.currentPage.chapterIndex)
            assertEquals(4L, c.currentChapterPage)
            assertEquals(400, c.currentPage.pageStart)
            assertEquals(500, c.currentPage.pageEnd)
            assertEquals(1, c.historyCount)
            assertEquals("the old request (12) must not add a history entry", listOf(13L), c.history.map { it.targetGlobalPage })
            assertEquals(2L, c.history.single().requestId)
            assertEquals("superseded/merged jobs are absorbed once", 1, c.historyCount)
            assertFalse(c.onJobCompleted(jobCh2.id))
            assertFalse(c.onJobCompleted(jobCh3.id))
            assertEquals(1, c.historyCount)
            assertEquals(13L, c.currentGlobalPage)
            assertEquals("no chapters after the needed prefix were scheduled", listOf("ch-2", "ch-3"), source.countWorkRequests)
        }

        // ---- 4) Cancel keeps the page/anchor; late job/replay callbacks are ignored. ----
        run {
            // 3b) H04 pause/background policy on the jump's TARGET_PREFIX job: no progress while paused,
            // resume continues the same job, the jump still commits once after its replay.
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 1, io = 1)
            assertPending(c.jumpToGlobalPage(20L))
            assertEquals(1, c.onSchedulerTick().executed.size) // batch 0
            assertTrue("the pending jump's prefix job can be paused", c.pausePrefixCounting())
            val pausedTick = c.onSchedulerTick()
            assertTrue("a user-paused prefix job executes nothing", pausedTick.executed.isEmpty())
            assertEquals(1, pausedTick.skippedPaused)
            assertEquals(PageJobState.PAUSED, c.pendingJob()!!.state)
            assertEquals("pause preserves the batch already executed", 1, c.pendingJob()!!.executedBatches)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)

            assertTrue("resume continues the paused prefix job", c.resumePrefixCounting())
            c.setBackground(true)
            assertTrue("background also stops prefix counting", c.onSchedulerTick().executed.isEmpty())
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(0, c.historyCount)
            c.setBackground(false)
            assertEquals("returning to foreground resumes a background-only pause",
                PageJobState.RUNNING, c.pendingJob()!!.state)

            // Remaining batches resume on the same job; only then is the next needed chapter scheduled.
            assertEquals(1, c.onSchedulerTick().executed.size) // batch 1
            assertEquals(1, c.onSchedulerTick().executed.size) // batch 2 -> ch-2 counted -> ch-3 job
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(3, c.pendingRequest!!.countingChapterIndex)
            assertEquals(listOf("ch-2", "ch-3"), source.countWorkRequests)
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)
            var ticks = 0
            while (c.pendingRequest?.phase == ExactJumpPhase.WAITING_FOR_PREFIX && ticks < 30) {
                c.onSchedulerTick()
                ticks++
                assertEquals("prefix batches never write history", 0, c.historyCount)
                assertEquals("prefix batches never move the page", initialPage, c.currentPage)
            }
            val replay = c.pendingRequest!!
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, replay.phase)
            assertEquals(1L, replay.requestId)
            assertEquals("target 20 lands on the real ch-5 page 2", 5, replay.chapterIndex)
            assertEquals(2L, replay.pageInChapter)
            assertEquals("after ch-2, ch-3, ch-4 and ch-5: three batches each", 9, ticks)
            assertEquals(listOf("ch-2", "ch-3", "ch-4", "ch-5"), source.countWorkRequests)
            assertEquals(listOf(1L), source.replayRequests.map { it.token })
            assertEquals(0, c.historyCount)
            source.completeReplay(replay.replayToken!!)
            assertEquals(20L, c.currentGlobalPage)
            assertEquals(5, c.currentPage.chapterIndex)
            assertEquals(2L, c.currentChapterPage)
            assertEquals(200, c.currentPage.pageStart)
            assertEquals(300, c.currentPage.pageEnd)
            assertEquals("resume + replay commits exactly one history entry", 1, c.historyCount)
            assertEquals(20L, c.history.single().targetGlobalPage)
            assertTrue("no pending job after the commit", c.schedulerJobs().all {
                it.state == PageJobState.COMPLETED || it.state == PageJobState.CANCELLED
            })
        }

        // ---- 4) Cancel keeps the page/anchor; late job/replay callbacks are ignored. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 10, io = 10)
            val before = c.currentPage
            val anchorBefore = c.currentAnchorUtf16
            assertTrue(c.jumpToGlobalPage(20L) is ExactJumpOutcome.Pending)
            val job = c.pendingJob()!!
            assertEquals(PageJobState.QUEUED, c.schedulerJobs().single().state)
            assertTrue(c.cancel())
            assertNull(c.pendingRequest)
            assertEquals("cancel keeps the current page", before, c.currentPage)
            assertEquals("cancel keeps the visible anchor", anchorBefore, c.currentAnchorUtf16)
            assertEquals("cancel must not write history", 0, c.historyCount)
            assertEquals("cancel must cancel the prefix job", PageJobState.CANCELLED, c.schedulerJobs().single().state)
            assertTrue(source.replayRequests.isEmpty())
            assertFalse("nothing pending -> cancel reports false", c.cancel())
            assertFalse("late completion of a cancelled prefix job is ignored", c.onJobCompleted(job.id))
            assertTrue("cancelled job never executes again", c.onSchedulerTick().executed.isEmpty())
            assertEquals(before, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals("late cancelled job counted as stale", 1L, c.staleJobCompletionsIgnored)
            assertEquals(0, source.replayRequests.size)
        }
        run {
            // Cancel while waiting for a chapter-page replay.
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, 5L, null, null, null), source, cpu = 10, io = 10)
            val out = c.jumpToGlobalPage(4L)
            assertPending(out)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals("known prefix + missing page starts goes straight to replay", 0, source.countWorkRequests.size)
            val token = c.pendingRequest!!.replayToken!!
            assertTrue(c.cancel())
            assertTrue("replay cancellation is propagated", source.cancelledReplays.contains(token))
            assertNull(c.pendingRequest)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            // Late replay result after cancel is ignored.
            source.completeReplay(token)
            assertEquals("late replay after cancel must not move the page", initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals(1L, c.staleReplayResultsIgnored)
            assertFalse(c.cancel())
        }
        run {
            // A new request that no longer needs the running prefix chapter cancels it; its late completion is stale.
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 10, io = 10)
            assertTrue(c.jumpToGlobalPage(12L) is ExactJumpOutcome.Pending)
            c.onSchedulerTick() // counts ch-2, starts ch-3
            val ch3Job = c.pendingJob()!!
            assertEquals("ch-3", ch3Job.key.chapterId)
            val out5 = c.jumpToGlobalPage(5L)
            assertPending(out5)
            assertEquals("new target 5 is already inside the exact prefix [0,3,3,8]", ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals(2L, c.pendingRequest!!.requestId)
            assertEquals(5L, c.pendingRequest!!.targetGlobalPage)
            assertEquals(2, c.pendingRequest!!.chapterIndex)
            assertEquals(1L, c.pendingRequest!!.pageInChapter)
            assertEquals("the no-longer-needed ch-3 prefix job is cancelled",
                PageJobState.CANCELLED, c.schedulerJobs().first { it.id == ch3Job.id }.state)
            assertFalse("late completion of the superseded prefix job is ignored", c.onJobCompleted(ch3Job.id))
            assertEquals("ch3 counting must not move the page or write history", 0, c.historyCount)
            assertTrue(c.onSchedulerTick().executed.isEmpty())
            source.completeReplay(2L)
            assertEquals(5L, c.currentGlobalPage)
            assertEquals(1L, c.currentChapterPage)
            assertEquals(100, c.currentPage.pageStart)
            assertEquals(1, c.historyCount)
            assertEquals("the superseded target 12 never commits", listOf(5L), c.history.map { it.targetGlobalPage })
            assertEquals("never schedules chapters past the ones the old target needed",
                listOf("ch-2", "ch-3"), source.countWorkRequests)
        }

        // ---- 5) Book/layout/structure key changes expire pending jobs and replay tokens. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 1, io = 1)
            assertTrue(c.jumpToGlobalPage(20L) is ExactJumpOutcome.Pending)
            val oldJob = c.pendingJob()!!
            assertEquals(1, c.onSchedulerTick().executed.size)
            val newKey = key.copy(layoutKey = "layout-2")
            c.switchKey(newKey, counts = listOf(3L, 0L, null, null, null, null))
            assertEquals(newKey, c.key)
            assertNull("layout change expires the pending request", c.pendingRequest)
            assertEquals("old layout job is cancelled", PageJobState.CANCELLED, c.schedulerJobs().first { it.id == oldJob.id }.state)
            assertEquals("key change keeps the visible old page", initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertFalse("late completion of the old-layout job is stale", c.onJobCompleted(oldJob.id))
            assertTrue(c.onSchedulerTick().executed.isEmpty())
            assertEquals(0, c.historyCount)

            // The new layout works under its own key.
            val out4 = c.jumpToGlobalPage(4L)
            assertPending(out4)
            assertEquals(2L, c.pendingRequest!!.requestId)
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(2, c.pendingRequest!!.countingChapterIndex)
            val newJob = c.pendingJob()!!
            assertEquals(PageCountKey("book-1", "rev-1", "st-1", "layout-2", "ch-2"), newJob.key)
            repeat(3) { c.onSchedulerTick() }
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals(2L, c.pendingRequest!!.replayToken)
            source.completeReplay(2L)
            assertEquals(4L, c.currentGlobalPage)
            assertEquals(1, c.historyCount)
            assertEquals(listOf(4L), c.history.map { it.targetGlobalPage })
            assertEquals("the old-layout job's late result never wrote history", 1, c.historyCount)
        }
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, 5L, 0L, 0L, 0L), source, cpu = 10, io = 10)
            assertTrue(c.jumpToGlobalPage(8L) is ExactJumpOutcome.Pending)
            val token1 = c.pendingRequest!!.replayToken!!
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            // Structure revision change: old replay token is cancelled and ignored.
            c.switchKey(key.copy(structureRevision = "st-2"), counts = listOf(3L, 0L, 5L, 0L, 0L, 0L))
            assertNull(c.pendingRequest)
            assertTrue(source.cancelledReplays.contains(token1))
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            source.completeReplay(token1)
            assertEquals("replay from the old structure must not move the page", initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals(1L, c.staleReplayResultsIgnored)

            // A new request started under the new structure gets a new token; the old token is still ignored.
            assertTrue(c.jumpToGlobalPage(4L) is ExactJumpOutcome.Pending)
            val token2 = c.pendingRequest!!.replayToken!!
            assertNotEquals(token1, token2)
            source.completeReplay(token1)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals(token2, c.pendingRequest!!.replayToken)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertEquals(2L, c.staleReplayResultsIgnored)
            source.completeReplay(token2)
            assertEquals(4L, c.currentGlobalPage)
            assertEquals(1, c.historyCount)

            // Book change with an explicitly anchored page: old replay token is stale, anchor is not history.
            assertTrue(c.jumpToGlobalPage(8L) is ExactJumpOutcome.Pending)
            val token3 = c.pendingRequest!!.replayToken!!
            val newBookKey = ExactJumpKey("book-2", "rev-2", "st-3", "layout-1")
            val anchored = page(0, 0L, 3L, 1L, 8L)
            c.switchKey(newBookKey, chapterIds = chapters, counts = listOf(3L, 0L, 5L, 0L, 0L, 0L), anchorPage = anchored)
            assertEquals(newBookKey, c.key)
            assertNull("book switch expires the pending request", c.pendingRequest)
            assertTrue(source.cancelledReplays.contains(token3))
            assertEquals("the explicitly anchored page replaces the old frame without history", anchored, c.currentPage)
            assertEquals(1, c.historyCount)
            source.completeReplay(token3)
            assertEquals(anchored, c.currentPage)
            assertEquals("stale result from the previous book must not write history", 1, c.historyCount)
            assertEquals(3L, c.staleReplayResultsIgnored)

            // A drag in flight is cancelled by a key change and never commits.
            c.dragStart(0.5)
            assertTrue(c.dragging)
            c.switchKey(key.copy(bookId = "book-3", textRevision = "rev-3"),
                chapterIds = chapters, counts = listOf(3L, 0L, 5L, 0L, 0L, 0L), anchorPage = anchored)
            assertFalse("key change cancels an in-flight drag", c.dragging)
            assertEquals(1, c.historyCount)
            assertEquals(anchored, c.currentPage)
        }

        // ---- 6) Drag: lock semantics at dragStart, no history before release, exactly one commit. ----
        run {
            // 6a) exact total known at dragStart: total/ratio target is locked across updates.
            val source = ControlledPageSource()
            val c = newController(realCounts.map { it.toLong() }, source, cpu = 10, io = 10)
            assertEquals(21L, c.totalPages)
            val start = c.dragStart(0.5)
            assertEquals(1L, start.dragId)
            assertEquals(21L, start.lockedTotalPages)
            assertEquals("1 + floor(0.5 * (21 - 1) + 0.5)", 11L, start.targetGlobalPage)
            assertTrue(start.hasExactTarget)
            assertTrue(c.dragging)
            assertNull("a drag must not leave a pending jump", c.pendingRequest)
            assertEquals("dragging must not move the page", initialPage, c.currentPage)
            assertEquals("dragging must not write history", 0, c.historyCount)

            assertEquals(6L, c.dragUpdate(0.25).targetGlobalPage)   // 1 + floor(5.0 + 0.5)
            assertEquals(16L, c.dragUpdate(0.75).targetGlobalPage)  // 1 + floor(15.0 + 0.5)
            assertEquals(11L, c.dragUpdate(0.5).targetGlobalPage)
            assertTrue("drag updates never commit", c.historyCount == 0)
            assertEquals(initialPage, c.currentPage)
            assertEquals("drag updates never schedule a jump", 0, c.historyCount)
            assertNull(c.pendingRequest)
            assertTrue(source.replayRequests.isEmpty())
            // Background scheduler ticks during the drag change nothing.
            assertTrue(c.onSchedulerTick().executed.isEmpty())
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)
            assertEquals(11L, c.dragUpdate(0.5).targetGlobalPage)

            // Only release resolves the target: ch-3 page 2, not yet cached -> one replay, then one commit.
            val release = c.dragRelease()
            assertFalse(c.dragging)
            val request = assertPending(release, initialPage)
            assertEquals(ExactJumpTrigger.DRAG_RELEASE, request.trigger)
            assertEquals(11L, request.targetGlobalPage)
            assertEquals(1L, request.requestId)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, request.phase)
            assertEquals(3, request.chapterIndex)
            assertEquals(2L, request.pageInChapter)
            assertEquals("five drag updates + release produce one replay at most", 1, source.replayRequests.size)
            assertEquals("release before the page is replayed writes no history", 0, c.historyCount)
            assertEquals(initialPage, c.currentPage)

            source.completeReplay(1L)
            assertEquals(11L, c.currentGlobalPage)
            assertEquals(3, c.currentPage.chapterIndex)
            assertEquals(2L, c.currentChapterPage)
            assertEquals(200, c.currentPage.pageStart)
            assertEquals(300, c.currentPage.pageEnd)
            assertEquals(21L, c.currentPage.totalPages)
            assertEquals("release commits exactly one history entry", 1, c.historyCount)
            val entry = c.history.single()
            assertEquals(ExactJumpTrigger.DRAG_RELEASE, entry.trigger)
            assertEquals(11L, entry.targetGlobalPage)
            assertEquals(1L, entry.requestId)
            assertEquals(1, entry.sequence)
            assertTrue(c.scheduleRemainingAfterSeal().isEmpty())
            val after = c.onSchedulerTick()
            assertTrue(after.executed.isEmpty())
            assertEquals("later progress callbacks add no history", 1, c.historyCount)
            assertEquals(11L, c.currentGlobalPage)
        }
        run {
            // 6b) total unknown at dragStart: background counting makes the total ready mid-drag.
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 1, io = 1)
            assertNull(c.totalPages)
            val before = c.currentPage
            val anchorBefore = c.currentAnchorUtf16
            val start = c.dragStart(0.5)
            assertEquals(1L, start.dragId)
            assertNull("total was unknown when the drag began", start.lockedTotalPages)
            assertNull("no global target can be previewed without a known total", start.targetGlobalPage)
            assertFalse(start.hasExactTarget)
            assertEquals(start, c.dragUpdate(0.5))
            assertNull(c.pendingRequest)
            assertEquals(0, c.historyCount)

            // Import seal schedules the remaining chapters as H04 background work while the finger is still down.
            val scheduled = c.scheduleRemainingAfterSeal()
            assertEquals(4, scheduled.size)
            assertTrue(scheduled.all { it is PageRequestResult.Created })
            assertEquals(listOf("ch-2", "ch-3", "ch-4", "ch-5"), source.countWorkRequests)
            assertTrue(c.schedulerJobs().all { it.kind == PageDemandKind.REMAINING_CHAPTERS })

            var ticks = 0
            while (c.totalPages == null && ticks < 100) {
                c.onSchedulerTick()
                ticks++
                // Every intermediate batch: no history, page unchanged, drag target still locked to "no target".
                assertTrue("drag must survive background counting", c.dragging)
                assertEquals(before, c.currentPage)
                assertEquals(anchorBefore, c.currentAnchorUtf16)
                assertEquals("background counting must never commit the drag", 0, c.historyCount)
                assertNull(c.pendingRequest)
                val preview = c.dragUpdate(0.5)
                assertEquals("same drag session throughout", start.dragId, preview.dragId)
                assertNull("total becoming ready must not move the in-flight target", preview.targetGlobalPage)
                assertNull(preview.lockedTotalPages)
            }
            assertEquals("4 chapters x 3 batches = 12 scheduler ticks", 12, ticks)
            assertEquals(21L, c.totalPages)
            assertEquals("background counting alone writes no history", 0, c.historyCount)
            assertEquals("background counting must not move the page", before, c.currentPage)
            assertEquals(before, c.currentPage)
            // Even after the total is exact, the same in-flight drag keeps its locked "no target" preview.
            assertNull("preview stays locked after the total arrives", c.dragUpdate(0.5).targetGlobalPage)
            assertNull(c.dragUpdate(0.75).targetGlobalPage)
            assertTrue(c.historyCount == 0)
            assertEquals(before, c.currentPage)
            assertNull(c.pendingRequest)

            // Release resolves the target from the total now known: 1 + floor(0.5 * 20 + 0.5) = 11.
            val release = c.dragRelease(0.5)
            assertFalse(c.dragging)
            val request = assertPending(release, before)
            assertEquals(ExactJumpTrigger.DRAG_RELEASE, request.trigger)
            assertEquals(11L, request.targetGlobalPage)
            assertEquals(1L, request.requestId)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, request.phase)
            assertEquals(3, request.chapterIndex)
            assertEquals(2L, request.pageInChapter)
            assertEquals("still no history until the page is actually committed", 0, c.historyCount)
            assertEquals(before, c.currentPage)

            source.completeReplay(1L)
            assertEquals(11L, c.currentGlobalPage)
            assertEquals(3, c.currentPage.chapterIndex)
            assertEquals(2L, c.currentChapterPage)
            assertEquals(200, c.currentPage.pageStart)
            assertEquals(300, c.currentPage.pageEnd)
            assertEquals(7L, c.currentPage.chapterPageCount)
            assertEquals(21L, c.currentPage.totalPages)
            assertEquals("release commits exactly one history entry", 1, c.historyCount)
            assertEquals(ExactJumpHistoryEntry(
                sequence = 1,
                requestId = 1L,
                trigger = ExactJumpTrigger.DRAG_RELEASE,
                targetGlobalPage = 11L,
                chapterIndex = 3,
                chapterId = "ch-3",
                pageInChapter = 2L,
                pageStart = 200,
                anchorUtf16 = 200,
                logicalTick = 12L,
            ), c.history.single())
            // Further ticks / seal checks cannot add a second history entry.
            assertTrue(c.scheduleRemainingAfterSeal().isEmpty())
            assertTrue(c.onSchedulerTick().executed.isEmpty())
            assertEquals(1, c.historyCount)
            assertEquals(11L, c.currentGlobalPage)
        }
        run {
            // 6c) a drag started while a jump waits for its prefix supersedes that jump; release without any
            // known total is rejected, never estimated.
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 10, io = 10)
            assertTrue(c.jumpToGlobalPage(20L) is ExactJumpOutcome.Pending)
            val job = c.pendingJob()!!
            val preview = c.dragStart(0.5)
            assertNull("dragStart supersedes the waiting jump", c.pendingRequest)
            assertEquals(PageJobState.CANCELLED, c.schedulerJobs().first { it.id == job.id }.state)
            assertNull(preview.targetGlobalPage)
            assertEquals(0, c.historyCount)
            val release = c.dragRelease()
            assertTrue("release without a known total must be rejected: $release", release is ExactJumpOutcome.Rejected)
            assertEquals(ExactJumpRejectReason.TOTAL_UNKNOWN, (release as ExactJumpOutcome.Rejected).reason)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertFalse(c.dragging)
            assertNull(c.pendingRequest)
            val noDrag = c.dragRelease()
            assertTrue("release without an active drag is rejected: $noDrag", noDrag is ExactJumpOutcome.Rejected)
            assertEquals(ExactJumpRejectReason.NO_ACTIVE_DRAG, (noDrag as ExactJumpOutcome.Rejected).reason)
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)
        }
    }

    @Test
    fun exactJumpBoundaryMatrix() {
        // ---- 1) Exact total known: last page commits, anything beyond is rejected (never clamped). ----
        run {
            // Prefix [0,3,3,8,10,10,10]; zero-page ch-1, ch-4, ch-5; total 10.
            val source = ControlledPageSource(pageCounts = listOf(3, 0, 5, 2, 0, 0))
            val c = newController(listOf(3L, 0L, 5L, 2L, 0L, 0L), source, cpu = 10, io = 10)
            assertEquals(10L, c.totalPages)
            assertTrue(c.isTotalExact)
            assertEquals(PageLocation(0, 2), c.locateGlobalPage(3L))
            assertEquals("binary reverse lookup skips zero-page ch-1", PageLocation(2, 0), c.locateGlobalPage(4L))
            assertEquals(PageLocation(2, 4), c.locateGlobalPage(8L))
            assertEquals(PageLocation(3, 1), c.locateGlobalPage(10L))
            assertNull(c.locateGlobalPage(11L))
            assertNull(c.globalPageOf(1, 0L))
            assertEquals(4L, c.globalPageOf(2, 0L))
            assertEquals(10L, c.globalPageOf(3, 1L))

            val over = c.jumpToGlobalPage(11L)
            assertTrue("beyond total must be rejected, not clamped: $over", over is ExactJumpOutcome.Rejected)
            val overRejected = over as ExactJumpOutcome.Rejected
            assertEquals(ExactJumpRejectReason.OUT_OF_RANGE, overRejected.reason)
            assertEquals("out-of-range target11", 11L, overRejected.targetGlobalPage)
            assertEquals("rejection keeps the current page", initialPage, c.currentPage)
            assertEquals("rejection writes no history", 0, c.historyCount)
            assertNull(c.pendingRequest)
            assertEquals("out-of-range never schedules counting", emptyList<String>(), source.countWorkRequests)
            assertTrue(source.replayRequests.isEmpty())

            val huge = c.jumpToGlobalPage(Long.MAX_VALUE)
            assertTrue("a huge target is out of range without overflowing comparisons: $huge", huge is ExactJumpOutcome.Rejected)
            assertEquals(ExactJumpRejectReason.OUT_OF_RANGE, (huge as ExactJumpOutcome.Rejected).reason)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertNull(c.pendingRequest)

            // g < 1 is invalid: explicit feedback, page/history untouched, no pending request left behind.
            for (invalid in listOf(0L, -1L, Long.MIN_VALUE)) {
                val out = c.jumpToGlobalPage(invalid)
                assertTrue("g=$invalid must be rejected: $out", out is ExactJumpOutcome.Rejected)
                val rejected = out as ExactJumpOutcome.Rejected
                assertEquals("g=$invalid reason", ExactJumpRejectReason.INVALID_TARGET, rejected.reason)
                assertEquals(invalid, rejected.targetGlobalPage)
                assertEquals(initialPage, c.currentPage)
                assertEquals(0, c.historyCount)
                assertNull(c.pendingRequest)
                assertTrue(source.replayRequests.isEmpty())
            }
            assertFalse("a rejected jump leaves nothing to cancel", c.cancel())

            // Exactly the last page (g == total) is valid: ch-3 page 1 is located and committed once.
            source.cache(3)
            val last = c.jumpToGlobalPage(10L)
            assertTrue("the exact last page is a valid jump: $last", last is ExactJumpOutcome.Committed)
            val lastCommit = last as ExactJumpOutcome.Committed
            val committedPage = lastCommit.page
            assertEquals(3, committedPage.chapterIndex)
            assertEquals("ch-3", committedPage.chapterId)
            assertEquals(1L, committedPage.pageInChapter)
            assertEquals(100, committedPage.pageStart)
            assertEquals(250, committedPage.pageEnd)
            assertEquals(2L, committedPage.chapterPageCount)
            assertEquals(10L, committedPage.globalPage)
            assertEquals(10L, committedPage.totalPages)
            assertEquals(10L, c.currentGlobalPage)
            assertEquals(1, c.historyCount)
            assertEquals(10L, c.history.single().targetGlobalPage)
            assertEquals("request id counts the six rejected/invalid attempts before it", 6L, lastCommit.requestId)
            assertEquals("known last page with cached starts needs no replay", 0, source.replayRequests.size)

            // Re-jumping to the last page is a normal successful jump with its own single entry.
            val again = c.jumpToGlobalPage(10L)
            assertTrue(again is ExactJumpOutcome.Committed)
            assertEquals(2, c.historyCount)
            val againCommit = again as ExactJumpOutcome.Committed
            assertEquals(7L, againCommit.requestId)
            assertEquals(10L, c.currentGlobalPage)

            // A rejected target after a successful jump keeps that page and adds no history.
            val overAgain = c.jumpToGlobalPage(12L)
            assertTrue(overAgain is ExactJumpOutcome.Rejected)
            assertEquals(committedPage, c.currentPage)
            assertEquals(2, c.historyCount)
        }

        // ---- 2) Unknown total: the jump counts only the prefix it needs; the real last page commits. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 10, io = 10)
            assertNull(c.totalPages)
            assertFalse(c.isTotalExact)
            source.cache(5)
            val out = c.jumpToGlobalPage(21L)
            assertPending(out)
            assertEquals(2, c.pendingRequest!!.countingChapterIndex)
            assertEquals(1L, c.pendingRequest!!.requestId)

            c.onSchedulerTick() // counts ch-2 -> prefix 8 < 21 -> ch-3
            assertEquals(ExactJumpPhase.WAITING_FOR_PREFIX, c.pendingRequest!!.phase)
            assertEquals(3, c.pendingRequest!!.countingChapterIndex)
            assertNull("total stays unknown while later chapters are uncounted", c.totalPages)
            assertEquals(0, c.historyCount)
            c.onSchedulerTick() // counts ch-3 -> prefix 15 < 21 -> ch-4
            assertEquals(4, c.pendingRequest!!.countingChapterIndex)
            assertNull(c.totalPages)
            assertEquals(0, c.historyCount)
            c.onSchedulerTick() // counts ch-4 -> prefix 17 < 21 -> ch-5
            assertEquals(5, c.pendingRequest!!.countingChapterIndex)
            assertNull(c.totalPages)
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)

            c.onSchedulerTick() // counts ch-5 -> prefix reaches the real total 21 -> last page ch-5 page 3
            assertEquals(listOf("ch-2", "ch-3", "ch-4", "ch-5"), source.countWorkRequests)
            assertEquals("the real total only becomes exact after the last needed chapter", 21L, c.totalPages)
            assertNull(c.pendingRequest)
            assertEquals(21L, c.currentGlobalPage)
            assertEquals(5, c.currentPage.chapterIndex)
            assertEquals(3L, c.currentChapterPage)
            assertEquals(300, c.currentPage.pageStart)
            assertEquals(450, c.currentPage.pageEnd)
            assertEquals(4L, c.currentPage.chapterPageCount)
            assertEquals(21L, c.currentPage.totalPages)
            assertEquals("the exact last page is one commit, one history entry", 1, c.historyCount)
            assertEquals(21L, c.history.single().targetGlobalPage)
            assertEquals(ExactJumpTrigger.DIRECT, c.history.single().trigger)
            assertEquals("cached page starts need no replay", 0, source.replayRequests.size)
        }

        // ---- 3) Beyond the real total discovered only after counting: rejected, page/history kept. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, null, null, null, null), source, cpu = 10, io = 10)
            assertPending(c.jumpToGlobalPage(22L))
            assertEquals(2, c.pendingRequest!!.countingChapterIndex)
            repeat(4) { c.onSchedulerTick() }
            assertEquals(21L, c.totalPages)
            val outcome = c.lastOutcome
            assertTrue("target 22 beyond real total 21 must be rejected after counting: $outcome",
                outcome is ExactJumpOutcome.Rejected)
            val rejected = outcome as ExactJumpOutcome.Rejected
            assertEquals(ExactJumpRejectReason.OUT_OF_RANGE, rejected.reason)
            assertEquals(22L, rejected.targetGlobalPage)
            assertNull("a rejected pending jump is cleared", c.pendingRequest)
            assertEquals("rejection keeps the current page", initialPage, c.currentPage)
            assertEquals("rejection after counting writes no history", 0, c.historyCount)
            assertEquals(listOf("ch-2", "ch-3", "ch-4", "ch-5"), source.countWorkRequests)
            assertTrue("no replay is requested for a rejected target", source.replayRequests.isEmpty())
            assertTrue(c.onSchedulerTick().executed.isEmpty())
            assertEquals(0, c.historyCount)
            assertEquals(initialPage, c.currentPage)
        }

        // ---- 4) Prefix hole: earlier known chapter counts beyond the hole are not trusted globally. ----
        run {
            val source = ControlledPageSource()
            // ch-0 known 3, ch-1 unknown (real zero), ch-2 known 5 but behind the hole, ch-3.. unknown.
            val c = newController(listOf(3L, null, 5L, null, null, null), source, cpu = 10, io = 10)
            assertNull(c.totalPages)
            assertEquals(3L, c.knownChapterCount(0))
            assertNull(c.knownChapterCount(1))
            assertEquals(5L, c.knownChapterCount(2))
            assertNull("chapters behind a hole have no exact global prefix", c.globalPageOf(2, 0L))
            assertNull(c.globalPageOf(2, 4L))
            assertEquals(PageLocation(0, 2), c.locateGlobalPage(3L))
            assertNull("a global page inside the hole is never guessed", c.locateGlobalPage(4L))
            assertNull(c.locateGlobalPage(5L))
            assertNull(c.locateGlobalPage(8L))

            // Filling the hole needs exactly ch-1; ch-2's cached count then becomes globally usable.
            val out = c.jumpToGlobalPage(4L)
            assertPending(out)
            assertEquals("only the hole chapter is scheduled", 1, c.pendingRequest!!.countingChapterIndex)
            assertEquals(listOf("ch-1"), source.countWorkRequests)
            assertEquals(1, c.schedulerJobs().size)
            source.cache(1)
            source.cache(2)
            c.onSchedulerTick()
            assertNull(c.pendingRequest)
            assertEquals("hole filled with zero pages: page 4 is ch-2 page 0, skipping ch-1", 4L, c.currentGlobalPage)
            assertEquals(2, c.currentPage.chapterIndex)
            assertEquals(0L, c.currentChapterPage)
            assertEquals(0, c.currentPage.pageStart)
            assertEquals(100, c.currentPage.pageEnd)
            assertEquals("total stays unknown because ch-3..ch-5 are still uncounted", null, c.totalPages)
            assertEquals(1, c.historyCount)
            assertEquals(listOf(4L), c.history.map { it.targetGlobalPage })
            assertEquals("only the hole chapter was counted, never the rest of the book", listOf("ch-1"), source.countWorkRequests)
            assertTrue(source.replayRequests.isEmpty())

            // Pages that the filled prefix now covers: g=8 is the last page of ch-2.
            val out8 = c.jumpToGlobalPage(8L)
            assertTrue(out8 is ExactJumpOutcome.Committed)
            assertEquals(8L, c.currentGlobalPage)
            assertEquals(2, c.currentPage.chapterIndex)
            assertEquals(4L, c.currentChapterPage)
            assertEquals(400, c.currentPage.pageStart)
            assertEquals(550, c.currentPage.pageEnd)
            assertEquals(2, c.historyCount)
            assertNull("g=9 still needs ch-3 and is not yet locatable", c.locateGlobalPage(9L))
            assertNull(c.totalPages)
            assertTrue("both hole-filled jumps hit cached page starts, no replay needed", source.replayRequests.isEmpty())
        }

        // ---- 5) Long overflow: no fabricated total, binary lookup/round trip stay overflow-safe. ----
        run {
            val source = ControlledPageSource()
            // prefix[0]=0, prefix[1]=2, prefix[2] overflows Long -> total is not exact.
            val c = newController(listOf(2L, Long.MAX_VALUE, 3L, 0L, 0L, 0L), source, cpu = 10, io = 10)
            assertNull("a Long prefix overflow keeps the exact total unknown", c.totalPages)
            assertFalse(c.isTotalExact)
            assertEquals(PageLocation(0, 1), c.locateGlobalPage(2L))
            assertEquals(PageLocation(1, 0), c.locateGlobalPage(3L))
            val maxLocation = c.locateGlobalPage(Long.MAX_VALUE)
            assertEquals("the last representable page lies in the overflowing chapter",
                PageLocation(1, Long.MAX_VALUE - 3L), maxLocation)
            assertEquals(Long.MAX_VALUE, c.globalPageOf(1, Long.MAX_VALUE - 3L))
            assertNull("pages whose Long global page would overflow are withheld", c.globalPageOf(1, Long.MAX_VALUE - 2L))
            assertNull("chapters after the overflow have no exact global prefix", c.globalPageOf(2, 0L))
            assertNull(c.sourceLocationOf(3L))

            // The last representable page is located exactly and waits for its replay (never estimated/overflowed).
            val out = c.jumpToGlobalPage(Long.MAX_VALUE)
            val request = assertPending(out, initialPage)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, request.phase)
            assertEquals(1, request.chapterIndex)
            assertEquals(Long.MAX_VALUE - 3L, request.pageInChapter)
            assertEquals(ExactJumpPhase.WAITING_FOR_PAGE, c.pendingRequest!!.phase)
            assertEquals(listOf(ExactJumpReplayRequest(1L, 1, "ch-1", Long.MAX_VALUE - 3L)), source.replayRequests)
            assertNull("overflow page starts cannot be materialized from cache", c.sourceLocationOf(Long.MAX_VALUE))
            assertNull(c.globalPageAtSource(1, 0))

            assertTrue(c.cancel())
            assertTrue(source.cancelledReplays.contains(1L))
            assertNull(c.pendingRequest)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            source.deliver(1L, pagesFor(1, 0), "oversized replay must not commit")
            assertEquals("a late replay after cancel is ignored", initialPage, c.currentPage)
            assertEquals(0, c.historyCount)

            // A second overflow fixture with the huge chapter first: page Long.MAX_VALUE is ch-0's last page.
            val other = newController(listOf(Long.MAX_VALUE, 1L, 0L, 0L, 0L, 0L), ControlledPageSource(), cpu = 10, io = 10)
            assertNull(other.totalPages)
            assertEquals(PageLocation(0, Long.MAX_VALUE - 1L), other.locateGlobalPage(Long.MAX_VALUE))
            assertEquals(Long.MAX_VALUE, other.globalPageOf(0, Long.MAX_VALUE - 1L))
            assertNull(other.globalPageOf(1, 0L))
        }

        // ---- 6) Empty book (all zero-page chapters): no target is ever valid. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(0L, 0L, 0L, 0L, 0L, 0L), source, cpu = 10, io = 10)
            assertEquals(0L, c.totalPages)
            assertTrue(c.isTotalExact)
            assertNull(c.locateGlobalPage(1L))
            for (target in listOf(1L, 2L, Long.MAX_VALUE)) {
                val out = c.jumpToGlobalPage(target)
                assertTrue("empty book has no page $target: $out", out is ExactJumpOutcome.Rejected)
                assertEquals(ExactJumpRejectReason.OUT_OF_RANGE, (out as ExactJumpOutcome.Rejected).reason)
                assertEquals(initialPage, c.currentPage)
                assertEquals(0, c.historyCount)
                assertNull(c.pendingRequest)
            }
            assertTrue(source.countWorkRequests.isEmpty())
            assertTrue(source.replayRequests.isEmpty())
        }

        // ---- 7) Invalid drag ratios are clamped; drag cancel never commits. ----
        run {
            val source = ControlledPageSource()
            val c = newController(listOf(3L, 0L, 5L, 2L, 0L, 0L), source, cpu = 10, io = 10)
            // For mapping-debug helper only: the default fixture keeps ch-3 = 2 pages but the initial page stays ch-0 p0.
            val start = c.dragStart(-3.0)
            assertEquals(0.0, start.ratio, 0.0)
            assertEquals(1L, start.targetGlobalPage)
            assertEquals(10L, c.dragUpdate(9.0).targetGlobalPage)
            assertTrue(c.dragging)
            assertEquals("drag cancel keeps the page and writes no history", 0, c.historyCount)
            assertTrue(c.cancel())
            assertFalse(c.dragging)
            assertNull(c.pendingRequest)
            assertEquals(initialPage, c.currentPage)
            assertEquals(0, c.historyCount)
            assertFalse(c.cancel())
        }
    }
}
