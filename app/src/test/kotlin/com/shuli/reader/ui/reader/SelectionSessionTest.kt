package com.shuli.reader.ui.reader

import com.shuli.reader.data.CopyVisible
import com.shuli.reader.data.HideSource
import com.shuli.reader.data.RangeKind
import com.shuli.reader.data.SourceProjectionMapBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Q04 JVM contract (`selectionSurvivesPageEdges`): selection endpoints are source offsets
 * (handles recomputed from glyph boxes), glyph boxes serve only hit-testing/highlight, dragging
 * past a page edge requests the unified page turn or scroll and extends on the matching commit;
 * selection spans hidden source ranges, keeps ZWJ/combining clusters whole, copies source vs
 * display goldens without missing/duplicated chars, offers share/correction, routes oversized
 * selections to the export entry without building a huge String, survives layout changes
 * (rotation) anchored to source, hides handles in background, and cancels without dangling
 * handles or actions.
 */
class SelectionSessionTest {
    private fun glyph(s: Long, e: Long, left: Float, right: Float): SelectionGlyph =
        SelectionGlyph(s, e, left, 0f, right, 100f)

    // source: □□甲乙\u0001丙丁👩\u200D🚀目标e\u0301戊己  (length 18)
    // display: 甲乙丙丁👩\u200D🚀目标e\u0301戊己       (length 15)
    private val source = "□□甲乙\u0001丙丁👩\u200D🚀目标e\u0301戊己"
    private val display = "甲乙丙丁👩\u200D🚀目标e\u0301戊己"
    private val ops = listOf(
        HideSource(0, 2, RangeKind.HiddenIndent),
        CopyVisible(2, 2),
        HideSource(4, 1, RangeKind.HiddenControl),
        CopyVisible(5, 13),
    )
    private val map = SourceProjectionMapBuilder.build(source, 0L, ops)
    private val p0 = SelectionPage(
        pageId = "p0", sourceStart = 2, sourceEndExclusive = 13,
        bounds = SelectionBounds(0f, 0f, 300f, 200f),
        glyphs = listOf(
            glyph(2, 3, 0f, 20f), glyph(3, 4, 20f, 40f),
            glyph(5, 6, 40f, 60f), glyph(6, 7, 60f, 80f),
            glyph(7, 12, 80f, 140f), glyph(12, 13, 140f, 160f),
        ),
    )
    private val p1 = SelectionPage(
        pageId = "p1", sourceStart = 13, sourceEndExclusive = 18,
        bounds = SelectionBounds(0f, 0f, 300f, 200f),
        glyphs = listOf(
            glyph(13, 14, 0f, 20f), glyph(14, 16, 20f, 50f),
            glyph(16, 17, 50f, 70f), glyph(17, 18, 70f, 90f),
        ),
    )

