package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.AnchorAffinity
import reader.layout.SourceRange

/**
 * F04 JVM contract: bidirectional projection mapping covers hidden indentation/controls,
 * collapsed blank runs, inserted user indentation and replacement groups. Mapping is monotonic
 * and legal; visible slices round-trip exactly; the whole replacement group maps back to all
 * its source units; inserted indentation maps to a zero-length source boundary with affinity;
 * "乙" bookmarks keep source offset 6; surrogate/ZWJ code units are never split.
 */
class SourceProjectionMapTest {
    @Test
    fun hiddenCollapsedInsertedRanges() {
        // 04 §6 example: "□□甲...乙" (7 UTF-16 units) -> "甲……乙"
        val source = "\u3000\u3000甲...乙"
        assertEquals(7, source.length)
        val map = SourceProjectionMapBuilder.build(
            source,
            0L,
            listOf(
                HideSource(0L, 2, RangeKind.HiddenIndent, AnchorAffinity.After),
                CopyVisible(2L, 1),
                ReplaceSource(3L, 3, "……"),
                CopyVisible(6L, 1),
            ),
        )
        assertEquals("甲……乙", map.projectedText)
        assertEquals(
            listOf(RangeKind.HiddenIndent, RangeKind.Visible, RangeKind.Replacement, RangeKind.Visible),
            map.runs.map { it.kind },
        )
        // Hidden indent [0,2) -> empty projected span.
        assertEquals(ProjectedRange(0, 0), map.projectedRangeFor(SourceRange(0L, 2L)))
        // Visible 甲 [2,3) -> [0,1), replacement [3,6) -> [1,3), visible 乙 [6,7) -> [3,4).
        assertEquals(ProjectedRange(0, 1), map.projectedRangeFor(SourceRange(2L, 3L)))
        assertEquals(ProjectedRange(1, 3), map.projectedRangeFor(SourceRange(3L, 6L)))
        assertEquals(ProjectedRange(3, 4), map.projectedRangeFor(SourceRange(6L, 7L)))
        assertEquals(ProjectedRange(0, 4), map.projectedRangeFor(SourceRange(0L, 7L)))
        // Whole replacement group maps back to all three source dots.
        assertEquals(SourceRange(3L, 6L), map.sourceRangeFor(ProjectedRange(1, 3)))
        assertEquals("……", map.projectedText.substring(1, 3))
        // 乙 bookmark always saves source offset 6.
        assertEquals(6L, map.sourceOffsetForProjected(3, AnchorAffinity.After))
        assertEquals(SourceRange(6L, 7L), map.sourceRangeFor(ProjectedRange(3, 4)))
        assertEquals(SourceRange(2L, 3L), map.sourceRangeFor(ProjectedRange(0, 1)))
        // Hidden source offsets snap to the nearest visible boundary.
        assertEquals(0, map.projectedOffsetForSource(0L, AnchorAffinity.After))
        assertEquals(0, map.projectedOffsetForSource(1L, AnchorAffinity.Before))
        assertEquals("projected offset 0 snaps to the first visible char at source 2", 2L, map.sourceOffsetForProjected(0, AnchorAffinity.After))
        assertEquals(7L, map.sourceOffsetForProjected(4, AnchorAffinity.After))

        // Monotonic and legal runs; visible content round-trips exactly.
        for ((a, b) in map.runs.zipWithNext()) {
            assertTrue(a.projectedStart <= b.projectedStart)
            assertTrue(a.sourceStart <= b.sourceStart)
            assertTrue(a.sourceStart >= 0L && a.sourceEndExclusive <= source.length.toLong())
        }
        for (run in map.runsOfKind(RangeKind.Visible)) {
            val projected = ProjectedRange(run.projectedStart, run.projectedEndExclusive)
            assertEquals(SourceRange(run.sourceStart, run.sourceEndExclusive), map.sourceRangeFor(projected))
            assertEquals(
                map.projectedText.substring(run.projectedStart, run.projectedEndExclusive),
                source.substring(run.sourceStart.toInt(), run.sourceEndExclusive.toInt()),
            )
        }

        // Inserted user indent + hidden control + hidden trailing whitespace.
        val bodySource = "\u3000\u3000甲\u0001乙  "
        val body = SourceProjectionMapBuilder.build(
            bodySource,
            0L,
            listOf(
                HideSource(0L, 2, RangeKind.HiddenIndent, AnchorAffinity.After),
                InsertDisplay("\u3000\u3000", 2L, AnchorAffinity.After, RangeKind.InsertedIndent),
                CopyVisible(2L, 1),
                HideSource(3L, 1, RangeKind.HiddenControl, AnchorAffinity.After),
                CopyVisible(4L, 1),
                HideSource(5L, 2, RangeKind.HiddenIndent, AnchorAffinity.Before),
            ),
        )
        assertEquals("\u3000\u3000甲乙", body.projectedText)
        // Inserted indentation maps to a zero-length source boundary with its affinity.
        assertEquals(SourceRange(2L, 2L), body.sourceRangeFor(ProjectedRange(0, 2)))
        assertEquals(AnchorAffinity.After, body.sourceAffinityForProjected(0))
        assertEquals(2L, body.sourceOffsetForProjected(1, AnchorAffinity.After))
        // Hidden control [3,4) maps to an empty span at projected offset 3; 乙 follows it.
        assertEquals(ProjectedRange(3, 3), body.projectedRangeFor(SourceRange(3L, 4L)))
        assertEquals(3, body.projectedOffsetForSource(3L))
        assertEquals(SourceRange(4L, 5L), body.sourceRangeFor(ProjectedRange(3, 4)))
        // Trailing hidden whitespace [5,7) -> empty span at projected offset 4.
        assertEquals(ProjectedRange(4, 4), body.projectedRangeFor(SourceRange(5L, 7L)))
        assertEquals(4, body.projectedOffsetForSource(6L))
        assertEquals(0, body.projectedRangeFor(SourceRange(0L, 2L)).length)

        // Collapsed blank lines map to an empty span at the paragraph boundary.
        val collapsedSource = "甲段。\n\n\n\n乙段。"
        val collapsed = SourceProjectionMapBuilder.build(
            collapsedSource,
            0L,
            listOf(
                CopyVisible(0L, 3),
                CollapseBlank(3L, 4, AnchorAffinity.After),
                CopyVisible(7L, 3),
            ),
        )
        assertEquals("甲段。乙段。", collapsed.projectedText)
        assertEquals(ProjectedRange(3, 3), collapsed.projectedRangeFor(SourceRange(3L, 7L)))
        assertEquals(3, collapsed.projectedOffsetForSource(4L))
        assertEquals(SourceRange(7L, 8L), collapsed.sourceRangeFor(ProjectedRange(3, 4)))
        assertEquals(1, collapsed.runsOfKind(RangeKind.CollapsedBlank).size)

        // Surrogate pairs and ZWJ emoji clusters are mapped by code unit, never split.
        val emojiSource = "👩\u200D🚀书签"
        val emoji = SourceProjectionMapBuilder.build(
            emojiSource,
            0L,
            listOf(CopyVisible(0L, emojiSource.length.toLong().toInt())),
        )
        assertEquals(emojiSource, emoji.projectedText)
        assertEquals(ProjectedRange(0, 5), emoji.projectedRangeFor(SourceRange(0L, 5L)))
        assertEquals(SourceRange(0L, 5L), emoji.sourceRangeFor(ProjectedRange(0, 5)))
        assertEquals("👩\u200D🚀", emoji.projectedText.substring(0, 5))
        assertEquals(2L, emoji.sourceOffsetForProjected(2, AnchorAffinity.After))
        assertEquals(2, emoji.projectedOffsetForSource(2L, AnchorAffinity.Before))
        assertEquals(ProjectedRange(5, 7), emoji.projectedRangeFor(SourceRange(5L, 7L)))
        assertEquals(SourceRange(3L, 7L), emoji.sourceRangeFor(ProjectedRange(3, 7)))

        // A non-zero source baseline shifts every mapped source offset consistently.
        val shifted = SourceProjectionMapBuilder.build(
            source,
            50L,
            listOf(
                HideSource(50L, 2, RangeKind.HiddenIndent, AnchorAffinity.After),
                CopyVisible(52L, 1),
                ReplaceSource(53L, 3, "……"),
                CopyVisible(56L, 1),
            ),
        )
        assertEquals(ProjectedRange(1, 3), shifted.projectedRangeFor(SourceRange(53L, 56L)))
        assertEquals(SourceRange(53L, 56L), shifted.sourceRangeFor(ProjectedRange(1, 3)))
        assertEquals(56L, shifted.sourceOffsetForProjected(3, AnchorAffinity.After))
    }
}
