package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger

/**
 * L06 mutable-resource ownership (`concurrentLayoutsAreIsolated`).
 *
 * - Two font metrics and two measure widths are interleaved on one thread and concurrently on
 *   worker threads; every published [TextLine] is a frozen copy that never changes when the
 *   worker-local scratch is reused, regrown or shrunk.
 * - 1/2/4 workers, different thread priorities and different task/completion orders all give
 *   the same frozen break list as the sequential reference.
 * - After a 400k/500k/2M code-point paragraph the per-thread scratch is shrunk under the byte
 *   budget [DEFAULT_SCRATCH_BUDGET_BYTES], so a following short chapter does not retain a
 *   multi-megabyte workspace.
 * - Cancelling a huge paragraph (cooperative cancel flag or thread interrupt) also releases the
 *   oversized buffers.
 * - Line-plan elastic decisions are owned by the layouter that produced them and are never
 *   read back from the thread scratch after another paragraph re-laid it out.
 */
class LayoutOwnershipTest {
    private val emA = 20f
    private val emB = 24f

    private fun metricsA(): GlyphMetrics = GlyphMetrics.fixed(emA) { cp ->
        when {
            cp == ' '.code -> emA * 0.30f
            cp in '0'.code..'9'.code -> emA * 0.55f
            cp in 'a'.code..'z'.code -> emA * 0.52f
            cp in 'A'.code..'Z'.code -> emA * 0.65f
            cp < 128 -> emA * 0.42f
            else -> emA
        }
    }

    private fun metricsB(): GlyphMetrics = GlyphMetrics.fixed(emB) { cp ->
        when {
            cp == ' '.code -> emB * 0.24f
            cp in '0'.code..'9'.code -> emB * 0.61f
            cp in 'a'.code..'z'.code -> emB * 0.47f
            cp in 'A'.code..'Z'.code -> emB * 0.71f
            cp < 128 -> emB * 0.38f
            else -> emB
        }
    }

    private fun metrics(metricsId: Int): GlyphMetrics = if (metricsId == 0) metricsA() else metricsB()

    private data class Key(val name: String, val metricsId: Int, val widthEm: Float, val title: Boolean = false)

    private val keys = listOf(
        Key("A-20", 0, 20f),
        Key("A-13", 0, 13f),
        Key("B-22", 1, 22f),
        Key("B-15-title", 1, 15f, title = true),
    )

    private fun config(key: Key): LayoutConfig {
        val em = if (key.metricsId == 0) emA else emB
        return LayoutConfig(
            fontSize = em,
            lineWidth = key.widthEm * em,
            firstLineIndentEm = if (key.title) 0f else 2f,
            autoSpaceEm = 0.25f,
            letterSpacingEm = 0f,
            align = if (key.title) TextAlign.START else TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            minLastLineGlyphs = 2,
            allowShortAsciiBreak = true,
        )
    }

    private fun repeated(unit: String, codePoints: Int): String {
        val sb = StringBuilder(codePoints + 8)
        var count = 0
        while (count < codePoints) {
            var i = 0
            while (i < unit.length && count < codePoints) {
                val cp = unit.codePointAt(i)
                sb.appendCodePoint(cp)
                i += Character.charCount(cp)
                count++
            }
        }
        return sb.toString()
    }

    private val mixedUnit =
        "甲乙丙，“丁戊”……己——庚！2026年12月abcXYZ http://example.com/abc/def "

    private val texts: List<Pair<String, String>> = listOf(
        "short" to repeated("甲，乙。丙；丁！", 180),
        "long" to repeated(mixedUnit, 4_000),
    )

