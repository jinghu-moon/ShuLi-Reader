package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.FontResolver
import reader.layout.FontSelection
import reader.layout.LayoutConsumer
import reader.layout.LayoutEnvironment
import reader.layout.LayoutInputSpec
import reader.layout.LayoutRoleSpec
import reader.layout.LayoutSessionFactory

/**
 * L01 device evidence: on real device density/fontScale metrics the shared LayoutSessionFactory
 * resolves effective px for body/title sizes, line heights, letter spacing, paragraph spacing,
 * content width/height, header/footer reserves and actual font selection; preview, pagination,
 * scrolling and counting consume the identical immutable inputs, and a system font-scale change
 * scales both pagination and scroll paragraph spacing identically.
 */
@RunWith(AndroidJUnit4::class)
class LayoutInputsDeviceTest {
    @Test
    fun sharedLayoutInputsUsePixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val fontScale = metrics.scaledDensity / metrics.density
        val env = LayoutEnvironment(
            density = density,
            fontScale = fontScale,
            viewportWidthPx = metrics.widthPixels.toFloat(),
            viewportHeightPx = metrics.heightPixels.toFloat(),
        )
        val fonts = FontResolver { id, weight -> FontSelection("typeface:$id:$weight", id, weight) }
        val spec = LayoutInputSpec(
            body = LayoutRoleSpec(18f, 1.5f, 0.05f, "serif", 400),
            title = LayoutRoleSpec(24f, 1.5f, 0.05f, "serif", 700),
            paragraphSpacing = 0.8f,
            titleSpacingAfterEm = 1.0f,
            horizontalPaddingDp = 8f,
            bodyPaddingTopDp = 4f,
            bodyPaddingBottomDp = 4f,
            headerReserveDp = 4f,
            footerReserveDp = 4f,
        )
        val factory = LayoutSessionFactory(fonts)
        val session = factory.session(spec, env)
        val inputs = session.inputs

        assertEquals(metrics.scaledDensity, inputs.environment.scaledDensity, 0.0001f)
        assertEquals(18f * metrics.scaledDensity, inputs.bodyFontSizePx, 0.01f)
        assertEquals(24f * metrics.scaledDensity, inputs.titleFontSizePx, 0.01f)
        assertEquals(inputs.bodyFontSizePx * 1.5f, inputs.bodyLineHeightPx, 0.01f)
        assertEquals(inputs.bodyFontSizePx * 0.8f, inputs.paragraphSpacingPx, 0.01f)
        assertEquals(metrics.widthPixels.toFloat() - 2f * 8f * density, inputs.contentWidthPx, 0.05f)
        assertEquals(metrics.heightPixels.toFloat() - 16f * density, inputs.contentHeightPx, 0.05f)
        assertEquals(4f * density, inputs.headerReservePx, 0.01f)
        assertEquals(4f * density, inputs.footerReservePx, 0.01f)
        assertEquals("typeface:serif:400", inputs.bodyFont.key)
        assertEquals("typeface:serif:700", inputs.titleFont.key)

        // All consumers share the exact same frozen inputs.
        for (consumer in LayoutConsumer.entries) {
            assertEquals(inputs, session.forConsumer(consumer))
            assertEquals(session.stableKey, session.forConsumer(consumer).stableKey())
        }
        assertEquals(inputs, factory.session(spec, env).inputs)

        // System font scale change: text sizes/spacing scale; pagination and scroll identical.
        val scaledEnv = env.copy(fontScale = fontScale * 1.3f)
        val scaledSession = factory.session(spec, scaledEnv)
        val pagination = scaledSession.forConsumer(LayoutConsumer.Pagination)
        val scroll = scaledSession.forConsumer(LayoutConsumer.Scroll)
        val preview = scaledSession.forConsumer(LayoutConsumer.Preview)
        val counting = scaledSession.forConsumer(LayoutConsumer.Counting)
        assertEquals(pagination.paragraphSpacingPx, scroll.paragraphSpacingPx, 0.0001f)
        assertEquals(pagination, scroll)
        assertEquals(pagination, preview)
        assertEquals(pagination, counting)
        assertEquals(inputs.paragraphSpacingPx * 1.3f, pagination.paragraphSpacingPx, 0.05f)
        assertEquals(inputs.bodyFontSizePx * 1.3f, pagination.bodyFontSizePx, 0.05f)
        assertEquals(inputs.contentWidthPx, pagination.contentWidthPx, 0.01f)
        assertEquals(inputs.contentHeightPx, pagination.contentHeightPx, 0.01f)
        assertNotEquals(session.stableKey, scaledSession.stableKey)

        // Conversion/punctuation/font-content changes are in the shared key.
        val converted = factory.session(spec.copy(chineseConversion = "simplified_to_traditional"), env)
        assertNotEquals(session.stableKey, converted.stableKey)
        val centered = factory.session(spec.copy(punctStyle = "centered"), env)
        assertNotEquals(session.stableKey, centered.stableKey)
        val changedFont = LayoutSessionFactory(FontResolver { id, w -> FontSelection("typeface:$id:$w:v2", id, w) })
            .session(spec, env)
        assertNotEquals(inputs.bodyFont.key, changedFont.inputs.bodyFont.key)
        assertNotEquals(session.stableKey, changedFont.stableKey)
        // Vertical-only change (header reserve) keeps width and horizontal inputs intact.
        val headerChanged = factory.session(spec.copy(headerReserveDp = 12f), env).inputs
        assertEquals(inputs.contentWidthPx, headerChanged.contentWidthPx, 0.01f)
        assertEquals(inputs.contentHeightPx - 8f * density, headerChanged.contentHeightPx, 0.05f)
        println(
            "[L01-device] density=$density fontScale=$fontScale bodyPx=${inputs.bodyFontSizePx} " +
                "titlePx=${inputs.titleFontSizePx} widthPx=${inputs.contentWidthPx} heightPx=${inputs.contentHeightPx} " +
                "gapPx=${inputs.paragraphSpacingPx}",
        )
    }
}
