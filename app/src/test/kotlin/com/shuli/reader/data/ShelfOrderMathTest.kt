package com.shuli.reader.data

import com.shuli.reader.ui.pages.ShelfEntry
import com.shuli.reader.ui.pages.shelfBookComparator
import com.shuli.reader.ui.pages.shelfEntryComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfOrderMathTest {

    private fun book(
        id: String,
        title: String,
        author: String = "",
        byteSize: Long = 1000L,
        progress: Float = 0f,
        lastReadAt: Long? = null,
        importedAt: Long = 0L,
        isPinned: Boolean = false,
        manualOrder: Int = Int.MAX_VALUE,
    ) = LocalBook(
        id = id,
        title = title,
        sourceName = "$title.txt",
        charset = "UTF-8",
        byteSize = byteSize,
        chapterCount = 10,
        totalChars = 10_000L,
        importedAt = importedAt,
        lastChapter = 0,
        lastCharOffset = 0,
        progress = progress,
        rulesVersion = 1,
        lastReadAt = lastReadAt,
        isPinned = isPinned,
        manualOrder = manualOrder,
        author = author,
    )

    @Test
    fun moveInsert_movesForwardAndBackward() {
        val initial = listOf("b:1", "b:2", "g:a", "b:3", "b:4")
        assertEquals(
            listOf("b:2", "g:a", "b:3", "b:1", "b:4"),
            ShelfOrderMath.moveInsert(initial, "b:1", "b:3"),
        )
        assertEquals(
            listOf("b:1", "b:4", "b:2", "g:a", "b:3"),
            ShelfOrderMath.moveInsert(initial, "b:4", "b:2"),
        )
    }

    @Test
    fun moveInsert_noOpWhenSameOrMissing() {
        val initial = listOf("b:1", "b:2")
        assertEquals(initial, ShelfOrderMath.moveInsert(initial, "b:1", "b:1"))
        assertEquals(initial, ShelfOrderMath.moveInsert(initial, "b:9", "b:1"))
        assertEquals(initial, ShelfOrderMath.moveInsert(initial, "b:1", "b:9"))
    }

    @Test
    fun isInsideCore_distinguishesCoreFromEdges() {
        // 100x100 矩形，coreFraction = 0.5 -> 核心区 [25, 75] x [25, 75]
        assertTrue(ShelfOrderMath.isInsideCore(50f, 50f, 0f, 0f, 100f, 100f, 0.5f))
        assertTrue(ShelfOrderMath.isInsideCore(25f, 75f, 0f, 0f, 100f, 100f, 0.5f))
        assertFalse(ShelfOrderMath.isInsideCore(10f, 50f, 0f, 0f, 100f, 100f, 0.5f))
        assertFalse(ShelfOrderMath.isInsideCore(50f, 90f, 0f, 0f, 100f, 100f, 0.5f))
    }

    @Test
    fun computeManualOrders_splitsBooksAndGroups() {
        val (books, groups) = ShelfOrderMath.computeManualOrders(
            listOf("b:alpha", "g:fav", "b:beta", "g:series"),
        )
        assertEquals(mapOf("alpha" to 0, "beta" to 2), books)
        assertEquals(mapOf("fav" to 1, "series" to 3), groups)
    }

    @Test
    fun edgeScrollSpeedMultiplier_scalesFrom1To10() {
        assertEquals(10f, ShelfOrderMath.edgeScrollSpeedMultiplier(0f, 100f), 0.001f)
        assertEquals(5.5f, ShelfOrderMath.edgeScrollSpeedMultiplier(50f, 100f), 0.001f)
        assertEquals(1f, ShelfOrderMath.edgeScrollSpeedMultiplier(100f, 100f), 0.001f)
        assertEquals(1f, ShelfOrderMath.edgeScrollSpeedMultiplier(160f, 100f), 0.001f)
    }

    @Test
    fun shelfSort_containsManualMode() {
        assertTrue(ShelfSort.entries.contains(ShelfSort.Manual))
        assertEquals("手动排序", ShelfSort.Manual.label)
        assertTrue(ShelfSort.entries.containsAll(listOf(ShelfSort.Author, ShelfSort.Progress, ShelfSort.Size)))
    }

    @Test
    fun shelfDisplay_normalizedClampsGridColumns() {
        assertEquals(2, ReaderSettings(shelfGridColumns = 1).normalized().shelfGridColumns)
        assertEquals(3, ReaderSettings(shelfGridColumns = 3).normalized().shelfGridColumns)
        assertEquals(5, ReaderSettings(shelfGridColumns = 5).normalized().shelfGridColumns)
        assertEquals(5, ReaderSettings(shelfGridColumns = 8).normalized().shelfGridColumns)
    }

    @Test
    fun shelfBookComparator_supportsAuthorProgressSizeAndDirections() {
        val books = listOf(
            book("1", "Bravo", author = "", byteSize = 300L, progress = 0.2f),
            book("2", "Alpha", author = "Zhang", byteSize = 100L, progress = 0.9f),
            book("3", "Charlie", author = "Li", byteSize = 500L, progress = 0.5f),
        )

        assertEquals(
            listOf("3", "2", "1"),
            books.sortedWith(shelfBookComparator(ShelfSort.Author, ascending = true, pinFirst = true)).map { it.id },
        )
        assertEquals(
            listOf("2", "3", "1"),
            books.sortedWith(shelfBookComparator(ShelfSort.Progress, ascending = false, pinFirst = true)).map { it.id },
        )
        assertEquals(
            listOf("1", "3", "2"),
            books.sortedWith(shelfBookComparator(ShelfSort.Progress, ascending = true, pinFirst = true)).map { it.id },
        )
        assertEquals(
            listOf("3", "1", "2"),
            books.sortedWith(shelfBookComparator(ShelfSort.Size, ascending = false, pinFirst = true)).map { it.id },
        )
        assertEquals(
            listOf("2", "1", "3"),
            books.sortedWith(shelfBookComparator(ShelfSort.Size, ascending = true, pinFirst = true)).map { it.id },
        )
    }

    @Test
    fun shelfEntryComparator_respectsPinFirstAndGroupsFirst() {
        val pinnedOldBook = ShelfEntry.BookEntry(book("b1", "Pinned", lastReadAt = 10L, isPinned = true))
        val newBook = ShelfEntry.BookEntry(book("b2", "Newest", lastReadAt = 100L, isPinned = false))
        val group = ShelfEntry.GroupEntry(
            BookGroup("g1", "Series", createdAt = 1L, isPinned = false),
            listOf(book("m1", "Vol1", lastReadAt = 50L)),
        )
        val entries = listOf(newBook, group, pinnedOldBook)

        assertEquals(
            listOf("b:b1", "b:b2", "g:g1"),
            entries.sortedWith(shelfEntryComparator(ShelfSort.RecentRead, ascending = false, pinFirst = true, groupsFirst = false)).map { it.key },
        )
        assertEquals(
            listOf("b:b2", "g:g1", "b:b1"),
            entries.sortedWith(shelfEntryComparator(ShelfSort.RecentRead, ascending = false, pinFirst = false, groupsFirst = false)).map { it.key },
        )
        assertEquals(
            listOf("b:b1", "g:g1", "b:b2"),
            entries.sortedWith(shelfEntryComparator(ShelfSort.RecentRead, ascending = false, pinFirst = true, groupsFirst = true)).map { it.key },
        )
        assertEquals(
            listOf("g:g1", "b:b2", "b:b1"),
            entries.sortedWith(shelfEntryComparator(ShelfSort.RecentRead, ascending = false, pinFirst = false, groupsFirst = true)).map { it.key },
        )
    }
}
