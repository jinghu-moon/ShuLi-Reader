package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException

class BookStoreTest {

    private fun refChapters(ref: PreprocessedBook): List<String> = ref.chapterStarts.indices.map { i ->
        val end = if (i + 1 < ref.chapterStarts.size) ref.chapterStarts[i + 1] - 1 else ref.text.length
        ref.text.substring(ref.chapterStarts[i], end)
    }

    @Test
    fun `builds caches validates and invalidates slb files`() {
        val dir = Files.createTempDirectory("slb-test").toFile()
        try {
            val content = buildString {
                append("导语内容。\n")
                for (i in 1..10) {
                    append("第${i}章 标题${i}\n")
                    repeat(5) { append("这是第${i}章的第${it + 1}段正文，用于测试章节缓存与定位读取。\n") }
                }
            }
            val src = File(dir, "book.txt").apply { writeText(content, Charsets.UTF_8) }
            val cache = File(dir, "book.slb")
            val pre = TextPreprocessor()
            val ref = BookBuilder().also { pre.processFile(src, it) }.build()
            val expectedChapters = refChapters(ref)

            val opened = BookOpener.open(src, cache, pre, rulesVersion = 1)
            assertFalse(opened.fromCache)
            assertTrue(opened.book.awaitComplete(15_000))
            assertEquals(expectedChapters.size, opened.book.chapterCount)
            assertFalse(opened.book.hasHeading(0)) // 前言
            for (i in 1 until opened.book.chapterCount) {
                assertTrue(opened.book.hasHeading(i))
            }
            var acc = 0L
            for (i in expectedChapters.indices) {
                assertEquals(acc, opened.book.chapterCharOffset(i))
                assertEquals(expectedChapters[i], String(opened.book.readChapter(i)))
                acc += expectedChapters[i].length
            }
            assertEquals(acc, opened.book.totalChars)
            opened.book.close()

            // 热开命中缓存
            val warm = BookOpener.open(src, cache, pre, rulesVersion = 1)
            assertTrue(warm.fromCache)
            assertNull(warm.job)
            warm.book.close()

            // 规则版本变动失效
            val v2 = BookOpener.open(src, cache, pre, rulesVersion = 2)
            assertFalse(v2.fromCache)
            assertTrue(v2.book.awaitComplete(15_000))
            v2.book.close()

            // 截断 / 未完成 / 垃圾文件判为无效
            val fp = SourceFingerprint.of(src)
            val cut = File(dir, "cut.slb").also {
                cache.copyTo(it, overwrite = true)
                RandomAccessFile(it, "rw").use { f -> f.setLength(f.length() - 8) }
            }
            assertNull(ChapterFile.openComplete(cut, 2, fp))

            val half = File(dir, "half.slb").also {
                cache.copyTo(it, overwrite = true)
                RandomAccessFile(it, "rw").use { f -> f.seek(12); f.writeInt(0) }
            }
            assertNull(ChapterFile.openComplete(half, 2, fp))

            val junk = File(dir, "junk.slb").also { it.writeBytes(ByteArray(200) { 3 }) }
            assertNull(ChapterFile.openComplete(junk, 2, fp))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `supports progressive reads and clean abort`() {
        val dir = Files.createTempDirectory("slb-prog").toFile()
        try {
            val content = buildString {
                for (i in 1..40) {
                    append("第${i}章 章节${i}\n")
                    repeat(8) { append("这是一段较长的正文用来模拟边建库边读的场景，确保读线程不会读到半截数据。\n") }
                }
            }
            val src = File(dir, "big.txt").apply { writeText(content, Charsets.UTF_8) }
            val cache = File(dir, "big.slb")
            val opened = BookOpener.open(src, cache, TextPreprocessor(), rulesVersion = 1)
            opened.book.onProgress = { Thread.sleep(2) }
            assertTrue(opened.book.awaitChapter(2, 15_000))
            assertTrue(opened.book.readChapter(0).isNotEmpty())
            opened.book.abort()
            opened.job!!.join(10_000)
            assertFalse(opened.job.isAlive)
            assertFalse(cache.exists())
            assertTrue(opened.book.failure is CancellationException)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `reading position round trips and clamps safely`() {
        val text = "第一章 开始\n第一段正文。\n第二段正文在这里".toCharArray()
        for (off in 0..text.size) {
            assertEquals(off, ChapterText.charOffset(text, ChapterText.locate(0, text, off)))
        }
        assertTrue(ChapterText.charOffset(text, ReadingPosition(0, 99, 99)) in 0..text.size)
    }

    @Test
    fun `chapter layout paginates lazily and resolves pageOf by char offset`() {
        val text = buildString {
            append("第一章 懒分页\n")
            repeat(60) {
                append("这是第${it + 1}段文字，用来测试按需逐页排版、标题行高以及字符偏移定位能力。\n")
            }
        }.trimEnd().toCharArray()

        val measurer = GlyphMeasurer { 5f }
        val layouters = Layouters(
            body = ParagraphLayouter(LayoutConfig(fontSize = 10f, lineWidth = 120f), measurer),
            title = ParagraphLayouter(LayoutConfig(fontSize = 14f, lineWidth = 120f, align = TextAlign.CENTER, firstLineIndentEm = 0f), measurer),
        )
        val layout = ChapterLayout(
            chapter = 0,
            text = text,
            metrics = PageMetrics(pageHeight = 100f, lineHeight = 18f, paragraphSpacing = 6f, titleLineHeight = 24f, titleSpacingAfter = 12f),
            layouters = layouters,
            hasTitle = true,
        )

        val p0 = layout.page(0)
        assertNotNull(p0)
        assertTrue(p0!!.lines.first().isTitle)
        assertEquals(1, layout.computedPages)
        assertFalse(layout.isComplete)

        val targetOffset = text.size / 2
        val targetPage = layout.pageOf(targetOffset)
        val p = layout.page(targetPage)!!
        assertTrue(p.startOffset <= targetOffset)
        assertTrue(p.endOffset >= targetOffset || layout.page(targetPage + 1) == null)

        layout.complete()
        assertTrue(layout.isComplete)
        assertTrue(layout.pageCount > 1)
        assertNull(layout.page(layout.pageCount))
    }

    @Test
    fun `writer preserves strict chapter order across buffered small and large chapters`() {
        val dir = Files.createTempDirectory("slb-order").toFile()
        try {
            val cache = File(dir, "order.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val expected = ArrayList<String>()
            val expectedTitles = ArrayList<String>()
            for (i in 0 until 20) {
                val title = "第${i + 1}章 顺序校验"
                // 混合极短章节与触发 16K flush 阈值的超长章节，确保待发布缓冲不会乱序
                val body = if (i % 4 == 3) {
                    "$title\n" + "长段落填充测试内容。".repeat(2200)
                } else {
                    "$title\n短章内容$i。"
                }
                writer.onChapter(title, hasHeading = true)
                writer.onRawChapter(body.toCharArray())
                expected += body
                expectedTitles += title
            }
            writer.complete()
            assertEquals(expected.size, cf.chapterCount)
            for (i in expected.indices) {
                assertEquals("title mismatch at ch=$i", expectedTitles[i], cf.title(i))
                assertEquals("body mismatch at ch=$i", expected[i], String(cf.readChapter(i)))
            }
            cf.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `rewriteChapters transferTo matches edited and untouched chapters exactly`() {
        val dir = Files.createTempDirectory("slb-rewrite-multi").toFile()
        try {
            val cache = File(dir, "multi.slb")
            val (cf, writer) = ChapterFile.startBuilding(cache, SourceFingerprint.NONE, rulesVersion = 1)
            val originals = (0 until 15).map { i ->
                val t = "第${i + 1}章 原标题"
                val b = "$t\n正文甲乙丙丁_${i}_" + "填充。".repeat(200)
                writer.onChapter(t, hasHeading = true)
                writer.onRawChapter(b.toCharArray())
                b
            }
            writer.complete()

            val edited0 = "第1章 新首章\n首章编辑后更长内容。".toCharArray()
            val edited7 = "第8章 中间章\n短".toCharArray()
            val updated = cf.rewriteChapters(mapOf(0 to edited0, 7 to edited7))
            assertEquals(originals.size, updated.chapterCount)
            var offsetAcc = 0L
            for (i in originals.indices) {
                val expected = when (i) {
                    0 -> String(edited0)
                    7 -> String(edited7)
                    else -> originals[i]
                }
                assertEquals("offset mismatch at ch=$i", offsetAcc, updated.chapterCharOffset(i))
                assertEquals("body mismatch at ch=$i", expected, String(updated.readChapter(i)))
                offsetAcc += expected.length
            }
            assertEquals(offsetAcc, updated.totalChars)
            updated.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
