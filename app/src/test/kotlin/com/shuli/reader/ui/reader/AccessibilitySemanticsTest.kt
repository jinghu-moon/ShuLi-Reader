package com.shuli.reader.ui.reader

import com.shuli.reader.data.ReaderBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V05 JVM contract (`onlyVisibleContentIsAnnounced`): only visible on-screen rows become
 * semantic nodes in logical source order; prefetch/offscreen rows are never announced or
 * focusable; day/night body contrast stays >=4.5:1; touch targets keep a 48dp physical floor
 * under font scaling; system-bar/cutout/gesture insets keep actions in the safe area.
 */
class AccessibilitySemanticsTest {
    private fun row(key: String, text: String, start: Int, visible: Boolean, heading: Boolean = false) =
        SemanticSourceRow(key, text, start, start + text.length, visible, heading, listOf("下一页"))

    @Test
    fun onlyVisibleContentIsAnnounced() {
        val rows = listOf(
            row("prefetch-prev", "预取上一页不应朗读", 0, visible = false),
            row("visible-2", "第二行可见正文。", 200, visible = true),
            row("visible-1", "第一章 标题", 100, visible = true, heading = true),
            row("prefetch-next", "预取下一页不应朗读", 300, visible = false),
            row("visible-3", "第三行可见正文。", 250, visible = true),
        )
        val nodes = ReaderAccessibility.visibleNodes(rows)
        assertEquals("only visible rows are announced", 3, nodes.size)
        assertEquals("logical source order", listOf("visible-1", "visible-2", "visible-3"), nodes.map { it.key })
        assertTrue("heading is announced as heading", nodes.first().isHeading)
        assertTrue(nodes.first().contentDescription.startsWith("标题。"))
        assertEquals("visible text is preserved", "第二行可见正文。", nodes[1].text)
        assertFalse("prefetch previous row is not announced",
            ReaderAccessibility.isAnnounced(rows[0], nodes))
        assertFalse("prefetch next row is not announced",
            ReaderAccessibility.isAnnounced(rows[3], nodes))
        assertTrue(nodes.any { "visible-2" == it.key })
        assertEquals("hidden rows are explicitly tracked", 2, ReaderAccessibility.hiddenRows(rows).size)
        assertTrue(ReaderAccessibility.hiddenRows(rows).all { !it.visible })
        assertTrue("nodes carry at least 48dp target metadata",
            nodes.all { it.minTouchTargetDp >= ReaderAccessibility.MIN_TOUCH_TARGET_DP })
        assertEquals("blank rows never become nodes", emptyList<AccessibleNode>(),
            ReaderAccessibility.visibleNodes(listOf(row("blank", "   ", 1, true))))
        assertEquals("hidden-only page has no nodes", emptyList<AccessibleNode>(),
            ReaderAccessibility.visibleNodes(listOf(row("hidden-page", "整页离屏", 0, false))))

        // Body contrast >= 4.5:1 in every day/night reader background.
        for (theme in ReaderBackground.entries) {
            val (ink, paper) = ReaderAccessibility.bodyColours(theme)
            val ratio = ReaderAccessibility.contrastRatio(ink, paper)
            assertTrue("${theme.name} body contrast $ratio must be >= 4.5", ratio >= 4.5)
            assertTrue(ReaderAccessibility.meetsBodyContrast(ink, paper))
        }
        val day = ReaderAccessibility.bodyContrastFor(ReaderBackground.PaperWhite)
        val night = ReaderAccessibility.bodyContrastFor(ReaderBackground.Night)
        assertTrue("day contrast $day", day >= 4.5)
        assertTrue("night contrast $night", night >= 4.5)
        assertEquals("contrast is symmetric", day, ReaderAccessibility.contrastRatio(0xFFFFFFFF.toInt(), 0xFF1F1F1F.toInt()), 0.0001)

        // Touch targets: physical 48dp floor, independent of font scale.
        val density = 2.75f
        val minPx = ReaderAccessibility.minimumTouchTargetPx(density)
        assertEquals(132f, minPx, 0.001f)
        assertTrue(ReaderAccessibility.fitsTouchTarget(132f, 132f, density))
        assertTrue(ReaderAccessibility.fitsTouchTarget(150f, 132f, density))
        assertFalse("131px is below 48dp", ReaderAccessibility.fitsTouchTarget(131f, 132f, density))
        assertFalse("height below 48dp fails", ReaderAccessibility.fitsTouchTarget(132f, 120f, density))
        assertEquals("font scaling must not shrink the touch target",
            minPx, ReaderAccessibility.minimumTouchTargetPx(density, fontScale = 2f), 0.001f)
        assertTrue(ReaderAccessibility.fitsTouchTarget(132f, 132f, density, fontScale = 2f))

        // System bars/cutout/gesture insets: bottom actions remain inside safe bounds.
        val insets = DisplayInsets(left = 60, top = 80, right = 60, bottom = 120)
        val viewportW = 1080
        val viewportH = 2200
        val action = ReaderAccessibility.safeActionBounds(viewportW, viewportH, insets, density)
        assertTrue("action must stay inside safe area: $action",
            ReaderAccessibility.isSafeBounds(action, viewportW, viewportH, insets))
        assertTrue(action.left >= insets.left)
        assertTrue(action.top >= insets.top)
        assertTrue(action.right <= viewportW - insets.right)
        assertTrue(action.bottom <= viewportH - insets.bottom)
        assertTrue("48dp action inside safe area", ReaderAccessibility.fitsTouchTarget(action.width, action.height, density))
        assertEquals("48dp width", 132f, action.width, 0.001f)
        assertEquals("bottom action sits above navigation inset", 2058f, action.bottom, 0.001f)

        // Font scaling: line height grows with system fontScale; bounded support up to 2x.
        val baseLine = ReaderAccessibility.bodyLineHeightPx(18f, 1.6f, density, 1f)
        val scaledLine = ReaderAccessibility.bodyLineHeightPx(18f, 1.6f, density, 1.5f)
        assertTrue(scaledLine > baseLine)
        assertEquals(baseLine * 1.5f, scaledLine, 0.001f)
        assertTrue(ReaderAccessibility.supportsLargeFontScale(1f, viewportW, density))
        assertTrue(ReaderAccessibility.supportsLargeFontScale(2f, viewportW, density))
        assertFalse(ReaderAccessibility.supportsLargeFontScale(2.5f, viewportW, density))
        assertFalse(ReaderAccessibility.supportsLargeFontScale(0.8f, viewportW, density))

        // Touch/reduce-motion/haptics preference switches remain explicit and testable.
        val prefs = AccessibilityPreferences()
        assertFalse(prefs.reduceMotion)
        assertTrue(prefs.touchFeedback)
        assertTrue(prefs.haptics)
        val reduced = prefs.copy(reduceMotion = true, touchFeedback = false, haptics = false)
        assertTrue(reduced.reduceMotion)
        assertFalse(reduced.touchFeedback || reduced.haptics)

        println(
            "[V05] visibleNodes=${nodes.size} hidden=${ReaderAccessibility.hiddenRows(rows).size} " +
                "dayContrast=${"%.2f".format(day)} nightContrast=${"%.2f".format(night)} " +
                "minTouchPx=$minPx action=$action scaledLine=$scaledLine",
        )
    }
}