    private class LineView(
        val offsets: IntArray,
        val codePoints: IntArray,
        val boxLeft: FloatArray,
        val widths: FloatArray,
        val drawLeft: FloatArray,
        val squeezeLeft: FloatArray,
        val squeezeRight: FloatArray,
        val autoGap: FloatArray,
        val endOffset: Int,
        val isParagraphEnd: Boolean,
        val hangIndex: Int,
    ) {
        fun matches(line: TextLine): Boolean =
            endOffset == line.endOffset &&
                isParagraphEnd == line.isParagraphEnd &&
                hangIndex == line.hangIndex &&
                offsets.contentEquals(line.offsets) &&
                codePoints.contentEquals(line.codePoints) &&
                boxLeft.contentEquals(line.boxLeft) &&
                widths.contentEquals(line.widths) &&
                drawLeft.contentEquals(line.drawLeft) &&
                squeezeLeft.contentEquals(line.squeezeLeft) &&
                squeezeRight.contentEquals(line.squeezeRight) &&
                autoGap.contentEquals(line.autoGap)
    }

    /** Deep copy of every published array; later scratch reuse must never change these values. */
    private fun snapshot(lines: List<TextLine>): List<LineView> = lines.map {
        LineView(
            offsets = it.offsets.copyOf(),
            codePoints = it.codePoints.copyOf(),
            boxLeft = it.boxLeft.copyOf(),
            widths = it.widths.copyOf(),
            drawLeft = it.drawLeft.copyOf(),
            squeezeLeft = it.squeezeLeft.copyOf(),
            squeezeRight = it.squeezeRight.copyOf(),
            autoGap = it.autoGap.copyOf(),
            endOffset = it.endOffset,
            isParagraphEnd = it.isParagraphEnd,
            hangIndex = it.hangIndex,
        )
    }

    private fun differs(lines: List<TextLine>, expected: List<LineView>): String? {
        if (lines.size != expected.size) return "line count ${lines.size} != ${expected.size}"
        for ((i, line) in lines.withIndex()) {
            if (!expected[i].matches(line)) {
                return "line $i start=${line.startOffset} end=${line.endOffset} hang=${line.hangIndex}"
            }
        }
        return null
    }

    private fun breakSignature(lines: List<TextLine>): List<List<Int>> = lines.map {
        listOf(it.startOffset, it.endOffset, it.hangIndex, if (it.isParagraphEnd) 1 else 0)
    }

    private fun expectedBreaks(expected: List<LineView>): List<List<Int>> = expected.map {
        listOf(it.offsets[0], it.endOffset, it.hangIndex, if (it.isParagraphEnd) 1 else 0)
    }

    private fun references(): Map<Pair<String, Int>, List<LineView>> {
        val refs = HashMap<Pair<String, Int>, List<LineView>>()
        for (text in texts) {
            for ((ki, key) in keys.withIndex()) {
                val lines = ParagraphLayouter(config(key), metrics(key.metricsId)).layout(text.second)
                assertTrue("${text.first}/${key.name} reference must produce lines", lines.isNotEmpty())
                refs[text.first to ki] = snapshot(lines)
            }
        }
        return refs
    }

    private fun runOnWorker(name: String, body: () -> Unit) {
        var failure: Throwable? = null
        val worker = Thread({
            try {
                body()
            } catch (t: Throwable) {
                failure = t
            }
        }, name)
        worker.start()
        worker.join(180_000)
        assertFalse("$name did not finish", worker.isAlive)
        failure?.let { throw AssertionError("$name failed: ${it.message}", it) }
    }

