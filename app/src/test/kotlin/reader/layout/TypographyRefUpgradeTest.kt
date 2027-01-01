package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypographyRefUpgradeTest {

    private val metrics = GlyphMetrics.fixed(10f) { cp ->
        if (cp == CjkRules.SPACE) 3f else 5f
    }

    private fun TextLine.text() = buildString { for (cp in codePoints) appendCodePoint(cp) }

    @Test
    fun `relax before stretch restores squeezed punctuation before widening han gaps`() {
        // 第一行末尾因为不可拆长词被拉松，且行内包含 “。” 相邻挤压对
        val text = "他说：“好。”然后ABCDEFGHIJKLMN"
        val cfg = LayoutConfig(
            fontSize = 10f,
            lineWidth = 105f,
            firstLineIndentEm = 0f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            hangPunct = false,
            minLastLineGlyphs = 0,
        )
        val lines = ParagraphLayouter(cfg, metrics).layout(text)
        assertTrue(lines.size >= 2)
        val l0 = lines[0]
        // 找到 ‘。’（idx 5）应该从完全挤压的 5f 往 10f 方向释放
        val periodIdx = l0.codePoints.indexOf('。'.code)
        assertTrue("Expected period in line 0: ${l0.text()}", periodIdx >= 0)
        assertTrue(
            "Expected squeezed period to relax above 5f, got ${l0.widths[periodIdx]}",
            l0.widths[periodIdx] > 5.01f,
        )
        assertTrue(
            "Expected squeezeRight to shrink below 5f, got ${l0.squeezeRight[periodIdx]}",
            l0.squeezeRight[periodIdx] < 4.99f,
        )
    }

    @Test
    fun `chws context rules trim adjacent punct next to ideographic space and middle dot`() {
        val text = "甲。「乙」　「丙」・丁"
        val cfg = LayoutConfig(
            fontSize = 10f,
            lineWidth = 200f,
            firstLineIndentEm = 0f,
            align = TextAlign.START,
            compactPunct = true,
            hangPunct = false,
        )
        val l0 = ParagraphLayouter(cfg, metrics).layout(text)[0]
        // 「丙」前的全角空格触发 ‘「’ 左裁边，但全角空格本身不被裁
        val fullSpaceIdx = l0.codePoints.indexOf(CjkRules.IDEO_SPACE)
        assertTrue(fullSpaceIdx > 0)
        assertEquals(10f, l0.widths[fullSpaceIdx], 0.001f)
        assertEquals(0f, l0.squeezeLeft[fullSpaceIdx], 0.001f)
        assertEquals(0f, l0.squeezeRight[fullSpaceIdx], 0.001f)
        assertEquals(5f, l0.squeezeLeft[fullSpaceIdx + 1], 0.001f)
        // ・ 前的 ‘」’ 被上下文触发右裁边，・ 自身不裁
        val dotIdx = l0.codePoints.indexOf('・'.code)
        assertTrue(dotIdx > 0)
        assertEquals(5f, l0.squeezeRight[dotIdx - 1], 0.001f)
        assertEquals(10f, l0.widths[dotIdx], 0.001f)
    }

    @Test
    fun `parley minus digit and nobreak space rules work`() {
        val layouter = ParagraphLayouter(
            LayoutConfig(fontSize = 10f, lineWidth = 85f, firstLineIndentEm = 0f, allowShortAsciiBreak = true),
            metrics,
        )
        // "-5" 不能在负号和 5 之间拆开
        val negLines = layouter.layout("一二三四五六七-5度")
        assertTrue(negLines.none { it.text().endsWith("-") })

        // U+00A0 不换行空格两侧不拆
        val nbspLines = layouter.layout("一二三四五六七A\u00A0B")
        val merged = nbspLines.joinToString("\n") { it.text() }
        assertTrue("NBSP should stay intact with neighbors", merged.contains("A\u00A0B"))
    }

    @Test
    fun `novel units stay glued to numbers and cjk rules cover new codepoints`() {
        val layouter = ParagraphLayouter(
            LayoutConfig(fontSize = 10f, lineWidth = 75f, firstLineIndentEm = 0f, minLastLineGlyphs = 0),
            metrics,
        )
        val lines = layouter.layout("剑气横飞300丈外")
        assertTrue("300丈 should not split between 0 and 丈: ${lines.map { it.text() }}", lines.none { it.text().startsWith("丈") })

        assertTrue(CjkRules.isExclamOrQuestion(0xFF01))
        assertTrue(CjkRules.isExclamOrQuestion(0xFF1F))
        assertTrue(CjkRules.isNoStart(0xFF05))
        assertTrue(CjkRules.isNoStart(0xFF5E))
        assertTrue(CjkRules.isNoStart(0x30FB))
        assertTrue(CjkRules.isNoEnd(0x20AC))
        assertFalse(CjkRules.isExclamOrQuestion('。'.code))
    }

    @Test
    fun `local knuth plass keeps full coverage and matches countLines`() {
        val samples = listOf(
            "他深吸一口气，望着面前长达二十几个字母的单词supercalifragilisticexpialidocious缓缓退后一步。",
            "一二三四五六七八九十，一二三四五六七八九十；长串测试ABCDEFGHIJKLMNOPQ后还有汉字。结尾。",
            "“你确定要这么做吗？”他低头看着2026-12-30的记录，沉默良久——最终只是轻叹一声。",
        )
        for (width in floatArrayOf(90f, 110f, 130f, 160f)) {
            for (s in samples) {
                val cfg = LayoutConfig(
                    fontSize = 10f,
                    lineWidth = width,
                    firstLineIndentEm = 2f,
                    align = TextAlign.JUSTIFY,
                    compactPunct = true,
                    elasticSqueeze = true,
                    hangPunct = true,
                )
                val layouter = ParagraphLayouter(cfg, metrics)
                val lines = layouter.layout(s)
                assertEquals("countLines mismatch for w=$width", lines.size, layouter.countLines(s))
                val joined = lines.joinToString("") { it.text() }
                assertEquals("Glyph coverage mismatch for w=$width", s, joined)
            }
        }
    }

    @Test
    fun `pagination prevents orphan line and keeps 3 line paragraph intact`() {
        val layouters = Layouters(
            body = ParagraphLayouter(
                LayoutConfig(fontSize = 10f, lineWidth = 80f, firstLineIndentEm = 0f, align = TextAlign.START),
                metrics,
            ),
        )
        // 每页容纳 4 行（4 * 20 = 80f）；先放一个 3 行段，再放一个 3 行段：
        // 若不防孤行，第 2 段会被拆成 1 行在页底 + 2 行在下一页；防孤行/3行防拆应把第 2 段整体推到第 2 页！
        val p1 = "一二三四五六七八一二三四五六七八一二三四" // 3 行
        val p2 = "甲乙丙丁戊己庚辛甲乙丙丁戊己庚辛甲乙丙丁" // 3 行
        val chars = "$p1\n$p2".toCharArray()
        val pm = PageMetrics(pageHeight = 80f, lineHeight = 20f, paragraphSpacing = 0f, widowOrphanControl = true)
        val layout = ChapterLayout(0, chars, pm, layouters, hasTitle = false)
        assertEquals(2, layout.pageCount)
        assertEquals(2, fastCountPages(chars, pm, layouters, hasTitle = false))
        assertEquals(3, layout.page(0)!!.lines.size)
        assertEquals(3, layout.page(1)!!.lines.size)
        assertEquals(0, layout.page(0)!!.lines.last().paragraph)
        assertEquals(1, layout.page(1)!!.lines.first().paragraph)
    }
}
