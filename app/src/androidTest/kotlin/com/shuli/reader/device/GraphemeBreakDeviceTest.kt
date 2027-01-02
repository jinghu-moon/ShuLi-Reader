package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.GlyphMetrics
import reader.layout.LayoutConfig
import reader.layout.ParagraphLayouter
import reader.layout.TextAlign
import reader.layout.TextLine

/**
 * L03 device evidence: on-device emergency line breaking never emits zero-length lines or
 * splits grapheme clusters (surrogate pairs, combining marks, ZWJ emoji, variation selectors,
 * flag pairs, dash/ellipsis pairs, NBSP/word-joiner joins, punctuation pairs) and preserves
 * the complete source range; an over-wide cluster is placed alone and reported.
 */
@RunWith(AndroidJUnit4::class)
class GraphemeBreakDeviceTest {
    private val em = 20f
    private val zwj = 0x200D
    private val wj = 0x2060

    private fun metrics(): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp == zwj || cp == 0x200C || cp == wj -> 0f
            cp in 0xFE00..0xFE0F || cp in 0x0300..0x036F -> 0f
            cp == 0x00A0 || cp == 0x202F -> em * 0.5f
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

    private fun isExtend(cp: Int): Boolean {
        if (cp == zwj || cp == 0x200C) return true
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun clusterBoundaries(text: String): Set<Int> {
        val cps = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            cps += cp
            i += Character.charCount(cp)
        }
        val set = HashSet<Int>()
        var utf16 = 0
        set += 0
        for (idx in cps.indices) {
            if (idx > 0) {
                val prev = cps[idx - 1]
                val cur = cps[idx]
                var ok = prev != zwj && !isExtend(cur)
                val ri = { cp: Int -> cp in 0x1F1E6..0x1F1FF }
                if (ok && ri(prev) && ri(cur)) {
                    var count = 0
                    var j = idx - 1
                    while (j >= 0 && ri(cps[j])) {
                        count++
                        j--
                    }
                    if (count % 2 == 1) ok = false
                }
                if (ok) set += utf16
            }
            utf16 += Character.charCount(cps[idx])
        }
        set += text.length
        return set
    }

    private fun check(text: String, widthEm: Float, allowShort: Boolean = false): Pair<List<TextLine>, ParagraphLayouter> {
        val layouter = ParagraphLayouter(config(widthEm, allowShort), metrics())
        val lines = layouter.layout(text)
        assertTrue("device layout produced no lines", lines.isNotEmpty())
        val boundaries = clusterBoundaries(text)
        var cursor = 0
        for (line in lines) {
            assertTrue("zero-length line on device at width=$widthEm", line.startOffset < line.endOffset)
            assertEquals("contiguous lines on device", cursor, line.startOffset)
            assertTrue("line start not a cluster boundary", line.startOffset in boundaries)
            assertTrue("line end not a cluster boundary", line.endOffset in boundaries)
            cursor = line.endOffset
        }
        assertEquals("complete copy range on device", text.length, cursor)
        return lines to layouter
    }

    private fun parts(lines: List<TextLine>, text: String) = lines.map { text.substring(it.startOffset, it.endOffset) }

    @Test
    fun emergencyBreakAlwaysAdvances() {
        val emojiText = "甲👩\u200D🚀乙"
        val (emojiLines, emojiLayouter) = check(emojiText, 1.0f)
        assertEquals(listOf("甲", "👩\u200D🚀", "乙"), parts(emojiLines, emojiText))
        assertEquals(1L, emojiLayouter.overwideClusterCount)
        assertEquals(1, emojiLayouter.lastOverwideClusterStart)
        assertEquals(4, emojiLayouter.lastOverwideClusterEnd)
        // Full UTF-16 copy range of the emoji cluster on a single line.
        val pure = "\uD83D\uDC69\u200D\uD83D\uDE80"
        val (pureLines, pureLayouter) = check(pure, 1.0f)
        assertEquals(listOf(pure), parts(pureLines, pure))
        assertEquals(pure.length, pureLines.single().endOffset)
        assertEquals(1L, pureLayouter.overwideClusterCount)

        val combining = "e\u0301e\u0301e\u0301"
        val (combLines, combLayouter) = check(combining, 0.4f)
        assertEquals(listOf("e\u0301", "e\u0301", "e\u0301"), parts(combLines, combining))
        assertEquals(3L, combLayouter.overwideClusterCount)

        val flags = "\uD83C\uDDE8\uD83C\uDDF3\uD83C\uDDEF\uD83C\uDDF5"
        val (flagLines, flagLayouter) = check(flags, 1.5f)
        assertEquals(listOf("🇨🇳", "🇯🇵"), parts(flagLines, flags))
        assertEquals(2L, flagLayouter.overwideClusterCount)

        for (pair in listOf("——", "……")) {
            val text = "甲${pair}乙"
            val (lines, layouter) = check(text, 1.5f)
            assertEquals(listOf("甲", pair, "乙"), parts(lines, text))
            assertEquals(1L, layouter.overwideClusterCount)
        }

        val nbspText = "A\u00A0B"
        val (nbspLines, _) = check(nbspText, 0.9f)
        assertEquals(listOf(nbspText), parts(nbspLines, nbspText))
        val wjText = "A\u2060B"
        val (wjLines, _) = check(wjText, 0.9f)
        assertEquals(listOf(wjText), parts(wjLines, wjText))

        val quoted = "「你好」"
        val (quotedLines, quoteLayouter) = check(quoted, 1.0f)
        val quoteParts = parts(quotedLines, quoted)
        assertTrue(quoteParts.none { it.startsWith("」") || it.endsWith("「") })
        assertEquals(quoted, quoteParts.joinToString(""))
        assertEquals(2L, quoteLayouter.overwideClusterCount)

        val url = "https://example.com/very/long/path/abcdefghijklmnopqrstuvwxyz0123456789"
        for (width in listOf(1.5f, 3.0f, 5.0f, 10.0f)) {
            val (urlLines, _) = check(url, width, allowShort = false)
            assertEquals(url, parts(urlLines, url).joinToString(""))
            assertTrue(urlLines.size > 1)
        }
        val letters = "abcdefghijklmnopqrstuvwxyz"
        val (letterLines, _) = check(letters, 1.0f, allowShort = false)
        assertEquals("ab", parts(letterLines, letters).first())

        val hard = "甲👩\u200D🚀e\u0301——……A\u00A0B\u2060「你好」abcdefghijklmnopqrstuvwxyz"
        for (width in 1..48) {
            val (lines, _) = check(hard, width.toFloat(), allowShort = (width % 2 == 0))
            assertEquals(hard, parts(lines, hard).joinToString(""))
            assertTrue(lines.size <= hard.length)
        }
        val (normal, normalLayouter) = check("甲乙丙", 1.0f)
        assertEquals(listOf("甲", "乙", "丙"), parts(normal, "甲乙丙"))
        assertEquals(0L, normalLayouter.overwideClusterCount)
        println("[L03-device] emergencyBreakAlwaysAdvances widths=1..48 linesOK=true")
    }
}
