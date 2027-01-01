package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

class EngineUpgradeTest {

    private fun simpleMetrics(em: Float = 20f): GlyphMetrics = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            else -> em
        }
    }

    // ─── EditDiff ────────────────────────────────────────────────────────────────

    @Test
    fun `edit diff computes minimal span and heals offsets and highlights`() {
        assertNull(EditDiff.compute("相同文本", "相同文本"))

        val edit = EditDiff.compute("甲乙丙丁戊己", "甲乙新插丙丁戊己")!!
        assertEquals(2, edit.start)
        assertEquals(2, edit.oldEnd)
        assertEquals(4, edit.newEnd)
        assertEquals(2, edit.delta)

        assertEquals(1, EditDiff.healOffset(1, edit))
        assertEquals(2, EditDiff.healOffset(2, edit))
        assertEquals(6, EditDiff.healOffset(4, edit))

        assertEquals(0 to 2, EditDiff.healSpan(0, 2, edit))
        assertEquals(5 to 7, EditDiff.healSpan(3, 5, edit))

        // 完全删除区间应返回 null
        val del = EditDiff.compute("一二三四五", "一五")!!
        assertNull(EditDiff.healSpan(1, 4, del))
        // 部分重叠应裁剪保留未删除端
        assertEquals(0 to 1, EditDiff.healSpan(0, 3, del))
        assertEquals(1 to 2, EditDiff.healSpan(2, 5, del))
    }

    // ─── ProgressMath ────────────────────────────────────────────────────────────

    @Test
    fun `progress math handles start end and floors intermediate ratios`() {
        assertEquals(
            0f,
            ProgressMath.bookRatio(
                chapterIndex = 0,
                pageIndex = 0,
                endOffset = 180,
                chapterCharOffset = 0L,
                totalChars = 10_000L,
                isLastPageOfBook = false,
            ),
            0f,
        )
        assertEquals(
            1f,
            ProgressMath.bookRatio(
                chapterIndex = 5,
                pageIndex = 9,
                endOffset = 500,
                chapterCharOffset = 9_500L,
                totalChars = 10_000L,
                isLastPageOfBook = true,
            ),
            0f,
        )
        // 9996 / 10000 = 0.9996，必须向下截断到 0.999，绝不能提前四舍五入显示 100%
        val nearEnd = ProgressMath.bookRatio(
            chapterIndex = 5,
            pageIndex = 8,
            endOffset = 496,
            chapterCharOffset = 9_500L,
            totalChars = 10_000L,
            isLastPageOfBook = false,
        )
        assertEquals(0.999f, nearEnd, 0.0001f)
        assertEquals("99.9%", ProgressMath.formatPercent(nearEnd))
        assertEquals("0.0%", ProgressMath.formatPercent(0f))
        assertEquals("100%", ProgressMath.formatPercent(1f))
    }

    // ─── BookPageCounts ──────────────────────────────────────────────────────────

    @Test
    fun `book page counts supports prefix lookup update and persistence`() {
        val counts = BookPageCounts(paginationHash = 42, counts = intArrayOf(3, 5, 2, 4))
        assertEquals(14, counts.totalPages)
        assertEquals(1, counts.globalPage(0, 0))
        assertEquals(4, counts.globalPage(1, 0))
        assertEquals(9, counts.globalPage(2, 0))
        assertEquals(14, counts.globalPage(3, 3))

        for (gp in 1..counts.totalPages) {
            val (ch, p) = counts.locateGlobalPage(gp)
            assertEquals(gp, counts.globalPage(ch, p))
        }

        assertTrue(counts.updateChapter(1, 8))
        assertEquals(17, counts.totalPages)
        assertEquals(12, counts.globalPage(2, 0))
        assertEquals(17, counts.globalPage(3, 3))

        val tmp = File.createTempFile("slpg-test-", ".pages")
        try {
            counts.saveTo(tmp)
            val loaded = BookPageCounts.loadFrom(tmp, expectedHash = 42, expectedChapters = 4)
            assertNotNull(loaded)
            assertEquals(17, loaded!!.totalPages)
            assertEquals(8, loaded.chapterPages(1))
            assertNull(BookPageCounts.loadFrom(tmp, expectedHash = 999, expectedChapters = 4))
            assertNull(BookPageCounts.loadFrom(tmp, expectedHash = 42, expectedChapters = 5))
        } finally {
            tmp.delete()
        }
    }

    // ─── fastCountPages == ChapterLayout.pageCount ───────────────────────────────

    @Test
    fun `fast count pages matches full chapter layout across randomized chapters`() {
        val metrics = simpleMetrics(20f)
        val rng = Random(20261228)
        val vocab = arrayOf(
            "天地玄黄，宇宙洪荒。",
            "“你确定要这么做？”林深低头看着终端上的日志。",
            "第 2026 次调用 Kotlin 排版引擎时，标点挤压与悬挂显得格外齐整！",
            "日期 2026-12-08，接口 https://example.com/a/b/c?x=1&y=2，还有 hello,world。",
            "沉默良久——他才开口……算了，不说了。",
            "他只说了一个字：“好。”",
        )

        for (widowControl in listOf(true, false)) {
            for (hasTitle in listOf(true, false)) {
                val widths = floatArrayOf(120f, 180f, 240f, 320f, 400f)
                for (w in widths) {
                    val bodyConfig = LayoutConfig(
                        fontSize = 20f,
                        lineWidth = w,
                        firstLineIndentEm = 2f,
                        autoSpaceEm = 0.25f,
                        letterSpacingEm = if (rng.nextBoolean()) 0.02f else 0f,
                        align = TextAlign.JUSTIFY,
                        compactPunct = true,
                        elasticSqueeze = true,
                        hangPunct = true,
                        strictBreakDashEllipsis = rng.nextBoolean(),
                        allowShortAsciiBreak = true,
                    )
                    val titleConfig = bodyConfig.copy(firstLineIndentEm = 0f, align = TextAlign.START)
                    val layouters = Layouters(
                        body = ParagraphLayouter(bodyConfig, metrics),
                        title = ParagraphLayouter(titleConfig, metrics),
                    )
                    val pageMetrics = PageMetrics(
                        pageHeight = (100 + rng.nextInt(260)).toFloat(),
                        lineHeight = 32f,
                        paragraphSpacing = 12f,
                        titleLineHeight = 40f,
                        titleSpacingAfter = 18f,
                        widowOrphanControl = widowControl,
                    )

                    val sb = StringBuilder()
                    if (hasTitle) sb.append("第").append(rng.nextInt(1, 99)).append("章 测试标题\n")
                    val paraCount = rng.nextInt(1, 14)
                    for (p in 0 until paraCount) {
                        if (p > 0) sb.append('\n')
                        val sentences = rng.nextInt(1, 6)
                        repeat(sentences) { sb.append(vocab[rng.nextInt(vocab.size)]) }
                    }
                    val chars = sb.toString().toCharArray()
                    val fast = fastCountPages(chars, pageMetrics, layouters, hasTitle)
                    val full = ChapterLayout(0, chars, pageMetrics, layouters, hasTitle).pageCount
                    assertEquals(
                        "Mismatch for w=$w widow=$widowControl hasTitle=$hasTitle",
                        full,
                        fast,
                    )
                }
            }
        }
    }

    // ─── Typography rules ────────────────────────────────────────────────────────

    @Test
    fun `elastic squeeze differs or improves packing without overflow`() {
        val metrics = simpleMetrics(20f)
        val text = "风声急，雨点落，灯火明，门外影，他停下脚步。"
        val width = 165f
        val withoutElastic = ParagraphLayouter(
            LayoutConfig(fontSize = 20f, lineWidth = width, compactPunct = false, hangPunct = false, elasticSqueeze = false),
            metrics,
        ).layout(text)
        val withElastic = ParagraphLayouter(
            LayoutConfig(fontSize = 20f, lineWidth = width, compactPunct = false, hangPunct = false, elasticSqueeze = true),
            metrics,
        ).layout(text)

        assertTrue(withElastic.size <= withoutElastic.size)
        for (line in withElastic) {
            val rightEdge = (0 until line.size).maxOfOrNull { line.boxLeft[it] + line.widths[it] } ?: 0f
            assertTrue("Line overflowed: $rightEdge > $width", rightEdge <= width + 0.5f)
        }
    }

    @Test
    fun `letter spacing expands line width and stays consistent with countLines`() {
        val metrics = simpleMetrics(20f)
        val text = "一二三四五六七八九十一二三四五六七八九十"
        val tight = ParagraphLayouter(LayoutConfig(fontSize = 20f, lineWidth = 220f, letterSpacingEm = 0f), metrics)
        val wide = ParagraphLayouter(LayoutConfig(fontSize = 20f, lineWidth = 220f, letterSpacingEm = 0.08f), metrics)
        assertTrue(wide.layout(text).size >= tight.layout(text).size)
        assertEquals(tight.layout(text).size, tight.countLines(text))
        assertEquals(wide.layout(text).size, wide.countLines(text))
    }

    @Test
    fun `short ascii break allows date and comma breaks while protecting double slash`() {
        val metrics = simpleMetrics(20f)
        val layouter = ParagraphLayouter(
            LayoutConfig(fontSize = 20f, lineWidth = 140f, allowShortAsciiBreak = true),
            metrics,
        )
        val dateText = "发布日期2026-12-08已经确认"
        val dateLines = layouter.layout(dateText)
        assertTrue(dateLines.size >= 2)
        // 确认 // 不被拆成两行
        val urlLines = layouter.layout("看https://a.cn")
        val merged = urlLines.joinToString("\n") { line ->
            buildString { for (i in 0 until line.size) appendCodePoint(line.codePoints[i]) }
        }
        assertTrue(merged.contains("//"))
    }

    @Test
    fun `non standard font metrics with zero trims never squeezes or produces negative shift`() {
        // 模拟第三方字体：汉字 0.95em，西文引号 0.4em 且无任何可挤压留白（leftTrim/rightTrim=0）
        val weirdMetrics = object : GlyphMetrics {
            override val cjkAdvance: Float = 19f
            override fun advance(cp: Int): Float = when (cp) {
                '“'.code, '”'.code, '，'.code, '。'.code -> 8f
                else -> 19f
            }
            override fun leftTrim(cp: Int): Float = 0f
            override fun rightTrim(cp: Int): Float = 0f
        }
        val layouter = ParagraphLayouter(
            LayoutConfig(
                fontSize = 20f,
                lineWidth = 200f,
                compactPunct = true,
                hangPunct = true,
                elasticSqueeze = true,
            ),
            weirdMetrics,
        )
        val lines = layouter.layout("“测试。”，“再测！”")
        for (line in lines) {
            for (k in 0 until line.size) {
                assertTrue("drawLeft should not shift left when trim=0", abs(line.drawLeft[k] - line.boxLeft[k]) < 0.01f)
                assertEquals(0f, line.squeezeLeft[k], 0.001f)
                assertEquals(0f, line.squeezeRight[k], 0.001f)
            }
        }
    }

    // ─── TextPreprocessor virtual split & ChapterFile.rewriteChapters ────────────

    @Test
    fun `hard virtual chapter split activates when heading chapter exceeds maxChapterChars`() {
        val longBody = buildString {
            append("第一章 超长章节\n")
            repeat(120) { i ->
                append("这是第").append(i).append("段正文内容，用于验证超长章节会自动按段落边界进行虚拟切分。\n")
            }
        }
        val bytes = longBody.toByteArray(Charsets.UTF_8)
        val pre = TextPreprocessor(
            TextPreprocessor.Options(
                detectChapters = true,
                mergeHardWraps = false,
                maxChapterChars = 400,
            ),
        )
        val profile = pre.analyzeBytes(bytes, bytes.size, truncated = false)
        val tmp = File.createTempFile("split-test-", ".slb")
        try {
            val (cf, writer) = ChapterFile.startBuilding(tmp, SourceFingerprint(bytes.size.toLong(), 0L), 4)
            pre.process(ByteArrayInputStream(bytes), profile, writer)
            writer.complete()
            assertTrue("Expected virtual split chapters, got ${cf.chapterCount}", cf.chapterCount >= 4)
            assertTrue(cf.hasHeading(0))
            assertFalse(cf.hasHeading(1))
            cf.close()
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `rewrite chapters updates text offsets and preserves heading flags atomically`() {
        val tmp = File.createTempFile("rewrite-test-", ".slb")
        try {
            val (cf, writer) = ChapterFile.startBuilding(tmp, SourceFingerprint.NONE, 4)
            writer.onChapter("第一章 序", hasHeading = true)
            writer.onRawChapter("第一章 序\n旧内容甲".toCharArray())
            writer.onChapter("第二章 续", hasHeading = false)
            writer.onRawChapter("第二段正文乙".toCharArray())
            writer.complete()

            val newCh0 = "第一章 序\n这是编辑后的加长新内容甲".toCharArray()
            val updated = cf.rewriteChapters(mapOf(0 to newCh0))
            assertEquals(String(newCh0), String(updated.readChapter(0)))
            assertEquals("第二段正文乙", String(updated.readChapter(1)))
            assertTrue(updated.hasHeading(0))
            assertFalse(updated.hasHeading(1))
            assertEquals(newCh0.size.toLong(), updated.chapterCharOffset(1))
            assertEquals((newCh0.size + "第二段正文乙".length).toLong(), updated.totalChars)
            updated.close()
        } finally {
            tmp.delete()
        }
    }

    // ─── Hit-test mapping, complex script clustering & Legado TocRules ───────────

    @Test
    fun `page hit test maps coordinates accurately to utf16 offsets`() {
        val metrics = simpleMetrics(20f)
        val cfg = LayoutConfig(fontSize = 20f, lineWidth = 120f, firstLineIndentEm = 0f, align = TextAlign.START)
        val layouter = ParagraphLayouter(cfg, metrics)
        val lines = layouter.layout("一二三四五六七八九十", baseOffset = 100)
        val pageLines = lines.mapIndexed { i, line -> PageLine(0, line, i * 30f, isTitle = false) }
        val page = Page(0, pageLines)

        assertEquals(100, page.hitTestCharOffset(2f, 10f, 30f, 30f))
        assertEquals(102, page.hitTestCharOffset(45f, 10f, 30f, 30f))
        assertTrue(page.hitTestCharOffset(2f, 40f, 30f, 30f) >= lines[1].startOffset)
    }

    @Test
    fun `edit diff extract snippet preserves context and changed spans`() {
        val oldText = "杨开是凌霄阁的试炼弟子，三年前进宗门。"
        val newText = "杨开是凌霄阁的外门弟子，三年前进宗门。"
        val edit = EditDiff.compute(oldText, newText)!!
        val snippet = EditDiff.extractSnippet(oldText, newText, edit, contextChars = 4)
        assertEquals("试炼", snippet.oldSnippet)
        assertEquals("外门", snippet.newSnippet)
        assertEquals("凌霄阁的", snippet.contextBefore)
        assertEquals("弟子，三", snippet.contextAfter)
    }

    @Test
    fun `complex script and zwj emoji detection flags shaping clusters`() {
        assertTrue(TextLineRenderer.isComplexOrJoiner(0x200D)) // ZWJ
        assertTrue(TextLineRenderer.isComplexOrJoiner(0xFE0F)) // VS16
        assertTrue(TextLineRenderer.isComplexOrJoiner(0x1F3FB)) // Emoji skin tone
        assertTrue(TextLineRenderer.isComplexOrJoiner(0x0627)) // Arabic Alef
        assertTrue(TextLineRenderer.isComplexOrJoiner(0x0E01)) // Thai Ko Kai
        assertFalse(TextLineRenderer.isComplexOrJoiner('A'.code))
        assertFalse(TextLineRenderer.isComplexOrJoiner('国'.code))
    }

    @Test
    fun `toc rules parser reads legado txtTocRule json`() {
        val sample = """
            [
              {"id": -1, "enable": true, "name": "章节", "rule": "^第[0-9一二三]+章.*$", "example": "第一章 序", "serialNumber": 0},
              {"id": -2, "enable": false, "name": "停用", "rule": "^===.*$", "serialNumber": 1}
            ]
        """.trimIndent()
        val parsed = TocRules.parse(sample)
        assertEquals(2, parsed.size)
        assertEquals(-1, parsed[0].id)
        assertTrue(parsed[0].enable)
        assertEquals("章节", parsed[0].name)
        assertFalse(parsed[1].enable)
    }
}
