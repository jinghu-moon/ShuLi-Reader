package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L03 JVM contract: emergency breaking always advances by whole grapheme clusters and never
 * emits a zero-length line or splits surrogate pairs, combining marks, ZWJ emoji sequences,
 * variation selectors, flag pairs, dash/ellipsis pairs, NBSP/word-joiner joins or punctuation
 * pairs. Order: legal soft break -> relaxed word boundary at a grapheme boundary -> whole
 * unbreakable unit alone (reported when wider than the line).
 */
class GraphemeBreakTest {
    private val em = 20f
    private val zwj = 0x200D
    private val zwnj = 0x200C
    private val wordJoiner = 0x2060
    private val nbsp = 0x00A0

    private fun metrics(): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp == zwj || cp == zwnj || cp == wordJoiner -> 0f
            cp in 0xFE00..0xFE0F -> 0f
            cp in 0x0300..0x036F -> 0f
            cp == nbsp || cp == 0x202F -> em * 0.5f
            cp in 0x1F1E6..0x1F1FF -> em
            cp > 0xFFFF -> em
            cp < 128 -> em * 0.5f
            else -> em
        }
    }

    private fun config(widthEm: Float, allowShortAsciiBreak: Boolean = false) = LayoutConfig(
        fontSize = em,
        lineWidth = widthEm * em,
        firstLineIndentEm = 0f,
        autoSpaceEm = 0f,
        letterSpacingEm = 0f,
        align = TextAlign.START,
        compactPunct = true,
        elasticSqueeze = false,
        hangPunct = false,
        autoSpaceNumberUnits = false,
        minLastLineGlyphs = 0,
        allowShortAsciiBreak = allowShortAsciiBreak,
    )

    private fun codePoints(text: String): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            out += cp
            i += Character.charCount(cp)
        }
        return out.toIntArray()
    }

    private fun isExtend(cp: Int): Boolean {
        if (cp == zwj || cp == zwnj) return true
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isRegionalIndicator(cp: Int) = cp in 0x1F1E6..0x1F1FF

    /** Independently computed UTF-16 offsets that are grapheme cluster boundaries. */
    private fun clusterBoundaries(text: String): Set<Int> {
        val cps = codePoints(text)
        val boundaries = HashSet<Int>()
        var utf16 = 0
        boundaries += 0
        for (i in cps.indices) {
            if (i > 0) {
                val prev = cps[i - 1]
                val cur = cps[i]
                var ok = true
                if (prev == zwj) ok = false
                if (isExtend(cur)) ok = false
                if (ok && isRegionalIndicator(prev) && isRegionalIndicator(cur)) {
                    var count = 0
                    var j = i - 1
                    while (j >= 0 && isRegionalIndicator(cps[j])) {
                        count++
                        j--
                    }
                    if (count % 2 == 1) ok = false
                }
                if (ok) boundaries += utf16
            }
            utf16 += Character.charCount(cps[i])
        }
        boundaries += text.length
        return boundaries
    }

    private fun verifyLines(
        text: String,
        widthEm: Float,
        allowShortAsciiBreak: Boolean = false,
    ): Pair<List<TextLine>, ParagraphLayouter> {
        val layouter = ParagraphLayouter(config(widthEm, allowShortAsciiBreak), metrics())
        val lines = layouter.layout(text)
        assertTrue("text must produce lines at width=$widthEm", lines.isNotEmpty())
        val boundaries = clusterBoundaries(text)
        var cursor = 0
        for (line in lines) {
            assertTrue(
                "zero-length line at width=$widthEm text=${text.take(24)}",
                line.startOffset < line.endOffset,
            )
            assertEquals("contiguous line at width=$widthEm", cursor, line.startOffset)
            assertTrue(
                "line start ${line.startOffset} must be a cluster boundary at width=$widthEm",
                line.startOffset in boundaries,
            )
            assertTrue(
                "line end ${line.endOffset} must be a cluster boundary at width=$widthEm",
                line.endOffset in boundaries,
            )
            cursor = line.endOffset
        }
        assertEquals("complete copy range at width=$widthEm", text.length, cursor)
        return lines to layouter
    }

    private fun texts(lines: List<TextLine>, text: String): List<String> =
        lines.map { text.substring(it.startOffset, it.endOffset) }

    @Test
    fun emergencyBreakAlwaysAdvances() {
        // ZWJ emoji cluster: never split the surrogate pairs / ZWJ; over-wide cluster alone + report.
        val emojiText = "甲👩\u200D🚀乙"
        val (emojiLines, emojiLayouter) = verifyLines(emojiText, 1.0f)
        assertEquals(listOf("甲", "👩\u200D🚀", "乙"), texts(emojiLines, emojiText))
        assertEquals(1L, emojiLayouter.overwideClusterCount)
        assertEquals(1, emojiLayouter.lastOverwideClusterStart)
        assertEquals(4, emojiLayouter.lastOverwideClusterEnd)
        val pureEmoji = "👩\u200D🚀"
        val (pureLines, pureLayouter) = verifyLines(pureEmoji, 1.0f)
        assertEquals(listOf(pureEmoji), texts(pureLines, pureEmoji))
        assertEquals(5, pureLines.single().endOffset) // full UTF-16 code-unit range
        assertEquals(1L, pureLayouter.overwideClusterCount)
        assertEquals(0, pureLayouter.lastOverwideClusterStart)
        assertEquals(3, pureLayouter.lastOverwideClusterEnd)
        // Wide enough: the emoji cluster fits and no over-wide report occurs.
        val (wideLines, wideLayouter) = verifyLines(emojiText, 4.0f)
        assertEquals(listOf("甲👩\u200D🚀乙"), texts(wideLines, emojiText))
        assertEquals(0L, wideLayouter.overwideClusterCount)

        // Combining acute accent stays attached to its base "e" at every width.
        val combining = "e\u0301e\u0301e\u0301"
        for (width in listOf(0.45f, 0.9f, 1.0f, 2.0f, 5.0f)) {
            val (lines, _) = verifyLines(combining, width)
            val parts = texts(lines, combining)
            assertTrue("no line may split e and its combining mark: $parts", parts.all { !it.endsWith("e") || it.endsWith("e\u0301") })
            assertEquals(combining, parts.joinToString(""))
            if (width < 1.0f) {
                assertEquals(listOf("e\u0301", "e\u0301", "e\u0301"), parts)
            }
        }
        val (combNarrow, combLayouter) = verifyLines(combining, 0.4f)
        assertEquals(3L, combLayouter.overwideClusterCount)
        assertEquals(listOf("e\u0301", "e\u0301", "e\u0301"), texts(combNarrow, combining))

        // Regional indicator flag pairs stay together; narrow width places each flag alone and reports.
        val flags = "\uD83C\uDDE8\uD83C\uDDF3\uD83C\uDDEF\uD83C\uDDF5" // 🇨🇳🇯🇵
        val (flagLines, flagLayouter) = verifyLines(flags, 1.5f)
        assertEquals(listOf("🇨🇳", "🇯🇵"), texts(flagLines, flags))
        assertEquals(2L, flagLayouter.overwideClusterCount)
        val (flagPair, _) = verifyLines(flags, 2.5f)
        assertEquals(listOf("🇨🇳", "🇯🇵"), texts(flagPair, flags))
        val (flagAll, _) = verifyLines(flags, 4.5f)
        assertEquals(listOf(flags), texts(flagAll, flags))

        // Dash and ellipsis pairs are never split; narrow width keeps the pair together (reported).
        for (pair in listOf("——", "……")) {
            val text = "甲${pair}乙"
            val (narrow, layouter) = verifyLines(text, 1.5f)
            assertEquals(listOf("甲", pair, "乙"), texts(narrow, text))
            assertEquals(1L, layouter.overwideClusterCount)
            val (wide, wideL) = verifyLines(text, 3.5f)
            assertEquals(listOf("甲$pair", "乙"), texts(wide, text))
            assertEquals(0L, wideL.overwideClusterCount)
        }

        // NBSP and word joiner joins are not breakable: A NBSP B / A WJ B stay together.
        val nbspText = "A\u00A0B"
        val (nbspLines, nbspLayouter) = verifyLines(nbspText, 0.9f)
        assertEquals(listOf(nbspText), texts(nbspLines, nbspText))
        assertEquals(1L, nbspLayouter.overwideClusterCount)
        assertEquals('\u00A0', texts(nbspLines, nbspText).single()[1])
        val wjText = "A\u2060B"
        val (wjLines, wjLayouter) = verifyLines(wjText, 0.9f)
        assertEquals(listOf(wjText), texts(wjLines, wjText))
        assertEquals(1L, wjLayouter.overwideClusterCount)

        // Head/tail prohibition and punctuation pairs: no line starts with closing punctuation
        // and no line ends with opening punctuation.
        val closing = "，。！？；：、）」』】》”’…—"
        val opening = "（「『【《“‘"
        val quoted = "「你好」"
        val (quotedLines, quoteLayouter) = verifyLines(quoted, 1.0f)
        val quoteParts = texts(quotedLines, quoted)
        assertTrue("no line starts with closing punctuation: $quoteParts", quoteParts.none { it.first() in closing })
        assertTrue("no line ends with opening punctuation: $quoteParts", quoteParts.none { it.last() in opening })
        assertEquals(quoted, quoteParts.joinToString(""))
        assertEquals(2L, quoteLayouter.overwideClusterCount)
        val cjkNoStart = "甲。乙"
        val (cjkLines, _) = verifyLines(cjkNoStart, 1.0f)
        val cjkParts = texts(cjkLines, cjkNoStart)
        assertTrue("no line starts with 。: $cjkParts", cjkParts.none { it.startsWith("。") })
        assertEquals(cjkNoStart, cjkParts.joinToString(""))

        // Long ASCII token with no legal break: relaxed word boundary breaks at grapheme boundaries.
        val letters = "abcdefghijklmnopqrstuvwxyz"
        val (letterLines, _) = verifyLines(letters, 1.0f, allowShortAsciiBreak = false)
        assertEquals(13, letterLines.size)
        assertEquals("ab", texts(letterLines, letters).first())
        assertEquals(letters, texts(letterLines, letters).joinToString(""))
        // Long URL: complete copy, no zero-length lines, no cluster splits at several widths.
        val url = "https://example.com/very/long/path/abcdefghijklmnopqrstuvwxyz0123456789?x=1&y=2"
        for (width in listOf(1.5f, 2.5f, 4.0f, 6.0f, 10.0f, 20.0f)) {
            val (urlLines, _) = verifyLines(url, width, allowShortAsciiBreak = false)
            assertEquals(url, texts(urlLines, url).joinToString(""))
            assertTrue(urlLines.size > 1)
            // Every line is non-empty, contiguous and starts/ends at grapheme boundaries (verifyLines).
            assertTrue(urlLines.all { it.startOffset < it.endOffset })
        }

        // Legal soft break is preferred before relaxing word boundaries: the space break wins
        // over a mid-word cut.
        val spaced = "abcdef ghijkl"
        val (spacedLines, _) = verifyLines(spaced, 4.0f, allowShortAsciiBreak = false)
        assertEquals("abcdef ", texts(spacedLines, spaced).first())
        assertEquals(listOf("abcdef ", "ghijkl"), texts(spacedLines, spaced))
        // Legal punctuation break is preferred over relaxed boundary.
        val punct = "甲乙，丙丁"
        val (punctLines, _) = verifyLines(punct, 2.5f)
        assertEquals(listOf("甲乙，", "丙丁"), texts(punctLines, punct))

        // Exhaustive narrow-width sweep on mixed hard input: always advances, never zero-length.
        val hard = "甲👩\u200D🚀e\u0301——……A\u00A0B\u2060「你好」abcdefghijklmnopqrstuvwxyz"
        for (width in 1..60) {
            val (lines, _) = verifyLines(hard, width.toFloat(), allowShortAsciiBreak = (width % 2 == 0))
            assertEquals(hard, texts(lines, hard).joinToString(""))
            assertTrue(lines.size <= hard.length)
        }
        // Normal CJK has no over-wide reports when each character fits.
        val (normal, normalLayouter) = verifyLines("甲乙丙", 1.0f)
        assertEquals(listOf("甲", "乙", "丙"), texts(normal, "甲乙丙"))
        assertEquals(0L, normalLayouter.overwideClusterCount)
    }
}
