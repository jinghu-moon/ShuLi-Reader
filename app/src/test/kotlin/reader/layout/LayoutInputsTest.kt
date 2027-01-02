package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * L01 JVM contract: one LayoutSessionFactory resolves effective px inputs (system font scale,
 * density, actual font selection, conversion/punctuation rules, reserves) and preview,
 * pagination, scrolling and counting all consume the exact same immutable inputs. Flipping each
 * key of 06 §6.2 is recorded with the affected consumers; vertical-only changes keep the
 * horizontal-break inputs intact.
 */
class LayoutInputsTest {
    private val env = LayoutEnvironment(
        density = 3f,
        fontScale = 1f,
        viewportWidthPx = 1080f,
        viewportHeightPx = 2400f,
    )
    private val fonts = FontResolver { id, weight -> FontSelection("key:$id:$weight", "family:$id", weight) }
    private val factory = LayoutSessionFactory(fonts)
    private val baseSpec = LayoutInputSpec(
        body = LayoutRoleSpec(18f, 1.5f, 0.05f, "serif", 400),
        title = LayoutRoleSpec(24f, 1.5f, 0.05f, "serif", 700),
        paragraphSpacing = 0.8f,
        titleSpacingAfterEm = 1.0f,
        horizontalPaddingDp = 24f,
        bodyPaddingTopDp = 12f,
        bodyPaddingBottomDp = 12f,
        headerReserveDp = 10f,
        footerReserveDp = 12f,
    )

    private fun horizontalKey(inputs: EffectiveLayoutInputs): String = listOf(
        inputs.contentWidthPx,
        inputs.bodyFontSizePx,
        inputs.bodyLetterSpacingPx,
        inputs.bodyFont.key,
        inputs.bodyFont.weight,
        inputs.titleFontSizePx,
        inputs.titleLetterSpacingPx,
        inputs.titleFont.key,
        inputs.punctStyle,
        inputs.chineseConversion,
        inputs.compactPunct,
        inputs.elasticSqueeze,
        inputs.autoSpace,
    ).joinToString("|")

