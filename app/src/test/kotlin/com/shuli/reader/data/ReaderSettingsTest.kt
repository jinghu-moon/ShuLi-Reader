package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSettingsTest {

    @Test
    fun `defaults are inside their own ranges`() {
        val defaults = ReaderSettings()
        assertEquals(defaults, defaults.normalized())
        assertEquals(2f, defaults.firstLineIndentEm)
        assertEquals(18f, defaults.fontSizeSp)
        assertEquals(BodyAlign.Justify, defaults.bodyAlign)
        assertTrue(defaults.bodyIndentApplies)
        assertTrue(defaults.bodyHangAllowed)
        assertTrue(defaults.elasticSqueeze)
        assertTrue(defaults.widowOrphanControl)
    }

    @Test
    fun `body align controls indent and hanging eligibility`() {
        assertTrue(ReaderSettings(bodyAlign = BodyAlign.Justify).bodyIndentApplies)
        assertTrue(ReaderSettings(bodyAlign = BodyAlign.Start).bodyIndentApplies)
        assertFalse(ReaderSettings(bodyAlign = BodyAlign.Center).bodyIndentApplies)
        assertFalse(ReaderSettings(bodyAlign = BodyAlign.End).bodyIndentApplies)

        assertTrue(ReaderSettings(bodyAlign = BodyAlign.Justify).bodyHangAllowed)
        assertTrue(ReaderSettings(bodyAlign = BodyAlign.End).bodyHangAllowed)
        assertFalse(ReaderSettings(bodyAlign = BodyAlign.Start).bodyHangAllowed)
        assertFalse(ReaderSettings(bodyAlign = BodyAlign.Center).bodyHangAllowed)
    }

    @Test
    fun `clamps body title header and footer values independently`() {
        val settings = ReaderSettings(
            fontSizeSp = 99f,
            lineHeight = 0.1f,
            paragraphSpacing = 9f,
            horizontalPaddingDp = 200,
            bodyPaddingTopDp = -5,
            bodyPaddingBottomDp = 99,
            firstLineIndentEm = 9f,
            letterSpacingEm = 0.5f,
            titleFontSizeSp = 99f,
            titleLineHeight = 0.1f,
            titleLetterSpacingEm = 0.8f,
            titleSpacingAfterEm = 9f,
            minLastLineGlyphs = 10,
            brightness = 5f,
            headerFontSizeSp = 28f,
            headerLineHeight = 0.4f,
            headerLetterSpacingEm = -0.5f,
            headerAlpha = 2f,
            headerPaddingTopDp = 120,
            headerPaddingBottomDp = -2,
            footerFontSizeSp = 4f,
            footerLineHeight = 4f,
            footerLetterSpacingEm = 0.9f,
            footerAlpha = 0f,
            footerPaddingTopDp = 90,
            footerPaddingBottomDp = -10,
        ).normalized()

        assertEquals(ReaderSettings.MAX_FONT_SIZE, settings.fontSizeSp)
        assertEquals(ReaderSettings.LINE_HEIGHT_RANGE.start, settings.lineHeight)
        assertEquals(ReaderSettings.PARAGRAPH_SPACING_RANGE.endInclusive, settings.paragraphSpacing)
        assertEquals(ReaderSettings.MAX_HORIZONTAL_PADDING, settings.horizontalPaddingDp)
        assertEquals(0, settings.bodyPaddingTopDp)
        assertEquals(48, settings.bodyPaddingBottomDp)
        assertEquals(4f, settings.firstLineIndentEm)
        assertEquals(ReaderSettings.LETTER_SPACING_RANGE.endInclusive, settings.letterSpacingEm)
        assertEquals(ReaderSettings.TITLE_FONT_SIZE_RANGE.endInclusive, settings.titleFontSizeSp)
        assertEquals(ReaderSettings.TITLE_LINE_HEIGHT_RANGE.start, settings.titleLineHeight)
        assertEquals(ReaderSettings.WIDE_LETTER_SPACING_RANGE.endInclusive, settings.titleLetterSpacingEm)
        assertEquals(ReaderSettings.TITLE_SPACING_AFTER_RANGE.endInclusive, settings.titleSpacingAfterEm)
        assertEquals(4, settings.minLastLineGlyphs)
        assertEquals(1f, settings.brightness)
        assertEquals(ReaderSettings.HF_SIZE_RANGE.endInclusive, settings.headerFontSizeSp)
        assertEquals(ReaderSettings.HF_LINE_HEIGHT_RANGE.start, settings.headerLineHeight)
        assertEquals(ReaderSettings.WIDE_LETTER_SPACING_RANGE.start, settings.headerLetterSpacingEm)
        assertEquals(ReaderSettings.HF_ALPHA_RANGE.endInclusive, settings.headerAlpha)
        assertEquals(48, settings.headerPaddingTopDp)
        assertEquals(0, settings.headerPaddingBottomDp)
        assertEquals(ReaderSettings.HF_SIZE_RANGE.start, settings.footerFontSizeSp)
        assertEquals(ReaderSettings.HF_LINE_HEIGHT_RANGE.endInclusive, settings.footerLineHeight)
        assertEquals(ReaderSettings.WIDE_LETTER_SPACING_RANGE.endInclusive, settings.footerLetterSpacingEm)
        assertEquals(ReaderSettings.HF_ALPHA_RANGE.start, settings.footerAlpha)
        assertEquals(48, settings.footerPaddingTopDp)
        assertEquals(0, settings.footerPaddingBottomDp)
    }

    @Test
    fun `header and footer content heights derive from font size and line height`() {
        val settings = ReaderSettings(
            headerFontSizeSp = 12f,
            headerLineHeight = 2.0f,
            footerFontSizeSp = 10f,
            footerLineHeight = 1.2f,
        )
        assertEquals(24f, settings.headerContentHeightDp, 0.001f)
        assertEquals(14f, settings.footerContentHeightDp, 0.001f)
    }

    @Test
    fun `four zones hold independent font id weight and color fields`() {
        val settings = ReaderSettings(
            bodyFontId = ReaderFontFamily.Default.id,
            bodyFontWeight = 320,
            titleFontId = ReaderFontFamily.Serif.id,
            titleFontWeight = 999,
            headerFontId = ReaderFontFamily.Sans.id,
            headerFontWeight = 50,
            footerFontId = CustomFontManager.customFontId("deadbeef"),
            footerFontWeight = 660,
            customTextColorArgb = 0xFF1F2329.toInt(),
            titleTextColorArgb = 0xFF1E3246.toInt(),
            headerTextColorArgb = 0xFF3B3225.toInt(),
            footerTextColorArgb = 0xFF4A4D52.toInt(),
        ).normalized()

        assertEquals("system", settings.bodyFontId)
        assertEquals(300, settings.bodyFontWeight)
        assertEquals("serif", settings.titleFontId)
        assertEquals(900, settings.titleFontWeight)
        assertEquals("sans", settings.headerFontId)
        assertEquals(100, settings.headerFontWeight)
        assertEquals("custom:deadbeef", settings.footerFontId)
        assertEquals(700, settings.footerFontWeight)
        assertEquals(0xFF1F2329.toInt(), settings.customTextColorArgb)
        assertEquals(0xFF1E3246.toInt(), settings.titleTextColorArgb)
        assertEquals(0xFF3B3225.toInt(), settings.headerTextColorArgb)
        assertEquals(0xFF4A4D52.toInt(), settings.footerTextColorArgb)

        val defaults = ReaderSettings()
        assertEquals(400, defaults.bodyFontWeight)
        assertEquals(700, defaults.titleFontWeight)
        assertEquals(400, defaults.headerFontWeight)
        assertEquals(400, defaults.footerFontWeight)
    }

    @Test
    fun `effective hang punct auto disables when horizontal padding is narrow`() {
        val narrow = ReaderSettings(fontSizeSp = 20f, horizontalPaddingDp = 10, hangPunct = true)
        assertFalse(narrow.effectiveHangPunct)

        val comfortable = ReaderSettings(fontSizeSp = 20f, horizontalPaddingDp = 14, hangPunct = true)
        assertTrue(comfortable.effectiveHangPunct)

        val turnedOff = ReaderSettings(fontSizeSp = 18f, horizontalPaddingDp = 24, hangPunct = false)
        assertFalse(turnedOff.effectiveHangPunct)
    }

    @Test
    fun `preserves auto scroll preference while disabling autoScrollEnabled in paged modes`() {
        for (mode in PageMode.entries.filter { it != PageMode.ScrollVertical }) {
            val settings = ReaderSettings(
                pageMode = mode,
                autoScroll = AutoScrollSpeed.Fast,
            ).normalized()
            assertEquals("Expected preference preserved for mode=$mode", AutoScrollSpeed.Fast, settings.autoScroll)
            assertFalse("Expected autoScrollEnabled false for mode=$mode", settings.autoScrollEnabled)
        }
    }

    @Test
    fun `page turn speed presets are strictly ordered`() {
        assertTrue(PageTurnSpeed.Fast.baseDragMs < PageTurnSpeed.Medium.baseDragMs)
        assertTrue(PageTurnSpeed.Medium.baseDragMs < PageTurnSpeed.Slow.baseDragMs)
        assertTrue(PageTurnSpeed.Fast.baseFlingMs < PageTurnSpeed.Medium.baseFlingMs)
        assertTrue(PageTurnSpeed.Medium.baseFlingMs < PageTurnSpeed.Slow.baseFlingMs)
    }

    @Test
    fun `keeps auto scroll in scroll vertical mode`() {
        val settings = ReaderSettings(
            pageMode = PageMode.ScrollVertical,
            autoScroll = AutoScrollSpeed.Slow,
        ).normalized()

        assertEquals(AutoScrollSpeed.Slow, settings.autoScroll)
    }

    @Test
    fun `follow system brightness is kept as -1`() {
        val settings = ReaderSettings(brightness = -1f).normalized()
        assertEquals(-1f, settings.brightness)
    }
}