    @Test
    fun selectionSurvivesPageEdges() {
        assertEquals(18, source.length)
        assertEquals(display, map.projectedText)
        assertEquals(15, display.length)
        val session = ReaderSelectionSession("rev-1", source, map, SelectionMode.PAGED, maxInlineCopyChars = 100)
        session.setPages(listOf(p0, p1), visiblePageId = "p0")
        assertFalse(session.snapshot().active)
        assertTrue(session.snapshot().handles.isEmpty())

        // Tap inside the left half of 甲 => collapsed source boundary 2.
        assertTrue(session.beginAt(p0, 5f, 50f))
        var snap = session.snapshot()
        assertTrue(snap.active)
        assertEquals(2L, snap.sourceStart)
        assertEquals(2L, snap.sourceEndExclusive)
        assertTrue("collapsed selection shows no handles", snap.handles.isEmpty())
        assertFalse(snap.handlesVisible)

        // Drag to the right half of 目 (glyph [140,160]) => source boundary 13; handles attach
        // to the glyphs at the two boundaries and never store pixel coordinates as the anchor.
        val extended = session.moveFocusHandle(p0, 155f, 50f)
        assertTrue(extended.extended)
        assertNull(extended.edgeRequested)
        snap = session.snapshot()
        assertEquals(2L, snap.sourceStart)
        assertEquals(13L, snap.sourceEndExclusive)
        assertEquals(2, snap.handles.size)
        val startHandle = snap.handles.first { it.kind == SelectionHandleKind.START }
        val endHandle = snap.handles.first { it.kind == SelectionHandleKind.END }
        assertTrue(startHandle.visible && endHandle.visible)
        assertEquals(2L, startHandle.sourceOffset)
        assertEquals(13L, endHandle.sourceOffset)
        assertEquals(0f, startHandle.left, 0.001f)
        assertEquals(160f, endHandle.right, 0.001f)
        assertTrue(snap.handlesVisible)
        assertEquals(11L, snap.selectionLengthSource)
        assertEquals(10L, snap.selectionLengthDisplay)

        // Golden copies over the hidden control character: display drops U+0001, source keeps it;
        // the ZWJ emoji and every other char appear exactly once.
        val displayCopy = session.copy(SelectionCopyMode.DISPLAY)
        assertTrue(displayCopy is SelectionCopyResult.Text)
        val displayText = (displayCopy as SelectionCopyResult.Text).text
        assertEquals("甲乙丙丁👩\u200D🚀目", displayText)
        assertEquals(10, displayText.length)
        assertFalse("display copy excludes the hidden control", displayText.contains('\u0001'))
        assertEquals(1, displayText.windowed("👩\u200D🚀".length).count { it == "👩\u200D🚀" })
        val sourceCopy = session.copy(SelectionCopyMode.SOURCE)
        assertTrue(sourceCopy is SelectionCopyResult.Text)
        val sourceText = (sourceCopy as SelectionCopyResult.Text).text
        assertEquals("甲乙\u0001丙丁👩\u200D🚀目", sourceText)
        assertEquals(11, sourceText.length)
        assertEquals(2L, sourceCopy.sourceStart)
        assertEquals(13L, sourceCopy.sourceEndExclusive)

        // Share/correction reuse the same anchored range and golden text.
        val share = session.shareRequest(SelectionCopyMode.DISPLAY)!!
        assertEquals(SelectionActionKind.SHARE, share.action)
        assertEquals("甲乙丙丁👩\u200D🚀目", share.text)
        assertEquals(2L, share.sourceStart)
        assertEquals(13L, share.sourceEndExclusive)
        assertFalse(share.requiresExport)
        val correction = session.correctionRequest(SelectionCopyMode.SOURCE)!!
        assertEquals(SelectionActionKind.CORRECTION, correction.action)
        assertEquals("甲乙\u0001丙丁👩\u200D🚀目", correction.text)
        assertEquals("rev-1", correction.documentKey)

        // Drag below the page bottom => one NEXT page-turn request, selection unchanged.
        val edgeNext = session.moveFocusHandle(p0, 150f, 250f)
        assertEquals(SelectionEdgeDirection.NEXT, edgeNext.edgeRequested)
        snap = session.snapshot()
        assertEquals(1, snap.pageTurnRequests)
        assertEquals(0, snap.scrollRequests)
        assertEquals(SelectionEdgeDirection.NEXT, snap.pendingEdge?.direction)
        assertEquals(2L, snap.sourceStart)
        assertEquals(13L, snap.sourceEndExclusive)

        // A commit in the wrong direction is ignored and leaves the pending request pending.
        assertFalse(session.onPageCommitted(p1, SelectionEdgeDirection.PREVIOUS))
        assertEquals(1, session.snapshot().ignoredCommits)
        assertEquals(13L, session.snapshot().sourceEndExclusive)
        assertNotNull(session.snapshot().pendingEdge)

        // Matching NEXT commit extends the focus to the new page's source end (18): [2,18).
        assertTrue(session.onPageCommitted(p1, SelectionEdgeDirection.NEXT))
        snap = session.snapshot()
        assertEquals(2L, snap.sourceStart)
        assertEquals(18L, snap.sourceEndExclusive)
        assertNull(snap.pendingEdge)
        assertEquals("甲乙丙丁👩\u200D🚀目标e\u0301戊己", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        assertEquals("甲乙\u0001丙丁👩\u200D🚀目标e\u0301戊己", (session.copy(SelectionCopyMode.SOURCE) as SelectionCopyResult.Text).text)
        assertEquals(15, session.snapshot().selectionLengthDisplay)
        assertEquals(16, session.snapshot().selectionLengthSource)

        // Bidirectional: start at the far end of p1 and drag above p1 => PREVIOUS request;
        // the matching commit extends the focus back to p0's source start (2): [2,18).
        assertTrue(session.beginAt(p1, 85f, 50f))
        assertEquals(18L, session.snapshot().sourceStart)
        assertEquals(18L, session.snapshot().sourceEndExclusive)
        val edgePrev = session.moveFocusHandle(p1, 50f, -20f)
        assertEquals(SelectionEdgeDirection.PREVIOUS, edgePrev.edgeRequested)
        assertEquals(2, session.snapshot().pageTurnRequests)
        assertTrue(session.onPageCommitted(p0, SelectionEdgeDirection.PREVIOUS))
        snap = session.snapshot()
        assertEquals(2L, snap.sourceStart)
        assertEquals(18L, snap.sourceEndExclusive)
        assertEquals("甲乙丙丁👩\u200D🚀目标e\u0301戊己", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        // Reversed anchor/focus is normalized while the anchor remains the original tap.
        assertEquals(18L, snap.anchorSource)
        assertEquals(2L, snap.focusSource)

        // Combining cluster: clicking left/right half of e+◌́ yields boundaries 14 and 16, never 15.
        assertTrue(session.beginAt(p1, 25f, 50f)) // left half of é [20,50] center 35 => 14
        assertEquals(14L, session.snapshot().sourceStart)
        val toLeft = session.moveFocusHandle(p0, 5f, 50f) // left half of 甲 => 2
        assertTrue(toLeft.extended)
        assertEquals(2L, session.snapshot().sourceStart)
        assertEquals(14L, session.snapshot().sourceEndExclusive)
        assertEquals("甲乙丙丁👩\u200D🚀目标", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        assertTrue(session.beginAt(p1, 45f, 50f)) // right half of é => 16 (whole cluster)
        assertEquals(16L, session.snapshot().sourceStart)
        session.moveFocusHandle(p0, 5f, 50f)
        assertEquals(16L, session.snapshot().sourceEndExclusive)
        assertEquals("甲乙丙丁👩\u200D🚀目标e\u0301", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        assertEquals(2L, session.snapshot().sourceStart)

        // Scroll mode uses the same anchor: edge drags request scroll and the matching viewport
        // commit extends the selection; page-turn counters are not touched.
        session.setMode(SelectionMode.SCROLL)
        val pageTurnsBeforeScroll = session.snapshot().pageTurnRequests
        val scrollsBefore = session.snapshot().scrollRequests
        assertTrue(session.beginAt(p0, 5f, 50f)) // anchor 2
        session.moveFocusHandle(p0, 155f, 50f) // focus 13
        val scrollEdge = session.moveFocusHandle(p0, 150f, 260f)
        assertEquals(SelectionEdgeDirection.NEXT, scrollEdge.edgeRequested)
        assertEquals(SelectionMode.SCROLL, session.snapshot().pendingEdge?.mode)
        assertEquals(scrollsBefore + 1, session.snapshot().scrollRequests)
        assertEquals(pageTurnsBeforeScroll, session.snapshot().pageTurnRequests)
        assertTrue(session.onPageCommitted(p1, SelectionEdgeDirection.NEXT))
        assertEquals(18L, session.snapshot().sourceEndExclusive)
        assertEquals("甲乙丙丁👩\u200D🚀目标e\u0301戊己", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)

        // Rotation/layout change: source range survives, handle boxes recompute from the new
        // glyph boxes; when the selection is off the visible page handles disappear (no orphans).
        val p0Shifted = p0.copy(glyphs = p0.glyphs.map { it.copy(left = it.left + 100f, right = it.right + 100f) })
        val p1Shifted = p1.copy(glyphs = p1.glyphs.map { it.copy(left = it.left + 100f, right = it.right + 100f) })
        session.onLayoutChanged(listOf(p0Shifted, p1Shifted), visiblePageId = "p0")
        snap = session.snapshot()
        assertEquals(2L, snap.sourceStart)
        assertEquals(18L, snap.sourceEndExclusive)
        assertEquals(2, snap.handles.size)
        assertTrue(snap.handlesVisible)
        assertEquals(100f, snap.handles.first { it.kind == SelectionHandleKind.START }.left, 0.001f)
        assertEquals(190f, snap.handles.first { it.kind == SelectionHandleKind.END }.right, 0.001f)
        val otherPage = SelectionPage(
            pageId = "other", sourceStart = 18, sourceEndExclusive = 18,
            bounds = SelectionBounds(0f, 0f, 300f, 200f), glyphs = emptyList(),
        )
        session.onLayoutChanged(listOf(otherPage), visiblePageId = "other")
        snap = session.snapshot()
        assertEquals(2L, snap.sourceStart)
        assertEquals(18L, snap.sourceEndExclusive)
        assertTrue("off-page selection has no dangling handles", snap.handles.isEmpty())
        assertFalse(snap.handlesVisible)
        assertEquals("甲乙丙丁👩\u200D🚀目标e\u0301戊己", (session.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        session.onLayoutChanged(listOf(p0Shifted, p1Shifted), visiblePageId = "p0")
        assertTrue(session.snapshot().handlesVisible)

        // Background hides handles and cancels an in-flight drag; foreground restores them;
        // cancel clears the selection and every action entry.
        session.onBackground()
        snap = session.snapshot()
        assertFalse(snap.handlesVisible)
        assertFalse(snap.dragging)
        assertNull(snap.pendingEdge)
        assertEquals(2L, snap.sourceStart)
        session.onForeground()
        assertTrue(session.snapshot().handlesVisible)
        assertEquals(2L, session.snapshot().sourceStart)
        session.cancel()
        snap = session.snapshot()
        assertFalse(snap.active)
        assertNull(snap.sourceStart)
        assertNull(snap.sourceEndExclusive)
        assertTrue(snap.handles.isEmpty())
        assertFalse(snap.handlesVisible)
        assertNull(session.shareRequest(SelectionCopyMode.DISPLAY))
        assertNull(session.correctionRequest(SelectionCopyMode.DISPLAY))
        assertEquals(SelectionCopyResult.Empty, session.copy(SelectionCopyMode.SOURCE))

        // Oversized selection: no inline String is built; copy/share/correction route to export.
        val small = ReaderSelectionSession("rev-1", source, map, SelectionMode.PAGED, maxInlineCopyChars = 10)
        small.setPages(listOf(p0, p1), visiblePageId = "p0")
        assertTrue(small.beginAt(p0, 5f, 50f))
        small.moveFocusHandle(p0, 155f, 50f) // [2,13): source 11 > 10, display 10 <= 10
        val tooLargeSource = small.copy(SelectionCopyMode.SOURCE)
        assertTrue(tooLargeSource is SelectionCopyResult.TooLarge)
        tooLargeSource as SelectionCopyResult.TooLarge
        assertEquals(11, tooLargeSource.chars)
        assertEquals(2L, tooLargeSource.sourceStart)
        assertEquals(13L, tooLargeSource.sourceEndExclusive)
        assertTrue("export guidance is explicit: ${tooLargeSource.message}", tooLargeSource.message.contains("导出"))
        val displayAtLimit = small.copy(SelectionCopyMode.DISPLAY)
        assertTrue("display length 10 is not over the inline limit", displayAtLimit is SelectionCopyResult.Text)
        assertEquals("甲乙丙丁👩\u200D🚀目", (displayAtLimit as SelectionCopyResult.Text).text)
        small.moveFocusHandle(p0, 250f, 250f) // NEXT request
        assertTrue(small.onPageCommitted(p1, SelectionEdgeDirection.NEXT)) // [2,18)
        val tooLargeDisplay = small.copy(SelectionCopyMode.DISPLAY)
        assertTrue(tooLargeDisplay is SelectionCopyResult.TooLarge)
        tooLargeDisplay as SelectionCopyResult.TooLarge
        assertEquals(15, tooLargeDisplay.chars)
        val shareLarge = small.shareRequest(SelectionCopyMode.DISPLAY)!!
        assertNull(shareLarge.text)
        assertTrue(shareLarge.requiresExport)
        assertEquals(SelectionActionKind.SHARE, shareLarge.action)
        val correctionLarge = small.correctionRequest(SelectionCopyMode.DISPLAY)!!
        assertNull(correctionLarge.text)
        assertTrue(correctionLarge.requiresExport)
        assertEquals("rev-1", correctionLarge.documentKey)

        // Inline share/correction under the limit carry the golden text.
        val inline = ReaderSelectionSession("rev-1", source, map, SelectionMode.PAGED, maxInlineCopyChars = 100)
        inline.setPages(listOf(p0, p1), visiblePageId = "p0")
        inline.beginAt(p0, 5f, 50f)
        inline.moveFocusHandle(p0, 35f, 50f) // 乙 right half => 4
        assertEquals("甲乙", (inline.copy(SelectionCopyMode.DISPLAY) as SelectionCopyResult.Text).text)
        val inlineShare = inline.shareRequest(SelectionCopyMode.DISPLAY)!!
        assertFalse(inlineShare.requiresExport)
        assertEquals("甲乙", inlineShare.text)
        assertEquals("甲乙", inline.correctionRequest(SelectionCopyMode.SOURCE)?.text)

        println(
            "[Q04] display='${(session.copy(SelectionCopyMode.SOURCE))}' pageTurns=${snap.pageTurnRequests} " +
                "scrolls=${snap.scrollRequests} ignored=${snap.ignoredCommits} tooLarge=${tooLargeDisplay.chars}",
        )
    }
}
