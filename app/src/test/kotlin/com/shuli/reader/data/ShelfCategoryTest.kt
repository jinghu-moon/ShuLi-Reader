package com.shuli.reader.data

import com.shuli.reader.ui.pages.ShelfDisplayConfig
import com.shuli.reader.ui.pages.ShelfViewPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfCategoryTest {

    private fun book(
        id: String = "b1",
        progress: Float = 0.5f,
        size: Long = 12L * 1024 * 1024,
        tags: List<String> = listOf("玄幻", "精校"),
        edits: Int = 2,
        sync: Boolean = true,
    ) = LocalBook(
        id = id,
        title = "测试书",
        sourceName = "测试书.txt",
        charset = "UTF-8",
        byteSize = size,
        chapterCount = 100,
        totalChars = 10000,
        importedAt = 1L,
        lastChapter = 0,
        lastCharOffset = 0,
        progress = progress,
        rulesVersion = 1,
        editCount = edits,
        tags = tags,
        syncToSource = sync,
        linkedSourceUri = if (sync) "content://book" else null,
    )

    @Test
    fun `manual category uses book ids and ignores rule`() {
        val category = ShelfCustomCategory(id = "c", name = "睡前", bookIds = listOf("b1"))
        assertTrue(ShelfCategoryMatcher.matches(category, book("b1")))
        assertFalse(ShelfCategoryMatcher.matches(category, book("b2")))
    }

    @Test
    fun `rule supports all and any matching`() {
        val allRule = ShelfCustomCategory(
            id = "c",
            name = "大部头精校",
            useRule = true,
            rule = ShelfCategoryRule(
                matchMode = "all",
                status = "reading",
                tags = listOf("玄幻"),
                size = "large",
                revised = true,
                notes = true,
            ),
        )
        val target = book()
        assertTrue(ShelfCategoryMatcher.matches(allRule, target, noteCount = 3))
        assertFalse(ShelfCategoryMatcher.matches(allRule, target.copy(progress = 1f), noteCount = 3))
        assertFalse(ShelfCategoryMatcher.matches(allRule, target, noteCount = 0))

        val anyRule = allRule.copy(rule = allRule.rule.copy(matchMode = "any"))
        assertTrue(ShelfCategoryMatcher.matches(anyRule, target.copy(progress = 1f), noteCount = 0))
    }

    @Test
    fun `empty rule never matches and description is readable`() {
        val empty = ShelfCustomCategory(id = "c", name = "空规则", useRule = true)
        assertFalse(ShelfCategoryMatcher.matches(empty, book()))
        assertFalse(ShelfCategoryMatcher.hasCondition(empty.rule))
        assertEquals("尚未勾选规则条件", ShelfCategoryMatcher.describe(empty.rule))
        assertEquals(
            "在读 + 标签:玄幻/精校 + ≥10MB + 有修订 + 有书签 + 待写回",
            ShelfCategoryMatcher.describe(
                ShelfCategoryRule(
                    status = "reading",
                    tags = listOf("玄幻", "精校"),
                    size = "large",
                    revised = true,
                    notes = true,
                    pendingSync = true,
                ),
            ),
        )
        assertTrue(ShelfCategoryMatcher.hasCondition(ShelfCategoryRule(revised = true)))
    }

    @Test
    fun `defaultConfig keeps user custom categories on reset`() {
        val custom = listOf(ShelfCustomCategory(id = "c1", name = "睡前"))
        val reset = ShelfViewPresets.defaultConfig(keepCustomCategories = custom)
        assertEquals(custom, reset.customCategories)
        assertEquals(ShelfSort.RecentEdit, reset.sortMode)
    }

    @Test
    fun `view presets apply expected layouts and detect active preset`() {
        val base = ShelfDisplayConfig()
        val (reading, readingMode) = ShelfViewPresets.apply(ShelfViewPresets.Reading, base)
        assertEquals(ShelfViewMode.Grid, readingMode)
        assertEquals(3, reading.gridColumns)
        assertTrue(reading.showContinueCard)
        assertEquals(ShelfViewPresets.Reading, ShelfViewPresets.activeId(reading, readingMode))

        val (proofread, proofreadMode) = ShelfViewPresets.apply(ShelfViewPresets.Proofread, base)
        assertEquals(ShelfViewMode.List, proofreadMode)
        assertEquals(ShelfSort.RecentEdit, proofread.sortMode)
        assertEquals(ShelfGroupDisplay.Flat, proofread.groupDisplay)
        assertEquals(ShelfViewPresets.Proofread, ShelfViewPresets.activeId(proofread, proofreadMode))

        val (library, libraryMode) = ShelfViewPresets.apply(ShelfViewPresets.Library, base)
        assertEquals(ShelfViewMode.List, libraryMode)
        assertFalse(library.showCover)
        assertTrue(library.compactHeader)
        assertEquals(ShelfGroupSource.Tag, library.groupSource)
        assertEquals(ShelfViewPresets.Library, ShelfViewPresets.activeId(library, libraryMode))
    }

}
