package com.shuli.reader.device

import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.AndroidFontMetrics
import reader.layout.DEFAULT_SCRATCH_BUDGET_BYTES
import reader.layout.GlyphMetrics
import reader.layout.LayoutCancelSignal
import reader.layout.LayoutConfig
import reader.layout.ParagraphLayouter
import reader.layout.TextAlign
import reader.layout.TextLine
import reader.layout.readerPaint
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger

/**
 * L06 device evidence (`concurrentLayoutsAreIsolated`): on a real Android runtime two real
 * fonts (serif/sans-serif through [AndroidFontMetrics]) and two measure widths are interleaved
 * on one thread and concurrently on worker threads. Every worker owns its own Paint, font
 * probe and paragraph scratch; only frozen [TextLine] results are published. Pages published
 * before scratch reuse/growth/shrink keep identical arrays, 1/2/4 workers with different
 * priorities and completion orders give the same breaks, and a 500k code-point paragraph on a
 * worker leaves the retained scratch under [DEFAULT_SCRATCH_BUDGET_BYTES] for a short chapter.
 * Cancelling a huge paragraph releases the oversized buffers as well.
 */
@RunWith(AndroidJUnit4::class)
class LayoutOwnershipDeviceTest {
    private val serifSize = 28f
    private val sansSize = 34f
    private val budget = DEFAULT_SCRATCH_BUDGET_BYTES

    private data class Key(
        val name: String,
        val metricsId: Int,
        val widthPx: Float,
        val title: Boolean = false,
    )

    private val keys = listOf(
        Key("serif-28-420", 0, 420f),
        Key("serif-28-300", 0, 300f),
        Key("sans-34-560", 1, 560f),
        Key("sans-34-380-title", 1, 380f, title = true),
    )

    /** Creates Paint + font probe resources; must be called on the thread that will use them. */
    private fun newMetrics(): Array<GlyphMetrics> = arrayOf(
        AndroidFontMetrics(readerPaint(serifSize, Typeface.SERIF)),
        AndroidFontMetrics(readerPaint(sansSize, Typeface.SANS_SERIF)),
    )

