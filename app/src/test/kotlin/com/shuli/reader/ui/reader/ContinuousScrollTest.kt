package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.GlyphMetrics
import reader.layout.InMemoryChapterSource
import reader.layout.LayoutConfig
import reader.layout.TextAlign
import kotlin.math.abs

/**
 * V03 JVM contract (`scrollingWithinOneParagraphRestoresLine`).
 *
 * A single giant paragraph is scrolled for 20 screens; the reading anchor is always the first
 * visible line's chapter-relative source start plus the in-line offset inside that line's box.
 * Reopen, a forward insertion of earlier line groups and the chapter-A → chapter-B splice must
 * keep the same source line visible. Groups hold at most [ContinuousScrollSession.groupSize]
 * frozen line ranges, only groups around the viewport carry glyph data, and no whole-paragraph
 * `ParagraphLayouter.layout` is ever invoked by the scroll path.
 */
class ContinuousScrollTest {
    private val em = 20f
    private val viewport = 900f
    private val groupSize = 8
    private val buffer = 1
    private val maxWindowGroups = 2 * buffer + 6
    private val maxWindowLines = maxWindowGroups * groupSize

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

    private fun bodyConfig(widthEm: Float = 20f) = LayoutConfig(
        fontSize = em,
        lineWidth = widthEm * em,
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
        allowShortAsciiBreak = true,
    )

    private fun titleConfig(widthEm: Float = 20f) =
        bodyConfig(widthEm).copy(firstLineIndentEm = 0f, align = TextAlign.START)

