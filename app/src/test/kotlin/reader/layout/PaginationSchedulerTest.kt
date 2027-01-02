package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H04 JVM contract (`overlappingDemandsShareOneJob`):
 * percentage-only display never traverses the book; multiple slots waiting for the same key
 * share one job/work allocation and one execution stream; CPU and I/O budgets are independent;
 * priority is current screen > adjacent page > active speech > target prefix > remaining
 * chapters; cancellation is checked per candidate batch; pause/background stops work without
 * blocking page turns or new demands; cached chapters are skipped and import seal schedules only
 * missing chapters; removing all waiters stops the job.
 */
class PaginationSchedulerTest {
    private fun key(chapter: String, layout: String = "layout") =
        PageCountKey("book", "rev-1", "st-1", layout, chapter)

    private fun demand(key: PageCountKey, kind: PageDemandKind, slot: String, target: Long? = null) =
        PageCountDemand(key, kind, slot, target)

    private class SimpleWork(
        override val totalBatches: Int,
        private val cpu: Int,
        private val io: Int,
    ) : PageCountWork {
        override fun cost(batchIndex: Int): BatchCost = BatchCost(cpu, io)
    }

    @Test
    fun overlappingDemandsShareOneJob() {
        // 1) Percentage-only display must not schedule/traverse anything.
        run {
            var factoryCalls = 0
            val s = PaginationScheduler(4, 4, { factoryCalls++; SimpleWork(10, 1, 1) })
            val results = s.requestDisplay(
                PageDisplayNeed.PERCENT_ONLY,
                demand(key("ch1"), PageDemandKind.CURRENT_SCREEN, "footer"),
            )
            assertTrue(results.isEmpty())
            assertEquals(0, factoryCalls)
            assertTrue(s.jobs().isEmpty())
            val tick = s.runTick()
            assertTrue(tick.executed.isEmpty())
            assertEquals(0, tick.cpuUsed)
            assertEquals(0, tick.ioUsed)
        }

        // 2) Footer/menu/slider waiting for the same key merge into ONE job and one batch stream.
        run {
            var factoryCalls = 0
            val s = PaginationScheduler(1, 1, { factoryCalls++; SimpleWork(3, 1, 1) })
            val k = key("ch1")
            val r1 = s.submit(demand(k, PageDemandKind.CURRENT_SCREEN, "footer"))
            assertTrue(r1 is PageRequestResult.Created)
            val id = (r1 as PageRequestResult.Created).jobId
            val r2 = s.submit(demand(k, PageDemandKind.ADJACENT_PAGE, "menu"))
            assertTrue(r2 is PageRequestResult.Merged)
            assertEquals(id, (r2 as PageRequestResult.Merged).jobId)
            assertEquals(2, r2.waiterCount)
            val r3 = s.submit(demand(k, PageDemandKind.TARGET_PREFIX, "slider", target = 12))
            assertTrue(r3 is PageRequestResult.Merged)
            assertEquals(3, (r3 as PageRequestResult.Merged).waiterCount)
            assertEquals("same key creates one work allocation", 1, factoryCalls)
            assertEquals(1, s.jobs().size)
            val job = s.job(id)!!
            assertEquals(PageDemandKind.CURRENT_SCREEN, job.kind)
            assertEquals(setOf("footer", "menu", "slider"), job.waiters.keys)
            assertEquals(3, job.totalBatches)
            // Three waiters still execute each batch exactly once (one job, one stream).
            var executedCount = 0
            repeat(3) {
                val tick = s.runTick()
                assertTrue(tick.executed.all { e -> e.jobId == id })
                executedCount += tick.executed.size
            }
            assertEquals("three waiters must not triple batches", 3, executedCount)
            assertEquals(PageJobState.COMPLETED, s.job(id)!!.state)
            assertEquals(3, s.job(id)!!.executedBatches)
            assertEquals(1, factoryCalls)

            // Different key is a separate job.
            val other = s.submit(demand(key("ch2"), PageDemandKind.CURRENT_SCREEN, "footer"))
            assertTrue(other is PageRequestResult.Created)
            assertTrue((other as PageRequestResult.Created).jobId != id)
            assertEquals(2, s.jobs().size)
        }

        // 3) CPU and I/O budgets are independent; priority ordering is deterministic.
        run {
            val kCpu = key("cpu-only")
            val kIo = key("io-only")
            val kMixed = key("mixed")
            val s = PaginationScheduler(
                cpuBudgetPerTick = 2,
                ioBudgetPerTick = 1,
                workFactory = { k ->
                    when (k.chapterId) {
                        "cpu-only" -> SimpleWork(2, cpu = 2, io = 0)
                        "io-only" -> SimpleWork(2, cpu = 0, io = 1)
                        else -> SimpleWork(1, cpu = 1, io = 1)
                    }
                },
            )
            val ioId = (s.submit(demand(kIo, PageDemandKind.ADJACENT_PAGE, "adj")) as PageRequestResult.Created).jobId
            val cpuId = (s.submit(demand(kCpu, PageDemandKind.CURRENT_SCREEN, "current")) as PageRequestResult.Created).jobId
            val mixedId = (s.submit(demand(kMixed, PageDemandKind.ACTIVE_SPEECH, "speech")) as PageRequestResult.Created).jobId
            val t1 = s.runTick()
            assertEquals("CPU job and I/O job both progress in one tick", 2, t1.executed.size)
            assertTrue(t1.executed.any { it.jobId == cpuId })
            assertTrue(t1.executed.any { it.jobId == ioId })
            assertEquals(2, t1.cpuUsed)
            assertEquals(1, t1.ioUsed)
            assertEquals(1, s.job(cpuId)!!.executedBatches)
            assertEquals(1, s.job(ioId)!!.executedBatches)
            assertEquals("mixed job cannot fit either budget", 0, s.job(mixedId)!!.executedBatches)
            val t2 = s.runTick()
            assertEquals(2, t2.executed.size)
            assertEquals(PageJobState.COMPLETED, s.job(cpuId)!!.state)
            assertEquals(PageJobState.COMPLETED, s.job(ioId)!!.state)
            assertEquals(0, s.job(mixedId)!!.executedBatches)
            // Budgets reset per tick; the remaining mixed job then runs on its own.
            val t3 = s.runTick()
            assertEquals(1, t3.executed.size)
            assertEquals(mixedId, t3.executed.single().jobId)
            assertEquals(PageJobState.COMPLETED, s.job(mixedId)!!.state)
        }
        run {
            // Same cost for all: current screen > adjacent page > remaining chapters.
            val s = PaginationScheduler(1, 1, { SimpleWork(1, 1, 1) })
            val remainingId = (s.submit(demand(key("remaining"), PageDemandKind.REMAINING_CHAPTERS, "r")) as PageRequestResult.Created).jobId
            val adjacentId = (s.submit(demand(key("adjacent"), PageDemandKind.ADJACENT_PAGE, "a")) as PageRequestResult.Created).jobId
            val currentId = (s.submit(demand(key("current"), PageDemandKind.CURRENT_SCREEN, "c")) as PageRequestResult.Created).jobId
            assertEquals(currentId, s.runTick().executed.single().jobId)
            assertEquals(adjacentId, s.runTick().executed.single().jobId)
            assertEquals(remainingId, s.runTick().executed.single().jobId)
            assertEquals(PageJobState.COMPLETED, s.job(remainingId)!!.state)
        }

        // 4) Cancellation is checked per candidate batch and between ticks; nothing runs after.
        run {
            val s = PaginationScheduler(
                cpuBudgetPerTick = 10,
                ioBudgetPerTick = 10,
                workFactory = { SimpleWork(5, 1, 1) },
                cancelCheckpoint = { _, batchIndex -> batchIndex == 2 },
            )
            val id = (s.submit(demand(key("ch"), PageDemandKind.CURRENT_SCREEN, "c")) as PageRequestResult.Created).jobId
            val tick = s.runTick()
            assertEquals(listOf(0, 1), tick.executed.map { it.batchIndex })
            assertEquals(listOf(id), tick.cancelledJobIds)
            assertEquals(PageJobState.CANCELLED, s.job(id)!!.state)
            assertEquals(2, s.job(id)!!.executedBatches)
            assertTrue(s.job(id)!!.cancelReason!!.contains("batch checkpoint"))
            assertTrue(s.runTick().executed.isEmpty())
            assertEquals(2, s.job(id)!!.executedBatches)
        }
        run {
            val s = PaginationScheduler(2, 2, { SimpleWork(5, 1, 1) })
            val id = (s.submit(demand(key("ch"), PageDemandKind.CURRENT_SCREEN, "c")) as PageRequestResult.Created).jobId
            assertEquals(2, s.runTick().executed.size)
            assertEquals(2, s.job(id)!!.executedBatches)
            assertTrue(s.cancel(id, "user cancel"))
            assertFalse(s.cancel(id, "again"))
            val after = s.runTick()
            assertTrue(after.executed.isEmpty())
            assertEquals(PageJobState.CANCELLED, s.job(id)!!.state)
            assertEquals("user cancel", s.job(id)!!.cancelReason)
            assertEquals(2, s.job(id)!!.executedBatches)
        }

        // 5) Pause/background stop work but never block page turns/submission; resume works.
        run {
            val s = PaginationScheduler(10, 10, { SimpleWork(3, 1, 1) })
            val k = key("ch")
            val id = (s.submit(demand(k, PageDemandKind.CURRENT_SCREEN, "footer")) as PageRequestResult.Created).jobId
            assertTrue(s.pause(id))
            val pausedTick = s.runTick()
            assertTrue(pausedTick.executed.isEmpty())
            assertEquals(1, pausedTick.skippedPaused)
            // Page turn while paused still submits/merges and does not block navigation.
            val turn = s.onPageTurn(demand(k, PageDemandKind.CURRENT_SCREEN, "page-turn"))
            assertTrue(turn is PageRequestResult.Merged)
            assertEquals(id, (turn as PageRequestResult.Merged).jobId)
            assertEquals(2, turn.waiterCount)
            assertEquals(PageJobState.PAUSED, s.job(id)!!.state)
            assertTrue(s.runTick().executed.isEmpty())
            assertTrue(s.resume(id))
            assertEquals(PageJobState.QUEUED, s.job(id)!!.state)
            assertEquals(3, s.runTick().executed.size)
            assertEquals(PageJobState.COMPLETED, s.job(id)!!.state)
        }
        run {
            val s = PaginationScheduler(10, 10, { SimpleWork(2, 1, 1) })
            val id = (s.submit(demand(key("ch"), PageDemandKind.ADJACENT_PAGE, "slot")) as PageRequestResult.Created).jobId
            assertTrue(s.pause(id, "user"))
            s.setBackground(true)
            assertTrue(s.runTick().executed.isEmpty())
            s.setBackground(false)
            assertEquals("explicit user pause survives returning to foreground", PageJobState.PAUSED, s.job(id)!!.state)
            assertTrue(s.runTick().executed.isEmpty())
            assertTrue(s.resume(id))
            assertEquals(2, s.runTick().executed.size)
            // Background alone pauses and foreground alone resumes.
            val id2 = (s.submit(demand(key("ch2"), PageDemandKind.CURRENT_SCREEN, "slot2")) as PageRequestResult.Created).jobId
            s.setBackground(true)
            assertTrue(s.runTick().executed.isEmpty())
            s.setBackground(false)
            assertEquals(2, s.runTick().executed.size)
            assertEquals(PageJobState.COMPLETED, s.job(id2)!!.state)
            assertNull(s.job(id2)!!.pauseReason)
        }

        // 6) Already cached chapters are skipped without allocating work.
        run {
            val cached = key("cached")
            var factoryCalls = 0
            val s = PaginationScheduler(
                4, 4,
                workFactory = { factoryCalls++; SimpleWork(4, 1, 1) },
                isChapterComplete = { it == cached },
            )
            val r = s.submit(demand(cached, PageDemandKind.CURRENT_SCREEN, "footer"))
            assertTrue("cached chapter must not schedule: $r", r is PageRequestResult.AlreadyKnown)
            assertEquals(0, factoryCalls)
            assertTrue(s.jobs().isEmpty())
            assertTrue(s.runTick().executed.isEmpty())
            // A global page demand only schedules current + remaining; cached ones remain skipped.
            val results = s.requestDisplay(
                PageDisplayNeed.GLOBAL_PAGE,
                demand(cached, PageDemandKind.CURRENT_SCREEN, "current"),
                listOf(
                    demand(key("rem1"), PageDemandKind.REMAINING_CHAPTERS, "rem"),
                    demand(key("rem2"), PageDemandKind.REMAINING_CHAPTERS, "rem"),
                ),
            )
            assertTrue(results[0] is PageRequestResult.AlreadyKnown)
            assertTrue(results[1] is PageRequestResult.Created)
            assertTrue(results[2] is PageRequestResult.Created)
            assertEquals(2, s.jobs().size)
            assertEquals(2, factoryCalls)
        }

        // 7) Import sealed schedules only missing chapters; duplicates merge; no demand stops job.
        run {
            val k1 = key("complete")
            val k2 = key("missing-2")
            val k3 = key("missing-3")
            var factoryCalls = 0
            val s = PaginationScheduler(
                10, 10,
                workFactory = { factoryCalls++; SimpleWork(2, 1, 1) },
                isChapterComplete = { it == k1 },
            )
            val results = s.onImportSealed("book", listOf(k1, k2, k3))
            assertTrue(results[0] is PageRequestResult.AlreadyKnown)
            assertTrue(results[1] is PageRequestResult.Created)
            assertTrue(results[2] is PageRequestResult.Created)
            assertEquals(2, s.jobs().size)
            assertEquals(2, factoryCalls)
            // A second seal for the same missing chapters merges, does not duplicate work.
            val again = s.onImportSealed("book", listOf(k1, k2, k3))
            assertTrue(again[1] is PageRequestResult.Merged)
            assertTrue(again[2] is PageRequestResult.Merged)
            assertEquals(2, s.jobs().size)
            assertEquals(2, factoryCalls)
            val sealTick = s.runTick()
            assertEquals("budget 10 runs both batches of both jobs", 4, sealTick.executed.size)
            assertTrue(s.runTick().executed.isEmpty())
            assertTrue(s.jobs().all { it.state == PageJobState.COMPLETED })

            // Stopping all waiters stops a job (hidden menu/tab/page no longer needs it).
            val k4 = key("stop-me")
            val stopId = (s.submit(demand(k4, PageDemandKind.CURRENT_SCREEN, "footer")) as PageRequestResult.Created).jobId
            assertTrue(s.submit(demand(k4, PageDemandKind.ADJACENT_PAGE, "menu")) is PageRequestResult.Merged)
            assertTrue(s.onSlotHidden("menu", k4).isEmpty())
            assertEquals(1, s.job(stopId)!!.waiterCount)
            val cancelled = s.onSlotHidden("footer", k4)
            assertEquals(listOf(stopId), cancelled)
            assertEquals(PageJobState.CANCELLED, s.job(stopId)!!.state)
            assertEquals("no demand", s.job(stopId)!!.cancelReason)
            assertTrue(s.runTick().executed.none { it.jobId == stopId })
        }

        // 8) Chapters/display needs: global page demand submits remaining; chapter-only only one.
        run {
            val s = PaginationScheduler(10, 10, { SimpleWork(1, 1, 1) })
            val chapterOnly = s.requestDisplay(
                PageDisplayNeed.CHAPTER_ONLY,
                demand(key("c1"), PageDemandKind.CURRENT_SCREEN, "footer"),
                listOf(demand(key("c2"), PageDemandKind.REMAINING_CHAPTERS, "rem")),
            )
            assertEquals(1, chapterOnly.size)
            assertEquals(1, s.jobs().size)
            val global = s.requestDisplay(
                PageDisplayNeed.GLOBAL_PAGE,
                demand(key("c3"), PageDemandKind.CURRENT_SCREEN, "footer"),
                listOf(demand(key("c4"), PageDemandKind.REMAINING_CHAPTERS, "rem")),
            )
            assertEquals(2, global.size)
            assertEquals(3, s.jobs().size)
        }

        println("[H04] criteria satisfied: one job per key, priority, CPU/IO budgets, cancel/pause, cached/import-seal")
    }
}