    private fun config(key: Key): LayoutConfig {
        val fontSize = if (key.metricsId == 0) serifSize else sansSize
        return LayoutConfig(
            fontSize = fontSize,
            lineWidth = key.widthPx,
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
        "short" to repeated("甲，乙。丙；丁！", 240),
        "long" to repeated(mixedUnit, 3_000),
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

    private fun references(metrics: Array<GlyphMetrics>): Map<Pair<String, Int>, List<LineView>> {
        val refs = HashMap<Pair<String, Int>, List<LineView>>()
        for (text in texts) {
            for ((ki, key) in keys.withIndex()) {
                val lines = ParagraphLayouter(config(key), metrics[key.metricsId]).layout(text.second)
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
        // Reference metrics are owned by the test thread and never touched by a worker.
        val referenceMetrics = newMetrics()
        val refs = references(referenceMetrics)

        // ---- 1) Same thread: interleave both real fonts and both widths; lines stay frozen.
        val published = ArrayList<Pair<List<TextLine>, List<LineView>>>()
        for (round in 0 until 2) {
            for (step in keys.indices) {
                val ki = (step + round) % keys.size
                val ti = (round + step) % texts.size
                val key = keys[ki]
                val lines = ParagraphLayouter(config(key), referenceMetrics[key.metricsId]).layout(texts[ti].second)
                val expected = refs.getValue(texts[ti].first to ki)
                val diff = differs(lines, expected)
                assertTrue("device same-thread interleave round=$round ${texts[ti].first}/${key.name}: $diff", diff == null)
                assertEquals(
                    "device same-thread breaks ${texts[ti].first}/${key.name}",
                    expectedBreaks(expected),
                    breakSignature(lines),
                )
                for ((index, pair) in published.withIndex()) {
                    val oldDiff = differs(pair.first, pair.second)
                    assertTrue("device published page $index changed during interleave: $oldDiff", oldDiff == null)
                }
                if (published.size < 4) published += lines to expected
                // Reuse the test thread scratch through a different font, width and text.
                val otherKi = (ki + 2) % keys.size
                val otherKey = keys[otherKi]
                assertEquals(
                    "device churn count ${texts[1 - ti].first}/${otherKey.name}",
                    refs.getValue(texts[1 - ti].first to otherKi).size,
                    ParagraphLayouter(config(otherKey), referenceMetrics[otherKey.metricsId]).countLines(texts[1 - ti].second),
                )
            }
        }
        // Grow the test thread's scratch, then lay out a short chapter and re-check old pages.
        val peakBefore = ParagraphLayouter.peakScratchBytes()
        val huge200k = repeated("甲，乙。丙；丁！", 200_000)
        val hugeCount = ParagraphLayouter(
            config(keys[0]), referenceMetrics[0], allowLocalDp = false,
        ).countLines(huge200k)
        val peakAfterHuge = ParagraphLayouter.peakScratchBytes()
        val retainedAfterHuge = ParagraphLayouter.retainedScratchBytes()
        val shortAfterHuge = ParagraphLayouter(config(keys[2]), referenceMetrics[1]).layout(texts[0].second)
        val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
        assertTrue("device 200k paragraph produced no lines", hugeCount > 0)
        assertTrue("device huge paragraph must grow the scratch: peak=$peakAfterHuge", peakAfterHuge > budget && peakAfterHuge > peakBefore)
        assertTrue("device retained after huge=$retainedAfterHuge exceeds budget=$budget", retainedAfterHuge <= budget)
        assertTrue("device short-after-huge retained=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
        val shortDiff = differs(shortAfterHuge, refs.getValue("short" to 2))
        assertTrue("device short chapter after huge differs: $shortDiff", shortDiff == null)
        for ((index, pair) in published.withIndex()) {
            val diff = differs(pair.first, pair.second)
            assertTrue("device published page $index changed after scratch shrink: $diff", diff == null)
        }
        println(
            "[L06-device] main-thread scratch: peakBefore=$peakBefore peakAfterHuge=$peakAfterHuge " +
                "retainedAfterHuge=$retainedAfterHuge retainedAfterShort=$retainedAfterShort budget=$budget",
        )

        // ---- 2) 2 and 4 workers: own Paint/font probes, priorities, reversed task order.
        val errors = Collections.synchronizedList(ArrayList<String>())
        val completionOrders = Collections.synchronizedList(ArrayList<List<Int>>())
        val runs = listOf(
            Triple(2, intArrayOf(Thread.MIN_PRIORITY, Thread.MAX_PRIORITY), false),
            Triple(4, intArrayOf(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY, Thread.MAX_PRIORITY, Thread.NORM_PRIORITY), false),
            Triple(4, intArrayOf(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY, Thread.MIN_PRIORITY, Thread.NORM_PRIORITY), true),
        )
        for ((threadCount, priorities, reversed) in runs) {
            runConcurrent(threadCount, priorities, reversed, refs, errors, completionOrders)
        }
        assertTrue("device concurrent isolation failures: ${errors.take(8)}", errors.isEmpty())
        println("[L06-device] workers 2/4 + priorities + reversed order: all breaks equal")

        // ---- 3) 500k code points on a worker, then a short chapter on the same worker.
        val stats = Collections.synchronizedList(ArrayList<String>())
        runOnWorker("l06-device-huge") {
            val before = ParagraphLayouter.retainedScratchBytes()
            val huge = repeated("甲，乙。丙；丁！", 500_000)
            val t0 = System.nanoTime()
            val count = ParagraphLayouter(
                config(keys[0]), newMetrics()[0], allowLocalDp = false,
            ).countLines(huge)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val retainedAfter = ParagraphLayouter.retainedScratchBytes()
            val peak = ParagraphLayouter.peakScratchBytes()
            val short = ParagraphLayouter(config(keys[2]), newMetrics()[1]).layout(texts[0].second)
            val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
            val diff = differs(short, refs.getValue("short" to 2))
            stats += "500k: before=$before peak=$peak retainedAfter=$retainedAfter retainedAfterShort=$retainedAfterShort lines=$count ms=$ms"
            assertTrue("device 500k paragraph produced no lines", count > 0)
            assertTrue("device 500k must grow the scratch above budget: peak=$peak", peak > budget)
            assertTrue("device 500k retainedAfter=$retainedAfter exceeds budget=$budget", retainedAfter <= budget)
            assertTrue("device short after 500k retained=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
            assertTrue("device short chapter after 500k differs: $diff", diff == null)
            assertEquals("device short after 500k breaks", expectedBreaks(refs.getValue("short" to 2)), breakSignature(short))
        }

        // ---- 4) Cancelling a huge paragraph releases its oversized buffers.
        runOnWorker("l06-device-cancel") {
            val huge = repeated("甲，乙。丙；丁！", 500_000)
            val checks = AtomicInteger(0)
            val signal = LayoutCancelSignal { checks.incrementAndGet() >= 200 }
            var cancelled = false
            try {
                ParagraphLayouter(
                    config(keys[0]), newMetrics()[0], allowLocalDp = false, cancelSignal = signal,
                ).countLines(huge)
            } catch (e: CancellationException) {
                cancelled = true
            }
            val retainedAfterCancel = ParagraphLayouter.retainedScratchBytes()
            val peak = ParagraphLayouter.peakScratchBytes()
            val short = ParagraphLayouter(config(keys[1]), newMetrics()[0]).layout(texts[0].second)
            val retainedAfterShort = ParagraphLayouter.retainedScratchBytes()
            val diff = differs(short, refs.getValue("short" to 1))
            stats += "cancel: checks=${checks.get()} peak=$peak retainedAfterCancel=$retainedAfterCancel retainedAfterShort=$retainedAfterShort"
            assertTrue("device cancelled 500k must throw CancellationException, checks=${checks.get()}", cancelled)
            assertTrue("device cancel checks=${checks.get()} must reach threshold", checks.get() >= 200)
            assertTrue("device cancelled layout must have grown the scratch: peak=$peak", peak > budget)
            assertTrue("device retained after cancel=$retainedAfterCancel exceeds budget=$budget", retainedAfterCancel <= budget)
            assertTrue("device short after cancel retained=$retainedAfterShort exceeds budget=$budget", retainedAfterShort <= budget)
            assertTrue("device short chapter after cancel differs: $diff", diff == null)
        }
        println("[L06-device] worker huge/cancel: ${stats.joinToString(" | ")}")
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
                    // Thread-exclusive Paint + AndroidFontMetrics: constructed and used on this worker only.
                    val ownMetrics = newMetrics()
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
                        if (retained > budget) {
                            errors += "threads=$threadCount task=$taskIndex retained=$retained exceeds budget"
                        }
                        // Reuse this worker's own scratch with another font, width and text.
                        val otherKi = (ki + 1) % keys.size
                        val otherKey = keys[otherKi]
                        ParagraphLayouter(config(otherKey), ownMetrics[otherKey.metricsId]).countLines(texts[1 - ti].second)
                        completed += taskIndex
                    }
                    val short = ParagraphLayouter(config(keys[2]), ownMetrics[1]).layout(texts[0].second)
                    val diff = differs(short, refs.getValue("short" to 2))
                    if (diff != null) errors += "threads=$threadCount device short chapter after long layouts: $diff"
                    val retained = ParagraphLayouter.retainedScratchBytes()
                    if (retained > budget) {
                        errors += "threads=$threadCount retained=$retained after short chapter exceeds budget"
                    }
                } catch (t: Throwable) {
                    synchronized(errors) {
                        errors += "threads=$threadCount worker=$index threw ${t::class.java.name}: ${t.message}"
                    }
                }
            }, "l06-device-worker-$threadCount-$index").also { it.priority = priorities[index % priorities.size] }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join(180_000) }
        for (worker in workers) {
            if (worker.isAlive) errors += "threads=$threadCount worker ${worker.name} did not finish"
        }
        synchronized(completed) { completionOrders += completed.toList() }
        val retainedHere = ParagraphLayouter.retainedScratchBytes()
        if (retainedHere > budget) {
            errors += "device test thread scratch grew to $retainedHere after worker layouts"
        }
    }
}