    @Test
    fun sharedLayoutInputsUsePixels() {
        val session = factory.session(baseSpec, env)
        val inputs = session.inputs

        // Effective px: sp * density * fontScale; dp * density for rectangles/reserves.
        assertEquals(54f, inputs.bodyFontSizePx, 0.001f)
        assertEquals(72f, inputs.titleFontSizePx, 0.001f)
        assertEquals(81f, inputs.bodyLineHeightPx, 0.001f)
        assertEquals(108f, inputs.titleLineHeightPx, 0.001f)
        assertEquals(43.2f, inputs.paragraphSpacingPx, 0.001f)
        assertEquals(72f, inputs.titleSpacingAfterPx, 0.001f)
        assertEquals(2.7f, inputs.bodyLetterSpacingPx, 0.001f)
        assertEquals(3.6f, inputs.titleLetterSpacingPx, 0.001f)
        assertEquals(936f, inputs.contentWidthPx, 0.001f) // 1080 - 2*24*3
        assertEquals(2262f, inputs.contentHeightPx, 0.001f) // 2400 - (12+12+10+12)*3
        assertEquals(30f, inputs.headerReservePx, 0.001f)
        assertEquals(36f, inputs.footerReservePx, 0.001f)
        assertEquals("key:serif:400", inputs.bodyFont.key)
        assertEquals("key:serif:700", inputs.titleFont.key)
        assertEquals("none", inputs.chineseConversion)
        assertEquals("standard", inputs.punctStyle)

        // All four consumers receive the identical frozen inputs and key.
        for (consumer in LayoutConsumer.entries) {
            assertEquals(inputs, session.forConsumer(consumer))
            assertEquals(session.stableKey, session.forConsumer(consumer).stableKey())
        }
        assertEquals(inputs, factory.session(baseSpec, env).inputs)

        // System font scale 1.5: text sizes and text-relative spacing scale by scaledDensity;
        // content rectangle (dp/density) is unchanged, and pagination/scroll stay in sync.
        val scaledEnv = env.copy(fontScale = 1.5f)
        val scaled = factory.session(baseSpec, scaledEnv)
        val s = scaled.inputs
        assertEquals(81f, s.bodyFontSizePx, 0.001f)
        assertEquals(108f, s.titleFontSizePx, 0.001f)
        assertEquals(121.5f, s.bodyLineHeightPx, 0.001f)
        assertEquals(64.8f, s.paragraphSpacingPx, 0.001f)
        assertEquals(4.05f, s.bodyLetterSpacingPx, 0.001f)
        assertEquals(inputs.contentWidthPx, s.contentWidthPx, 0.001f)
        assertEquals(inputs.contentHeightPx, s.contentHeightPx, 0.001f)
        for (consumer in LayoutConsumer.entries) {
            assertEquals(s, scaled.forConsumer(consumer))
        }
        assertNotEquals(inputs.stableKey(), s.stableKey())

        // 06 §6.2: flip each key and record which consumers observe a change.
        val expectedConsumers = LayoutConsumer.entries.toSet()
        val flips = linkedMapOf(
            "body fontSize" to factory.session(baseSpec.copy(body = baseSpec.body.copy(fontSizeSp = 20f)), env),
            "title fontSize" to factory.session(baseSpec.copy(title = baseSpec.title.copy(fontSizeSp = 30f)), env),
            "horizontalPadding" to factory.session(baseSpec.copy(horizontalPaddingDp = 12f), env),
            "viewport width" to factory.session(baseSpec, env.copy(viewportWidthPx = 720f)),
            "viewport height" to factory.session(baseSpec, env.copy(viewportHeightPx = 1800f)),
            "headerReserve" to factory.session(baseSpec.copy(headerReserveDp = 20f), env),
            "footerReserve" to factory.session(baseSpec.copy(footerReserveDp = 24f), env),
            "lineHeight" to factory.session(baseSpec.copy(body = baseSpec.body.copy(lineHeight = 1.8f)), env),
            "paragraphSpacing" to factory.session(baseSpec.copy(paragraphSpacing = 1.2f), env),
            "titleSpacingAfter" to factory.session(baseSpec.copy(titleSpacingAfterEm = 2f), env),
            "letterSpacing" to factory.session(baseSpec.copy(body = baseSpec.body.copy(letterSpacingEm = 0.1f)), env),
            "chineseConversion" to factory.session(baseSpec.copy(chineseConversion = "simplified_to_traditional"), env),
            "punctStyle" to factory.session(baseSpec.copy(punctStyle = "centered"), env),
            "compactPunct" to factory.session(baseSpec.copy(compactPunct = true), env),
            "elasticSqueeze" to factory.session(baseSpec.copy(elasticSqueeze = false), env),
            "effectiveHangPunct" to factory.session(baseSpec.copy(effectiveHangPunct = false), env),
            "autoSpace" to factory.session(baseSpec.copy(autoSpace = false), env),
            "widowOrphanControl" to factory.session(baseSpec.copy(widowOrphanControl = false), env),
            "rulesVersion" to factory.session(baseSpec.copy(rulesVersion = 2), env),
            "wordListVersion" to factory.session(baseSpec.copy(wordListVersion = 2), env),
            "font contents" to LayoutSessionFactory(FontResolver { id, w -> FontSelection("key:$id:$w:v2", "family:$id", w) })
                .session(baseSpec, env),
        )
        val report = StringBuilder()
        for ((name, flipped) in flips) {
            val changed = LayoutConsumer.entries.filter { consumer ->
                session.forConsumer(consumer).stableKey() != flipped.forConsumer(consumer).stableKey()
            }.toSet()
            assertEquals("flip $name must be observed by every consumer", expectedConsumers, changed)
            assertNotEquals("flip $name must change the stable key", session.stableKey, flipped.stableKey)
            report.append("flip ").append(name).append(" -> ")
                .append(changed.joinToString(",") { it.name }).append('\n')
        }

        // Theme/numbers/clock/colour are not layout inputs: same spec+env resolves identically.
        assertEquals(session.stableKey, factory.session(baseSpec, env).stableKey)
        assertNotEquals(inputs.bodyFont.key, LayoutSessionFactory(FontResolver { id, w -> FontSelection("key:$id:$w:v2", "family:$id", w) })
            .session(baseSpec, env).inputs.bodyFont.key)

        // Vertical-only flips keep horizontal-break inputs (L2 cache reuse in 06 §6.2).
        val verticalSpecs = listOf(
            baseSpec.copy(paragraphSpacing = 1.2f),
            baseSpec.copy(headerReserveDp = 20f),
            baseSpec.copy(footerReserveDp = 24f),
            baseSpec.copy(bodyPaddingTopDp = 20f),
            baseSpec.copy(bodyPaddingBottomDp = 20f),
            baseSpec.copy(body = baseSpec.body.copy(lineHeight = 1.8f)),
            baseSpec.copy(titleSpacingAfterEm = 2f),
        )
        for (verticalSpec in verticalSpecs) {
            val vertical = factory.session(verticalSpec, env)
            assertEquals(horizontalKey(inputs), horizontalKey(vertical.inputs))
            assertNotEquals(session.stableKey, vertical.stableKey)
        }
        // Header reserve flip changes height only, not width (height change triggers L3 re-page).
        val headerFlip = factory.session(baseSpec.copy(headerReserveDp = 20f), env).inputs
        assertEquals(inputs.contentWidthPx, headerFlip.contentWidthPx, 0.001f)
        assertEquals(inputs.contentHeightPx - 10f * 3f, headerFlip.contentHeightPx, 0.001f)
        assertEquals(inputs.paragraphSpacingPx, headerFlip.paragraphSpacingPx, 0.001f)
        // Title-only flip changes title inputs and leaves body inputs untouched.
        val titleFlip = factory.session(baseSpec.copy(title = baseSpec.title.copy(fontSizeSp = 30f)), env).inputs
        assertEquals(inputs.bodyFontSizePx, titleFlip.bodyFontSizePx, 0.001f)
        assertEquals(inputs.bodyLineHeightPx, titleFlip.bodyLineHeightPx, 0.001f)
        assertEquals(inputs.bodyFont, titleFlip.bodyFont)
        assertNotEquals(inputs.titleFontSizePx, titleFlip.titleFontSizePx)

        println("[L01] " + report.toString().trim().replace("\n", " | "))
        println(
            "[L01] base body=${inputs.bodyFontSizePx}px title=${inputs.titleFontSizePx}px " +
                "width=${inputs.contentWidthPx}px height=${inputs.contentHeightPx}px " +
                "gap=${inputs.paragraphSpacingPx}px fontScale=${inputs.environment.fontScale}",
        )
    }
}
