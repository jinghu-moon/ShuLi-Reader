package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderJumpSessionTest {

    private fun target(
        chapter: Int,
        charOffset: Int,
        global: Long,
        title: String = "第${chapter + 1}章",
        context: String = "上下文",
        page: Int? = null,
    ) = ReaderJumpTarget(
        chapterIndex = chapter,
        charOffset = charOffset,
        globalOffset = global,
        pageInChapter = page,
        chapterTitle = title,
        context = context,
    )

    private val offsets = longArrayOf(0L, 4_000L, 9_000L)

    private fun characterResolver(totalChars: Long, snapshotOffsets: LongArray): (Double) -> ReaderJumpTarget? = { ratio ->
        val global = jumpGlobalOffsetForRatio(ratio, totalChars)
        locateJumpOffset(snapshotOffsets, global)?.let { (chapter, local) ->
            ReaderJumpTarget(
                chapterIndex = chapter,
                charOffset = local,
                globalOffset = global,
                chapterTitle = "第${chapter + 1}章",
                context = "目标上下文",
            )
        }
    }

    @Test
    fun previewDoesNotChangeHistory() {
        val history = ReaderJumpHistory()
        val session = JumpPreviewSession(history)
        val origin = target(chapter = 1, charOffset = 100, global = 4_100)
        session.begin(
            mode = JumpRatioMode.CharacterRatio,
            from = origin,
            resolver = characterResolver(totalChars = 10_000L, snapshotOffsets = offsets),
        )
        assertTrue(session.isActive)
        assertEquals(JumpRatioMode.CharacterRatio, session.mode)

        // A precise page count arriving mid-drag must not switch the locked character ratio.
        val previewHigh = session.update(0.8)
        assertNotNull(previewHigh)
        assertEquals(JumpRatioMode.CharacterRatio, previewHigh!!.mode)
        assertEquals(8_000L, previewHigh.target.globalOffset)
        assertEquals(1, previewHigh.target.chapterIndex)
        assertEquals(4_000, previewHigh.target.charOffset)
        assertTrue("preview must not record history", history.size == 0)

        // Changing the drag target changes only the preview.
        val previewLow = session.update(0.2)
        assertEquals(2_000L, previewLow!!.target.globalOffset)
        assertEquals(0, previewLow.target.chapterIndex)
        assertEquals(2_000, previewLow.target.charOffset)
        assertEquals(0, history.size)
        assertFalse(history.canGoBack)
        assertEquals("official progress must not be written by preview", origin, origin)

        val committed = session.commit(0.2)
        assertEquals(2_000L, committed!!.target.globalOffset)
        assertEquals(1, history.size)
        assertTrue(history.canGoBack)
        assertFalse(session.isActive)
        assertNull("session must not commit twice", session.commit(0.2))
        assertEquals(1, history.size)
    }

    @Test
    fun exactPageModeIsLockedForTheWholeDrag() {
        val history = ReaderJumpHistory()
        val session = JumpPreviewSession(history)
        val origin = target(chapter = 0, charOffset = 0, global = 0, page = 0)
        session.begin(
            mode = JumpRatioMode.ExactBookPages,
            from = origin,
            resolver = { ratio ->
                val page = jumpPageForRatio(ratio, 10)
                // 10 pages over 3 chapters: 4, 3, 3.
                val (chapter, pageInChapter) = when {
                    page <= 4 -> 0 to (page - 1)
                    page <= 7 -> 1 to (page - 5)
                    else -> 2 to (page - 8)
                }
                target(
                    chapter = chapter,
                    charOffset = 0,
                    global = offsets[chapter],
                    page = pageInChapter,
                    title = "第${chapter + 1}章",
                )
            },
        )
        val first = session.update(0.5)!!
        assertEquals(JumpRatioMode.ExactBookPages, first.mode)
        assertEquals("page 5 is chapter 1 page 0", 1, first.target.chapterIndex)
        assertEquals(0, first.target.pageInChapter)
        assertEquals(0, history.size)

        val committed = session.commit(1.0)!!
        assertEquals("page 10 is chapter 2 page 2", 2, committed.target.chapterIndex)
        assertEquals(2, committed.target.pageInChapter)
        assertEquals(1, history.size)
    }

    @Test
    fun cancelDoesNotPushHistoryOrLeavePreviewActive() {
        val history = ReaderJumpHistory()
        val session = JumpPreviewSession(history)
        val origin = target(chapter = 0, charOffset = 10, global = 10)
        session.begin(
            mode = JumpRatioMode.CharacterRatio,
            from = origin,
            resolver = characterResolver(totalChars = 10_000L, snapshotOffsets = offsets),
        )
        session.update(0.7)
        session.cancel()
        assertFalse(session.isActive)
        assertNull(session.currentPreview)
        assertNull(session.commit(0.7))
        assertNull(session.update(0.7))
        assertEquals(0, history.size)
        assertFalse(history.canGoBack)
    }

    @Test
    fun secondBeginReplacesAnAbandonedPreviewWithoutHistory() {
        val history = ReaderJumpHistory()
        val session = JumpPreviewSession(history)
        val origin = target(chapter = 1, charOffset = 0, global = 4_000)
        session.begin(JumpRatioMode.CharacterRatio, origin, characterResolver(10_000L, offsets))
        session.update(0.9)
        session.begin(JumpRatioMode.CharacterRatio, origin, characterResolver(10_000L, offsets))
        session.commit(0.1)
        assertEquals(1, history.size)
        assertEquals(4_000L, history.backTarget { it }!!.globalOffset)
    }

    @Test
    fun backTargetReturnsOriginalAndReResolvesAfterRechaptering() {
        val history = ReaderJumpHistory()
        val original = target(chapter = 1, charOffset = 100, global = 4_100, context = "原句")
        val destination = target(chapter = 2, charOffset = 10, global = 9_010)
        assertTrue(history.record(original, destination, JumpRatioMode.CharacterRatio))
        assertEquals(1, history.size)

        // The source was re-chaptered: the same global offset is now in chapter 2 at offset 100.
        val rebased = history.backTarget { old ->
            ReaderJumpTarget(
                chapterIndex = 2,
                charOffset = 100,
                globalOffset = old.globalOffset,
                chapterTitle = "合并后的章",
                context = old.context,
            )
        }
        assertNotNull(rebased)
        assertEquals(2, rebased!!.chapterIndex)
        assertEquals(100, rebased.charOffset)
        assertEquals(4_100L, rebased.globalOffset)
        assertEquals("原句", rebased.context)
        assertEquals(0, history.size)
        assertNull(history.backTarget { it })
    }

    @Test
    fun backTargetSkipsEntriesThatNoLongerResolve() {
        val history = ReaderJumpHistory()
        history.record(target(0, 0, 0), target(1, 0, 4_000), JumpRatioMode.CharacterRatio)
        history.record(target(1, 0, 4_000), target(2, 0, 9_000), JumpRatioMode.CharacterRatio)
        val result = history.backTarget { old ->
            if (old.globalOffset == 4_000L) null else old
        }
        assertEquals(0L, result!!.globalOffset)
        assertEquals(0, history.size)
    }

    @Test
    fun historyIgnoresNoOpAndKeepsOnlyTheNewestEntries() {
        val history = ReaderJumpHistory(maxEntries = 3)
        val same = target(0, 0, 0)
        assertFalse(history.record(same, same, JumpRatioMode.CharacterRatio))
        assertEquals(0, history.size)
        repeat(5) { index ->
            history.record(
                target(0, index, index.toLong()),
                target(1, index, 4_000L + index),
                JumpRatioMode.CharacterRatio,
            )
        }
        assertEquals(3, history.size)
        // Newest entry is returned first; the two oldest were evicted.
        assertEquals(4L, history.backTarget { it }!!.globalOffset)
        assertEquals(3L, history.backTarget { it }!!.globalOffset)
        assertEquals(2L, history.backTarget { it }!!.globalOffset)
        assertNull(history.backTarget { it })
    }

    @Test
    fun globalOffsetsUseDoubleRatioAndLongRange() {
        assertEquals(8_000_000_000L, jumpGlobalOffsetForRatio(0.8, 10_000_000_000L))
        assertEquals(1_250_000_000L, jumpGlobalOffsetForRatio(0.125, 10_000_000_000L))
        assertEquals(0L, jumpGlobalOffsetForRatio(-1.0, 1_000L))
        assertEquals(999L, jumpGlobalOffsetForRatio(2.0, 1_000L))
        assertEquals(0L, jumpGlobalOffsetForRatio(Double.NaN, 1_000L))
        assertEquals(0L, jumpGlobalOffsetForRatio(0.5, 0L))

        assertEquals(1, jumpPageForRatio(0.0, 10))
        assertEquals(4, jumpPageForRatio(0.5, 9))
        assertEquals(10, jumpPageForRatio(1.0, 10))
        assertEquals(1, jumpPageForRatio(0.5, 0))
    }

    @Test
    fun locateJumpOffsetFindsChapterByLargestStart() {
        assertEquals(0 to 1, locateJumpOffset(offsets, 1L))
        assertEquals(1 to 0, locateJumpOffset(offsets, 4_000L))
        assertEquals(1 to 999, locateJumpOffset(offsets, 4_999L))
        assertEquals(2 to 0, locateJumpOffset(offsets, 9_000L))
        assertEquals(2 to 500, locateJumpOffset(offsets, 9_500L))
        assertNull(locateJumpOffset(LongArray(0), 10L))
    }

    @Test
    fun exactPageHistoryIgnoresOnlyTheSamePage() {
        val history = ReaderJumpHistory()
        val page0 = target(1, charOffset = 0, global = 4_000, page = 0)
        assertFalse(history.record(page0, target(1, 0, 4_000, page = 0), JumpRatioMode.ExactBookPages))
        assertTrue(history.record(page0, target(1, 0, 4_000, page = 1), JumpRatioMode.ExactBookPages))
        assertEquals(1, history.size)
    }

    @Test
    fun characterHistoryNoOpIgnoresTheFromPageIndex() {
        val history = ReaderJumpHistory()
        val from = target(0, charOffset = 100, global = 100, page = 3)
        val to = target(0, charOffset = 100, global = 100, page = null)
        assertFalse(history.record(from, to, JumpRatioMode.CharacterRatio))
        assertTrue(history.record(from, target(0, 101, 101, page = null), JumpRatioMode.CharacterRatio))
        assertEquals(1, history.size)
    }
}
