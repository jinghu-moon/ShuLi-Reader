package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader

/** 本地 TXT 输入回归。不依赖书库、外部小说、网络或 APK 资源。 */
class NovelInputTest {
    private val processor = TextPreprocessor(TextPreprocessor.Options(mergeHardWraps = false))

    private fun parse(text: String, step: Int = 65536): PreprocessedBook {
        val sink = BookBuilder()
        val input = object : StringReader(text) {
            override fun read(dst: CharArray, off: Int, len: Int): Int =
                super.read(dst, off, minOf(len, step))
        }
        processor.process(input, processor.analyzeText(text), sink)
        return sink.build()
    }

    @Test fun splitCrLfAndSupplementaryCharacter() {
        val text = "第一章 渡口\r\n船上刻着𠮷字。\r\n第二章 到站\r\n靠岸。"
        val expected = parse(text)
        assertTrue(expected.text.contains("𠮷字"))
        assertEquals(2, expected.chapterHasHeading.count { it })
        for (width in listOf(1, 2, 7, 257)) {
            val actual = parse(text, width)
            assertEquals(expected.text, actual.text)
            assertEquals(expected.chapterTitles, actual.chapterTitles)
        }
    }

    @Test fun damagedUtf8DoesNotSwallowAdjacentText() {
        val input = "第一章 夜航\n靠".toByteArray() + 0xff.toByte() + "岸。".toByteArray()
        val sink = BookBuilder()
        processor.process(input.inputStream(), processor.analyzeText("第一章 夜航\n靠岸。", Charsets.UTF_8), sink)
        assertTrue(sink.build().text.contains("靠\uFFFD岸"))
    }

    @Test fun novelStructurePreservesProseAcrossReadSizes() {
        val scenes = listOf(
            "目录\n第一章 渡口\n第二章 帆影\n\n第一章 渡口\n晨雾未散。\n第二章 帆影\n帆影远去。",
            "第一卷 南行\n第一章 相逢\n街上人多。\n第二卷 北上\n第一章 相逢\n街上人少。",
            "楔子\n风从河上吹来。\n第一章 开端\n“你来了？”\n“是。”\n番外 旧闻\n他收好了信。",
            "第一章 初见\n" + "\n".repeat(100) + "　　江水拍岸。\n＊＊＊\n　　天亮了。",
            "第一章 旧影\n“第一章讲到了哪里？”\n旧事又浮上心头。\n后记\n待续。",
        )
        for (scene in scenes) {
            val reference = parse(scene)
            // v2 trims leading full-width spaces. Compare all non-whitespace text.
            assertEquals(scene.filterNot { it.isWhitespace() }, reference.text.filterNot { it.isWhitespace() })
            for (step in listOf(1, 7, 29)) {
                val actual = parse(scene, step)
                assertEquals(reference.text, actual.text)
                assertEquals(reference.chapterTitles, actual.chapterTitles)
            }
        }
    }

    private class Scan : PreprocessSink {
        var headings = 0
        var total = 0
        var chars = 0L
        val marks = mutableListOf<String>()
        override fun onChapter(title: String, hasHeading: Boolean) {
            total++
            if (hasHeading) headings++
        }
        override fun onParagraph(buf: CharArray, len: Int) {
            chars += len
            if (len <= 32 && len > 0 && buf[0] == '【') marks += String(buf, 0, len)
        }
    }

    @Test fun giantParagraphsAndLongNovel() {
        // 默认覆盖三类巨段。完整门禁另加 85.5 MB 单章和八个离线夹具。
        val file = File.createTempFile("shuli-input", ".txt")
        try {
            fun exercise(chunk: String, repeats: Int, bytes: Long? = null) {
                val heading = "第一章 江上"
                file.bufferedWriter().use { writer ->
                    writer.append(heading).append('\n')
                    repeat(repeats) { writer.append(chunk) }
                }
                if (bytes != null) assertEquals(bytes, file.length())
                val sink = Scan()
                processor.processFile(file, sink)
                assertEquals(1, sink.headings)
                assertEquals(heading.length + chunk.count { it != '\n' }.toLong() * repeats, sink.chars)
                if (ChapterFile.FORMAT_VERSION >= 3) assertEquals(1, sink.total)
            }
            exercise("风起云涌".repeat(250), 2000)
            exercise("“走！”“好！”".repeat(125), 2000)
            exercise("NightTrain".repeat(100), 2000)
            val root = System.getenv("SHULI_FIXTURE_DIR")?.let { File(it) } ?: return
            val paragraph = "江".repeat(999) + "。\n"
            exercise(paragraph, 28_500, 28_500L * 3001 + "第一章 江上\n".toByteArray().size)
            val files = root.listFiles { file -> file.extension == "txt" }.orEmpty()
            assertEquals(8, files.size)
            for (input in files) {
                val sink = Scan()
                TextPreprocessor().processFile(input, sink)
                val headings = when {
                    input.name.startsWith("three_") -> 3
                    input.name.startsWith("no_toc_") -> 0
                    else -> 1
                }
                val marks = if ("single_paragraph" in input.name) emptyList()
                    else listOf("【合成定位标记25】", "【合成定位标记50】", "【合成定位标记75】")
                assertEquals(input.name, headings, sink.headings)
                assertEquals(input.name, marks, sink.marks)
                assertTrue(input.name, sink.chars > 0)
                if (headings > 0 && ChapterFile.FORMAT_VERSION >= 3) assertEquals(input.name, headings, sink.total)
                println(
                    "[FIXTURE] ${input.name} headings=${sink.headings} " +
                        "marks=${sink.marks.size} chars=${sink.chars}",
                )
            }
            println("[FIXTURE] verified=${files.size}")
        } finally {
            file.delete()
        }
    }
}
