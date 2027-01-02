package com.shuli.reader.ui.reader

import com.shuli.reader.data.ContentBookmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Q05 JVM contract (`bookmarkWithinVisibleRangeLightsUp`): an explicit selection wins over the
 * visible first line; a bookmark inside the visible page's source range lights up regardless of
 * font-size/page-boundary changes (offset 41 on the page included); two bookmarks on one screen
 * are listed and deleted independently; real repository save/reopen, text/visible filters and
 * re-chaptering keep the same source sentence and chapter lookup; ambiguous repeated snippets
 * require verification before a bookmark is created; paged and scroll jumps resolve to the same
 * source sentence; a new content revision requires confirmation and old-revision bookmarks are
 * not lit as current.
 */
class BookmarkSessionTest {
    // 100 甲 + 60 乙 + 100 丙 + 重文甲重文乙 = 266 UTF-16 units
    private val text = "甲".repeat(100) + "乙".repeat(60) + "丙".repeat(100) + "重文甲重文乙"
    private val chapters = listOf(
        BookmarkChapter("ch1", "第一章", 0L, 160L),
        BookmarkChapter("ch2", "第二章", 160L, 266L),
    )
    private val context = BookmarkVisibleContext(
        pageId = "p1", pageSourceStart = 100L, pageSourceEndExclusive = 160L,
        firstLineSourceStart = 100L, firstLineSourceEndExclusive = 110L,
    )

