package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L04 JVM contract (`longParagraphIndependentOfReadSize`):
 * - 599/600/601 code points: v2's code-point threshold decides the ordinary path vs bounded
 *   greedy; ordinary paragraphs keep the whole v2 algorithm (including local DP at <=600).
 * - longer paragraphs are laid out by a bounded window that emits lines incrementally, carries
 *   word/punctuation-parity state across windows and keeps the last two lines pending so the
 *   real paragraph-end repair is applied only at finish.
 * - line ranges are identical for any read/chunk boundary and match a full greedy reference.
 */
class StreamingLineTest {
    private val em = 20f

    private fun metrics(): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            cp == 0x200D || cp == 0x200C || cp == 0x2060 -> 0f
            cp in 0xFE00..0xFE0F -> 0f
            cp in 0x0300..0x036F -> 0f
            cp > 0xFFFF -> em
            else -> em
        }
    }

    private fun config(widthEm: Float = 20f, indentEm: Float = 2f) = LayoutConfig(
        fontSize = em,
        lineWidth = widthEm * em,
        firstLineIndentEm = indentEm,
        autoSpaceEm = 0.25f,
        letterSpacingEm = 0f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        autoSpaceNumberUnits = true,
        minLastLineGlyphs = 2,
        allowShortAsciiBreak = true,
    )

    private fun reference(text: CharSequence, cfg: LayoutConfig, ordinary: Boolean): List<ParagraphLineRange> {
        val layouter = ParagraphLayouter(cfg, metrics(), allowLocalDp = ordinary)
        return layouter.layout(text).mapIndexed { index, line ->
            ParagraphLineRange(
                startOffset = line.startOffset,
                endOffset = line.endOffset,
                hangOffset = if (line.hangIndex >= 0) line.offsets[line.hangIndex] else -1,
                lineIndex = index,
                isParagraphEnd = line.isParagraphEnd,
                isFirstLine = index == 0,
            )
        }
    }

    private fun feed(
        text: CharSequence,
        cfg: LayoutConfig,
        chunkSize: Int,
        windowCodePoints: Int,
    ): StreamingParagraphLayouter {
        val layouter = StreamingParagraphLayouter(cfg, metrics(), windowCodePoints = windowCodePoints)
        var at = 0
        while (at < text.length) {
            val end = minOf(text.length, at + chunkSize)
            layouter.append(text.subSequence(at, end))
            at = end
        }
        layouter.finish()
        return layouter
    }

    private fun repeated(unit: String, codePoints: Int): String {
        val sb = StringBuilder(codePoints + unit.length * 2)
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

    private fun assertRanges(
        label: String,
        text: CharSequence,
        expected: List<ParagraphLineRange>,
        actual: List<ParagraphLineRange>,
    ) {
        assertEquals("$label line count", expected.size, actual.size)
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            assertEquals("$label line $i start", e.startOffset, a.startOffset)
            assertEquals("$label line $i end", e.endOffset, a.endOffset)
            assertEquals("$label line $i hang", e.hangOffset, a.hangOffset)
            assertEquals("$label line $i index", e.lineIndex, a.lineIndex)
            assertEquals("$label line $i end flag", e.isParagraphEnd, a.isParagraphEnd)
            assertEquals("$label line $i first flag", e.isFirstLine, a.isFirstLine)
        }
        var cursor = 0
        for (i in actual.indices) {
            val line = actual[i]
            assertEquals("$label line $i start must be contiguous", cursor, line.startOffset)
            assertTrue("$label line $i must advance", line.endOffset > line.startOffset)
            assertEquals("$label line $i index", i, line.lineIndex)
            assertEquals("$label line $i first flag", i == 0, line.isFirstLine)
            assertEquals(
                "$label line $i paragraph-end flag belongs to the last line only",
                i == actual.size - 1,
                line.isParagraphEnd,
            )
            cursor = line.endOffset
        }
        assertEquals("$label covers the whole paragraph", text.length, cursor)
    }

    @Test
    fun longParagraphIndependentOfReadSize() {
        // 599/600/601: the v2 code-point threshold decides ordinary vs bounded greedy.
        for (size in listOf(599, 600, 601)) {
            val cfg = config()
            val text = repeated("甲，乙。丙；丁！", size)
            assertEquals(size, text.codePointCount(0, text.length))
            val ordinary = size <= MAX_DP_GLYPHS
            val expected = reference(text, cfg, ordinary = ordinary)
            for (chunk in listOf(1, 7, 257, 4096, text.length)) {
                val stream = feed(text, cfg, chunk, windowCodePoints = 128)
                assertRanges("size=$size chunk=$chunk", text, expected, stream.lines)
                assertEquals(
                    "size=$size chunk=$chunk path",
                    if (ordinary) ParagraphLayoutPath.ORDINARY else ParagraphLayoutPath.BOUNDED_GREEDY,
                    stream.path,
                )
                if (!ordinary) {
                    assertTrue("size=$size chunk=$chunk must emit before finish", stream.linesEmittedBeforeFinish > 0)
                }
                // Before the >600 code-point threshold is known, at most 601 code points must be
                // buffered; after that the selected window bounds the working set.
                val budget = maxOf(stream.windowCodePoints, MAX_DP_GLYPHS + 1)
                assertTrue(
                    "size=$size chunk=$chunk bounded working set peak=${stream.peakBufferedCodePoints} budget=$budget",
                    stream.peakBufferedCodePoints <= budget + 8,
                )
            }
        }

        // Large paragraphs across patterns, window sizes and read boundaries: line ranges match
        // the full greedy reference (allowLocalDp=false, same as v2 for >600 code points).
        val patterns = listOf(
            "dense" to repeated("甲，乙。丙；丁！", 10_000),
            "plain" to repeated("甲乙丙丁", 10_000),
            "latin" to repeated("abcdefghijklmnopqrstuvwxyz0123456789", 10_000),
            "combining" to repeated("e\u0301", 10_000),
            "emoji" to repeated("👩\u200D🚀", 10_000),
            "dashes" to "——".repeat(5_000),
            "ellipsis" to "……".repeat(5_000),
        )
        for ((name, text) in patterns) {
            val cfg = config()
            val expected = reference(text, cfg, ordinary = false)
            var baseline: List<ParagraphLineRange>? = null
            for (window in listOf(256, 1024)) {
                for (chunk in listOf(1, 13, 1024, 65_536)) {
                    val stream = feed(text, cfg, chunk, windowCodePoints = window)
                    assertRanges("$name window=$window chunk=$chunk", text, expected, stream.lines)
                    assertEquals(ParagraphLayoutPath.BOUNDED_GREEDY, stream.path)
                    assertTrue(
                        "$name window=$window chunk=$chunk must stream before finish",
                        stream.linesEmittedBeforeFinish > 0,
                    )
                    val windowBudget = maxOf(window, MAX_DP_GLYPHS + 1)
                    assertTrue(
                        "$name window=$window chunk=$chunk peak=${stream.peakBufferedCodePoints}",
                        stream.peakBufferedCodePoints <= windowBudget + 8,
                    )
                    assertTrue(
                        "$name window=$window chunk=$chunk working set peak=${stream.peakWorkingCodePoints}",
                        stream.peakWorkingCodePoints <= windowBudget + 130,
                    )
                    if (baseline == null) baseline = stream.lines else assertEquals(baseline, stream.lines)
                }
            }
        }

        // Real paragraph-end repair on a long paragraph: 601 glyphs at 10 glyphs per line leaves
        // one orphan; the bounded path must pull one glyph from the previous line into the last.
        run {
            val cfg = config(widthEm = 10f, indentEm = 0f)
            val text = "甲".repeat(601)
            val expected = reference(text, cfg, ordinary = false)
            assertEquals(listOf(10, 9, 2), expected.takeLast(3).map { it.endOffset - it.startOffset })
            for (chunk in listOf(1, 17, 601)) {
                val stream = feed(text, cfg, chunk, windowCodePoints = 256)
                assertRanges("repair chunk=$chunk", text, expected, stream.lines)
                assertEquals(listOf(10, 9, 2), stream.lines.takeLast(3).map { it.endOffset - it.startOffset })
            }
            // 600 stays on the ordinary path and is allowed to use the v2 local DP.
            val ordinaryText = "甲".repeat(600)
            val ordinaryExpected = reference(ordinaryText, cfg, ordinary = true)
            val ordinaryStream = feed(ordinaryText, cfg, 23, windowCodePoints = 256)
            assertRanges("600 ordinary", ordinaryText, ordinaryExpected, ordinaryStream.lines)
            assertEquals(ParagraphLayoutPath.ORDINARY, ordinaryStream.path)
        }

        // 500k / 2M: bounded working set and chunk independence without materialising whole
        // paragraph line arrays inside the streaming engine.
        val hugeCases = listOf(
            "500k-latin" to repeated("abcdefghijklmnopqrstuvwxyz0123456789", 500_000),
            "2m-plain" to repeated("甲乙丙丁", 2_000_000),
        )
        for ((name, text) in hugeCases) {
            val cfg = config()
            val started = System.nanoTime()
            val expected = reference(text, cfg, ordinary = false)
            val referenceMs = (System.nanoTime() - started) / 1_000_000
            val window = 4096
            var previous: List<ParagraphLineRange>? = null
            for (chunk in listOf(4096, 65_536, 131_072)) {
                val t0 = System.nanoTime()
                val stream = feed(text, cfg, chunk, windowCodePoints = window)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                assertRanges("$name chunk=$chunk", text, expected, stream.lines)
                assertEquals(ParagraphLayoutPath.BOUNDED_GREEDY, stream.path)
                assertTrue("$name emits before finish", stream.linesEmittedBeforeFinish > 0)
                assertTrue(
                    "$name peak=${stream.peakBufferedCodePoints} budget=$window",
                    stream.peakBufferedCodePoints <= window + 8,
                )
                assertTrue(
                    "$name working peak=${stream.peakWorkingCodePoints}",
                    stream.peakWorkingCodePoints <= window + 130,
                )
                if (previous == null) previous = stream.lines else assertEquals(previous, stream.lines)
                println(
                    "[L04] $name chunk=$chunk codePoints=${text.codePointCount(0, text.length)} " +
                        "lines=${stream.lines.size} peakBuffered=${stream.peakBufferedCodePoints} " +
                        "peakWorking=${stream.peakWorkingCodePoints} window=$window streamMs=$elapsedMs " +
                        "fullReferenceMs=$referenceMs",
                )
            }
        }

        println("[L04] criteria satisfied: 599/600/601 routing, 10k pattern matrix, 500k/2M bounded windows")
    }
}
