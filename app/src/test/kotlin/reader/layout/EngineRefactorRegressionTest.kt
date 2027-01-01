package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class EngineRefactorRegressionTest {

    private fun fixedMetrics(em: Float = 20f): GlyphMetrics = object : GlyphMetrics {
        override val cjkAdvance: Float = em
        override fun advance(cp: Int): Float = if (cp < 128) em * 0.5f else em
        override fun leftTrim(cp: Int): Float = if (CjkRules.punctClass(cp) == PunctClass.OPEN) em * 0.5f else 0f
        override fun rightTrim(cp: Int): Float = when (CjkRules.punctClass(cp)) {
            PunctClass.CLOSE, PunctClass.STOP -> em * 0.5f
            else -> 0f
        }
    }

    @Test
    fun textPreprocessor_readerStreamingMatchesInputStreamExactly() {
        val sample = buildString {
            appendLine("第一章 初见")
            appendLine("  林深推开门，看见桌上放着一盏旧灯。")
            appendLine("  “你也在这里？”他轻声问。")
            appendLine()
            appendLine("第二章 归途")
            appendLine("  夜风吹过长街，灯影摇曳不定。")
            appendLine("  他说：“明天见！”")
        }
        val bytes = sample.toByteArray(Charsets.UTF_8)
        val pre = TextPreprocessor(TextPreprocessor.Options(mergeHardWraps = false))
        val profile = pre.analyzeBytes(bytes, bytes.size, truncated = false)

        val b1 = BookBuilder()
        pre.process(bytes.inputStream(), profile, b1)
        val fromStream = b1.build()

        val b2 = BookBuilder()
        InputStreamReader(bytes.inputStream(), profile.charset).use { r ->
            pre.process(r, profile, b2)
        }
        val fromReader = b2.build()

        assertEquals(fromStream.text, fromReader.text)
        assertEquals(fromStream.chapterTitles, fromReader.chapterTitles)
        assertTrue(fromStream.chapterStarts.contentEquals(fromReader.chapterStarts))
        assertTrue(fromStream.chapterHasHeading.contentEquals(fromReader.chapterHasHeading))
        assertEquals(fromStream.paragraphCount, fromReader.paragraphCount)
    }

    @Test
    fun textPreprocessor_multiLineBufferZeroCopyPreservesLinesAcrossChunks() {
        // 超过 64 KB 读缓冲，验证跨缓冲行与缓冲内整行零拷贝切片结果正确
        val sb = StringBuilder(90_000)
        for (i in 1..200) {
            sb.append("第").append(i).append("章 标题").append(i).append('\n')
            sb.append("这是一个用于验证零拷贝分片与跨缓冲拼接边界的测试段落，编号").append(i).append("。\n")
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)
        val pre = TextPreprocessor(TextPreprocessor.Options(mergeHardWraps = false))
        val profile = pre.analyzeBytes(bytes, bytes.size, truncated = false)
        val builder = BookBuilder()
        pre.process(bytes.inputStream(), profile, builder)
        val book = builder.build()
        assertEquals(200, book.chapterTitles.size)
        assertEquals("第1章 标题1", book.chapterTitles.first())
        assertEquals("第200章 标题200", book.chapterTitles.last())
    }

    @Test
    fun replaceFileSafely_replacesExistingAndPreservesContent() {
        val dir = Files.createTempDirectory("shuli-replace-test").toFile()
        try {
            val target = File(dir, "book.slb")
            val tmp = File(dir, "book.slb.tmp")
            target.writeText("old-content")
            tmp.writeText("new-content")
            replaceFileSafely(tmp, target)
            assertEquals("new-content", target.readText())
            assertFalse(tmp.exists())
            assertFalse(File(dir, "book.slb.bak").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun chapterFile_openCompleteRejectsOverflowedHeaderWithoutCrash() {
        val dir = Files.createTempDirectory("shuli-corrupt-slb").toFile()
        try {
            val f = File(dir, "bad.slb")
            val header = ByteBuffer.allocate(ChapterFile.HEADER_SIZE + 4).order(ByteOrder.LITTLE_ENDIAN)
            header.put(byteArrayOf('S'.code.toByte(), 'L'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte()))
                .putInt(ChapterFile.FORMAT_VERSION)
                .putInt(1) // rulesVersion
                .putInt(1) // state = complete
                .putLong(10L)
                .putLong(0L)
                .putInt(1) // chapters
                .putInt(Int.MAX_VALUE) // malicious/corrupt indexLength causing Int overflow on + 4
                .putLong(0L)
                .putLong(ChapterFile.HEADER_SIZE.toLong())
                .putLong(0L)
            f.writeBytes(header.array())
            assertNull(ChapterFile.openComplete(f, rulesVersion = 1))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun paragraphLayouter_countLinesMatchesLayoutWithKnuthPlassAndOrphanRepair() {
        val cfg = LayoutConfig(
            fontSize = 20f,
            lineWidth = 200f,
            firstLineIndentEm = 2f,
            autoSpaceEm = 0.25f,
            align = TextAlign.JUSTIFY,
            compactPunct = true,
            elasticSqueeze = true,
            hangPunct = true,
            minLastLineGlyphs = 3,
        )
        val layouter = ParagraphLayouter(cfg, fixedMetrics(20f))
        val samples = listOf(
            "这是一段测试局部 Knuth-Plass DP 与末行防孤字回溯的中文段落，包含标点，如：“你好！”以及结尾的字。",
            "他说：“这件事情，我们必须仔细地、认真地、谨慎地考虑清楚才行，不然的话，后果可能会很严重啊。”一。",
            "短段测试。",
            "2026-12-30 测试混排 ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 结尾字。",
        )
        for (p in samples) {
            val lines = layouter.layout(p)
            assertEquals("countLines mismatch for: $p", lines.size, layouter.countLines(p))
            assertEquals(lines.size, layouter.countLines(p.toCharArray(), 0, p.length))
            assertTrue(lines.isNotEmpty())
            // 验证末行不超出容器版心宽度（包含弹性微压修正后）
            val last = lines.last()
            val maxRight = last.boxLeft.indices.maxOf { last.boxLeft[it] + last.widths[it] }
            assertTrue("last line overflowed: $maxRight > ${cfg.lineWidth}", maxRight <= cfg.lineWidth + 1.0f)
        }
    }

    @Test
    fun chapterTitleHelper_suggestsSubtitleWithoutFullChapterCopy() {
        val text = "第 1 回\n\n   “窗外雨停了。”林深轻声叹息，随后起身。\n第二段内容"
        val suggested = ChapterTitleHelper.suggestSubtitleFromBody(text, hasHeading = true, maxLen = 20)
        assertNotNull(suggested)
        assertEquals("窗外雨停了", suggested)
        assertEquals("第 1 回 窗外雨停了", ChapterTitleHelper.buildCompletedTitle("第 1 回", suggested!!))
    }
}
