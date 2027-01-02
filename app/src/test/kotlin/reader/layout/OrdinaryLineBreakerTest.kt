package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L02 JVM contract: ordinary paragraphs reuse the v2 greedy/last-line-repair/trigger/local
 * Knuth-Plass path on the same projection and match the frozen legacy projection line by line
 * at four widths. Any single changed line end (even with equal line counts) must report the
 * first differing width/paragraph/line; alignment, punctuation trimming, squeeze, hanging and
 * number-unit spacing remain effective and DP trigger counts match the direct layouter.
 */
class OrdinaryLineBreakerTest {
    private fun resource(name: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream("annotated/$name")) {
            "Missing test resource annotated/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun legacyMetrics(em: Float = 20f): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            else -> em
        }
    }

    private val widths = intArrayOf(300, 340, 350, 420)

    private fun bodyConfig(width: Int) = LayoutConfig(
        fontSize = 20f,
        lineWidth = width.toFloat(),
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        allowShortAsciiBreak = true,
    )

    private fun titleConfig(width: Int) = bodyConfig(width).copy(
        fontSize = 24f,
        firstLineIndentEm = 0f,
        align = TextAlign.START,
    )

    private fun referenceLines(golden: ReferenceSnapshot, width: Int): List<LineBreak> =
        golden.lines.filter { it.width == width }.map {
            LineBreak(width, it.paragraph, it.isTitle, it.line, it.startOffset, it.endOffset, it.text)
        }

    @Test
    fun ordinaryLinesMatchLegacyProjection() {
        val raw = resource("legacy_projection_input.txt")
        val golden = LegacyReference.decode(resource("legacy_layout_golden.tsv"))
        val projected = LegacyProjection.project(raw).map {
            OrdinaryLineBreaker.ProjectedParagraph(it.text, it.isTitle)
        }
        val metrics = legacyMetrics(20f)
        val report = StringBuilder()
        val breaksByWidth = HashMap<Int, List<LineBreak>>()
        val triggersByWidth = HashMap<Int, Long>()

        for (width in widths) {
            val expected = referenceLines(golden, width)
            val actual = OrdinaryLineBreaker.breakProjected(projected, bodyConfig(width), titleConfig(width), metrics, width)
            assertEquals("width=$width line count", expected.size, actual.lines.size)
            val divergence = OrdinaryLineBreaker.firstDivergence(width, expected, actual.lines)
            assertNull(
                "width=$width first divergence: ${divergence?.detail} " +
                    "expectedStart=${divergence?.expectedStart} expectedEnd=${divergence?.expectedEnd} " +
                    "actualStart=${divergence?.actualStart} actualEnd=${divergence?.actualEnd}",
                divergence,
            )
            breaksByWidth[width] = actual.lines
            triggersByWidth[width] = actual.triggers
            report.append("width=$width lines=${actual.lines.size} triggers=${actual.triggers} firstDivergence=none\n")
        }

        // A fresh legacy capture on the same projection agrees with the frozen golden and our breaks.
        val captured = LegacyReference.capture(raw, widths)
        for (width in widths) {
            val expected = referenceLines(captured, width)
            assertNull(OrdinaryLineBreaker.firstDivergence(width, expected, breaksByWidth.getValue(width)))
            assertTrue(triggersByWidth.getValue(width) >= 0L)
        }

        // L01 effective inputs at density=1/fontScale=1 reproduce the legacy width=300 breaks.
        val env = LayoutEnvironment(density = 1f, fontScale = 1f, viewportWidthPx = 300f, viewportHeightPx = 680f)
        val spec = LayoutInputSpec(
            body = LayoutRoleSpec(20f, 1f, 0f, "serif", 400),
            title = LayoutRoleSpec(24f, 1f, 0f, "serif", 700),
            paragraphSpacing = 0f,
            titleSpacingAfterEm = 0f,
            horizontalPaddingDp = 0f,
            bodyPaddingTopDp = 0f,
            bodyPaddingBottomDp = 0f,
            headerReserveDp = 0f,
            footerReserveDp = 0f,
            compactPunct = true,
            elasticSqueeze = true,
            effectiveHangPunct = true,
            autoSpace = true,
        )
        val inputs = LayoutSessionFactory(FontResolver { id, w -> FontSelection("f:$id:$w", id, w) })
            .session(spec, env).inputs
        assertEquals(20f, inputs.bodyFontSizePx, 0.001f)
        assertEquals(24f, inputs.titleFontSizePx, 0.001f)
        assertEquals(300f, inputs.contentWidthPx, 0.001f)
        val fromInputs = OrdinaryLineBreaker.breakProjected(
            projected,
            OrdinaryLineBreaker.bodyLayoutConfig(inputs),
            OrdinaryLineBreaker.titleLayoutConfig(inputs),
            metrics,
            300,
        )
        assertNull(
            "L01-derived configs must match legacy width=300 breaks",
            OrdinaryLineBreaker.firstDivergence(300, referenceLines(golden, 300), fromInputs.lines),
        )

        // Negative control: changing one line end while keeping the same line count is reported.
        val expected340 = referenceLines(golden, 340)
        val target = expected340[2]
        val mutated = expected340.mapIndexed { i, lb ->
            if (i == 2) lb.copy(endOffset = lb.endOffset - 1, text = lb.text.dropLast(1)) else lb
        }
        assertEquals(expected340.size, mutated.size)
        val diff = OrdinaryLineBreaker.firstDivergence(340, expected340, mutated)
        assertNotNull(diff)
        assertEquals(340, diff!!.width)
        assertEquals(target.paragraphIndex, diff.paragraphIndex)
        assertEquals(target.lineIndex, diff.lineIndex)
        assertTrue(diff.detail, diff.detail.contains("line[width=340") && diff.detail.contains("endOffset"))
        assertEquals(target.endOffset, diff.expectedEnd)
        assertEquals(target.endOffset - 1, diff.actualEnd)

        // Per-width first divergence for a body paragraph mutation is preserved in order.
        for (width in widths) {
            val original = breaksByWidth.getValue(width)
            val paragraphIndex = projected.indexOfFirst { !it.isTitle }
            val pos = original.indexOfFirst { it.paragraphIndex == paragraphIndex }
            assertTrue("width=$width has body line", pos >= 0)
            val changed = original.mapIndexed { i, lb ->
                if (i == pos) lb.copy(endOffset = lb.endOffset - 1) else lb
            }
            val d = OrdinaryLineBreaker.firstDivergence(width, original, changed)
            assertNotNull(d)
            assertEquals(width, d!!.width)
            assertEquals(paragraphIndex, d.paragraphIndex)
            assertEquals(original[pos].lineIndex, d.lineIndex)
        }

        // Same engine with alignment/punctuation/squeeze/hang/number-unit flips equals direct layouter.
        val sample = projected.first { !it.isTitle && it.text.length > 10 }
        val flips = listOf(
            "alignStart" to bodyConfig(300).copy(align = TextAlign.START),
            "alignCenter" to bodyConfig(300).copy(align = TextAlign.CENTER),
            "compactPunctOff" to bodyConfig(300).copy(compactPunct = false),
            "elasticSqueezeOff" to bodyConfig(300).copy(elasticSqueeze = false),
            "hangPunctOff" to bodyConfig(300).copy(hangPunct = false),
            "autoSpaceOff" to bodyConfig(300).copy(autoSpaceEm = 0f),
            "shortAsciiBreakOff" to bodyConfig(300).copy(allowShortAsciiBreak = false),
            "noIndent" to bodyConfig(300).copy(firstLineIndentEm = 0f),
            "numberUnitOff" to bodyConfig(300).copy(autoSpaceNumberUnits = false),
        )
        val base = OrdinaryLineBreaker.breakProjected(listOf(sample), bodyConfig(300), titleConfig(300), metrics, 300)
            .lines.map { it.startOffset to it.endOffset }
        val variantBreaks = ArrayList<List<Pair<Int, Int>>>()
        for ((name, cfg) in flips) {
            val direct = ParagraphLayouter(cfg, metrics)
            val laid = direct.layout(sample.text)
            val ours = OrdinaryLineBreaker.breakProjected(listOf(sample), cfg, titleConfig(300), metrics, 300)
            assertEquals("$name lines", laid.map { it.startOffset to it.endOffset }, ours.lines.map { it.startOffset to it.endOffset })
            assertEquals("$name triggers", direct.knuthPlassTriggerCount, ours.triggers)
            variantBreaks += ours.lines.map { it.startOffset to it.endOffset }
        }
        assertTrue("at least one typography flag must change breaks", variantBreaks.any { it != base })

        println("[L02]\n" + report.toString().trim())
    }
}