    @Test
    fun bookmarkWithinVisibleRangeLightsUp() {
        assertEquals(266, text.length)
        val repo = InMemoryBookmarkRepository()
        val ids = IntArray(1)
        val nextId = { "bm-${++ids[0]}" }
        val session = BookmarkSession("book1", "r1", repo, text, chapters, nowMillis = { 1_000L }, idFactory = nextId)
        assertEquals("r1", session.activeRevisionId)

        // No explicit selection => bookmark at the visible first line start.
        val firstLine = session.add(null, context)
        assertTrue(firstLine is BookmarkAddResult.Added)
        firstLine as BookmarkAddResult.Added
        assertEquals("bm-1", firstLine.bookmarkId)
        assertEquals(100L, firstLine.sourceOffset)
        assertFalse(firstLine.fromSelection)
        assertEquals("首行", firstLine.label)
        assertEquals("乙".repeat(10), firstLine.excerpt)

        // Explicit selection wins (offset 141, the 41st char after page start), not the first line.
        val sel141 = session.add(BookmarkSelection(141L, 143L), context, "伏笔")
        assertTrue(sel141 is BookmarkAddResult.Added)
        sel141 as BookmarkAddResult.Added
        assertEquals("bm-2", sel141.bookmarkId)
        assertEquals(141L, sel141.sourceOffset)
        assertTrue(sel141.fromSelection)
        assertEquals("伏笔", sel141.label)
        assertEquals("乙乙", sel141.excerpt)

        // Second bookmark on the same screen with a distinct id/offset.
        val sel150 = session.add(BookmarkSelection(150L, 152L), context, "批注")
        assertTrue(sel150 is BookmarkAddResult.Added)
        sel150 as BookmarkAddResult.Added
        assertEquals("bm-3", sel150.bookmarkId)
        assertEquals(150L, sel150.sourceOffset)
        assertEquals(3, repo.list("book1").size)

        // Delete the first-line bookmark; the two same-screen bookmarks remain.
        assertTrue(session.delete("bm-1"))
        assertFalse("deleting an already deleted bookmark is false", session.delete("bm-1"))
        assertFalse(session.delete("missing"))
        var all = session.items(BookmarkFilter.All, context)
        assertEquals(listOf("bm-2", "bm-3"), all.map { it.bookmarkId })
        assertEquals(listOf(141L, 150L), all.map { it.utf16 })
        assertTrue(all.all { it.lit })

        // Same screen lists both; deleting one never deletes the other.
        var visible = session.visibleAt(context)
        assertEquals(listOf("bm-2", "bm-3"), visible.map { it.bookmarkId })
        assertTrue(session.delete("bm-2"))
        visible = session.visibleAt(context)
        assertEquals(listOf("bm-3"), visible.map { it.bookmarkId })
        assertEquals(150L, visible.single().utf16)
        assertEquals("bm-3", repo.get("bm-3")?.bookmarkId)
        assertFalse(session.delete("bm-2"))
        assertEquals(1, repo.list("book1").size)
        // Re-add at 141 for the following checks.
        val sel141Again = session.add(BookmarkSelection(141L, 143L), context, "伏笔")
        assertTrue(sel141Again is BookmarkAddResult.Added)
        sel141Again as BookmarkAddResult.Added
        assertEquals("bm-4", sel141Again.bookmarkId)
        assertEquals(listOf("bm-4", "bm-3"), session.visibleAt(context).map { it.bookmarkId })

        // Font-size change moves the page boundary: new page [120,180), first line starts at 120.
        // Both bookmarks (141, 150) stay inside the source range and therefore stay lit even
        // though neither equals the page start or the first line start.
        val relaid = context.copy(
            pageSourceStart = 120L, pageSourceEndExclusive = 180L,
            firstLineSourceStart = 120L, firstLineSourceEndExclusive = 130L,
        )
        visible = session.visibleAt(relaid)
        assertEquals(listOf("bm-4", "bm-3"), visible.map { it.bookmarkId })
        assertTrue("bookmark at offset 141 lights up after font-size change", visible.all { it.lit })
        assertEquals(141L, visible.first().utf16)
        val otherPage = context.copy(pageSourceStart = 160L, pageSourceEndExclusive = 220L, firstLineSourceStart = 160L, firstLineSourceEndExclusive = 170L)
        assertTrue("no bookmark is lit on a page that does not own them", session.visibleAt(otherPage).isEmpty())
        all = session.items(BookmarkFilter.All, otherPage)
        assertEquals(2, all.size)
        assertFalse(all.any { it.lit })
        val pageStartingAt141 = context.copy(pageSourceStart = 141L, pageSourceEndExclusive = 160L, firstLineSourceStart = 141L, firstLineSourceEndExclusive = 150L)
        assertTrue("bookmark at the page start still lights up", session.visibleAt(pageStartingAt141).any { it.utf16 == 141L && it.lit })

        // Text filter on label/excerpt and combined visible filter.
        assertEquals(listOf("bm-4"), session.items(BookmarkFilter.Text("伏笔")).map { it.bookmarkId })
        assertEquals(listOf("bm-3"), session.items(BookmarkFilter.Text("批注")).map { it.bookmarkId })
        assertTrue(session.items(BookmarkFilter.Text("不存在")).isEmpty())
        assertEquals(listOf("bm-4", "bm-3"), session.items(BookmarkFilter.Visible, context).map { it.bookmarkId })

        // Reopen: a fresh session over the same repository sees all saved bookmarks with the same
        // offsets/labels; a new bookmark is visible to the first session too.
        val reopened = BookmarkSession("book1", "r1", repo, text, chapters, nowMillis = { 2_000L }, idFactory = nextId)
        val reopenedItems = reopened.items(BookmarkFilter.All, context)
        assertEquals(listOf("bm-4", "bm-3"), reopenedItems.map { it.bookmarkId })
        assertEquals(listOf(141L, 150L), reopenedItems.map { it.utf16 })
        assertEquals(listOf("伏笔", "批注"), reopenedItems.map { it.label })
        val sel155 = reopened.add(BookmarkSelection(155L, 157L), context, "备注")
        assertTrue(sel155 is BookmarkAddResult.Added)
        (sel155 as BookmarkAddResult.Added).let { assertEquals("bm-5", it.bookmarkId); assertEquals(155L, it.sourceOffset) }
        assertEquals(3, session.items(BookmarkFilter.All, context).size)

        // Re-chaptering: source offsets/excerpts do not move; the same bookmark resolves to the
        // new chapter containing its offset.
        val rechapters = listOf(
            BookmarkChapter("chA", "第一卷", 0L, 120L),
            BookmarkChapter("chB", "第二卷", 120L, 200L),
            BookmarkChapter("chC", "第三卷", 200L, 266L),
        )
        reopened.onRechaptered(rechapters)
        val beforeJump = reopened.items(BookmarkFilter.All, context)
        assertEquals(listOf(141L, 150L, 155L), beforeJump.map { it.utf16 })
        val jump = reopened.resolveJump("bm-4")
        assertTrue(jump is BookmarkJumpResult.Jump)
        jump as BookmarkJumpResult.Jump
        assertEquals(141L, jump.sourceOffset)
        assertEquals("chB", jump.chapterId)
        assertEquals("第二卷", jump.chapterTitle)
        assertEquals("乙乙", jump.excerpt)
        assertEquals("r1", jump.revisionId)
        assertEquals("chB", reopened.resolveJump("bm-3").let { (it as BookmarkJumpResult.Jump).chapterId })
        assertEquals(150L, (reopened.resolveJump("bm-3") as BookmarkJumpResult.Jump).sourceOffset)

        // Paged and scroll views resolve to the same source sentence; only the requested view
        // mode differs. A deleted bookmark is Missing.
        val pagedJump = reopened.resolveJump("bm-4", BookmarkViewMode.PAGED) as BookmarkJumpResult.Jump
        val scrollJump = reopened.resolveJump("bm-5", BookmarkViewMode.SCROLL) as BookmarkJumpResult.Jump
        val paged155 = reopened.resolveJump("bm-5", BookmarkViewMode.PAGED) as BookmarkJumpResult.Jump
        assertEquals(paged155.sourceOffset, scrollJump.sourceOffset)
        assertEquals(paged155.chapterId, scrollJump.chapterId)
        assertEquals(paged155.excerpt, scrollJump.excerpt)
        assertEquals(BookmarkViewMode.SCROLL, scrollJump.viewMode)
        assertEquals(BookmarkViewMode.PAGED, pagedJump.viewMode)
        assertEquals(BookmarkJumpResult.Missing, reopened.resolveJump("bm-2"))

        // Repeated snippet ("重文" at 260 and 263) is ambiguous: no bookmark until the reader
        // confirms one candidate; a unique snippet is added directly; unknown/mismatched offsets fail.
        val beforeSnippets = repo.list("book1").size
        val ambiguous = reopened.addFromSnippet("重文", "摘录")
        assertTrue(ambiguous is BookmarkAddResult.NeedsVerification)
        ambiguous as BookmarkAddResult.NeedsVerification
        assertEquals(listOf(260L, 263L), ambiguous.candidates)
        assertEquals(beforeSnippets, repo.list("book1").size)
        val confirmed = reopened.confirmSnippet("重文", 263L, "摘录")
        assertTrue(confirmed is BookmarkAddResult.Added)
        confirmed as BookmarkAddResult.Added
        assertEquals("bm-6", confirmed.bookmarkId)
        assertEquals(263L, confirmed.sourceOffset)
        assertFalse(confirmed.fromSelection)
        assertEquals(beforeSnippets + 1, repo.list("book1").size)
        val unique = reopened.addFromSnippet("文乙")
        assertTrue(unique is BookmarkAddResult.Added)
        unique as BookmarkAddResult.Added
        assertEquals("bm-7", unique.bookmarkId)
        assertEquals(264L, unique.sourceOffset)
        assertEquals("不存在", (reopened.addFromSnippet("不存在") as BookmarkAddResult.NotFound).snippet)
        assertEquals(beforeSnippets + 2, repo.list("book1").size)
        assertTrue(reopened.confirmSnippet("重文", 999L) is BookmarkAddResult.NotFound)
        assertEquals(beforeSnippets + 2, repo.list("book1").size)

        // New content revision: old-revision bookmarks are not lit as current, jumps require
        // confirmation, and only an explicit confirmation clamps/lands at the stored sentence.
        val newText = text + "新增"
        reopened.onRevisionChanged("r2", newText)
        assertEquals("r2", reopened.activeRevisionId)
        val stale = reopened.items(BookmarkFilter.All, context)
        assertEquals(5, stale.size)
        assertFalse("old-revision bookmarks are not lit current", stale.any { it.lit })
        assertTrue(reopened.visibleAt(context).isEmpty())
        val needs = reopened.resolveJump("bm-4")
        assertTrue(needs is BookmarkJumpResult.NeedsVerification)
        needs as BookmarkJumpResult.NeedsVerification
        assertEquals(BookmarkVerifyReason.REVISION_CHANGED, needs.reason)
        assertTrue("verification message is explicit: ${needs.message}", needs.message.contains("核对"))
        val confirmedJump = reopened.resolveJump("bm-4", confirmed = true)
        assertTrue(confirmedJump is BookmarkJumpResult.Jump)
        confirmedJump as BookmarkJumpResult.Jump
        assertEquals(141L, confirmedJump.sourceOffset)
        assertEquals("r2", confirmedJump.revisionId)
        assertEquals("chB", confirmedJump.chapterId)
        assertEquals(BookmarkJumpResult.Missing, reopened.resolveJump("bm-4-not-there"))

        // Every bookmark on the screen is deleted individually; nothing else is touched.
        val idsToDelete = reopened.items(BookmarkFilter.All).map { it.bookmarkId }
        assertEquals(5, idsToDelete.size)
        for (id in idsToDelete) assertTrue("delete $id", reopened.delete(id))
        assertTrue(reopened.items(BookmarkFilter.All).isEmpty())
        assertTrue(repo.list("book1").isEmpty())

        println(
            "[Q05] jump=${jump.sourceOffset}/${jump.chapterId} scroll=$scrollJump.sourceOffset " +
                "ambiguous=${ambiguous.candidates} confirmed=${confirmed.sourceOffset} revision=${needs.reason}",
        )
    }

}