    private fun spec(
        widthEm: Float = 20f,
        lineHeight: Float = 32f,
        paragraphSpacing: Float = 14f,
        titleLineHeight: Float = 40f,
        titleSpacingAfter: Float = 12f,
        layoutKey: String = "w${widthEm}-lh${lineHeight}-ps${paragraphSpacing}",
        textRevision: String = "rev1",
        structureRevision: String = "st1",
    ) = ScrollLayoutSpec(
        textRevision = textRevision,
        structureRevision = structureRevision,
        layoutKey = layoutKey,
        lineHeightPx = lineHeight,
        titleLineHeightPx = titleLineHeight,
        paragraphSpacingPx = paragraphSpacing,
        titleSpacingAfterPx = titleSpacingAfter,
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

    private fun paragraphStart(source: InMemoryChapterSource, index: Int): Int {
        var offset = 0
        for (i in 0 until index) offset += source.paragraphLength(i) + 1
        return offset
    }

    private fun chapterContentEnd(source: InMemoryChapterSource): Int {
        if (source.paragraphCount == 0) return 0
        var offset = 0
        for (i in 0 until source.paragraphCount) offset += source.paragraphLength(i) + if (i < source.paragraphCount - 1) 1 else 0
        return offset
    }

    private class Fixture(
        val giant: String,
        val chapterA: InMemoryChapterSource,
        val chapterB: InMemoryChapterSource,
        val chapterC: InMemoryChapterSource,
        val book: ScrollBook,
    )

    private fun fixture(giantCodePoints: Int = 120_000): Fixture {
        val giant = repeated("山桥下的风从远处来，船灯照着江面，甲乙丙丁。", giantCodePoints)
        val chapterA = InMemoryChapterSource(
            "ch-a", 0,
            mutableListOf(
                "第一章 山桥灯火",
                "序：江面起雾，归舟未还，岸上的人还在等。",
                "岸边灯火明灭，风从桥下过，船影在江心摇晃。",
                "这是紧挨巨段的短段，用来验证向前插入行组。",
                giant,
                "末段：江面归舟，灯火渐远。",
            ),
            hasTitle = true,
        )
        val chapterB = InMemoryChapterSource(
            "ch-b", 1,
            MutableList(7) { index ->
                "归途上的灯还亮着，原创测试段落第${index}段，山桥在身后远去。"
            }.also { it.add(0, "第二章 江面归舟") },
            hasTitle = true,
        )
        val chapterC = InMemoryChapterSource("ch-c", 2, mutableListOf(), hasTitle = false)
        return Fixture(giant, chapterA, chapterB, chapterC, ScrollBook(listOf(chapterA, chapterB, chapterC), "rev1", "st1"))
    }

    private fun openSession(
        fx: Fixture,
        layout: ScrollLayoutSpec = spec(),
        body: LayoutConfig = bodyConfig(),
        title: LayoutConfig = titleConfig(),
        startChapterOrder: Int? = 0,
        startParagraphIndex: Int = 4,
        viewportHeight: Float = viewport,
    ): ContinuousScrollSession = ContinuousScrollSession(
        book = fx.book,
        initialLayout = layout,
        bodyConfig = body,
        titleConfig = title,
        metrics = metrics(),
        viewportHeightPx = viewportHeight,
        groupSize = groupSize,
        bufferGroups = buffer,
        startChapterOrder = startChapterOrder,
        startParagraphIndex = startParagraphIndex,
    ).also { it.open() }

    private fun assertWindowBounded(session: ContinuousScrollSession, where: String) {
        val st = session.stats()
        assertEquals("$where: whole-paragraph layouts must stay zero", 0, st.wholeParagraphLayouts)
        assertTrue(
            "$where: materialised lines ${st.materializedLines} <= $maxWindowLines",
            st.materializedLines <= maxWindowLines,
        )
        assertTrue(
            "$where: materialised groups ${st.materializedGroups} <= $maxWindowLines",
            st.materializedGroups <= maxWindowLines,
        )
        assertTrue(
            "$where: materialised lines peak ${st.materializedLinesPeak} <= $maxWindowLines",
            st.materializedLinesPeak <= maxWindowLines,
        )
        assertTrue(
            "$where: materialised groups peak ${st.materializedGroupsPeak} <= $maxWindowLines",
            st.materializedGroupsPeak <= maxWindowLines,
        )
        for (group in session.groups) {
            assertTrue("$where: a group must stay finite", group.lineCount in 1..groupSize)
            assertEquals("$where: ranges and lines agree", group.lineCount, group.ranges.size)
            if (group.materialized) {
                assertNotNull("$where: a materialised group carries frozen glyph lines", group.displayLines)
                assertEquals(group.lineCount, group.displayLines!!.size)
            } else {
                assertNull("$where: an off-window group must not hold glyph lines", group.displayLines)
            }
        }
        assertEquals(session.groups.sumOf { it.ranges.size }, st.retainedRangeLines)
        assertEquals(session.groups.count { it.materialized }, st.materializedGroups)
        assertEquals(session.groups.sumOf { if (it.materialized) it.lineCount else 0 }, st.materializedLines)
    }

    private fun firstVisibleAnchor(session: ContinuousScrollSession): ScrollAnchor =
        requireNotNull(session.anchor) { "the session must expose a first visible line" }

    @Test
    fun scrollingWithinOneParagraphRestoresLine() {
        val fx = fixture()
        val session = openSession(fx)

        // 1) Open: finite line groups only, one paragraph read, no whole-paragraph layout.
        val opened = firstVisibleAnchor(session)
        assertEquals(0, opened.chapterOrder)
        assertEquals("ch-a", opened.chapterId)
        assertEquals(4, opened.paragraphIndex)
        assertEquals(0, opened.lineIndex)
        assertEquals(0f, opened.intraLineOffsetPx, 0.0001f)
        assertEquals("the giant paragraph starts at its paragraph start", paragraphStart(fx.chapterA, 4), opened.sourceStart)
        assertFalse(session.groups.isEmpty())
        assertTrue("opening builds only a bounded discovery window: ${session.groups.size}", session.groups.size <= 40)
        assertTrue(session.groups.all { it.key.paragraphIndex == 4 })
        assertTrue(session.groups.all { it.key.layoutKey == session.layout.stableKey() })
        assertEquals("opening must not read paragraphs before the giant one", 1, fx.chapterA.readCalls)
        assertEquals(setOf(4), fx.chapterA.paragraphsRead)
        assertEquals(fx.giant.length, fx.chapterA.charsRead.toInt())
        assertWindowBounded(session, "open")
        val openedStats = session.stats()
        assertTrue("groups are discovered lazily, not for the whole paragraph: ${openedStats.discoveredGroups}",
            openedStats.discoveredGroups < 40)
        assertTrue("retained working set is bounded: ${openedStats.workingSetLinesPeak}",
            openedStats.workingSetLinesPeak <= maxWindowLines + 64)
        println(
            "[V03-jvm] open groups=${openedStats.discoveredGroups} materializedGroups=${openedStats.materializedGroups} " +
                "materializedLines=${openedStats.materializedLines} wholeParagraphLayouts=${openedStats.wholeParagraphLayouts} " +
                "readCalls=${openedStats.readParagraphCalls} charsRead=${openedStats.charsRead}",
        )

        // 2) 20 screens of continuous scrolling inside the same giant paragraph.
        var scrolled = 0f
        for (i in 0 until 21) {
            val before = firstVisibleAnchor(session)
            val delta = viewport * (0.97f + (i % 3) * 0.03f) // 0.97 / 1.00 / 1.03 screens
            assertTrue("scroll step $i must move", session.scrollByPx(delta))
            scrolled += delta
            val a = firstVisibleAnchor(session)
            assertEquals("still inside the giant paragraph at step $i", 4, a.paragraphIndex)
            assertEquals(0, a.chapterOrder)
            assertTrue(
                "scroll step $i moves forward: line ${before.lineIndex} -> ${a.lineIndex}",
                a.lineIndex > before.lineIndex ||
                    (a.lineIndex == before.lineIndex && a.intraLineOffsetPx > before.intraLineOffsetPx),
            )
            assertWindowBounded(session, "screen $i")
        }
        assertTrue("scrolled at least 20 screens: $scrolled", scrolled >= 20f * viewport - 0.01f)
        val saved = firstVisibleAnchor(session)
        assertTrue("scrolled deep into the single paragraph: line ${saved.lineIndex}", saved.lineIndex >= 400)
        assertTrue("first visible line has a later source start: ${saved.sourceStart}", saved.sourceStart >= 8000)
        assertTrue("the in-line offset is real, not always zero: ${saved.intraLineOffsetPx}", saved.intraLineOffsetPx > 0f)
        assertTrue("the anchor's line box is respected: ${saved.intraLineOffsetPx} < ${session.layout.lineHeightPx + session.layout.paragraphSpacingPx}",
            saved.intraLineOffsetPx < session.layout.lineHeightPx + session.layout.paragraphSpacingPx)
        val afterScreens = session.stats()
        assertTrue("old groups leave the materialised window: evictions=${afterScreens.evictions}", afterScreens.evictions > 0)
        assertTrue("some discovered groups are no longer materialised",
            session.groups.any { !it.materialized && it.displayLines == null })
        assertTrue("materialisation is bounded by the window: peak=${afterScreens.materializedGroupsPeak}",
            afterScreens.materializedGroupsPeak <= maxWindowGroups)
        assertTrue("20 screens did not build the whole paragraph: ${afterScreens.discoveredGroups} groups",
            afterScreens.discoveredGroups < 160)
        assertEquals("only the giant paragraph was read", 1, fx.chapterA.readCalls)
        assertWindowBounded(session, "after 20 screens")
        println(
            "[V03-jvm] screens=20 anchorLine=${saved.lineIndex} sourceStart=${saved.sourceStart} " +
                "intra=${saved.intraLineOffsetPx} discoveredGroups=${afterScreens.discoveredGroups} " +
                "materializedGroups=${afterScreens.materializedGroups} materializedLines=${afterScreens.materializedLines} " +
                "peakGroups=${afterScreens.materializedGroupsPeak} peakLines=${afterScreens.materializedLinesPeak} " +
                "workingSetPeak=${afterScreens.workingSetLinesPeak} evictions=${afterScreens.evictions} " +
                "wholeParagraphLayouts=${afterScreens.wholeParagraphLayouts}",
        )

        // 3) Page turn by actual line bottoms + paragraph spacing; no cut or skipped line, reversible.
        val pageStart = firstVisibleAnchor(session)
        val visibleBefore = session.visibleLines()
        assertTrue(visibleBefore.isNotEmpty())
        val lastFullyVisible = visibleBefore.last { it.boxBottomInViewportPx <= viewport + 0.001f }
        assertTrue("page turn must move", session.pageForward())
        val afterPage = firstVisibleAnchor(session)
        assertEquals("page turn snaps to a line box top", 0f, afterPage.intraLineOffsetPx, 0.0001f)
        assertEquals("page turn lands on the very next line (no cut, no skip)", lastFullyVisible.lineIndex + 1, afterPage.lineIndex)
        assertEquals("the next line starts where the last fully visible line ends", lastFullyVisible.sourceEnd, afterPage.sourceStart)
        assertWindowBounded(session, "page forward")
        assertTrue("page backward must move", session.pageBackward())
        val afterBack = firstVisibleAnchor(session)
        assertEquals("backward page returns to the same line", pageStart.lineIndex, afterBack.lineIndex)
        assertEquals(pageStart.sourceStart, afterBack.sourceStart)
        assertEquals("backward page lands on a line box top (no cut line)", 0f, afterBack.intraLineOffsetPx, 0.001f)

        // 4) Exit and reopen with the same layout: exact line and in-line offset.
        val beforeClose = firstVisibleAnchor(session)
        session.close()
        assertEquals("closing releases every materialised line", 0, session.stats().materializedLines)
        assertEquals("closing releases every group", 0, session.groups.size)
        val reopened = session.reopen()
        val restored = firstVisibleAnchor(reopened)
        assertEquals("reopen restores the exact first visible line", beforeClose.lineIndex, restored.lineIndex)
        assertEquals(beforeClose.sourceStart, restored.sourceStart)
        assertEquals(beforeClose.sourceEnd, restored.sourceEnd)
        assertEquals(beforeClose.chapterOrder, restored.chapterOrder)
        assertEquals(beforeClose.paragraphIndex, restored.paragraphIndex)
        assertEquals("reopen restores the exact in-line offset", beforeClose.intraLineOffsetPx, restored.intraLineOffsetPx, 0.0001f)
        assertEquals("reopen restores the stable group key", beforeClose.groupKey, restored.groupKey)
        assertEquals(beforeClose, restored)
        assertWindowBounded(reopened, "reopen")
        assertEquals("reopen reads only the giant paragraph again", 2, fx.chapterA.readCalls)
        assertEquals(setOf(4), fx.chapterA.paragraphsRead)
        println(
            "[V03-jvm] reopen line=${restored.lineIndex} sourceStart=${restored.sourceStart} " +
                "intra=${restored.intraLineOffsetPx} exact=true readCalls=${fx.chapterA.readCalls} " +
                "wholeParagraphLayouts=${reopened.stats().wholeParagraphLayouts}",
        )

        // 5) Forward insertion of line groups (earlier paragraph) must not move the visible line.
        assertTrue("there is earlier content to insert", reopened.hasPrependableContent)
        val beforePrepend = firstVisibleAnchor(reopened)
        val visibleBeforePrepend = reopened.visibleLines()
        val indexBeforePrepend = reopened.anchorGroupIndex()
        val added = reopened.prependPreviousParagraph()
        assertTrue("prepend inserted earlier line groups: $added", added > 0)
        assertEquals("prepending does not move the reading anchor", beforePrepend, reopened.anchor)
        assertEquals("the anchor's list index shifts by the inserted groups", indexBeforePrepend + added, reopened.anchorGroupIndex())
        val visibleAfterPrepend = reopened.visibleLines()
        assertEquals(
            "visible source lines are identical after prepend",
            visibleBeforePrepend.map { Triple(it.chapterOrder, it.lineIndex, it.sourceStart) },
            visibleAfterPrepend.map { Triple(it.chapterOrder, it.lineIndex, it.sourceStart) },
        )
        assertEquals(
            "visible screen positions are identical after prepend",
            visibleBeforePrepend.map { it.boxTopInViewportPx },
            visibleAfterPrepend.map { it.boxTopInViewportPx },
        )
        assertTrue("prepend events are counted", reopened.stats().prepends >= 1)

        // Scroll up into the prepended paragraph and back down: the source line/offset returns.
        var upSteps = 0
        while (firstVisibleAnchor(reopened).paragraphIndex == 4 && upSteps < 25) {
            assertTrue(reopened.scrollByPx(-viewport) || firstVisibleAnchor(reopened).paragraphIndex != 4)
            upSteps++
        }
        val up = firstVisibleAnchor(reopened)
        assertTrue("scrolled up into earlier content: paragraph ${up.paragraphIndex} after $upSteps screens", up.paragraphIndex < 4)
        assertEquals("the paragraph before the giant one is reachable", 3, up.paragraphIndex)
        assertTrue("there is still earlier content or room to go back down", reopened.canScrollBackward() || up.paragraphIndex == 3)
        for (i in 0 until upSteps) {
            assertTrue("scroll back down step $i", reopened.scrollByPx(viewport))
        }
        val backDown = firstVisibleAnchor(reopened)
        assertEquals("up-then-down around a prepended group returns to the same line", beforePrepend.lineIndex, backDown.lineIndex)
        assertEquals(beforePrepend.sourceStart, backDown.sourceStart)
        assertEquals("and the same in-line offset", beforePrepend.intraLineOffsetPx, backDown.intraLineOffsetPx, 0.01f)

        // Insert all remaining earlier groups: still no drift, and the frontier reaches the book start.
        var guard = 0
        var totalAdded = 0
        while (guard++ < 10) {
            val more = reopened.prependPreviousParagraph()
            if (more == 0) break
            totalAdded += more
        }
        assertTrue("earlier paragraphs were prepended at the front: $totalAdded", totalAdded > 0)
        assertFalse("nothing remains before the book start", reopened.hasPrependableContent)
        assertEquals(0, reopened.prependPreviousParagraph())
        val afterAllPrepends = firstVisibleAnchor(reopened)
        assertEquals("prepending everything still keeps the line", beforePrepend.lineIndex, afterAllPrepends.lineIndex)
        assertEquals(beforePrepend.sourceStart, afterAllPrepends.sourceStart)
        assertEquals(beforePrepend.intraLineOffsetPx, afterAllPrepends.intraLineOffsetPx, 0.0001f)
        assertWindowBounded(reopened, "after prepends")
        assertEquals("prepends never re-read other chapters", setOf(4, 3, 2, 1, 0), fx.chapterA.paragraphsRead)
        assertEquals("chapter B was not touched by prepends", 0, fx.chapterB.readCalls)

        // 6) Cross-chapter splice: chapter A's tail flows directly into chapter B's title.
        val tailStart = paragraphStart(fx.chapterA, 5)
        assertTrue(reopened.jumpToSource(0, tailStart))
        val atTail = firstVisibleAnchor(reopened)
        assertEquals(0, atTail.chapterOrder)
        assertEquals(5, atTail.paragraphIndex)
        assertEquals(tailStart, atTail.sourceStart)
        var sawBothChapters = false
        var crossed = false
        for (step in 0 until 600) {
            val visible = reopened.visibleLines()
            if (visible.any { it.chapterOrder == 0 } && visible.any { it.chapterOrder == 1 }) sawBothChapters = true
            if (firstVisibleAnchor(reopened).chapterOrder == 1) {
                crossed = true
                break
            }
            assertTrue("crossing step $step must advance", reopened.scrollByPx(8f))
        }
        assertTrue("scrolling from chapter A's tail reaches chapter B", crossed)
        assertTrue("one viewport spanned chapter A's tail and chapter B's head", sawBothChapters)
        val crossAnchor = firstVisibleAnchor(reopened)
        assertEquals(1, crossAnchor.chapterOrder)
        assertEquals("ch-b", crossAnchor.chapterId)
        val crossGroups = reopened.groups
        val firstB = crossGroups.indexOfFirst { it.key.chapterOrder == 1 }
        assertTrue("chapter B groups were appended", firstB > 0)
        assertEquals("chapter B follows chapter A directly", 0, crossGroups[firstB - 1].key.chapterOrder)
        assertEquals("chapter B starts at its own paragraph 0", 0, crossGroups[firstB].paragraphIndex)
        assertEquals("chapter B's title starts at its chapter source 0", 0, crossGroups[firstB].sourceStart)
        assertTrue("chapter B's first group is its title", crossGroups[firstB].key.isTitle)
        assertEquals("chapter A's last group ends at chapter A's content end", chapterContentEnd(fx.chapterA), crossGroups[firstB - 1].sourceEnd)
        assertEquals("chapter B's first group starts where chapter A ends", 0, crossGroups[firstB].sourceStart)
        assertWindowBounded(reopened, "cross-chapter")
        println(
            "[V03-jvm] crossChapter firstBGroup=$firstB prevChapter=${crossGroups[firstB - 1].key.chapterOrder} " +
                "prevSourceEnd=${crossGroups[firstB - 1].sourceEnd} nextSourceStart=${crossGroups[firstB].sourceStart} " +
                "anchorLine=${crossAnchor.lineIndex} sawBothChapters=$sawBothChapters",
        )

        // 7) Chapter navigation stays available and lands on the chapter head.
        assertTrue("jump to chapter A", reopened.jumpToChapter(0))
        var head = firstVisibleAnchor(reopened)
        assertEquals(0, head.chapterOrder)
        assertEquals(0, head.paragraphIndex)
        assertEquals(0, head.lineIndex)
        assertEquals(0f, head.intraLineOffsetPx, 0.0001f)
        assertTrue("chapter A opens on its title", reopened.visibleLines().first().isTitle)
        assertTrue("jump to chapter B", reopened.jumpToChapter(1))
        head = firstVisibleAnchor(reopened)
        assertEquals(1, head.chapterOrder)
        assertEquals(0, head.paragraphIndex)
        assertEquals(0, head.lineIndex)
        assertEquals(0, head.sourceStart)
        assertEquals(0f, head.intraLineOffsetPx, 0.0001f)
        assertTrue("chapter B opens on its title", reopened.visibleLines().first().isTitle)
        assertFalse("unknown chapter is rejected", reopened.jumpToChapter(99))
        assertFalse("an empty chapter cannot be a jump target", reopened.jumpToChapter(2))
        assertEquals("a rejected jump keeps the current anchor", 1, firstVisibleAnchor(reopened).chapterOrder)
    }

    @Test
    fun emptyTitleOnlyAndShortBooksAreHandled() {
        // Empty book: no anchor, no groups, no fake scroll range and no crash.
        val emptySource = InMemoryChapterSource("empty", 0, mutableListOf(), hasTitle = false)
        val emptyBook = ScrollBook(listOf(emptySource), "rev1", "st1")
        val empty = ContinuousScrollSession(
            emptyBook, spec(), bodyConfig(), titleConfig(), metrics(), viewport,
            groupSize, buffer, startChapterOrder = 0, startParagraphIndex = 0,
        )
        empty.open()
        assertNull("an empty book has no reading anchor", empty.anchor)
        assertTrue(empty.groups.isEmpty())
        assertTrue(empty.visibleLines().isEmpty())
        assertFalse(empty.canScrollForward())
        assertFalse(empty.canScrollBackward())
        assertFalse("scrolling an empty book does nothing", empty.scrollByPx(viewport))
        assertFalse(empty.pageForward())
        assertFalse(empty.pageBackward())
        assertEquals(0, empty.prependPreviousParagraph())
        assertFalse(empty.hasPrependableContent)
        val emptyStats = empty.stats()
        assertEquals(0, emptyStats.materializedLines)
        assertEquals(0, emptyStats.discoveredGroups)
        assertEquals(0, emptyStats.wholeParagraphLayouts)
        assertNull("reopening an empty book stays empty", empty.reopen().anchor)

        // Title-only chapter: one title line, no body, no fake page.
        val onlyTitle = InMemoryChapterSource("title-only", 0, mutableListOf("第一章 仅标题"), hasTitle = true)
        val titleBook = ScrollBook(listOf(onlyTitle), "rev1", "st1")
        val titleSession = ContinuousScrollSession(
            titleBook, spec(), bodyConfig(), titleConfig(), metrics(), viewport,
            groupSize, buffer, startChapterOrder = 0, startParagraphIndex = 0,
        )
        titleSession.open()
        val titleAnchor = firstVisibleAnchor(titleSession)
        assertEquals(0, titleAnchor.chapterOrder)
        assertEquals(0, titleAnchor.paragraphIndex)
        assertTrue(titleAnchor.isTitle)
        assertEquals(1, titleSession.groups.size)
        val titleGroup = titleSession.groups.single()
        assertEquals(1, titleGroup.lineCount)
        assertEquals(40f, titleGroup.heightPx, 0.0001f)
        assertEquals(0f, titleGroup.gapBeforePx, 0.0001f)
        assertTrue(titleSession.visibleLines().single().isTitle)
        assertFalse("a title-only chapter has nothing below", titleSession.canScrollForward())
        assertFalse("there is nothing above the title", titleSession.canScrollBackward())
        assertFalse(titleSession.pageForward())
        assertEquals("reopen keeps the title anchor", titleAnchor, titleSession.reopen().anchor)

        // Short paragraphs: real paragraph gap, exact in-line offset and end-of-book clamp.
        val short = InMemoryChapterSource(
            "short", 0, mutableListOf("短段一。", "短段二，稍长一点，仍然只有一行。", "第三段。"), hasTitle = false,
        )
        val shortBook = ScrollBook(listOf(short), "rev1", "st1")
        val shortSession = ContinuousScrollSession(
            shortBook, spec(), bodyConfig(), titleConfig(), metrics(), viewport,
            groupSize, buffer, startChapterOrder = 0, startParagraphIndex = 0,
        )
        shortSession.open()
        assertEquals(3, shortSession.groups.size)
        assertTrue(shortSession.groups.all { it.lineCount == 1 })
        assertEquals("first paragraph has no gap before it", 0f, shortSession.groups[0].gapBeforePx, 0.0001f)
        assertEquals("later paragraphs use the paragraph spacing", 14f, shortSession.groups[1].gapBeforePx, 0.0001f)
        assertEquals(14f, shortSession.groups[2].gapBeforePx, 0.0001f)
        assertEquals(32f, shortSession.groups[0].heightPx, 0.0001f)
        assertEquals(46f, shortSession.groups[1].heightPx, 0.0001f)
        val start = firstVisibleAnchor(shortSession)
        assertEquals(0, start.paragraphIndex)
        assertEquals(0f, start.intraLineOffsetPx, 0.0001f)
        // The paragraph gap is part of the first line's box of the next paragraph: reaching the
        // second paragraph's first line takes the first line box (32) plus gap (14) plus inside.
        val intoSecond = 32f + 14f + 16f
        assertTrue(shortSession.scrollByPx(intoSecond))
        val second = firstVisibleAnchor(shortSession)
        assertEquals("scrolled into the second paragraph's first line", 1, second.paragraphIndex)
        assertEquals("the in-line offset includes the paragraph gap", 14f + 16f, second.intraLineOffsetPx, 0.001f)
        assertEquals("the second paragraph starts at its own source start", paragraphStart(short, 1), second.sourceStart)
        val visible = shortSession.visibleLines()
        assertEquals("the first paragraph has scrolled above the viewport", 1, visible.first().paragraphIndex)
        val bodyLine = visible.first { it.paragraphIndex == 1 }
        assertEquals("the first line box of a paragraph carries its gap", 14f + 32f, bodyLine.boxHeightPx, 0.0001f)
        assertEquals("the glyph top sits below the gap", 14f, bodyLine.textTopInViewportPx - bodyLine.boxTopInViewportPx, 0.0001f)
        assertEquals("the anchor line box top is at -intra", -30f, bodyLine.boxTopInViewportPx, 0.001f)
        // Everything fits on the tall viewport: there is no next screen to turn to.
        assertFalse("a fully visible tail has no next screen", shortSession.pageForward())
        // Shrink the viewport so paging has to use the real line bottoms; page forward reaches
        // the real end and clamps; nothing beyond the last line is invented.
        shortSession.setViewportHeight(60f)
        val steps = (0 until 5).count { shortSession.pageForward() }
        // Contract: one forward page lands on the very next line box (p2 is the last line
        // and fits the 60px viewport after the turn), so the remaining tail takes one step.
        assertEquals("page forward consumes the remaining tail line in one step", 1, steps)
        assertFalse("at the end there is nothing below", shortSession.canScrollForward())
        val atEnd = firstVisibleAnchor(shortSession)
        assertEquals("the end anchor stays on the last paragraph", 2, atEnd.paragraphIndex)
        assertEquals("the end anchor stays on the last line", 0, atEnd.lineIndex)
        assertEquals("the end anchor sits on a line boundary", 0f, atEnd.intraLineOffsetPx, 0.0001f)
        assertWindowBounded(shortSession, "short")
    }

    @Test
    fun layoutAndSpacingChangesRegroupWithoutReusingOldGroups() {
        val fx = fixture(60_000)
        val session = openSession(fx)
        for (i in 0 until 5) assertTrue(session.scrollByPx(viewport * 0.98f))
        val saved = firstVisibleAnchor(session)
        val oldKeys = session.groups.map { it.key }.toSet()
        val oldRanges = session.groups.flatMap { g -> g.ranges.map { it.startOffset to it.endOffset } }
        val oldLineHeight = session.layout.lineHeightPx

        // Change line height, paragraph spacing and the layout key: old groups must not be reused.
        val newSpec = spec(widthEm = 16f, lineHeight = 36f, paragraphSpacing = 18f, titleLineHeight = 44f, titleSpacingAfter = 16f, layoutKey = "w16-lh36-ps18")
        session.updateLayout(newSpec, bodyConfig(16f), titleConfig(16f), metrics(), metrics())
        val afterHeight = firstVisibleAnchor(session)
        val statsAfter = session.stats()
        assertEquals("layout rebuild is recorded once", 1L, statsAfter.layoutRebuilds)
        assertEquals("no old-layout group is reused", 0, statsAfter.reusedOldLayoutGroups)
        assertNotEquals("the layout identity changed", oldLineHeight, newSpec.lineHeightPx)
        assertTrue("the anchor is re-identified under the new layout", afterHeight.layoutKey == newSpec.stableKey())
        assertTrue("every discovered group belongs to the new layout", session.groups.all { it.key.layoutKey == newSpec.stableKey() })
        assertTrue("no old group key survives", session.groups.none { it.key in oldKeys })
        assertTrue("groups were regrouped at the new width",
            session.groups.flatMap { g -> g.ranges.map { it.startOffset to it.endOffset } } != oldRanges)
        assertTrue("every group honors the new line height",
            session.groups.all { abs(it.lineHeightPx - 36f) < 0.0001f })
        assertTrue("the new grouping uses at most groupSize lines",
            session.groups.all { it.lineCount in 1..groupSize })
        assertEquals("paragraph spacing reaches the geometry", 18f, newSpec.paragraphSpacingPx, 0.0001f)
        assertWindowBounded(session, "after line-height change")
        // Source-based restore: the restored line contains the saved source position (≤ 1 line).
        assertEquals(0, afterHeight.chapterOrder)
        assertEquals(4, afterHeight.paragraphIndex)
        assertEquals("a different layout restores to a line boundary", 0f, afterHeight.intraLineOffsetPx, 0.0001f)
        assertTrue(
            "the restored line contains the previously visible source start: [${afterHeight.sourceStart}, ${afterHeight.sourceEnd}) vs ${saved.sourceStart}",
            afterHeight.sourceStart <= saved.sourceStart && saved.sourceStart < afterHeight.sourceEnd,
        )
        val newVisible = session.visibleLines()
        assertTrue(newVisible.isNotEmpty())
        assertTrue("new line bottoms use the new line height: ${newVisible.first().boxHeightPx}",
            abs(newVisible.first().boxHeightPx - 36f) < 0.0001f || abs(newVisible.first().boxHeightPx - (18f + 36f)) < 0.0001f)

        // Paragraph spacing change: the first line box of the body paragraph carries the gap.
        val para2Start = paragraphStart(fx.chapterA, 2)
        assertTrue(session.jumpToSource(0, para2Start))
        val para2 = firstVisibleAnchor(session)
        assertEquals(2, para2.paragraphIndex)
        assertEquals(para2Start, para2.sourceStart)
        val para2Line = session.visibleLines().first()
        assertEquals("the paragraph gap belongs to the first line box", 18f + 36f, para2Line.boxHeightPx, 0.0001f)
        assertEquals(18f, para2Line.textTopInViewportPx - para2Line.boxTopInViewportPx, 0.0001f)

        // Viewport-height-only change: same groups (no regroup), same anchor, more visible lines.
        val beforeResize = firstVisibleAnchor(session)
        val layoutRebuildsBeforeResize = session.stats().layoutRebuilds
        val visibleAt900 = session.visibleLines().size
        val groupsBeforeResize = session.groups.map { it.key to it.ranges.map { r -> r.startOffset to r.endOffset } }
        session.setViewportHeight(1500f)
        session.refreshWindow()
        assertEquals("a viewport-height change keeps the anchor", beforeResize, session.anchor)
        assertTrue("a viewport-height change does not regroup existing groups",
            session.groups.map { it.key to it.ranges.map { r -> r.startOffset to r.endOffset } }.take(groupsBeforeResize.size) == groupsBeforeResize)
        assertEquals("a viewport-height change is not a layout rebuild", layoutRebuildsBeforeResize, session.stats().layoutRebuilds)
        assertTrue("a taller viewport reveals more lines", session.visibleLines().size >= visibleAt900)
        assertWindowBounded(session, "after viewport resize")

        // Width-only change (same heights): groups must be regrouped, source anchor preserved.
        val beforeWidth = firstVisibleAnchor(session)
        val keysBeforeWidth = session.groups.map { it.key }.toSet()
        val widthSpec = spec(widthEm = 24f, lineHeight = 36f, paragraphSpacing = 18f, titleLineHeight = 44f, titleSpacingAfter = 16f, layoutKey = "w24-lh36-ps18")
        session.updateLayout(widthSpec, bodyConfig(24f), titleConfig(24f), metrics(), metrics())
        val afterWidth = firstVisibleAnchor(session)
        val widthStats = session.stats()
        assertEquals(2L, widthStats.layoutRebuilds)
        assertEquals(0, widthStats.reusedOldLayoutGroups)
        assertTrue("width change regroups", session.groups.none { it.key in keysBeforeWidth })
        assertTrue("width change groups use the new layout key", session.groups.all { it.key.layoutKey == widthSpec.stableKey() })
        assertEquals(0f, afterWidth.intraLineOffsetPx, 0.0001f)
        assertTrue(
            "the restored line contains the saved source start after a width change",
            afterWidth.sourceStart <= beforeWidth.sourceStart && beforeWidth.sourceStart < afterWidth.sourceEnd,
        )
        assertWindowBounded(session, "after width change")
        println(
            "[V03-jvm] relayout savedLine=${saved.lineIndex} savedSource=${saved.sourceStart} " +
                "afterHeightLine=${afterHeight.lineIndex} afterWidthLine=${afterWidth.lineIndex} " +
                "reusedOldLayoutGroups=${widthStats.reusedOldLayoutGroups} rebuilds=${widthStats.layoutRebuilds}",
        )
    }

    @Test
    fun fiveHundredThousandCodePointSingleParagraphStaysBounded() {
        val giant = repeated("甲，乙。丙；丁！山桥下的风从远处来，船灯照着江面。", 500_000)
        assertEquals(500_000, giant.length)
        val source = InMemoryChapterSource("huge", 0, mutableListOf(giant), hasTitle = false)
        val book = ScrollBook(listOf(source), "rev1", "st1")
        val startedAt = System.nanoTime()
        val session = ContinuousScrollSession(
            book, spec(), bodyConfig(), titleConfig(), metrics(), viewport,
            groupSize, buffer, startChapterOrder = 0, startParagraphIndex = 0,
        )
        session.open()
        val opened = firstVisibleAnchor(session)
        assertEquals(0, opened.paragraphIndex)
        assertEquals(0, opened.lineIndex)
        assertEquals(0, opened.sourceStart)
        val openStats = session.stats()
        assertEquals("opening one paragraph reads it once", 1, openStats.readParagraphCalls)
        assertEquals("only the paragraph text is read", 500_000L, openStats.charsRead)
        assertEquals("retained text is the single active paragraph", 500_000, openStats.retainedTextChars)
        assertEquals("no whole-paragraph layout", 0, openStats.wholeParagraphLayouts)
        assertTrue("opening discovers only a bounded prefix of the paragraph: ${openStats.discoveredGroups} groups",
            openStats.discoveredGroups <= 40)
        assertTrue("materialised lines at open are bounded: ${openStats.materializedLines}", openStats.materializedLines <= maxWindowLines)
        assertTrue("materialised groups at open are bounded: ${openStats.materializedGroups}", openStats.materializedGroups <= maxWindowGroups)
        assertTrue("opening does not build the whole paragraph's line array: ${openStats.discoveredGroups * groupSize} lines",
            openStats.discoveredGroups * groupSize < 5_000)
        assertWindowBounded(session, "500k open")

        var scrolled = 0f
        for (i in 0 until 21) {
            val delta = viewport * (0.97f + (i % 3) * 0.03f)
            assertTrue(session.scrollByPx(delta))
            scrolled += delta
            assertWindowBounded(session, "500k screen $i")
        }
        assertTrue(scrolled >= 20f * viewport - 0.01f)
        val saved = firstVisibleAnchor(session)
        assertTrue("scrolled >= 400 lines into the 500k paragraph: ${saved.lineIndex}", saved.lineIndex >= 400)
        val depthStats = session.stats()
        assertEquals("the whole 500k paragraph is never whole-laid-out", 0, depthStats.wholeParagraphLayouts)
        assertEquals("still only one paragraph read", 1, depthStats.readParagraphCalls)
        assertEquals(500_000L, depthStats.charsRead)
        assertTrue("discovered groups stay far below the paragraph's full line count: ${depthStats.discoveredGroups}",
            depthStats.discoveredGroups * groupSize < 5_000)
        assertTrue("offscreen groups release glyph lines: evictions=${depthStats.evictions}", depthStats.evictions > 0)
        assertTrue("materialised lines stay bounded: ${depthStats.materializedLines} <= $maxWindowLines",
            depthStats.materializedLines <= maxWindowLines)
        assertTrue("materialised groups stay bounded: ${depthStats.materializedGroups} <= $maxWindowGroups",
            depthStats.materializedGroups <= maxWindowGroups)
        assertTrue("per-operation working set stays bounded: ${depthStats.workingSetLinesPeak} <= ${maxWindowLines + 128}",
            depthStats.workingSetLinesPeak <= maxWindowLines + 128)
        val afterScrollMs = (System.nanoTime() - startedAt) / 1_000_000.0

        val reopened = session.reopen()
        val restored = firstVisibleAnchor(reopened)
        assertEquals(saved.lineIndex, restored.lineIndex)
        assertEquals(saved.sourceStart, restored.sourceStart)
        assertEquals(saved.intraLineOffsetPx, restored.intraLineOffsetPx, 0.0001f)
        val reopenStats = reopened.stats()
        assertEquals(0, reopenStats.wholeParagraphLayouts)
        assertEquals("reopen reads the single paragraph once more", 2, source.readCalls)
        assertEquals(1, reopenStats.readParagraphCalls)
        assertEquals(500_000L, reopenStats.charsRead)
        assertTrue(reopenStats.materializedLines <= maxWindowLines)
        // Reopening inside the single 500k paragraph must stream from its start to the saved
        // line (no random-access line index); discovered groups are therefore bounded by the
        // saved depth plus the window, and stay far below the paragraph's full group count.
        val reopenGroupBound = restored.lineIndex / groupSize + maxWindowGroups + 4
        assertTrue(
            "reopen discovered groups ${reopenStats.discoveredGroups} <= depth bound $reopenGroupBound " +
                "(saved line ${restored.lineIndex}, full paragraph groups ~${"%.0f".format(500_000 / 18.0 / groupSize)})",
            reopenStats.discoveredGroups <= reopenGroupBound,
        )
        assertTrue(
            "reopen must not discover the whole giant paragraph: ${reopenStats.discoveredGroups * groupSize} lines",
            reopenStats.discoveredGroups * groupSize < 5_000,
        )
        assertWindowBounded(reopened, "500k reopen")
        val totalMs = (System.nanoTime() - startedAt) / 1_000_000.0
        println(
            "[V03-jvm] huge500k openGroups=${openStats.discoveredGroups} openLines=${openStats.materializedLines} " +
                "scrolledLines=${saved.lineIndex} scrolledSource=${saved.sourceStart} discoveredGroups=${depthStats.discoveredGroups} " +
                "materializedGroups=${depthStats.materializedGroups} materializedLines=${depthStats.materializedLines} " +
                "peakGroups=${depthStats.materializedGroupsPeak} peakLines=${depthStats.materializedLinesPeak} " +
                "workingSetPeak=${depthStats.workingSetLinesPeak} evictions=${depthStats.evictions} " +
                "retainedTextChars=${depthStats.retainedTextChars} readCalls=${depthStats.readParagraphCalls} " +
                "wholeParagraphLayouts=${depthStats.wholeParagraphLayouts} reopenMs=${"%.1f".format(afterScrollMs)} totalMs=${"%.1f".format(totalMs)}",
        )
    }
}
