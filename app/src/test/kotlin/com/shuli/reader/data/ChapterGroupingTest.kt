package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * C02 JVM contract: only adjacent, same-volume, canonically equivalent headings with no
 * effective body after the earlier heading merge into one display group. Both source ranges
 * stay, every logical chapter remains addressable, and same-number conflicts are reported.
 */
class ChapterGroupingTest {

    private fun heading(
        id: String,
        text: String,
        start: Long,
        end: Long,
        hasBodyAfter: Boolean,
        volume: String = "",
    ) = ChapterHeadingOccurrence(id, text, SourceRange(start, end), hasBodyAfter, volume)

    @Test
    fun adjacentEquivalentHeadingsOnly() {
        val headings = listOf(
            heading("c10a", "第0001章 神奇的任务", 0, 12, hasBodyAfter = false),
            heading("c10b", "　　第0001章．神奇的任务", 13, 32, hasBodyAfter = true),
            heading("c93a", "第3章 你很有钱？", 40, 52, hasBodyAfter = false),
            heading("c93b", "第3章王心妍", 53, 64, hasBodyAfter = true),
            heading("c20a", "第5章 风起", 70, 80, hasBodyAfter = true),
            heading("c21a", "第5章 风起", 81, 91, hasBodyAfter = true),
            heading("v1c10", "第10章 隔卷", 100, 110, hasBodyAfter = false, volume = "v1"),
            heading("v2c10", "第10章 隔卷", 111, 121, hasBodyAfter = true, volume = "v2"),
            heading("c7a", "第7章 连续", 130, 140, hasBodyAfter = false),
            heading("c7b", "第7章 连续", 141, 151, hasBodyAfter = false),
            heading("c7c", "第7章 连续", 152, 162, hasBodyAfter = true),
            heading("special", "序章", 170, 172, hasBodyAfter = true),
        )

        val result = ChapterHeadingGrouper.group(headings)

        // Display grouping never deletes logical chapters or reorders them.
        assertEquals(headings.size, result.logicalChapterCount)
        assertEquals(headings.map { it.chapterId }, result.groups.flatMap { it.chapterIds })
        assertEquals(9, result.groups.size)

        // Adjacent equal headings with no body between merge and keep both raw source ranges.
        val merged = result.groups[0]
        assertEquals(listOf("c10a", "c10b"), merged.chapterIds)
        assertEquals(listOf(headings[0].sourceRange, headings[1].sourceRange), merged.headingRanges)
        assertEquals(listOf(headings[0].headingText, headings[1].headingText), merged.headingTexts)
        assertEquals("第0001章 神奇的任务", merged.displayTitle)

        // Same number but a different subtitle stays two chapters and is reported for review.
        assertEquals(listOf("c93a"), result.groups[1].chapterIds)
        assertEquals(listOf("c93b"), result.groups[2].chapterIds)
        // Same number/title but each heading has its own body: never merged.
        assertEquals(listOf("c20a"), result.groups[3].chapterIds)
        assertEquals(listOf("c21a"), result.groups[4].chapterIds)
        // Same number in different volumes: neither merged nor reported as a conflict.
        assertEquals(listOf("v1c10"), result.groups[5].chapterIds)
        assertEquals(listOf("v2c10"), result.groups[6].chapterIds)
        // A chain of equivalent adjacent empty headings merges once; source ranges all stay.
        val chain = result.groups[7]
        assertEquals(listOf("c7a", "c7b", "c7c"), chain.chapterIds)
        assertEquals(3, chain.headingRanges.size)
        assertEquals(chain.chapterIds.size, chain.headingTexts.size)
        // Special headings without a chapter-number key stay their own display group.
        assertEquals(listOf("special"), result.groups[8].chapterIds)

        val conflicts = result.conflicts.associateBy { it.numberKey }
        assertEquals(setOf("3", "5"), conflicts.keys)
        assertEquals(listOf("c93a", "c93b"), conflicts.getValue("3").chapterIds)
        assertEquals("章", conflicts.getValue("3").unit)
        assertEquals(listOf("c20a", "c21a"), conflicts.getValue("5").chapterIds)
        assertTrue("merged adjacent duplicate is not a pending conflict", "1" !in conflicts)
        assertTrue("merged empty chain is not a pending conflict", "7" !in conflicts)
        assertTrue("same number in another volume is not a same-volume conflict", "10" !in conflicts)
    }

    @Test
    fun headingKeyCanonicalizesFormsButKeepsSubtitlesDistinct() {
        val spaced = ChapterHeadingGrouper.headingKey("第0001章 神奇的任务")
        val punctuated = ChapterHeadingGrouper.headingKey("　　第０００１章．神奇的任务")
        assertEquals(spaced, punctuated)
        assertEquals("1", spaced!!.number)
        assertEquals("章", spaced.unit)
        assertEquals("神奇的任务", spaced.subtitle)

        val sameNumberDifferentSubtitle = ChapterHeadingGrouper.headingKey("第3章王心妍")
        assertNotEquals(ChapterHeadingGrouper.headingKey("第3章 你很有钱？"), sameNumberDifferentSubtitle)
        assertEquals("你很有钱", ChapterHeadingGrouper.headingKey("第3章 你很有钱？")!!.subtitle)

        val volume = ChapterHeadingGrouper.headingKey("第一卷 风起")
        assertEquals("一", volume!!.number)
        assertEquals("卷", volume.unit)
        assertNull("special headings do not take part in number grouping", ChapterHeadingGrouper.headingKey("序章"))
    }
}
