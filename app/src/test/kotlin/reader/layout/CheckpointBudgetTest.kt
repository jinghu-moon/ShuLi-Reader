package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P05 JVM contract (`oversizeCheckpointNeverTruncates`, 06 §5.3):
 * - checkpoints every 16 pages; a single serialized entry <= 1 KiB, per book <= 4 MiB, global
 *   <= 32 MiB, charged on serialized bytes plus index overhead;
 * - an oversized state is never truncated: it is skipped and the previous safe checkpoint is
 *   returned as fallback;
 * - remote retention spacing doubles (16/32/64/128/256/512) away from the current page while
 *   hot points and chapter tails are preferred; 100k pages force per-book eviction and multiple
 *   books force global eviction;
 * - corrupt shards and wrong layout keys are removed and report replay from an earlier safe
 *   point or chapter start (-1);
 * - stats report space, hit rate and replay-line counts.
 */
class CheckpointBudgetTest {
    private fun checkpoint(
        layoutKey: String,
        chapterId: String,
        pageIndex: Int,
        tailLines: Int = 0,
    ): PageCheckpoint {
        val tails = listOf(
            ParagraphLineRange(
                startOffset = pageIndex * 100,
                endOffset = pageIndex * 100 + 10,
                hangOffset = -1,
                lineIndex = 0,
                isParagraphEnd = false,
                isFirstLine = true,
                elasticPerMark = 0f,
            ),
            ParagraphLineRange(
                startOffset = pageIndex * 100 + 10,
                endOffset = pageIndex * 100 + 20,
                hangOffset = -1,
                lineIndex = 1,
                isParagraphEnd = false,
                isFirstLine = false,
                elasticPerMark = 0f,
            ),
        ).take(tailLines)
        return PageCheckpoint(
            version = CheckpointCodec.FORMAT_VERSION,
            key = ReplayLayoutKey("rev-1", "st-1", layoutKey),
            chapterId = chapterId,
            pageIndex = pageIndex,
            paragraphIndex = pageIndex,
            lineInParagraph = 5,
            sourceOffset = pageIndex * 100 + 37,
            safeReplayOffset = pageIndex * 100,
            paragraphLineCount = 10,
            pendingTail = tails,
            punctuationRunParity = 0,
            latinTokenLength = 0,
            openParagraph = true,
            firstLineConsumed = true,
        )
    }

    private fun smallKey() = ReplayLayoutKey("rev-1", "st-1", "small-layout")

