package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P04 JVM contract (`checkpointReplayEqualsSequential`):
 * a stable page boundary stores the chapter-local page index, paragraph/line cursor, relative
 * source position, safe replay point, pending tail lines and a versioned layout key. Replaying
 * from a serialized/reopened checkpoint must reproduce every subsequent page start of the
 * sequential chapter layout, including pages that begin inside a giant paragraph (first-line
 * indent, punctuation parity, tail repair and intra-paragraph line numbering preserved).
 * Page-number-only or line-count-only data must never guess a character position.
 */
class CheckpointReplayTest {
    private val em = 20f

    private fun metrics() = PageMetrics(
        pageHeight = 50f,
        lineHeight = 10f,
        paragraphSpacing = 4f,
        titleLineHeight = 12f,
        titleSpacingAfter = 6f,
        widowOrphanControl = true,
    )

    private fun metricsFor() = GlyphMetrics.fixed(em) { cp ->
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

    private fun bodyConfig() = LayoutConfig(
        fontSize = em,
        lineWidth = 20f * em,
        firstLineIndentEm = 2f,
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

    private fun titleConfig() = bodyConfig().copy(firstLineIndentEm = 0f, align = TextAlign.START)

    private fun repeated(unit: String, times: Int): String {
        val sb = StringBuilder(unit.length * times)
        repeat(times) { sb.append(unit) }
        return sb.toString()
    }

    private fun codePoints(text: String): Int = text.codePointCount(0, text.length)

    private fun document(): ChapterReplayDocument {
        val giant = repeated("甲，乙——丙……丁abcdefghijklmnopqrstuvwxyz0123456789", 150) +
            "甲".repeat(101)
        assertTrue(codePoints(giant) > MAX_DP_GLYPHS)
        val secondGiant = repeated("e\u0301👩\u200D🚀甲乙", 300)
        assertTrue(codePoints(secondGiant) > MAX_DP_GLYPHS)
        return ChapterReplayDocument(
            chapterId = "ch-replay",
            key = ReplayLayoutKey(
                textRevision = "rev-7",
                structureRevision = "st-3",
                layoutKey = "body=20|w=400|indent=2",
            ),
            paragraphs = listOf(
                ChapterParagraph("第一章 起点", isTitle = true),
                ChapterParagraph(giant),
                ChapterParagraph(secondGiant),
                ChapterParagraph("短段一。"),
                ChapterParagraph("短段二尾。"),
            ),
        )
    }

    private fun chapterEnd(doc: ChapterReplayDocument): Int =
        doc.paragraphs.sumOf { it.text.length } + (doc.paragraphs.size - 1)

    private fun Success(outcome: ReplayOutcome): ReplayOutcome.Success {
        assertTrue("expected Success but was $outcome", outcome is ReplayOutcome.Success)
        return outcome as ReplayOutcome.Success
    }

    @Test
    fun checkpointReplayEqualsSequential() {
        val doc = document()
        val pager = ChapterReplayPager(
            bodyConfig = bodyConfig(),
            titleConfig = titleConfig(),
            metrics = metrics(),
            metricsSource = metricsFor(),
            windowCodePoints = 512,
        )
        val result = pager.paginate(doc)
        val giantParagraph = 1
        assertTrue("chapter must produce many pages: ${result.pageCount}", result.pageCount >= 8)
        assertTrue("giant paragraph must have many lines", result.linePlans[giantParagraph].size >= 100)
        assertTrue("giant paragraph must span multiple pages",
            result.pages.count { it.startParagraph == giantParagraph } >= 4)
        assertEquals(0, result.pages.first().sourceStart)
        assertEquals(chapterEnd(doc), result.pages.last().sourceEnd)
        for (i in 0 until result.pageCount) {
            assertEquals("page index $i", i, result.pages[i].pageIndex)
            if (i > 0) {
                assertEquals(
                    "page $i starts at previous page ownership end",
                    result.pages[i - 1].sourceEnd,
                    result.pages[i].sourceStart,
                )
                assertTrue(result.pages[i].sourceStart > result.pages[i - 1].sourceStart)
            }
            val cp = result.checkpointForPage(i)
            assertNotNull(cp)
            cp!!
            assertEquals("checkpoint page $i", i, cp.pageIndex)
            assertEquals("checkpoint source page $i", result.pages[i].sourceStart, cp.sourceOffset)
            assertEquals("checkpoint paragraph page $i", result.pages[i].startParagraph, cp.paragraphIndex)
            assertEquals("checkpoint line page $i", result.pages[i].startLine, cp.lineInParagraph)
            assertEquals("checkpoint chapter", doc.chapterId, cp.chapterId)
            assertEquals("checkpoint key", doc.key, cp.key)
            assertEquals("checkpoint pending tail <=2", cp.pendingTail.size <= minOf(2, cp.lineInParagraph), true)
            val plan = result.linePlans[cp.paragraphIndex]
            val expectedTail = plan.subList(maxOf(0, cp.lineInParagraph - 2), cp.lineInParagraph)
            assertEquals("pending tail for page $i", expectedTail, cp.pendingTail)
        }

        // Every checkpoint survives encode/decode (reopen) and replays all following page starts
        // exactly; replay starts from the checkpoint's cursor instead of reusing sequential pages.
        var replayedMidGiant = 0
        var replayNanos = 0L
        for (i in result.pages.indices) {
            val original = result.checkpointForPage(i)!!
            val reopened = CheckpointCodec.decode(CheckpointCodec.encode(original))
            assertEquals("codec round trip page $i", original, reopened)
            val t0 = System.nanoTime()
            val replay = Success(pager.replay(doc, reopened))
            replayNanos += System.nanoTime() - t0
            assertEquals("replay chapter $i", doc.chapterId, replay.chapterId)
            assertEquals("replay first page $i", i, replay.fromPage)
            assertEquals("replay page count $i", result.pageCount - i, replay.pages.size)
            for (k in replay.pages.indices) {
                val expected = result.pages[i + k]
                val actual = replay.pages[k]
                assertEquals("replay page ${i + k} index", expected.pageIndex, actual.pageIndex)
                assertEquals("replay page ${i + k} source start", expected.sourceStart, actual.sourceStart)
                assertEquals("replay page ${i + k} source end", expected.sourceEnd, actual.sourceEnd)
                assertEquals("replay page ${i + k} start paragraph", expected.startParagraph, actual.startParagraph)
                assertEquals("replay page ${i + k} start line", expected.startLine, actual.startLine)
                assertEquals("replay page ${i + k} line refs", expected.lines, actual.lines)
            }
            // A page start inside a giant paragraph carries the full resume state.
            if (original.paragraphIndex == giantParagraph && original.lineInParagraph > 0) {
                replayedMidGiant++
                assertTrue("mid-giant page $i must store a line cursor", original.lineInParagraph > 0)
                assertEquals("safe replay point is paragraph start", result.paragraphStarts[giantParagraph], original.safeReplayOffset)
                assertTrue("mid-giant page $i must store a pending tail", original.pendingTail.isNotEmpty())
                assertTrue("punctuation parity in 0..1", original.punctuationRunParity in 0..1)
                assertTrue("first line already consumed", original.firstLineConsumed)
                assertNotNull("open paragraph state", original.openParagraph)
            }
        }
        assertTrue("there must be pages starting mid-giant-paragraph", replayedMidGiant >= 3)

        // Page-number and source-position predecessor lookup.
        for (i in result.pages.indices) {
            val start = result.pages[i].sourceStart
            val byStart = result.checkpointAtOrBeforeSource(start)
            assertEquals("checkpoint at page $i start", i, byStart?.pageIndex)
            val inside = start + (result.pages[i].sourceEnd - start) / 2
            assertEquals("predecessor inside page $i", i, result.checkpointAtOrBeforeSource(inside)?.pageIndex)
            assertNull("no predecessor before book start", result.checkpointAtOrBeforeSource(-1))
        }

        // Line-count-only data must request a plan/replay and must not fabricate a char position.
        val lineOnly = result.lineCountOnlyLookup(giantParagraph, 37)
        assertTrue("line count only must not be exact", lineOnly is ReplayLookup.NeedsPlan)
        assertTrue((lineOnly as ReplayLookup.NeedsPlan).reason.isNotBlank())

        // Red/negative cases: an incomplete or corrupted resume state is rejected instead of
        // silently producing shifted page starts; a different layout key/version is stale.
        val midGiantPage = result.pages.indexOfFirst { it.startParagraph == giantParagraph && it.startLine > 0 }
        assertTrue(midGiantPage >= 0)
        val valid = result.checkpointForPage(midGiantPage)!!
        val zeroCursor = valid.copy(
            lineInParagraph = 0,
            sourceOffset = result.paragraphStarts[giantParagraph],
            pendingTail = emptyList(),
            punctuationRunParity = 0,
            latinTokenLength = 0,
        )
        val zeroOutcome = pager.replay(doc, zeroCursor)
        assertTrue("a valid paragraph-start checkpoint must replay", zeroOutcome is ReplayOutcome.Success)
        val zeroReplay = zeroOutcome as ReplayOutcome.Success
        assertEquals(result.paragraphStarts[giantParagraph], zeroReplay.pages.first().sourceStart)
        assertTrue(
            "dropping the line cursor/state must change the replayed page start",
            zeroReplay.pages.first().sourceStart != valid.sourceOffset,
        )
        val noSource = valid.copy(sourceOffset = -1)
        assertTrue("missing source offset must mismatch", pager.replay(doc, noSource) is ReplayOutcome.Mismatch)
        val wrongTail = valid.copy(pendingTail = listOf(ParagraphLineRange(0, 1, -1, 0, false, true)))
        assertTrue("wrong pending tail must mismatch", pager.replay(doc, wrongTail) is ReplayOutcome.Mismatch)
        assertTrue("layout key change must be stale",
            pager.replay(doc, valid.copy(key = valid.key.copy(layoutKey = "other"))) is ReplayOutcome.Stale)
        assertTrue("text revision change must be stale",
            pager.replay(doc, valid.copy(key = valid.key.copy(textRevision = "rev-8"))) is ReplayOutcome.Stale)
        assertTrue("format version change must be stale",
            pager.replay(doc, valid.copy(version = 999)) is ReplayOutcome.Stale)
        assertTrue("chapter change must be stale",
            pager.replay(doc, valid.copy(chapterId = "other")) is ReplayOutcome.Stale)

        // Replay from a mid-giant checkpoint reports the same page starts as a fresh sequential
        // run of the tail of the chapter, which we also check against the complete run.
        val replayMid = Success(pager.replay(doc, valid))
        assertEquals(result.pageCount - midGiantPage, replayMid.pages.size)
        assertEquals(result.pages[midGiantPage].sourceStart, replayMid.pages.first().sourceStart)
        assertEquals(result.pages.last().sourceStart, replayMid.pages.last().sourceStart)

        // The checkpointed page's source end/start must be usable for page down/navigation.
        assertTrue(result.pages[midGiantPage].sourceEnd > result.pages[midGiantPage].sourceStart)
        assertFalse(result.pages.any { it.sourceEnd <= it.sourceStart })

        println(
            "[P04] pages=${result.pageCount} giantLines=${result.linePlans[giantParagraph].size} " +
                "midGiantPages=$replayedMidGiant replayAllMs=${replayNanos / 1_000_000} " +
                "checkpoints=${result.checkpoints.size}",
        )
    }
}
