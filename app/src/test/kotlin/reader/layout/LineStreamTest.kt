package reader.layout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L05 JVM contract (`countPlanAndDrawUseSameBreaks`):
 * one line stream drives three consumers — a full line-count summary, a recoverable line-end
 * plan and visible [TextLine] materialisation. Counting never materialises hit boxes, the
 * plan replays the exact lines without re-breaking, an unfinished/open segment is never
 * marked exact, and body and title paragraphs use the same stream.
 */
class LineStreamTest {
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

    private fun config(widthEm: Float = 20f, title: Boolean = false) = LayoutConfig(
        fontSize = em,
        lineWidth = widthEm * em,
        firstLineIndentEm = if (title) 0f else 2f,
        autoSpaceEm = 0.25f,
        align = if (title) TextAlign.START else TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
        allowShortAsciiBreak = true,
    )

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

    private fun cpCount(text: CharSequence): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            i += if (c in '\uD800'..'\uDBFF' && i + 1 < text.length && text[i + 1] in '\uDC00'..'\uDFFF') 2 else 1
            count++
        }
        return count
    }

    private data class Core(
        val start: Int,
        val end: Int,
        val hang: Int,
        val index: Int,
        val first: Boolean,
        val endOfParagraph: Boolean,
    )

    private fun core(r: ParagraphLineRange) = Core(
        r.startOffset, r.endOffset, r.hangOffset, r.lineIndex, r.isFirstLine, r.isParagraphEnd,
    )

    private fun reference(text: CharSequence, cfg: LayoutConfig): List<Core> {
        val ordinary = cpCount(text) <= MAX_DP_GLYPHS
        return ParagraphLayouter(cfg, metrics(), allowLocalDp = ordinary).layout(text).mapIndexed { index, line ->
            Core(
                start = line.startOffset,
                end = line.endOffset,
                hang = if (line.hangIndex >= 0) line.offsets[line.hangIndex] else -1,
                index = index,
                first = index == 0,
                endOfParagraph = line.isParagraphEnd,
            )
        }
    }

    private fun feed(
        session: ParagraphLineStreamSession,
        text: CharSequence,
        chunk: Int,
    ) {
        var at = 0
        while (at < text.length) {
            val end = minOf(text.length, at + chunk)
            session.append(text.subSequence(at, end))
            at = end
        }
    }

    @Test
    fun countPlanAndDrawUseSameBreaks() {
        val bodyLong = repeated("甲，乙。丙；丁！", 10_000)
        val bodyShort = repeated("甲，乙。丙；丁！", 300)
        val titleLong = repeated("第一章 少年甲乙丙丁", 1_000)
        val titleShort = repeated("序言：甲乙丙丁", 100)
        val cases = listOf(
            Triple("body-long", bodyLong, config()),
            Triple("body-short", bodyShort, config()),
            Triple("title-long", titleLong, config(title = true)),
            Triple("title-short", titleShort, config(title = true)),
        )

        for ((name, text, cfg) in cases) {
            val isTitle = name.startsWith("title")
            val expected = reference(text, cfg)
            val ordinary = cpCount(text) <= MAX_DP_GLYPHS

            // 1) count-only consumer: never receives or materialises hit boxes.
            val countSink = LineCountSink()
            val countSession = ParagraphLineStreamSession(
                cfg = cfg,
                metrics = metrics(),
                paragraphId = 11,
                isTitle = isTitle,
                sink = countSink,
                windowCodePoints = 512,
            )
            feed(countSession, text, chunk = 7)
            val open = countSession.openSummary()
            assertFalse("$name open summary must not be complete", open.complete)
            assertFalse("$name open summary must not claim exact count", open.exactCount)
            val countSummary = countSession.finish()
            assertTrue("$name count summary complete", countSummary.complete)
            assertTrue("$name count summary exact", countSummary.exactCount)
            assertEquals("$name count summary paragraph", 11, countSummary.paragraphId)
            assertEquals("$name count summary title", isTitle, countSummary.isTitle)
            assertEquals("$name count equals distinct breaks", expected.size, countSummary.lineCount)
            assertEquals(expected.size, countSink.lineCount)
            assertEquals("$name count consumer materialises no TextLine", 0, countSession.displayLines.size)
            assertEquals("$name count has no hit boxes", 0, countSession.materializedLineCount)
            assertEquals("$name long-path flag", !ordinary, countSummary.longPath)

            // 2) plan consumer: recovers exact line ends and replays visible lines without re-breaking.
            val planSink = LinePlanSink()
            val planSession = ParagraphLineStreamSession(
                cfg = cfg,
                metrics = metrics(),
                paragraphId = 12,
                isTitle = isTitle,
                sink = planSink,
                windowCodePoints = 512,
            )
            feed(planSession, text, chunk = 13)
            val planSummary = planSession.finish()
            val plan = planSink.toPlan(paragraphId = 12, isTitle = isTitle, summary = planSummary)
            assertEquals("$name plan line count", expected.size, plan.lineCount)
            assertEquals("$name plan matches distinct breaks", expected, plan.lines.map(::core))
            assertEquals("$name plan consumer materialises no TextLine", 0, planSession.displayLines.size)
            assertTrue("$name plan complete", plan.complete && plan.exactCount)
            assertEquals("$name plan long path", !ordinary, plan.longPath)

            val visible = if (plan.lineCount >= 6) 2..4 else 0 until minOf(plan.lineCount, 2)
            val materialised = plan.materialize(text, cfg, metrics(), visible)
            assertEquals("$name replay only requested lines", visible.count(), materialised.size)
            val full = ParagraphLayouter(cfg, metrics()).layout(text)
            val visibleList = visible.toList()
            for ((offset, line) in materialised.withIndex()) {
                val index = visibleList[offset]
                val referenceLine = full[index]
                assertEquals("$name replay line $index start", referenceLine.startOffset, line.startOffset)
                assertEquals("$name replay line $index end", referenceLine.endOffset, line.endOffset)
                assertArrayEquals("$name replay line $index offsets", referenceLine.offsets, line.offsets)
                assertArrayEquals("$name replay line $index boxes", referenceLine.boxLeft, line.boxLeft, 0.001f)
                assertArrayEquals("$name replay line $index widths", referenceLine.widths, line.widths, 0.001f)
                assertArrayEquals("$name replay line $index draws", referenceLine.drawLeft, line.drawLeft, 0.001f)
                assertArrayEquals(
                    "$name replay line $index squeeze left",
                    referenceLine.squeezeLeft, line.squeezeLeft, 0.001f,
                )
                assertArrayEquals(
                    "$name replay line $index squeeze right",
                    referenceLine.squeezeRight, line.squeezeRight, 0.001f,
                )
                assertArrayEquals("$name replay line $index auto gaps", referenceLine.autoGap, line.autoGap, 0.001f)
            }

            // 3) display consumer: the same breaks, but only the visible line range is materialised.
            val displaySession = ParagraphLineStreamSession(
                cfg = cfg,
                metrics = metrics(),
                paragraphId = 13,
                isTitle = isTitle,
                sink = LineCountSink(),
                windowCodePoints = 512,
                visibleLines = visible,
            )
            feed(displaySession, text, chunk = 257)
            val displaySummary = displaySession.finish()
            assertEquals("$name display count equals distinct breaks", expected.size, displaySummary.lineCount)
            assertEquals("$name display materialises only visible range", visible.count(), displaySession.displayLines.size)
            assertEquals(visible.count(), displaySession.materializedLineCount)
            assertTrue("$name display ranges match plan", displaySession.displayLines.all { it.offsets.isNotEmpty() })
            for ((offset, line) in displaySession.displayLines.withIndex()) {
                val index = visibleList[offset]
                val expectedLine = full[index]
                assertArrayEquals("$name display line $index offsets", expectedLine.offsets, line.offsets)
                assertArrayEquals("$name display line $index widths", expectedLine.widths, line.widths, 0.001f)
                assertTrue("$name display line $index has hit boxes", line.boxLeft.size == line.codePoints.size)
            }
            assertTrue(
                "$name display hit boxes are not shared with count consumer",
                displaySession.materializedLineCount > countSession.materializedLineCount,
            )
        }

        // Plan replay must actually use the recorded line ends, not re-break: corrupting one
        // recorded end changes the materialised line end accordingly.
        run {
            val cfg = config()
            val text = bodyLong
            val sink = LinePlanSink()
            val session = ParagraphLineStreamSession(cfg, metrics(), 1, false, sink, windowCodePoints = 1024)
            feed(session, text, chunk = 100)
            val summary = session.finish()
            val plan = sink.toPlan(1, false, summary)
            val original = plan.lines[3]
            val broken = plan.lines.toMutableList()
            broken[3] = original.copy(endOffset = original.endOffset - 1)
            val corrupted = plan.copy(lines = broken)
            val replayed = corrupted.materialize(text, cfg, metrics(), 3..3).single()
            assertEquals(original.endOffset - 1, replayed.endOffset)
            assertTrue(replayed.endOffset < original.endOffset)
            assertTrue("one-char corruption must not change count", plan.lineCount == corrupted.lineCount)
        }

        // An open segment (not finished) is never exact, even when the prefix so far is ordinary.
        run {
            val cfg = config()
            val text = repeated("甲乙丙丁", 400)
            val session = ParagraphLineStreamSession(
                cfg, metrics(), 5, false, LineCountSink(), windowCodePoints = 256,
            )
            session.append(text.substring(0, 100))
            val open = session.openSummary()
            assertFalse(open.complete)
            assertFalse(open.exactCount)
            session.append(text.substring(100))
            val sealed = session.finish()
            assertTrue(sealed.complete)
            assertTrue(sealed.exactCount)
            assertEquals(reference(text, cfg).size, sealed.lineCount)
        }

        // 100k paragraph: counting, plan and a visible slice agree, and the display path only
        // materialises the slice while count-only keeps zero TextLines.
        run {
            val cfg = config()
            val text = repeated("甲乙，丙丁。", 100_000)
            val expected = reference(text, cfg)
            val t0 = System.nanoTime()
            val countSession = ParagraphLineStreamSession(
                cfg, metrics(), 7, false, LineCountSink(), windowCodePoints = 2048,
            )
            feed(countSession, text, chunk = 4096)
            val countSummary = countSession.finish()
            val countMs = (System.nanoTime() - t0) / 1_000_000
            val planSink = LinePlanSink()
            val planSession = ParagraphLineStreamSession(cfg, metrics(), 7, false, planSink, windowCodePoints = 2048)
            feed(planSession, text, chunk = 65_536)
            val planSummary = planSession.finish()
            val plan = planSink.toPlan(7, false, planSummary)
            val displaySession = ParagraphLineStreamSession(
                cfg, metrics(), 7, false, LineCountSink(), windowCodePoints = 2048,
                visibleLines = 50..53,
            )
            feed(displaySession, text, chunk = 65_536)
            displaySession.finish()
            assertEquals(expected.size, countSummary.lineCount)
            assertEquals(expected.size, plan.lineCount)
            assertEquals(4, displaySession.displayLines.size)
            assertTrue(countSession.displayLines.isEmpty())
            assertTrue(planSession.displayLines.isEmpty())
            val full = ParagraphLayouter(cfg, metrics(), allowLocalDp = false).layout(text)
            for ((offset, line) in displaySession.displayLines.withIndex()) {
                assertArrayEquals(full[50 + offset].offsets, line.offsets)
            }
            println(
                "[L05] 100k codePoints lines=${expected.size} countMs=$countMs " +
                    "displayLines=${displaySession.displayLines.size} countMaterialised=${countSession.materializedLineCount}",
            )
        }

        println("[L05] criteria satisfied: count == plan == display breaks, open summary not exact, body/title replayable")
    }
}