    @Test
    fun oversizeCheckpointNeverTruncates() {
        // ---- 1) Oversized state (>1 KiB) is skipped, never truncated, and falls back. ----
        run {
            val longLayout = "k".repeat(232)
            val base = checkpoint(longLayout, "c1", 0)
            val withTail = checkpoint(longLayout, "c1", 48, tailLines = 2)
            val baseBytes = CheckpointCodec.encode(base).toByteArray(Charsets.UTF_8).size
            val tailBytes = CheckpointCodec.encode(withTail).toByteArray(Charsets.UTF_8).size
            assertTrue("base checkpoint must fit 1 KiB: $baseBytes", baseBytes <= 1024)
            assertTrue("two-tail state must exceed 1 KiB: $tailBytes", tailBytes > 1024)

            val store = CheckpointStore()
            for (p in listOf(0, 16, 32)) {
                val r = store.put("oversize-book", checkpoint(longLayout, "c1", p), currentPage = 0)
                assertTrue("page $p stored: $r", r is CheckpointPutResult.Stored)
            }
            val oversized = store.put("oversize-book", withTail, currentPage = 0)
            assertTrue("oversized must be skipped: $oversized", oversized is CheckpointPutResult.OversizeSkipped)
            oversized as CheckpointPutResult.OversizeSkipped
            assertEquals(tailBytes, oversized.encodedBytes)
            assertEquals("fallback is the previous safe point", 32, oversized.fallbackPage)
            assertEquals(listOf(0, 16, 32), store.storedPages("oversize-book", "c1"))
            assertTrue(store.get("oversize-book", withTail.key, "c1", 48) is CheckpointGetResult.Miss)
            val hit = store.get("oversize-book", withTail.key, "c1", 32)
            assertTrue(hit is CheckpointGetResult.Hit)
            assertEquals(
                "earlier safe checkpoint is unchanged",
                checkpoint(longLayout, "c1", 32),
                (hit as CheckpointGetResult.Hit).checkpoint,
            )
            val stats = store.stats()
            assertEquals(1L, stats.oversized)
            assertTrue("largest encoded observed ${stats.largestEncodedBytes}", stats.largestEncodedBytes > 1024)
            assertTrue("per-book bytes within 4 MiB", store.bytesForBook("oversize-book") <= 4L * 1024 * 1024)
        }

        // ---- 2) Corrupt shard / wrong layout key: remove and report replay point. ----
        run {
            val store = CheckpointStore()
            val key = smallKey()
            for (p in listOf(0, 16, 32, 48)) {
                val r = store.put("book", checkpoint("small-layout", "c1", p), currentPage = 48)
                assertTrue("put $p: $r", r is CheckpointPutResult.Stored)
            }
            store.injectCorrupt("book", "c1", 32, "torn-checkpoint-bytes")
            val corrupt32 = store.get("book", key, "c1", 32)
            assertTrue("corrupt entry must be reported", corrupt32 is CheckpointGetResult.Corrupt)
            corrupt32 as CheckpointGetResult.Corrupt
            assertEquals("c1", corrupt32.chapterId)
            assertEquals("fallback to previous checkpoint", 16, corrupt32.replayFromPage)
            assertFalse(store.storedPages("book", "c1").contains(32))
            assertTrue("earlier checkpoint still readable", store.get("book", key, "c1", 16) is CheckpointGetResult.Hit)
            assertTrue("corrupt entry is a miss next time", store.get("book", key, "c1", 32) is CheckpointGetResult.Miss)
            store.recordReplayLines(120)

            store.injectCorrupt("book", "c1", 0, "bad")
            val corrupt0 = store.get("book", key, "c1", 0)
            assertTrue(corrupt0 is CheckpointGetResult.Corrupt)
            assertEquals("no earlier point -> replay from chapter start", -1, (corrupt0 as CheckpointGetResult.Corrupt).replayFromPage)

            // A different layout key invalidates the stored point; replay restarts at chapter start.
            val stale = store.get("book", key.copy(layoutKey = "other-layout"), "c1", 48)
            assertTrue("wrong layout key must be stale: $stale", stale is CheckpointGetResult.Stale)
            stale as CheckpointGetResult.Stale
            assertEquals(-1, stale.replayFromPage)
            assertEquals("c1", stale.chapterId)
            assertFalse(store.storedPages("book", "c1").contains(48))

            val stats = store.stats()
            assertTrue(stats.corrupt >= 2)
            assertTrue(stats.stale >= 1)
            assertTrue(stats.hits >= 1)
            assertTrue(stats.misses >= 1)
            assertTrue(stats.hitRate in 0.0..1.0)
            assertEquals(120L, stats.replayLines)
            println(
                "[P05-corrupt] entries=${stats.entries} bytes=${stats.totalBytes} hits=${stats.hits} " +
                    "misses=${stats.misses} stale=${stats.stale} corrupt=${stats.corrupt} " +
                    "hitRate=${"%.3f".format(stats.hitRate)} replayLines=${stats.replayLines}",
            )
        }

        // ---- 3) Interval/spacing policy and 100k pages forcing per-book eviction. ----
        run {
            val store = CheckpointStore()
            assertEquals(16, store.retentionInterval(0))
            assertEquals(16, store.retentionInterval(128))
            assertEquals(32, store.retentionInterval(200))
            assertEquals(64, store.retentionInterval(1000))
            assertEquals(128, store.retentionInterval(5000))
            assertEquals(256, store.retentionInterval(20000))
            assertEquals(512, store.retentionInterval(50000))
            assertTrue("tail is always a checkpoint", store.shouldCheckpoint(99999, 0, isChapterTail = true))
            assertTrue(store.shouldCheckpoint(16, 0))
            assertFalse(store.shouldCheckpoint(24, 0))
            assertFalse(store.shouldCheckpoint(528, 0)) // remote interval at 528 is 64
            assertFalse(store.shouldCheckpoint(99984, 0))
            assertTrue(store.shouldCheckpoint(99840, 0))

            val longLayout = "k".repeat(210)
            val key = ReplayLayoutKey("rev-1", "st-1", longLayout)
            var stored = 0
            var oversizedCount = 0
            val pages = listOf(0, 16, 32, 48, 64, 80, 96)
            val started = System.nanoTime()
            for (c in 0 until 1000) {
                val chapterId = "c$c"
                for (p in pages) {
                    val r = store.put(
                        "big-book",
                        checkpoint(longLayout, chapterId, p),
                        isChapterTail = false,
                        currentPage = 0,
                    )
                    when (r) {
                        is CheckpointPutResult.Stored -> stored++
                        is CheckpointPutResult.OversizeSkipped -> oversizedCount++
                        is CheckpointPutResult.Rejected -> error("unexpected rejection: $r")
                    }
                }
                // Chapter tail at page 99 (the 100k-page book is 1000 chapters x 100 pages).
                val tail = store.put(
                    "big-book",
                    checkpoint(longLayout, chapterId, 99),
                    isChapterTail = true,
                    currentPage = 0,
                )
                assertTrue("tail stored: $tail", tail is CheckpointPutResult.Stored)
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(0, oversizedCount)
            val stats = store.stats()
            assertTrue("100k pages must trigger per-book eviction: ${stats.evictions}", stats.evictions > 0)
            assertTrue(
                "per-book bytes ${store.bytesForBook("big-book")} must stay within 4 MiB",
                store.bytesForBook("big-book") <= 4L * 1024 * 1024,
            )
            assertTrue("entries must be thinned: ${stats.entries}", stats.entries < 8000)
            assertTrue("largest entry within 1 KiB: ${stats.largestEncodedBytes}", stats.largestEncodedBytes <= 1024)
            // Retained non-tail points follow the doubled remote spacing; chapter tails survive.
            var tailRetained = 0
            var nonTailRetained = 0
            for (c in 0 until 1000) {
                val chapterId = "c$c"
                val retained = store.storedPages("big-book", chapterId)
                for (p in retained) {
                    if (p == 99) {
                        tailRetained++
                    } else {
                        nonTailRetained++
                        assertEquals(
                            "non-tail page $p in $chapterId must be aligned to remote spacing",
                            0,
                            p % store.retentionInterval(p),
                        )
                    }
                }
            }
            assertTrue("tail retention: $tailRetained", tailRetained >= 900)
            assertTrue("non-tail retention: $nonTailRetained", nonTailRetained > 0)
            val hit = store.get("big-book", key, "c999", 99)
            assertTrue("tail must still be readable: $hit", hit is CheckpointGetResult.Hit)
            val miss = store.get("big-book", key, "c999", 16 + 99999)
            assertTrue(miss is CheckpointGetResult.Miss)
            println(
                "[P05-100k] stored=$stored lines=${stats.entries} perBookBytes=${store.bytesForBook("big-book")} " +
                    "evictions=${stats.evictions} tails=$tailRetained nonTails=$nonTailRetained " +
                    "largest=${stats.largestEncodedBytes} elapsedMs=$elapsedMs",
            )
        }

        // ---- 3b) One 100k-page chapter: remote spacing actually doubles up to 512. ----
        run {
            val store = CheckpointStore()
            val longLayout = "k".repeat(210)
            val started = System.nanoTime()
            var accepted = 0
            var skippedSpacing = 0
            for (p in 0 until 100_000 step 16) {
                val r = store.put(
                    "one-chapter",
                    checkpoint(longLayout, "solo", p),
                    isChapterTail = false,
                    currentPage = 0,
                )
                when (r) {
                    is CheckpointPutResult.Stored -> accepted++
                    is CheckpointPutResult.Rejected -> skippedSpacing++
                    else -> error("unexpected solo result at $p: $r")
                }
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            val retained = store.storedPages("one-chapter", "solo")
            var maxInterval = 0
            for (p in retained) {
                val interval = store.retentionInterval(p)
                maxInterval = maxOf(maxInterval, interval)
                assertEquals("remote page $p must follow doubled spacing", 0, p % interval)
            }
            assertTrue("retained remote pages: ${retained.size}", retained.isNotEmpty())
            assertTrue("solo accepted some points: $accepted", accepted > 0)
            assertTrue("remote spacing skips out-of-bucket points: $skippedSpacing", skippedSpacing > 0)
            assertEquals("remote spacing must reach the 512-page bucket", 512, maxInterval)
            assertTrue("per-book budget", store.bytesForBook("one-chapter") <= 4L * 1024 * 1024)
            val stats = store.stats()
            assertTrue("evictions ${stats.evictions}", stats.evictions > 0)
            assertTrue("entries thinned: ${stats.entries}", stats.entries < 6250)
            println(
                "[P05-solo100k] pages=6250 candidates retained=${retained.size} maxInterval=$maxInterval " +
                    "bytes=${store.bytesForBook("one-chapter")} evictions=${stats.evictions} elapsedMs=$elapsedMs",
            )
        }

        // ---- 4) Multiple books force global 32 MiB eviction while every book stays <=4 MiB. ----
        run {
            val store = CheckpointStore()
            val longLayout = "k".repeat(210)
            val started = System.nanoTime()
            var putCount = 0
            for (b in 0 until 9) {
                val book = "global-book-$b"
                for (i in 0 until 5000) {
                    val chapterId = "t$i"
                    val r = store.put(
                        book,
                        checkpoint(longLayout, chapterId, 0),
                        isChapterTail = true,
                        currentPage = 0,
                    )
                    assertTrue("global put $b/$i: $r", r is CheckpointPutResult.Stored)
                    putCount++
                }
                assertTrue(
                    "$book bytes ${store.bytesForBook(book)} <= 4 MiB",
                    store.bytesForBook(book) <= 4L * 1024 * 1024,
                )
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            val stats = store.stats()
            assertTrue("global budget ${stats.totalBytes} must be <= 32 MiB", stats.totalBytes <= 32L * 1024 * 1024)
            assertTrue("global eviction must be triggered: entries=${stats.entries}", stats.entries < putCount)
            assertTrue("global evictions ${stats.evictions}", stats.evictions > 0)
            assertTrue(stats.perBookBytes.values.all { it <= 4L * 1024 * 1024 })
            assertTrue("largest entry within 1 KiB: ${stats.largestEncodedBytes}", stats.largestEncodedBytes <= 1024)
            assertTrue("replay lines report", store.stats().replayLines == 0L)
            println(
                "[P05-global] puts=$putCount entries=${stats.entries} totalBytes=${stats.totalBytes} " +
                    "evictions=${stats.evictions} books=${stats.perBookBytes.size} " +
                    "largest=${stats.largestEncodedBytes} elapsedMs=$elapsedMs",
            )
        }

        println("[P05] criteria satisfied: 1 KiB entry cap, 4 MiB/book, 32 MiB global, spacing, bad-point recovery")
    }
}
