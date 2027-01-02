package com.shuli.reader.device

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.AndroidFontMetrics
import reader.layout.AnchorAffinity
import reader.layout.ColdJumpKey
import reader.layout.ColdJumpSession
import reader.layout.ExactPageResult
import reader.layout.LayoutConfig
import reader.layout.ParagraphLayouter
import reader.layout.PersistedJumpPosition
import reader.layout.TextAlign

/**
 * P06 D evidence (`localJumpStaysStableWhenExactPagesArrive`) on a real Android Paint/font:
 * local and exact page boundaries are generated from measured line starts on the device, then
 * a cold jump to the middle of the chapter is checked for temporary-frame stability,
 * reversible local paging, no reflow when exact pages arrive, hot/cold equality after the next
 * active navigation, and non-persistence of temporary page ordinals.
 */
class ColdJumpDeviceTest {
    @Test
    fun localJumpStaysStableWhenExactPagesArrive() {
        val paint = Paint().apply {
            isAntiAlias = true
            textSize = 40f
        }
        val metrics = AndroidFontMetrics(paint)
        val cfg = LayoutConfig(
            fontSize = 40f,
            lineWidth = 720f,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            allowShortAsciiBreak = true,
        )
        val unit = "甲，乙。丙；丁！这是一段用于冷跳设备测试的中文正文。"
        val text = buildString { repeat(180) { append(unit) } }
        val lines = ParagraphLayouter(cfg, metrics).layout(text)
        assertTrue("device layout must produce many lines: ${lines.size}", lines.size >= 120)
        val lineStarts = lines.map { it.startOffset }.distinct().sorted()
        assertEquals(0, lineStarts.first())
        val chapterLength = text.length

        // Two different legal page grids over the same measured lines: local temporary pages use
        // every 4th line, exact pages use every 6th line (so page boundaries differ).
        val localStarts = lineStarts.filterIndexed { i, _ -> i % 4 == 0 }
        val exactStarts = lineStarts.filterIndexed { i, _ -> i % 6 == 0 }
        assertTrue("local and exact boundaries must differ", localStarts != exactStarts)
        assertEquals(0, localStarts.first())
        assertEquals(0, exactStarts.first())

        val targetLine = lineStarts[lineStarts.size / 2]
        val target = targetLine
        val highlightStart = target
        val highlightEnd = minOf(chapterLength, target + 2)
        val key = ColdJumpKey("device-book", "rev-device", "st-device", "layout-device", "ch-device")
        val exact = ExactPageResult(key, exactStarts, exactStarts.size)

        val cold = ColdJumpSession.coldJump(
            key, chapterLength, target, highlightStart, highlightEnd, localStarts,
        )
        val temp = cold.currentFrame
        assertTrue("cold jump starts temporary", temp.temporary)
        assertTrue("temporary page start is a legal measured line boundary", localStarts.contains(temp.pageStart))
        assertNull("temporary frame claims no global page", temp.globalPage)
        assertNull("temporary page ordinal must not be persistable", cold.persistableGlobalPage)
        assertEquals(
            PersistedJumpPosition("device-book", "rev-device", "st-device", target, AnchorAffinity.After),
            cold.persistablePosition(),
        )
        val targetPercent = target.toDouble() / chapterLength * 100.0
        assertEquals("source percentage first", targetPercent, temp.percent, 1e-9)
        assertEquals(highlightStart, temp.highlightStart)
        assertEquals(highlightEnd, temp.highlightEnd)

        // Local next/previous stay on measured boundaries and are reversible.
        val next = cold.next()
        assertTrue("local next start is measured", localStarts.contains(next.pageStart))
        assertEquals("local previous restores the exact temporary frame", temp, cold.previous())
        assertTrue("consumed boundary retained", cold.consumedBoundaries().contains(temp.pageStart))

        // Exact pages arrive from background counting: no reflow, no total/global claim yet.
        val before = cold.currentFrame
        assertTrue(cold.onExactArrived(exact))
        assertEquals("exact arrival must not change the current frame", before, cold.currentFrame)
        assertFalse(cold.exactApplied)
        assertNotNull(cold.pendingExact)
        assertTrue(cold.currentFrame.temporary)
        assertNull(cold.persistableGlobalPage)

        // Hot jump with exact pages already known.
        val hot = ColdJumpSession.hotJump(
            key, chapterLength, target, highlightStart, highlightEnd, exact,
        )
        val hotFrame = hot.currentFrame
        assertFalse(hotFrame.temporary)
        assertTrue(hotFrame.exactApplied)
        assertTrue("exact page start is a measured line boundary", exactStarts.contains(hotFrame.pageStart))
        assertTrue("hot frame has exact global page", (hotFrame.globalPage ?: 0L) >= 1L)
        assertEquals(exactStarts.size, hotFrame.totalPages)
        assertEquals(targetPercent, hotFrame.percent, 1e-9)
        assertEquals(highlightStart, hotFrame.highlightStart)
        assertTrue("exact global page is persistable", hot.persistableGlobalPage != null)

        // Next active navigation applies exact pages and equals the hot jump frame.
        val rebased = cold.rebaseToExactOnNextNavigation()
        assertEquals("cold after exact + active navigation equals hot", hotFrame, rebased)
        assertTrue(cold.exactApplied)
        assertNull(cold.pendingExact)
        assertNull("temporary ordinal gone after exact switch", cold.currentFrame.localPageOrdinal)
        val hotNext = hot.next()
        val coldNext = cold.next()
        assertEquals("hot next equals cold next", hotNext, coldNext)
        val hotBack = hot.previous()
        val coldBack = cold.previous()
        assertEquals("hot previous equals cold previous", hotBack, coldBack)
        assertEquals(hotFrame, coldBack)

        // Next/previous before exact arrival stay local and reversible even after exact arrives.
        run {
            val s = ColdJumpSession.coldJump(key, chapterLength, target, highlightStart, highlightEnd, localStarts)
            val localNext = s.next()
            assertTrue(s.onExactArrived(exact))
            assertEquals(localNext, s.currentFrame)
            val after = s.next()
            assertTrue("after active navigation the frame is exact", after.exactApplied)
            assertFalse(after.temporary)
            assertEquals(highlightStart, after.highlightStart)
        }

        println(
            "[P06-device] lines=${lines.size} chapterLength=$chapterLength localPages=${localStarts.size} " +
                "exactPages=${exactStarts.size} tempStart=${temp.pageStart} hotStart=${hotFrame.pageStart} " +
                "target=$target percent=${temp.percent}",
        )
    }
}
