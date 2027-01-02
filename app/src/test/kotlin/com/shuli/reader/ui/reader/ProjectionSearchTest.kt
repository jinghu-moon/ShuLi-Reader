package com.shuli.reader.ui.reader

import com.shuli.reader.data.CollapseBlank
import com.shuli.reader.data.CopyVisible
import com.shuli.reader.data.HideSource
import com.shuli.reader.data.MappingOp
import com.shuli.reader.data.RangeKind
import com.shuli.reader.data.ReplaceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Q02 JVM contract (`displayedAndSourceSearchDifferPredictably`): DISPLAY is the default and
 * maps matches through F04 to the exact original source range; SOURCE finds raw text including
 * hidden/collapsed/replaced content with explicit hidden-area warnings; matches bind a snapshot
 * version; summaries are separate context clipped at grapheme boundaries; a ZWJ emoji matches
 * once as a complete source range; source offsets 6 and 16,383 map correctly; highlights split
 * over page ownership boundaries without loss.
 */
class ProjectionSearchTest {
    private fun doc(
        key: String,
        source: String,
        ops: List<MappingOp>,
        pages: List<SearchPageRange> = emptyList(),
    ): SearchDocument = SearchDocument.mapped(key, source, ops, pages)

    @Test
    fun displayedAndSourceSearchDifferPredictably() {
        // Default is DISPLAY; hidden two-cell indent maps projected match [4,6) back to source [6,8).
        val offset6Source = "□□甲乙丙丁目标戊"
        val offset6Doc = doc("v1", offset6Source, listOf(HideSource(0, 2, RangeKind.HiddenIndent), CopyVisible(2, 7)))
        assertEquals("甲乙丙丁目标戊", offset6Doc.displayText)
        val d6 = ProjectionSearch.search(offset6Doc, "目标", contextChars = 4)
        assertEquals(SearchScope.DISPLAY, d6.scope)
        assertEquals("显示文本", d6.scope.label)
        assertEquals(1, d6.count)
        val item6 = d6.items.single()
        assertEquals("source offset 6", 6L, item6.sourceStart)
        assertEquals(8L, item6.sourceEndExclusive)
        assertEquals("projected offset 4", 4, item6.displayRange.start)
        assertEquals(6, item6.displayRange.endExclusive)
        assertEquals("显示文本", SearchScope.DISPLAY.label)
        assertEquals("目标", item6.matchText)
        assertEquals("甲乙丙丁", item6.summaryBefore)
        assertEquals("戊", item6.summaryAfter)
        assertEquals("甲乙丙丁目标戊", item6.summary)
        assertEquals(0, item6.hiddenSourceChars)
        assertNull(item6.warning)
        assertFalse(d6.isStale("v1"))
        assertTrue("edited snapshot makes the old hit stale", d6.isStale("v2"))

        // Offset 16,383 in a large source: display search maps across many windows exactly.
        val fillerLen = 16_381 // hidden 2 + filler 16381 -> target starts at 16383
        val filler = "甲".repeat(fillerLen)
        val largeSource = "□□" + filler + "目标尾"
        val largeDoc = doc("v2", largeSource, listOf(HideSource(0, 2, RangeKind.HiddenIndent), CopyVisible(2, largeSource.length - 2)))
        assertEquals(largeSource.length - 2, largeDoc.displayText.length)
        val largeDisplay = ProjectionSearch.search(largeDoc, "目标", windowChars = 1024)
        assertEquals(1, largeDisplay.count)
        assertEquals(16_383L, largeDisplay.items.single().sourceStart)
        assertEquals(16_385L, largeDisplay.items.single().sourceEndExclusive)
        assertEquals(16_381, largeDisplay.items.single().displayRange.start)
        assertEquals(16_383, largeDisplay.items.single().displayRange.endExclusive)
        val largeSourceSearch = ProjectionSearch.search(largeDoc, "目标", scope = SearchScope.SOURCE, windowChars = 1024)
        assertEquals(16_383L, largeSourceSearch.items.single().sourceStart)
        assertEquals(16_385L, largeSourceSearch.items.single().sourceEndExclusive)
        assertEquals(16_381, largeSourceSearch.items.single().displayRange.start)

        // Hidden control/space: SOURCE finds hidden text with a warning; DISPLAY does not.
        val hiddenSource = "甲□乙目标丙"
        val hiddenDoc = doc("v3", hiddenSource, listOf(CopyVisible(0, 1), HideSource(1, 1, RangeKind.HiddenControl), CopyVisible(2, 4)))
        val hiddenHit = ProjectionSearch.search(hiddenDoc, "□", scope = SearchScope.SOURCE)
        assertEquals(1, hiddenHit.count)
        assertEquals(1L, hiddenHit.items.single().sourceStart)
        assertEquals(2L, hiddenHit.items.single().sourceEndExclusive)
        assertEquals(1, hiddenHit.items.single().hiddenSourceChars)
        assertNotNull(hiddenHit.items.single().warning)
        assertTrue(hiddenHit.items.single().warning!!.contains("隐藏"))
        assertTrue(hiddenHit.hasHiddenMatch())
        assertEquals(0, ProjectionSearch.search(hiddenDoc, "□", scope = SearchScope.DISPLAY).count)
        val hiddenDisplayHit = ProjectionSearch.search(hiddenDoc, "目标")
        assertEquals("display target maps after hidden char", 3L, hiddenDisplayHit.items.single().sourceStart)
        assertEquals(5L, hiddenDisplayHit.items.single().sourceEndExclusive)

        // Collapsed spaces: DISPLAY "甲乙目标" has no two spaces; SOURCE finds the raw spaces and warns.
        val spacedSource = "甲  乙目标"
        val spacedDoc = doc("v4", spacedSource, listOf(CopyVisible(0, 1), CollapseBlank(1, 2), CopyVisible(3, 3)))
        assertEquals("甲乙目标", spacedDoc.displayText)
        assertEquals(0, ProjectionSearch.search(spacedDoc, "  ", scope = SearchScope.DISPLAY).count)
        val spaces = ProjectionSearch.search(spacedDoc, "  ", scope = SearchScope.SOURCE).items.single()
        assertEquals(1L, spaces.sourceStart)
        assertEquals(3L, spaces.sourceEndExclusive)
        assertEquals(2, spaces.hiddenSourceChars)
        assertNotNull(spaces.warning)
        assertEquals(0, spaces.displayRange.length) // collapsed hidden run maps to an empty projected range
        assertEquals("甲乙目标", spacedDoc.displayText)
        val spaceTarget = ProjectionSearch.search(spacedDoc, "目标").items.single()
        assertEquals(4L, spaceTarget.sourceStart)
        assertEquals(6L, spaceTarget.sourceEndExclusive)

        // Replacement (simplified traditional): display "漢書" vs source "汉书" both map the whole group.
        val replacedSource = "汉书"
        val replacedDoc = doc("v5", replacedSource, listOf(ReplaceSource(0, 2, "漢書")))
        assertEquals("漢書", replacedDoc.displayText)
        val displayTraditional = ProjectionSearch.search(replacedDoc, "漢書").items.single()
        assertEquals(0L, displayTraditional.sourceStart)
        assertEquals(2L, displayTraditional.sourceEndExclusive)
        assertEquals("漢書", displayTraditional.matchText)
        val sourceSimplified = ProjectionSearch.search(replacedDoc, "汉书", scope = SearchScope.SOURCE).items.single()
        assertEquals(0L, sourceSimplified.sourceStart)
        assertEquals(2L, sourceSimplified.sourceEndExclusive)
        assertEquals("汉书", sourceSimplified.matchText)
        assertEquals(SearchScope.DISPLAY, displayTraditional.scope)
        assertEquals(SearchScope.SOURCE, sourceSimplified.scope)
        assertNull(ProjectionSearch.search(replacedDoc, "汉书", scope = SearchScope.DISPLAY).items.firstOrNull())

        // ZWJ emoji matches once as one complete source range; summaries never cut a surrogate/ZWJ cluster.
        val emojiSource = "甲👩\u200D🚀目标乙"
        val emojiDoc = doc("v6", emojiSource, listOf(CopyVisible(0, emojiSource.length)))
        val emoji = ProjectionSearch.search(emojiDoc, "👩\u200D🚀", contextChars = 2).items.single()
        assertEquals(1L, emoji.sourceStart)
        assertEquals(6L, emoji.sourceEndExclusive)
        assertEquals(1, emoji.displayRange.start)
        assertEquals(6, emoji.displayRange.endExclusive)
        assertEquals("👩\u200D🚀", emoji.matchText)
        assertEquals("甲", emoji.summaryBefore)
        assertEquals("目标", emoji.summaryAfter.take(2))
        assertEquals("甲👩\u200D🚀目标", emoji.summaryBefore + emoji.matchText + emoji.summaryAfter.take(2))
        // context 1 starts inside the second surrogate pair of the ZWJ emoji: clip forward to boundary.
        val emojiTarget = ProjectionSearch.search(emojiDoc, "目标", contextChars = 1).items.single()
        assertEquals(6L, emojiTarget.sourceStart)
        assertEquals(8L, emojiTarget.sourceEndExclusive)
        assertFalse("summary must not start on a low surrogate", emojiTarget.summaryBefore.firstOrNull()?.isLowSurrogate() == true)
        // context 1 ending after target is fine; context 1 before target must not split 🚀/ZWJ cluster.
        assertTrue(emojiTarget.summaryBefore.isEmpty() || emojiTarget.summaryBefore.endsWith("👩\u200D🚀"))
        // A 5-char before-context reaches the start of the ZWJ cluster; shorter context clips to empty.
        val context5 = ProjectionSearch.search(emojiDoc, "目标", contextChars = 5).items.single()
        assertEquals("👩\u200D🚀", context5.summaryBefore)
        assertEquals("乙", context5.summaryAfter)
        assertEquals("👩\u200D🚀目标乙", context5.summary)
        // emoji search appears exactly once even when fed in small windows.
        val emojiSmallWindow = ProjectionSearch.search(emojiDoc, "👩\u200D🚀", windowChars = 8, contextChars = 2)
        assertEquals(1, emojiSmallWindow.count)

        // Result limit / truncation and no match.
        val limitDocSource = "目标目标目标".repeat(10)
        val limitDoc = doc("v7", limitDocSource, listOf(CopyVisible(0, limitDocSource.length)))
        val limited = ProjectionSearch.search(limitDoc, "目标", maxResults = 3)
        assertEquals(3, limited.count)
        assertTrue(limited.truncated)
        assertEquals(0, ProjectionSearch.search(limitDoc, "不存在").count)

        // Page highlights split a source-spanning hit over half-open page ownership ranges.
        val pageSource = "0123456789ABCDEFGHIJ"
        val pages = listOf(SearchPageRange("p0", 0, 10), SearchPageRange("p1", 10, 20))
        val pageDoc = doc("v8", pageSource, listOf(CopyVisible(0, pageSource.length)), pages)
        val spanning = ProjectionSearch.search(pageDoc, "89AB").items.single()
        assertEquals(8L, spanning.sourceStart)
        assertEquals(12L, spanning.sourceEndExclusive)
        val segs = ProjectionSearch.highlightsByPage(pageDoc, spanning)
        assertEquals(2, segs.size)
        assertEquals("p0", segs[0].pageId)
        assertEquals(8, segs[0].startInPage)
        assertEquals(10, segs[0].endInPageExclusive)
        assertEquals("p1", segs[1].pageId)
        assertEquals(0, segs[1].startInPage)
        assertEquals(2, segs[1].endInPageExclusive)
        assertEquals(8L, segs.first().sourceRange.start)
        assertEquals(12L, segs.last().sourceRange.endExclusive)
        assertEquals("each page segment covers the full matching source exactly once",
            spanning.sourceRange.length, segs.sumOf { (it.sourceRange.endExclusive - it.sourceRange.start).toInt() }.toLong())

        // Re-query after an edit produces new version and fresh positions.
        val editedSource = "□□甲乙丙丁目标戊改"
        val editedDoc = doc("v9", editedSource, listOf(HideSource(0, 2, RangeKind.HiddenIndent), CopyVisible(2, editedSource.length - 2)))
        val edited = ProjectionSearch.search(editedDoc, "目标")
        assertEquals("v9", edited.snapshotKey)
        assertTrue(d6.isStale(edited.snapshotKey))
        assertEquals(6L, edited.items.single().sourceStart)
        assertEquals("戊改", edited.items.single().summaryAfter)

        println(
            "[Q02] offset6=${item6.sourceRange} offset16383=${largeDisplay.items.single().sourceStart} " +
                "hiddenHit=${hiddenHit.items.single().sourceStart}/${hiddenHit.items.single().hiddenSourceChars} " +
                "emoji=${emoji.sourceRange} pageSegs=${segs.size} staleOld=${d6.isStale(edited.snapshotKey)}",
        )
    }
}
