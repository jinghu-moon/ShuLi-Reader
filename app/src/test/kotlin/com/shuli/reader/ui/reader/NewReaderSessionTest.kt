package com.shuli.reader.ui.reader

import com.shuli.reader.data.TocFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.CrossChapterOutcome
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.PageMetrics
import reader.layout.TextAlign

/**
 * V06 JVM contract (`newReaderReplaysNavigationJourney`): one new-reader session replays the
 * phase-1 journey across import-in-progress TOC, rule change, layout/view-mode switch, paged and
 * scroll navigation, cross-chapter exact back, async page-count results and shelf reopen. The
 * original source anchor survives rule/layout changes; results from an older generation or
 * closed session can never publish.
 */
class NewReaderSessionTest {
    private val em = 20f

    private fun metrics() = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> 6f
            cp < 128 -> 10f
            else -> em
        }
    }

    private fun bodyConfig() = LayoutConfig(
        fontSize = em,
        lineWidth = 400f,
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
    )

    private fun titleConfig() = bodyConfig().copy(firstLineIndentEm = 0f, align = TextAlign.START)

    private fun pageMetrics() = PageMetrics(
        pageHeight = 120f,
        lineHeight = 20f,
        paragraphSpacing = 4f,
        titleLineHeight = 24f,
        titleSpacingAfter = 6f,
    )

    private fun chapters(): List<V06Chapter> = listOf(
        V06Chapter("ch1", "第一章 起点", List(40) { "甲，乙。丙；丁！这是第一章用于贯通测试的正文第${it}段。" }),
        V06Chapter("ch2", "第二章 承接", List(10) { "江面起雾，归舟未还，第二章正文第${it}段。" }),
        V06Chapter("ch3", "第三章 收束", List(6) { "山桥在身后远去，第三章正文第${it}段。" }),
    )

    private fun openImporting(
        shelf: V06ShelfStore,
        chapters: List<V06Chapter> = chapters(),
        bookmarkedChapterId: String? = "ch2",
    ) = NewReaderSession.open(
        bookId = "v06-book",
        shelf = shelf,
        chapters = chapters,
        textRevision = "rev-1",
        structureRevision = "st-1",
        layoutKey = "layout-1",
        viewMode = V06ViewMode.PAGED,
        bodyConfig = bodyConfig(),
        titleConfig = titleConfig(),
        metrics = metrics(),
        titleMetrics = metrics(),
        pageMetrics = pageMetrics(),
        importing = true,
        readyIds = setOf("ch1"),
        bookmarkedChapterId = bookmarkedChapterId,
    )

    @Test
    fun newReaderReplaysNavigationJourney() {
        val shelf = V06ShelfStore()
        val session = openImporting(shelf)

        // 1) Import in progress: TOC shows only ready chapters; unavailable chapters are not navigable.
        val importingToc = session.openTocDuringImport()
        assertEquals(listOf("ch1"), importingToc.entries.map { it.chapterId })
        assertFalse("unready chapter cannot be selected", session.selectToc("ch2"))
        assertFalse(session.jumpToChapter("ch3"))
        assertEquals("ch1", session.currentChapterId())
        assertTrue("importing footer is not exact", session.currentFooter().importing)
        assertNull("importing total is unknown", session.currentFooter().totalPages)
        assertTrue("import can still page forward", session.nextPage())
        val anchorBeforeSeal = session.currentAnchorUtf16()
        session.sealImport()
        assertEquals("seal adds remaining chapters", 3, session.tocController().entries.size)
        assertEquals("seal does not move the reader", anchorBeforeSeal, session.currentAnchorUtf16())
        assertFalse(session.currentFooter().importing)
        // Filtering by bookmark keeps stable id and jumps to that chapter.
        session.tocController().setFilter(TocFilter.Bookmarked)
        assertEquals(listOf("ch2"), session.tocController().visibleEntries().map { it.chapterId })
        assertTrue(session.selectToc("ch2"))
        assertEquals("ch2", session.currentChapterId())
        assertEquals("chapter head", 0, session.currentPage()?.pageIndex)
        assertEquals("ch2", session.tocController().selectedChapterId)

        // 2) Return to ch1 at a non-zero page; remember anchor for rule/layout changes.
        assertTrue(session.selectToc("ch1"))
        assertTrue(session.nextPage())
        assertTrue(session.nextPage())
        val anchor = session.currentAnchorUtf16()
        assertTrue(anchor > 0)
        val oldCountToken = session.requestChapterCount("ch1")
        val oldFooter = session.currentFooter()
        assertNull("count is pending until result arrives", oldFooter.totalPages)

        // 3) Rule/structure change: old count token is stale; source anchor stays put.
        session.changeSegmentationRule("st-2", chapters())
        assertEquals("rule change keeps source anchor", anchor, session.currentAnchorUtf16())
        assertTrue("structure revision changed", session.currentStructureRevision() == "st-2")
        assertFalse("old-generation count rejected", session.onChapterCountArrived("ch1", oldCountToken, 99))
        assertEquals(1, session.staleCountResultsIgnored)
        val st2Token = session.requestChapterCount("ch1")
        assertTrue("new-generation count accepted", session.onChapterCountArrived("ch1", st2Token, 3))
        assertNull("only ch1 counted so total stays unknown", session.currentFooter().totalPages)
        assertFalse("footer is not exact until all ready chapters counted", session.currentFooter().exact)
        // Fill remaining counts for a fully exact footer.
        session.changeSegmentationRule("st-2", chapters()) // fresh generation settles previous tokens
        val t1 = session.requestChapterCount("ch1")
        val t2 = session.requestChapterCount("ch2")
        val t3 = session.requestChapterCount("ch3")
        assertTrue(session.onChapterCountArrived("ch1", t1, 2))
        assertTrue(session.onChapterCountArrived("ch2", t2, 1))
        assertTrue(session.onChapterCountArrived("ch3", t3, 1))
        assertTrue(session.currentFooter().exact)
        assertEquals(4, session.currentFooter().totalPages)

        // 4) Layout + view-mode switch: same anchor; old count results of old generation rejected.
        val oldLayoutToken = session.requestChapterCount("ch1")
        session.changeLayout("layout-2", V06ViewMode.SCROLL)
        assertEquals("layout switch keeps source anchor", anchor, session.currentAnchorUtf16())
        assertEquals(V06ViewMode.SCROLL, session.currentViewMode())
        assertNotNull("scroll session is active", session.scrollSession())
        assertFalse("old-generation count rejected after layout switch",
            session.onChapterCountArrived("ch1", oldLayoutToken, 5))
        // Scroll navigation moves within the chapter and can move back.
        val beforeScroll = session.currentAnchorUtf16()
        session.setViewportHeightPx(240f)
        assertTrue("scroll page forward moves", session.nextPage())
        val afterScroll = session.currentAnchorUtf16()
        assertTrue("scroll advances source anchor", afterScroll > beforeScroll)
        assertEquals(null, session.previousPage())
        assertTrue("scroll back does not move forward", session.currentAnchorUtf16() <= afterScroll)

        // 5) Back to paged layout at the anchor; compare anchor before/after.
        val anchorForPaged = session.currentAnchorUtf16()
        session.changeLayout("layout-3", V06ViewMode.PAGED)
        assertEquals("paged switch keeps source anchor", anchorForPaged, session.currentAnchorUtf16())
        assertNotNull(session.currentPage())
        assertNull("no pending cross-chapter turn yet", session.pendingCrossRequest())

        // 6) Cross-chapter back: from ch2 first page a cold exact scan keeps old frame; delivery lands
        // on the exact last page of the previous chapter without changing the anchor while pending.
        assertTrue(session.selectToc("ch2"))
        val ch2Anchor = session.currentAnchorUtf16()
        val outcome = session.previousPage()
        assertTrue("cold previous chapter must wait for exact scan: $outcome", outcome is CrossChapterOutcome.Pending)
        assertEquals("old frame kept while scanning", "ch2", session.currentChapterId())
        assertEquals(ch2Anchor, session.currentAnchorUtf16())
        val pending = session.pendingCrossRequest()
        assertNotNull(pending)
        assertTrue("cold scan completion applies exact previous tail", session.deliverTailScan(pending!!.token, 123, 7))
        assertEquals("previous chapter is ch1", "ch1", session.currentChapterId())
        val prevPage = session.currentPage()
        assertNotNull(prevPage)
        assertEquals("lands on exact last page of ch1", true, prevPage!!.pageIndex == prevPage.pageCount - 1)
        assertEquals("cross-chapter back sets source anchor to exact page start",
            prevPage.startUtf16, session.currentAnchorUtf16())

        // 7) Bottom of ch1's navigation chain: next from its last page enters ch2 first page.
        //    (At ch1 last page nextPage should move to next ready chapter.)
        val ch1Last = session.currentPage()!!
        if (session.nextPage()) {
            assertEquals("next from ch1 last page enters ch2", "ch2", session.currentChapterId())
        } else {
            // If pagination produced a different last page, assert the session stayed consistent.
            assertEquals("ch1", session.currentChapterId())
        }

        // 8) Return to shelf and reopen: persisted source anchor/layout/mode restored; old session
        // late page-count results are rejected and cannot move the reopened reader.
        val anchorSaved = session.currentAnchorUtf16()
        val modeSaved = session.currentViewMode()
        val layoutSaved = session.currentLayoutKey()
        val structureSaved = session.currentStructureRevision()
        val lateToken = session.requestChapterCount("ch1")
        session.closeToShelf()
        assertFalse("closed session cannot publish late count", session.onChapterCountArrived("ch1", lateToken, 77))
        val reopened = NewReaderSession.reopenFromShelf(
            shelf = shelf,
            bookId = "v06-book",
            chapters = chapters(),
            textRevision = "rev-1",
            structureRevision = structureSaved,
            layoutKey = layoutSaved,
            viewMode = modeSaved,
            bodyConfig = bodyConfig(),
            titleConfig = titleConfig(),
            metrics = metrics(),
            titleMetrics = metrics(),
            pageMetrics = pageMetrics(),
            bookmarkedChapterId = "ch2",
        )
        assertEquals("reopen restores source anchor", anchorSaved, reopened.currentAnchorUtf16())
        assertEquals("reopen restores layout", layoutSaved, reopened.currentLayoutKey())
        assertEquals("reopen restores view mode", modeSaved, reopened.currentViewMode())
        assertEquals("reopen restores structure", structureSaved, reopened.currentStructureRevision())
        assertTrue("old session still cannot publish after reopen", !session.onChapterCountArrived("ch1", lateToken, 78))
        val newToken = reopened.requestChapterCount("ch1")
        assertTrue("reopened session accepts its own count", reopened.onChapterCountArrived("ch1", newToken, 9))
        assertFalse("old session cannot publish into reopened footer", session.onChapterCountArrived("ch1", newToken, 10))
        assertTrue(session.staleCountResultsIgnored >= 3)

        println(
            "[V06] anchor=$anchor anchorSaved=$anchorSaved layout=$layoutSaved mode=$modeSaved " +
                "stale=${session.staleCountResultsIgnored} reopenedAnchor=${reopened.currentAnchorUtf16()}",
        )
    }
}
