package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class ParagraphLayouterTest {

    private fun near(a: Float, b: Float) = abs(a - b) < 0.02f

    private val fakeFont = GlyphMeasurer { cp -> if (cp == 0x20) 3f else 5f }

    private fun cfg(
        width: Float = 100f,
        indentEm: Float = 0f,
        justify: Boolean = true,
        compact: Boolean = true,
        hang: Boolean = true,
        align: TextAlign = if (justify) TextAlign.JUSTIFY else TextAlign.START,
        numUnits: Boolean = true,
        minLast: Int = 2,
    ) = LayoutConfig(
        fontSize = 10f,
        lineWidth = width,
        firstLineIndentEm = indentEm,
        align = align,
        compactPunct = compact,
        hangPunct = hang,
        autoSpaceNumberUnits = numUnits,
        minLastLineGlyphs = minLast,
    )

    private fun layout(text: String, c: LayoutConfig = cfg()) = ParagraphLayouter(c, fakeFont).layout(text)

    private fun TextLine.text() = buildString { for (cp in codePoints) appendCodePoint(cp) }

    private fun TextLine.rightEdge(): Float {
        var r = 0f
        for (k in 0 until size) if (k != hangIndex) r = maxOf(r, boxLeft[k] + widths[k])
        return r
    }

    @Test
    fun `hanging punctuation stays outside line width`() {
        val ls = layout("一二三四五六七八九十，下一行")
        assertEquals("一二三四五六七八九十，", ls[0].text())
        assertEquals(10, ls[0].hangIndex)
        assertTrue(near(ls[0].boxLeft[10], 100f))
        assertEquals(0f, ls[0].widths[10], 0.001f)
        assertTrue(near(ls[0].rightEdge(), 100f))
        assertEquals("下一行", ls[1].text())
    }

    @Test
    fun `kinsoku pulls previous char when hang disabled`() {
        val ls = layout("一二三四五六七八九十，下一行", cfg(hang = false))
        assertEquals("一二三四五六七八九", ls[0].text())
        assertEquals("十，下一行", ls[1].text())
        assertTrue(near(ls[0].rightEdge(), 100f))
    }

    @Test
    fun `opening bracket cannot stay at line end`() {
        val ls = layout("一二三四五六七八九（甲乙丙")
        assertEquals("一二三四五六七八九", ls[0].text())
        assertTrue(ls[1].text().startsWith("（甲"))
    }

    @Test
    fun `paired dash is not split across lines`() {
        // 默认宽松模式：成对破折号不拆开，允许出现在下一行行首以避免过度拉松上一行
        val loose = layout("一二三四五六七八九——十")
        assertEquals("一二三四五六七八九", loose[0].text())
        assertEquals("——十", loose[1].text())

        // 严格避头尾模式：成对破折号禁行首，将前一个字一并拉到下一行
        val strict = layout("一二三四五六七八九——十", cfg().copy(strictBreakDashEllipsis = true))
        assertEquals("一二三四五六七八", strict[0].text())
        assertEquals("九——十", strict[1].text())
    }

    @Test
    fun `punctuation squeezing respects compactPunct flag`() {
        val ls = layout("说：“好。”再", cfg(justify = false))
        assertEquals(5f, ls[0].widths[1], 0.001f)
        assertEquals(10f, ls[0].widths[2], 0.001f)
        assertEquals(5f, ls[0].widths[4], 0.001f)
        assertEquals(10f, ls[0].widths[5], 0.001f)

        val loose = layout("说：“好。”再", cfg(justify = false, compact = false))
        assertEquals(10f, loose[0].widths[4], 0.001f)
    }

    @Test
    fun `opening quote at line start shifts drawLeft`() {
        val ls = layout("一二三四五六七八九十“好")
        assertEquals("“好", ls[1].text())
        assertEquals(5f, ls[1].widths[0], 0.001f)
        assertTrue(near(ls[1].drawLeft[0], ls[1].boxLeft[0] - 5f))
    }

    @Test
    fun `auto spacing handles cjk latin numbers currency and percent`() {
        val mixed = layout("中文abc中文", cfg(justify = false))
        assertTrue(near(mixed[0].boxLeft[2], 22.5f))
        assertTrue(near(mixed[0].boxLeft[5], 40f))

        val date = layout("2026年12月", cfg(justify = false))
        assertTrue(near(date[0].boxLeft[4], 22.5f))
        assertTrue(near(date[0].boxLeft[5], 35f))

        val tight = layout("2026年12月", cfg(justify = false, numUnits = false))
        assertTrue(near(tight[0].boxLeft[4], 20f))
        assertTrue(near(tight[0].boxLeft[5], 30f))

        val cur = layout("是¥99", cfg(justify = false))
        assertTrue(near(cur[0].boxLeft[1], 12.5f))

        val pct = layout("50%的", cfg(justify = false))
        assertTrue(near(pct[0].boxLeft[3], 17.5f))

        val pctPunct = layout("50%。", cfg(justify = false))
        assertTrue(near(pctPunct[0].boxLeft[3], 15f))

        val lone = layout("是¥元", cfg(justify = false))
        assertTrue(near(lone[0].boxLeft[1], 10f))
    }

    @Test
    fun `protects numbers with units and allows long url soft break`() {
        val numUnit = layout("一二三四五六七2026年")
        assertEquals("一二三四五六七", numUnit[0].text())
        assertEquals("2026年", numUnit[1].text())

        val ordinal = layout("一二三四五六七八第3章")
        assertTrue(ordinal.none { it.text().endsWith("第") })

        val url = layout("http://example.com/aaaaaaaaaabbbbbbbbbb")
        assertEquals("http://example.com/", url[0].text())

        val shortHyphen = layout("一二三四五六七八Wi-Fi连接")
        assertTrue(shortHyphen.none { it.text().endsWith("Wi-") })
    }

    @Test
    fun `supplementary plane characters track utf16 offsets`() {
        val ls = ParagraphLayouter(cfg(), fakeFont).layout("𠮷野家", baseOffset = 100)
        assertEquals(3, ls[0].size)
        assertEquals(listOf(100, 102, 103), ls[0].offsets.toList())
        assertEquals(104, ls[0].endOffset)
    }

    @Test
    fun `alignment modes behave correctly`() {
        val start = layout("一二三四五六七八九十，下一行", cfg(align = TextAlign.START))
        assertEquals(-1, start[0].hangIndex)
        assertTrue(near(start[0].rightEdge(), 90f))

        val end = layout("一二三四五，", cfg(align = TextAlign.END, indentEm = 2f))
        assertTrue(near(end[0].rightEdge(), 100f))
        assertTrue(near(end[0].boxLeft[0], 45f))

        val center = layout("“好”", cfg(align = TextAlign.CENTER, indentEm = 2f))
        assertTrue(near(center[0].boxLeft[0], 100f - center[0].rightEdge()))

        // END 对齐下同样允许行末标点悬挂，文字主体贴齐版心右缘
        val endHang = layout("一二三四五六七八九十，下一行", cfg(align = TextAlign.END, indentEm = 2f))
        assertEquals(10, endHang[0].hangIndex)
        assertTrue(near(endHang[0].rightEdge(), 100f))
        assertTrue(near(endHang[0].boxLeft[10], 100f))

        // CENTER 对齐禁用缩进与悬挂
        val centerMulti = layout("一二三四五六七八九十，下一行", cfg(align = TextAlign.CENTER, indentEm = 2f))
        assertEquals(-1, centerMulti[0].hangIndex)
        assertTrue(near(centerMulti[0].boxLeft[0], 100f - centerMulti[0].rightEdge()))

        // lineCountHash 区分缩进/悬挂实际生效的对齐切换
        val hStart = cfg(indentEm = 2f, align = TextAlign.START).lineCountHash()
        val hCenter = cfg(indentEm = 2f, align = TextAlign.CENTER).lineCountHash()
        val hEnd = cfg(indentEm = 2f, align = TextAlign.END).lineCountHash()
        val hJustify = cfg(indentEm = 2f, align = TextAlign.JUSTIFY).lineCountHash()
        assertTrue(hStart != hCenter)
        assertTrue(hStart != hEnd)
        assertTrue(hCenter != hEnd)
        assertTrue(hStart != hJustify)
    }

    @Test
    fun `short last line control prevents single orphan glyph`() {
        val ls = layout("一二三四五六七八九十一。")
        assertEquals(listOf("一二三四五六七八九", "十一。"), ls.map { it.text() })

        val off = layout("一二三四五六七八九十一。", cfg(minLast = 0))
        assertEquals("一。", off[1].text())
    }

    @Test
    fun `empty string produces no lines`() {
        assertTrue(layout("").isEmpty())
    }

    @Test
    fun `randomized layout invariants hold`() {
        val han = "的一是不了人我在有他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工话儿者向情部正名定女问力机给等几很业最间新什少"
        var multiLine = 0
        var shortLast = 0
        val flushByWidth = HashMap<Float, IntArray>()

        for (seed in 0 until 40) {
            val rnd = Random(seed)
            val text = buildString {
                val target = 150 + rnd.nextInt(200)
                while (length < target) {
                    when (rnd.nextInt(100)) {
                        in 55..66 -> append("，。、；：！？"[rnd.nextInt(7)])
                        in 67..70 -> append('“')
                        in 71..74 -> append('”')
                        in 75..77 -> append("（《「【"[rnd.nextInt(4)])
                        in 78..80 -> append("）》」】"[rnd.nextInt(4)])
                        in 81..83 -> append("——")
                        in 84..86 -> append("……")
                        in 87..92 -> {
                            if (isNotEmpty() && last() != ' ' && rnd.nextBoolean()) append(' ')
                            repeat(1 + rnd.nextInt(4)) { append('a' + rnd.nextInt(26)) }
                            if (rnd.nextBoolean()) append(' ')
                        }
                        in 93..95 -> append(1000 + rnd.nextInt(9000))
                        else -> append(han[rnd.nextInt(han.length)])
                    }
                }
            }.trim()

            for (width in listOf(70f, 100f, 160f, 205f)) {
                for (align in TextAlign.entries) {
                    val ls = layout(text, cfg(width = width, indentEm = 2f, align = align))
                    assertEquals(text.indices.toList(), ls.flatMap { it.offsets.toList() })
                    if (ls.size >= 2) {
                        multiLine++
                        val last = ls.last()
                        val glyphs = (0 until last.size).count {
                            val c = last.codePoints[it]
                            val k = CjkRules.punctClass(c)
                            c != 0x20 && k != PunctClass.STOP && k != PunctClass.CLOSE
                        }
                        if (glyphs < 2) shortLast++
                    }
                    for ((li, l) in ls.withIndex()) {
                        for (k in 0 until l.size) {
                            if (k == l.hangIndex) {
                                assertEquals(0f, l.widths[k], 0.001f)
                                assertTrue(l.boxLeft[k] <= width + 0.02f)
                            } else {
                                assertTrue(l.boxLeft[k] + l.widths[k] <= width + 0.02f)
                            }
                            if (k > 0) {
                                assertTrue(l.boxLeft[k] >= l.boxLeft[k - 1] + l.widths[k - 1] - 0.02f)
                            }
                        }
                        if (li < ls.lastIndex && align == TextAlign.JUSTIFY) {
                            val st = flushByWidth.getOrPut(width) { IntArray(2) }
                            st[0]++
                            if (width - l.rightEdge() <= 1f) st[1]++
                        }
                    }
                }
            }
        }

        val shortRatio = shortLast.toDouble() / multiLine
        assertTrue("shortRatio=$shortRatio", shortRatio <= 0.02)
        val ok205 = flushByWidth.getValue(205f)
        assertTrue(ok205[1].toDouble() / ok205[0] >= 0.85)
    }
}