    @Test
    fun concurrentLayoutsAreIsolated() {
        val refs = references()
        val budget = DEFAULT_SCRATCH_BUDGET_BYTES

        // ---- 1) Same thread, interleaved fonts/widths: returned lines are frozen copies.
        val published = ArrayList<Pair<List<TextLine>, List<LineView>>>()
        for (round in 0 until 3) {
            for (step in keys.indices) {
                val ki = (step + round) % keys.size
                val ti = (round + step) % texts.size
                val key = keys[ki]
                val lines = ParagraphLayouter(config(key), metrics(key.metricsId)).layout(texts[ti].second)
                val expected = refs.getValue(texts[ti].first to ki)
                val diff = differs(lines, expected)
                assertTrue("same-thread interleave round=$round ${texts[ti].first}/${key.name}: $diff", diff == null)
                assertEquals(
                    "same-thread breaks round=$round ${texts[ti].first}/${key.name}",
                    expectedBreaks(expected),
                    breakSignature(lines),
                )
                for ((index, pair) in published.withIndex()) {
                    val oldDiff = differs(pair.first, pair.second)
                    assertTrue("published page $index changed during interleave: $oldDiff", oldDiff == null)
                }
                if (published.size < 6) published += lines to expected
                // Force this thread's scratch through another font metric, width and text.
                val otherKi = (ki + 2) % keys.size
                val otherKey = keys[otherKi]
                val churn = ParagraphLayouter(config(otherKey), metrics(otherKey.metricsId))
                assertEquals(
                    "churn count ${texts[1 - ti].first}/${otherKey.name}",
                    refs.getValue(texts[1 - ti].first to otherKi).size,
                    churn.countLines(texts[1 - ti].second),
                )
            }
        }
        for ((index, pair) in published.withIndex()) {
            val diff = differs(pair.first, pair.second)
            assertTrue("published page $index changed after interleaved reuse: $diff", diff == null)
        }

        // ---- 2) Grow the main thread's scratch with 400k code points, then lay out a short chapter.
        val peakBefore = ParagraphLayouter.peakScratchBytes()
        val retainedBefore = ParagraphLayouter.retainedScratchBytes()
        val huge400k = repeated("甲，乙。丙；丁！", 400_000)
        val hugeCount = ParagraphLayouter(config(keys[0]), metrics(0), allowLocalDp = false).countLines(huge400k)
        val retainedAfterHuge = ParagraphLayouter.retainedScratchBytes()
        val peakAfterHuge = ParagraphLayouter.peakScratchBytes()
        val shortAfterHuge = ParagraphLayouter(config(keys[2]), metrics(1)).layout(texts[0].second)
        val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
        println(
            "[L06] main-thread scratch: retainedBefore=$retainedBefore peakBefore=$peakBefore " +
                "peakAfterHuge=$peakAfterHuge retainedAfterHuge=$retainedAfterHuge " +
                "retainedAfterShort=$retainedAfterShort budget=$budget",
        )
        assertTrue("400k paragraph produced no lines", hugeCount > 0)
        assertTrue("huge paragraph must grow the scratch above budget: peak=$peakAfterHuge", peakAfterHuge > budget)
        assertTrue("retained after huge=$retainedAfterHuge exceeds budget=$budget", retainedAfterHuge <= budget)
        assertTrue("short-after-huge retained=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
        val shortDiff = differs(shortAfterHuge, refs.getValue("short" to 2))
        assertTrue("short chapter after huge differs: $shortDiff", shortDiff == null)
        // Every page published before the huge layout must still hold identical frozen arrays.
        for ((index, pair) in published.withIndex()) {
            val diff = differs(pair.first, pair.second)
            assertTrue("published page $index changed after scratch shrink: $diff", diff == null)
        }

        // ---- 3) A dedicated worker lays out 500k and 2M code points, then a short chapter.
        val hugeStats = Collections.synchronizedList(ArrayList<String>())
        runOnWorker("l06-huge-worker") {
            var prevRetained = ParagraphLayouter.retainedScratchBytes()
            for ((label, codePoints) in listOf("500k" to 500_000, "2M" to 2_000_000)) {
                val huge = repeated("甲，乙。丙；丁！", codePoints)
                val t0 = System.nanoTime()
                val count = ParagraphLayouter(config(keys[0]), metrics(0), allowLocalDp = false).countLines(huge)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val retainedAfter = ParagraphLayouter.retainedScratchBytes()
                val peak = ParagraphLayouter.peakScratchBytes()
                val short = ParagraphLayouter(config(keys[2]), metrics(1)).layout(texts[0].second)
                val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
                val diff = differs(short, refs.getValue("short" to 2))
                assertTrue("$label paragraph produced no lines", count > 0)
                assertTrue("$label must grow scratch above budget: peak=$peak budget=$budget", peak > budget)
                assertTrue("$label retainedAfter=$retainedAfter exceeds budget=$budget", retainedAfter <= budget)
                assertTrue("$label short retainedAfterShort=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
                assertTrue("short after $label differs: $diff", diff == null)
                assertEquals("short after $label breaks", expectedBreaks(refs.getValue("short" to 2)), breakSignature(short))
                hugeStats += "$label: beforeRetained=$prevRetained peak=$peak retainedAfter=$retainedAfter " +
                    "retainedAfterShort=$retainedAfterShort lines=$count countMs=$ms"
                prevRetained = retainedAfterShort
            }
        }
        println("[L06] huge-then-short on dedicated worker: ${hugeStats.joinToString(" | ")}")

        // ---- 4) 1/2/4 workers, different priorities and completion orders: identical breaks.
        val errors = Collections.synchronizedList(ArrayList<String>())
        val completionOrders = Collections.synchronizedList(ArrayList<List<Int>>())
        val runs = listOf(
            Triple(1, intArrayOf(Thread.NORM_PRIORITY), false),
            Triple(2, intArrayOf(Thread.MIN_PRIORITY, Thread.MAX_PRIORITY), false),
            Triple(4, intArrayOf(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY, Thread.MAX_PRIORITY, Thread.NORM_PRIORITY), false),
            Triple(4, intArrayOf(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY, Thread.MIN_PRIORITY, Thread.NORM_PRIORITY), true),
        )
        for ((threadCount, priorities, reversed) in runs) {
            runConcurrent(threadCount, priorities, reversed, refs, errors, completionOrders)
        }
        assertTrue("concurrent isolation failures: ${errors.take(8)}", errors.isEmpty())
        println(
            "[L06] workers 1/2/4 + priorities + reversed order: all breaks equal; " +
                "completionOrders=${completionOrders.map { it.take(4) }}",
        )

        // ---- 5) Cancel or interrupt a 2M paragraph: oversized buffers are released as well.
        val cancelStats = Collections.synchronizedList(ArrayList<String>())
        runOnWorker("l06-cancel-worker") {
            val huge = repeated("甲，乙。丙；丁！", 2_000_000)
            val checks = AtomicInteger(0)
            val signal = LayoutCancelSignal { checks.incrementAndGet() >= 200 }
            val peakBefore = ParagraphLayouter.peakScratchBytes()
            var cancelled = false
            try {
                ParagraphLayouter(config(keys[0]), metrics(0), allowLocalDp = false, cancelSignal = signal).countLines(huge)
            } catch (e: CancellationException) {
                cancelled = true
            }
            val retainedAfterCancel = ParagraphLayouter.retainedScratchBytes()
            val peakAfter = ParagraphLayouter.peakScratchBytes()
            val short = ParagraphLayouter(config(keys[2]), metrics(1)).layout(texts[0].second)
            val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
            val diff = differs(short, refs.getValue("short" to 2))
            cancelStats += "cancelFlag: checks=${checks.get()} peakBefore=$peakBefore peakAfter=$peakAfter " +
                "retainedAfterCancel=$retainedAfterCancel retainedAfterShort=$retainedAfterShort"
            assertTrue("cooperative cancel must throw CancellationException, checks=${checks.get()}", cancelled)
            assertTrue("cancel must be observed after the scratch grew: peak=$peakAfter budget=$budget", peakAfter > budget && peakAfter > peakBefore)
            assertTrue("checks=${checks.get()} must reach the cancellation threshold", checks.get() >= 200)
            assertTrue("cancelled huge layout retained=$retainedAfterCancel exceeds budget=$budget", retainedAfterCancel <= budget)
            assertTrue("short after cancel retained=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
            assertTrue("short chapter after cancel differs: $diff", diff == null)
            assertEquals("short chapter after cancel breaks", expectedBreaks(refs.getValue("short" to 2)), breakSignature(short))
        }
        runOnWorker("l06-interrupt-worker") {
            val huge = repeated("甲，乙。丙；丁！", 2_000_000)
            val checks = AtomicInteger(0)
            val signal = LayoutCancelSignal {
                if (checks.incrementAndGet() == 1) Thread.currentThread().interrupt()
                false
            }
            var cancelled = false
            try {
                ParagraphLayouter(config(keys[0]), metrics(0), allowLocalDp = false, cancelSignal = signal).countLines(huge)
            } catch (e: CancellationException) {
                cancelled = true
            }
            val interrupted = Thread.currentThread().isInterrupted
            val retainedAfterCancel = ParagraphLayouter.retainedScratchBytes()
            val peakAfter = ParagraphLayouter.peakScratchBytes()
            Thread.interrupted() // clear the interrupt status before reusing the worker
            val short = ParagraphLayouter(config(keys[1]), metrics(0)).layout(texts[0].second)
            val afterShort = ParagraphLayouter.retainedScratchBytes()
            val diff = differs(short, refs.getValue("short" to 1))
            cancelStats += "interrupt: checks=${checks.get()} interrupted=$interrupted peakAfter=$peakAfter " +
                "retainedAfterCancel=$retainedAfterCancel afterShort=$afterShort"
            assertTrue("interrupted huge paragraph must throw CancellationException, checks=${checks.get()}", cancelled)
            assertTrue("worker interrupt flag must be observed", interrupted)
            assertTrue("interrupted layout must have grown the scratch: peak=$peakAfter", peakAfter > budget)
            assertTrue("interrupted layout retained=$retainedAfterCancel exceeds budget=$budget", retainedAfterCancel <= budget)
            assertTrue("short after interrupt retained=$afterShort exceeds budget=$budget", afterShort <= budget)
            assertTrue("short chapter after interrupt differs: $diff", diff == null)
        }
        println("[L06] cancel/interrupt on dedicated workers: ${cancelStats.joinToString(" | ")}")
    }

    private fun runConcurrent(
        threadCount: Int,
        priorities: IntArray,
        reversed: Boolean,
        refs: Map<Pair<String, Int>, List<LineView>>,
        errors: MutableList<String>,
        completionOrders: MutableList<List<Int>>,
    ) {
        val order = ArrayList<Pair<Int, Int>>()
        for (repeat in 0 until 3) {
            for (ti in texts.indices) {
                for (ki in keys.indices) order += ti to ki
            }
        }
        if (reversed) order.reverse()
        val next = AtomicInteger(0)
        val barrier = CyclicBarrier(threadCount)
        val completed = Collections.synchronizedList(ArrayList<Int>())
        val workers = (0 until threadCount).map { index ->
            Thread({
                try {
                    // Thread-exclusive font probes: created on, and used only by, this worker.
                    val ownMetrics = intArrayOf(0, 1).map { metrics(it) }
                    barrier.await()
                    while (true) {
                        val taskIndex = next.getAndIncrement()
                        if (taskIndex >= order.size) break
                        val (ti, ki) = order[taskIndex]
                        val key = keys[ki]
                        val lines = ParagraphLayouter(config(key), ownMetrics[key.metricsId]).layout(texts[ti].second)
                        val expected = refs.getValue(texts[ti].first to ki)
                        val diff = differs(lines, expected)
                        if (diff != null) {
                            errors += "threads=$threadCount reversed=$reversed ${texts[ti].first}/${key.name} task=$taskIndex: $diff"
                        }
                        if (breakSignature(lines) != expectedBreaks(expected)) {
                            errors += "threads=$threadCount reversed=$reversed breaks differ for ${texts[ti].first}/${key.name} task=$taskIndex"
                        }
                        val retained = ParagraphLayouter.retainedScratchBytes()
                        if (retained > DEFAULT_SCRATCH_BUDGET_BYTES) {
                            errors += "threads=$threadCount task=$taskIndex retained=$retained exceeds budget"
                        }
                        // Reuse this worker's scratch with yet another font/width/text.
                        val otherKi = (ki + 1) % keys.size
                        val otherKey = keys[otherKi]
                        ParagraphLayouter(config(otherKey), ownMetrics[otherKey.metricsId]).countLines(texts[1 - ti].second)
                        completed += taskIndex
                    }
                    val short = ParagraphLayouter(config(keys[2]), ownMetrics[1]).layout(texts[0].second)
                    val diff = differs(short, refs.getValue("short" to 2))
                    if (diff != null) errors += "threads=$threadCount short chapter after long layouts: $diff"
                    val retained = ParagraphLayouter.retainedScratchBytes()
                    if (retained > DEFAULT_SCRATCH_BUDGET_BYTES) {
                        errors += "threads=$threadCount retained=$retained after short chapter exceeds budget"
                    }
                } catch (t: Throwable) {
                    synchronized(errors) {
                        errors += "threads=$threadCount worker=$index threw ${t::class.java.name}: ${t.message}"
                    }
                }
            }, "l06-worker-$threadCount-$index").also { it.priority = priorities[index % priorities.size] }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join(180_000) }
        for (worker in workers) {
            if (worker.isAlive) errors += "threads=$threadCount worker ${worker.name} did not finish"
        }
        synchronized(completed) { completionOrders += completed.toList() }
        val retainedHere = ParagraphLayouter.retainedScratchBytes()
        if (retainedHere > DEFAULT_SCRATCH_BUDGET_BYTES) {
            errors += "test thread scratch grew to $retainedHere after worker layouts"
        }
    }

    /**
     * The elastic-squeeze decision of every line belongs to the plan produced by its own
     * layouter. Re-laying another paragraph on the same thread (same scratch) must not change
     * what `lastLineElastic` reports for the first paragraph.
     */
    @Test
    fun publishedElasticDecisionsAreOwnedByTheirLayouter() {
        val fixtureA = "甲乙丙，丁戊己。庚辛壬，癸子丑。寅卯辰，巳午未。申酉戌，亥一二。三四五，六七八。九十百，千万亿。"
        var cfgA = LayoutConfig(fontSize = emA, lineWidth = 160f, firstLineIndentEm = 0f, autoSpaceEm = 0f, align = TextAlign.START)
        var rangesA = emptyList<ParagraphLineRange>()
        var elasticIndex = -1
        for (width in 120..320 step 5) {
            cfgA = cfgA.copy(
                lineWidth = width.toFloat(),
                align = TextAlign.START,
                compactPunct = true,
                elasticSqueeze = true,
                hangPunct = false,
                minLastLineGlyphs = 0,
            )
            rangesA = ParagraphLayouter(cfgA, metricsA(), allowLocalDp = false).layoutRanges(fixtureA)
            elasticIndex = rangesA.indexOfFirst { it.elasticPerMark > 0f }
            if (elasticIndex >= 0) break
        }
        assertTrue("fixture must exercise elastic squeeze", elasticIndex >= 0)
        val expected = rangesA[elasticIndex].elasticPerMark
        assertTrue("expected elastic > 0", expected > 0f)

        // First layouter: plan A is produced, then other paragraphs re-use the thread scratch.
        val layouterA = ParagraphLayouter(cfgA, metricsA(), allowLocalDp = false)
        val planA = layouterA.layoutRanges(fixtureA)
        assertEquals("plan A elastic at chosen line", expected, planA[elasticIndex].elasticPerMark, 0f)

        val fixtureB = "甲".repeat(1000) // no punctuation -> no elastic squeeze, many lines
        val cfgB = LayoutConfig(
            fontSize = emA,
            lineWidth = 100f,
            firstLineIndentEm = 0f,
            autoSpaceEm = 0f,
            align = TextAlign.START,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = false,
            minLastLineGlyphs = 0,
        )
        val layouterB = ParagraphLayouter(cfgB, metricsA(), allowLocalDp = false)
        val planB = layouterB.layoutRanges(fixtureB)
        assertTrue("second layout needs more lines than $elasticIndex: ${planB.size}", elasticIndex < planB.size)
        assertEquals("second paragraph must not use elastic at the chosen line", 0f, planB[elasticIndex].elasticPerMark, 0f)

        // Before L06 this read the shared thread scratch and returned plan B's 0f.
        assertEquals(
            "elastic decision must come from layouter A, not from the thread scratch",
            expected,
            layouterA.lastLineElastic(elasticIndex),
            0f,
        )

        // A third layout on a different font/width and a large paragraph must not change plan A.
        ParagraphLayouter(cfgB.copy(fontSize = emB, lineWidth = 300f), metricsB(), allowLocalDp = false)
            .countLines(repeated("甲，乙。丙；丁！", 600_000))
        assertEquals(
            "elastic decision from layouter A must survive scratch reallocation",
            expected,
            layouterA.lastLineElastic(elasticIndex),
            0f,
        )
    }
}
