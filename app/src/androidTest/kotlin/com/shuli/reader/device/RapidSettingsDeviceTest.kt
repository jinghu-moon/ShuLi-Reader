package com.shuli.reader.device

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.AndroidFontMetrics
import reader.layout.AnchorAffinity
import reader.layout.FooterSnapshot
import reader.layout.LayoutConfig
import reader.layout.ParagraphLayouter
import reader.layout.RapidSettingsSession
import reader.layout.RenderOnlySpec
import reader.layout.SettingsAnchor
import reader.layout.SettingsFrame
import reader.layout.SettingsLayoutSpec
import reader.layout.SettingsResultOutcome
import reader.layout.SettingsStartOutcome
import reader.layout.TextAlign

/**
 * H05 D evidence (`rapidSettingsOnlyPublishLastKey`) on the real Android Paint/font stack:
 * ten rapid font-size changes only compute/accept the final key, the original anchor is fixed,
 * the debounce/release starts once, old results cannot overwrite the footer, and a color-only
 * change leaves the measured line count and layout starts unchanged.
 */
class RapidSettingsDeviceTest {
    @Test
    fun rapidSettingsOnlyPublishLastKey() {
        val unit = "甲，乙。丙；丁！这是一段用于连续调参设备测试的中文正文，字号不断变化。"
        val text = buildString { repeat(90) { append(unit) } }
        fun lineCountFor(sizePx: Float): Int {
            val paint = Paint().apply {
                isAntiAlias = true
                textSize = sizePx
            }
            val metrics = AndroidFontMetrics(paint)
            val cfg = LayoutConfig(
                fontSize = sizePx,
                lineWidth = 720f,
                firstLineIndentEm = 2f,
                autoSpaceEm = 0.25f,
                align = TextAlign.JUSTIFY,
                compactPunct = true,
                elasticSqueeze = true,
                hangPunct = true,
                allowShortAsciiBreak = true,
            )
            val lines = ParagraphLayouter(cfg, metrics).layout(text)
            assertTrue("device layout must produce lines", lines.isNotEmpty())
            return lines.size
        }

        val anchor = SettingsAnchor("device-book", "rev-device", "st-device", 100, AnchorAffinity.After)
        val starts = ArrayList<Triple<Long, String, SettingsAnchor>>()
        val session = RapidSettingsSession(debounceMs = 600) { seq, spec, key, fixedAnchor ->
            starts += Triple(seq, key, fixedAnchor)
        }
        session.beginBurst(anchor)
        val sizes = (0 until 10).map { 28f + it }
        val outcomes = sizes.mapIndexed { i, size ->
            val out = session.onSettingChange(i * 35L, SettingsLayoutSpec(fontSizeSp = size))
            assertFalse(out.memoryHit)
            assertTrue(out.scheduled)
            assertNull("no publication during burst", session.footer())
            assertEquals("anchor fixed across burst", anchor, session.anchor)
            out
        }
        assertTrue(starts.isEmpty())
        val lastChange = 9 * 35L
        assertTrue(session.onTick(lastChange + 599) is SettingsStartOutcome.None)
        val started = session.onTick(lastChange + 600)
        assertTrue("final key starts once at debounce", started is SettingsStartOutcome.Started)
        assertTrue(session.onRelease(lastChange + 600) is SettingsStartOutcome.None)
        assertEquals("all ten changes compute once", 1, session.layoutStartCount)
        assertEquals(1, starts.size)
        val finalOutcome = outcomes.last()
        assertEquals(finalOutcome.layoutKey, starts.single().second)
        assertEquals(anchor, starts.single().third)

        // Real measured line count of the final font size on this device.
        val finalLines = lineCountFor(sizes.last())
        // Old intermediate result is stale and cannot touch the footer.
        val first = outcomes.first()
        assertTrue(
            session.onResult(first.requestSeq, SettingsFrame(first.requestSeq, first.layoutKey, anchor, 1))
                is SettingsResultOutcome.Ignored,
        )
        assertNull(session.footer())
        val accepted = session.onResult(
            finalOutcome.requestSeq,
            SettingsFrame(finalOutcome.requestSeq, finalOutcome.layoutKey, anchor, finalLines),
        )
        assertTrue(accepted is SettingsResultOutcome.Accepted)
        val footer: FooterSnapshot = (accepted as SettingsResultOutcome.Accepted).footer
        assertEquals(finalOutcome.layoutKey, footer.layoutKey)
        assertEquals(anchor, footer.anchor)
        assertEquals(finalLines, footer.lineCount)
        assertEquals(setOf(finalOutcome.layoutKey), session.publishedLayoutKeys())
        assertEquals(anchor, session.currentFrame()!!.anchor)
        // Real color-only change: no relayout, no key change, footer unchanged, line count equal.
        val startsBefore = session.layoutStartCount
        val linesBeforeColor = lineCountFor(sizes.last())
        assertTrue(session.onRenderChange(RenderOnlySpec(colorArgb = 0xFF00AAFF.toInt(), theme = "dark")))
        val linesAfterColor = lineCountFor(sizes.last())
        assertEquals("color must not change line breaks", linesBeforeColor, linesAfterColor)
        assertEquals("color change starts no layout", startsBefore, session.layoutStartCount)
        assertEquals(finalOutcome.layoutKey, session.currentLayoutKey())
        assertEquals(footer, session.footer())
        assertTrue(session.onTick(lastChange + 5000) is SettingsStartOutcome.None)
        assertEquals(1, session.layoutStartCount)
        assertEquals(anchor, session.currentFrame()!!.anchor)
        println(
            "[H05-device] sizes=${sizes.first()}..${sizes.last()} starts=${session.layoutStartCount} " +
                "finalLines=$finalLines anchor=${footer.anchor.utf16} colorLines=$linesAfterColor " +
                "key=${footer.layoutKey}",
        )
    }
}
