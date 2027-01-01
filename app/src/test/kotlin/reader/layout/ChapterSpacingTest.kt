package reader.layout

import com.shuli.reader.data.TocRuleStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C01 JVM contract: full-width digits and horizontal whitespace inside chapter numbers must
 * not lose headings, while matching must stay on one physical line, use the trimmed title
 * range/length and map titles back to the raw line (spaces/full-width digits preserved).
 */
class ChapterSpacingTest {
    private fun preprocess(source: String, useBuiltinRules: Boolean): PreprocessedBook {
        val options = TextPreprocessor.Options(
            normalizePunctuation = false,
            detectChapters = true,
            mergeHardWraps = false,
            tocRules = if (useBuiltinRules) TocRuleStore.BUILTIN_RULES else null,
        )
        val sink = BookBuilder()
        TextPreprocessor(options).processBytes(source.toByteArray(Charsets.UTF_8), sink)
        return sink.build()
    }

    private fun body(count: Int, prefix: String): String = buildString {
        repeat(count) { append("${prefix}${it + 1}。\n") }
    }

    @Test
    fun chapterNumberSpacesStayOnOneLine() {
        val headings = listOf("第 6949 章 风起", "第\u00A06950\u3000章 雨落", "第６９５１章\u3000归途")
        val source = buildString {
            headings.forEachIndexed { index, heading ->
                append(heading).append('\n')
                repeat(5) { line -> append("第${index + 1}段正文${line + 1}。\n") }
            }
        }
        for (useRules in listOf(false, true)) {
            val book = preprocess(source, useRules)
            assertEquals("headings for useRules=$useRules: ${book.chapterTitles}", 3, book.chapterTitles.size)
            assertTrue("all headings detected for useRules=$useRules", book.chapterHasHeading.all { it })
            assertTrue(book.chapterTitles[0].contains("6949"))
            assertTrue(book.chapterTitles[1].contains("6950"))
            // The existing text cleaner normalizes full-width alnum in emitted text; matching
            // still has to hit the original full-width heading line and map its title range back.
            assertTrue(
                "full-width heading maps back for useRules=$useRules: ${book.chapterTitles[2]}",
                book.chapterTitles[2].contains("6951"),
            )
            assertTrue(book.text.contains("第1段正文1。"))
            assertTrue(book.text.contains("第2段正文3。"))
            assertTrue(book.text.contains("第3段正文5。"))
            // The v2 preprocessor emits title lines as paragraphs too; keep that baseline but
            // assert no later heading was swallowed into an earlier chapter title.
            assertFalse(book.chapterTitles[0].contains("6950"))
            assertFalse(book.chapterTitles[0].contains("雨落"))
            assertFalse(book.chapterTitles[1].contains("6951"))
        }

        // Title length and candidate range are measured after trimming indentation.
        val indented = "          第一章 起风\n" + body(4, "正文")
        for (useRules in listOf(false, true)) {
            val options = TextPreprocessor.Options(
                normalizePunctuation = false,
                detectChapters = true,
                mergeHardWraps = false,
                maxTitleLength = 10,
                tocRules = if (useRules) TocRuleStore.BUILTIN_RULES else null,
            )
            val sink = BookBuilder()
            TextPreprocessor(options).processBytes(indented.toByteArray(Charsets.UTF_8), sink)
            val book = sink.build()
            assertEquals("indented title for useRules=$useRules: ${book.chapterTitles}", 1, book.chapterTitles.size)
            assertTrue("indented title must be a real heading for useRules=$useRules", book.chapterHasHeading[0])
            assertTrue(book.chapterTitles[0].contains("第一章 起风"))
        }

        // Special headings, volume reset and in-text references keep their existing semantics.
        for (useRules in listOf(false, true)) {
            val special = preprocess("序 言\n" + body(5, "序正文") + "尾 声\n" + body(5, "尾正文") + "番 外\n" + body(5, "外正文"), useRules)
            assertEquals("special headings for useRules=$useRules: ${special.chapterTitles}", 3, special.chapterTitles.size)
            assertTrue(special.chapterHasHeading.all { it })
            assertTrue(special.chapterTitles[0].contains("序"))
            assertTrue(special.chapterTitles[1].contains("尾"))
            assertTrue(special.chapterTitles[2].contains("番"))
        }
        assertFalse(ChapterTitles.matches("他说第 1 章很难懂。".toCharArray(), 0, "他说第 1 章很难懂。".length))
        assertTrue(ChapterTitles.matches("序 言".toCharArray(), 0, 3))
        assertTrue(ChapterTitles.matches("尾 声".toCharArray(), 0, 3))
        assertTrue(ChapterTitles.matches("番 外".toCharArray(), 0, 3))
        assertTrue(ChapterTitles.matches("第 6 9 4 9 章".toCharArray(), 0, "第 6 9 4 9 章".length))

        for (useRules in listOf(false, true)) {
            val volume = preprocess(
                "第一卷 风起\n第 1 章 初入\n" + body(6, "卷一正文") +
                    "第二卷 云涌\n第 1 章 再入\n" + body(6, "卷二正文"),
                useRules,
            )
            assertEquals("volume headings for useRules=$useRules: ${volume.chapterTitles}", 4, volume.chapterTitles.size)
            assertTrue(volume.chapterTitles[0].contains("第一卷"))
            assertTrue(volume.chapterTitles[1].contains("第 1 章"))
            assertTrue(volume.chapterTitles[2].contains("第二卷"))
            assertTrue(volume.chapterTitles[3].contains("第 1 章"))
            assertTrue(volume.chapterHasHeading.all { it })
        }

        // Adjacent chapter headings stay on their own lines; nothing is swallowed into one title.
        for (useRules in listOf(false, true)) {
            val adjacent = preprocess("第 1 章 上\n第 2 章 下\n" + body(5, "邻正文"), useRules)
            assertEquals("adjacent headings for useRules=$useRules: ${adjacent.chapterTitles}", 2, adjacent.chapterTitles.size)
            assertTrue(adjacent.chapterTitles[0].contains("第 1 章 上"))
            assertTrue(adjacent.chapterTitles[1].contains("第 2 章 下"))
            assertFalse(adjacent.chapterTitles[0].contains("第 2 章"))
            assertFalse(adjacent.chapterTitles[1].contains("第 1 章"))
        }
    }
}
