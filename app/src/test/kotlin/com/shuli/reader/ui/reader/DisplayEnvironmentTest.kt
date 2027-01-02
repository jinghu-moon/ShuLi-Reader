package com.shuli.reader.ui.reader

import com.shuli.reader.data.PaperTexture
import com.shuli.reader.data.ReaderBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V04 JVM contract (`settingsReflowOnlyOnGeometryChanges`): day/night, textures and custom
 * background images redraw only; title style changes never reflow body; width/font/system font
 * scale reflow only when the effective geometry/typography changes; vertical-only changes
 * repaginate without reflow; large-screen single-column cap keeps effective width stable;
 * cutout/system-bar insets keep content inside the safe area; presets are per-book over global.
 */
class DisplayEnvironmentTest {
    private val baseGeometry = DisplayGeometry(widthPx = 1080, heightPx = 2200, density = 2.75f)
    private val baseAppearance = DisplayAppearance()

    private fun session() = DisplayReflowSession(baseAppearance, baseGeometry)

    @Test
    fun settingsReflowOnlyOnGeometryChanges() {
        val s = session()

        // Day/night linked colour change: zero reflow/repagination, one redraw.
        val dayNight = DisplayAppearance(theme = ReaderBackground.Night, autoDayNight = true)
        var delta = s.update(nextAppearance = dayNight)
        assertFalse("day/night must not reflow body", delta.bodyReflowed)
        assertFalse("day/night must not reflow title", delta.titleReflowed)
        assertFalse("day/night must not repaginate", delta.repaginated)
        assertTrue(delta.redrawn)
        assertEquals(0, s.counts.bodyReflows)
        assertEquals(0, s.counts.titleReflows)
        assertEquals(0, s.counts.repaginations)
        assertEquals(1, s.counts.redraws)

        // Texture replacement and custom background image: redraw only.
        val textured = dayNight.copy(
            paperTexture = PaperTexture.Xuan,
            paperImagePath = "/tmp/paper-a.png",
            brightness = 0.4f,
            keepScreenOn = true,
        )
        delta = s.update(nextAppearance = textured)
        assertFalse("texture/image/brightness must not reflow", delta.bodyReflowed || delta.titleReflowed || delta.repaginated)
        assertTrue(delta.redrawn)
        val changedImage = textured.copy(paperTexture = PaperTexture.Image, paperImagePath = "/tmp/paper-b.png")
        delta = s.update(nextAppearance = changedImage)
        assertFalse("replacing a texture image must not reflow", delta.bodyReflowed || delta.titleReflowed || delta.repaginated)
        assertEquals(0, s.counts.repaginations)

        // Title-only change: title reflows once, body stays untouched.
        val titleChanged = changedImage.copy(titleFontSizeSp = 28f, titleAlign = "center")
        delta = s.update(nextAppearance = titleChanged)
        assertFalse("title style must not reflow body", delta.bodyReflowed)
        assertTrue("title style must reflow title", delta.titleReflowed)
        assertTrue("title style change repaginates", delta.repaginated)
        assertEquals(0, s.counts.bodyReflows)
        assertEquals(1, s.counts.titleReflows)
        assertEquals(1, s.counts.repaginations)

        // Width change affects both body and title line breaking.
        delta = s.update(nextGeometry = baseGeometry.copy(widthPx = 900))
        assertTrue("width change must reflow body/title: delta=$delta counts=${s.counts} " +
            "newWidth=${s.geometry.contentWidthPx}", delta.bodyReflowed && delta.titleReflowed && delta.repaginated)
        assertEquals(1, s.counts.bodyReflows)
        assertEquals(2, s.counts.titleReflows)

        // Height-only change (e.g. split-screen bottom area): repaginate only, no line reflow.
        delta = s.update(nextGeometry = s.geometry.copy(heightPx = 1500))
        assertFalse(delta.bodyReflowed || delta.titleReflowed)
        assertTrue(delta.repaginated)
        assertEquals(1, s.counts.bodyReflows)

        // System font scale change: both body and title typography reflow.
        delta = s.update(nextGeometry = s.geometry.copy(fontScale = 1.3f))
        assertTrue(delta.bodyReflowed && delta.titleReflowed && delta.repaginated)

        // Same-name font file content fingerprint change: reflow; unknown/no-op stays stable.
        val before = s.counts
        delta = s.update(nextAppearance = s.appearance.copy(bodyFontFingerprint = "serif-v2-content"))
        assertTrue(delta.bodyReflowed)
        assertFalse("body-only font change must not reflow title", delta.titleReflowed)
        delta = s.update(nextAppearance = s.appearance.copy(titleFontFingerprint = "title-v2-content"))
        assertTrue(delta.titleReflowed)
        assertFalse("title-only font change must not reflow body again", delta.bodyReflowed)
        val noop = s.update()
        assertFalse(noop.bodyReflowed || noop.titleReflowed || noop.repaginated || noop.redrawn)
        assertTrue(s.counts.bodyReflows > before.bodyReflows)

        // Large-screen single column: width beyond the cap keeps the effective content width and
        // therefore does not reflow; the column stays centered and inside the cutout insets.
        val large = DisplayAppearance()
        val largeGeometry = DisplayGeometry(
            widthPx = 2560, heightPx = 1600, density = 2f, fontScale = 1f,
            insets = DisplayInsets(left = 80, top = 60, right = 80, bottom = 90),
            horizontalPaddingDp = 16f, maxSingleColumnWidthDp = 640f,
        )
        val lane = DisplayReflowSession(large, largeGeometry)
        val cappedWidth = largeGeometry.contentWidthPx
        assertEquals(1280f, cappedWidth, 0.01f)
        assertEquals(80f + (2560 - 160 - 1280f) / 2f, largeGeometry.contentLeftPx, 0.01f)
        assertTrue("content must start after the left cutout", largeGeometry.contentLeftPx >= 80f)
        assertTrue("content must end before the right cutout", largeGeometry.contentLeftPx + cappedWidth <= 2480f)
        assertTrue("content top must be below status/cutout", largeGeometry.contentTopPx >= 60f)
        assertTrue("content bottom avoids gesture/navigation inset", largeGeometry.contentBottomPx <= 1510f)
        val wider = largeGeometry.copy(widthPx = 3000)
        val deltaLarge = lane.update(nextGeometry = wider)
        assertFalse("width beyond single-column cap must not reflow", deltaLarge.bodyReflowed || deltaLarge.titleReflowed)
        assertEquals(cappedWidth, wider.contentWidthPx, 0.01f)
        // But orientation/height/insets that actually change effective geometry do repaginate.
        val rotated = wider.copy(widthPx = 1200, heightPx = 2560, insets = DisplayInsets(80, 60, 80, 90))
        val deltaRotate = lane.update(nextGeometry = rotated)
        assertTrue("orientation changing effective width reflows", deltaRotate.bodyReflowed && deltaRotate.titleReflowed)

        // Per-book override wins over global; clearing falls back to global.
        val presets = DisplayPresetStore(baseAppearance)
        presets.setGlobal(dayNight.copy(paperTexture = PaperTexture.None))
        presets.setBookOverride("book-a", dayNight.copy(paperTexture = PaperTexture.Image, paperImagePath = "/tmp/a.png"))
        assertEquals(PaperTexture.Image, presets.effectiveFor("book-a").paperTexture)
        assertTrue(presets.hasBookOverride("book-a"))
        assertEquals(PaperTexture.None, presets.effectiveFor("book-b").paperTexture)
        presets.setGlobal(dayNight.copy(theme = ReaderBackground.Night, paperTexture = PaperTexture.Kraft))
        assertEquals("book override survives global change", PaperTexture.Image, presets.effectiveFor("book-a").paperTexture)
        assertEquals("other books follow new global", PaperTexture.Kraft, presets.effectiveFor("book-b").paperTexture)
        presets.clearBookOverride("book-a")
        assertFalse(presets.hasBookOverride("book-a"))
        assertEquals("clearing override falls back to global", PaperTexture.Kraft, presets.effectiveFor("book-a").paperTexture)

        println(
            "[V04] bodyReflows=${s.counts.bodyReflows} titleReflows=${s.counts.titleReflows} " +
                "repaginations=${s.counts.repaginations} redraws=${s.counts.redraws} " +
                "largeWidth=${largeGeometry.contentWidthPx} left=${largeGeometry.contentLeftPx}",
        )
    }

}
