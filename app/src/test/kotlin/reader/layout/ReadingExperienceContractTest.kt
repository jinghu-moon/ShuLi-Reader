package reader.layout

import com.shuli.reader.data.TocRuleStore
import com.shuli.reader.data.locateGlobalOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

/** 跨版本断言放在调用侧。更换存储时只需替换这里的导入适配。 */
private fun withImportedBook(
    text: String,
    options: TextPreprocessor.Options = TextPreprocessor.Options(mergeHardWraps = false),
    checkBook: (ChapterFile) -> Unit,
) {
    val file = File.createTempFile("reading-contract-", ".slb")
    try {
        val (book, writer) = ChapterFile.startBuilding(file, SourceFingerprint.NONE, rulesVersion = 1)
        try {
            val processor = TextPreprocessor(options)
            val profile = processor.analyzeText(
                text.take(TextPreprocessor.SAMPLE_LIMIT),
                truncated = text.length > TextPreprocessor.SAMPLE_LIMIT,
            )
            processor.process(text.reader(), profile, writer)
            writer.complete()
        } catch (e: Throwable) {
            writer.failed(e)
            throw e
        } finally {
            book.close()
        }
        val reopened = checkNotNull(ChapterFile.openComplete(file, 1))
        try {
            checkBook(reopened)
        } finally {
            reopened.close()
        }
    } finally {
        file.delete()
    }
}

class ReadingExperienceContractTest {
    @Test
    fun repeatedNumberWithDistinctBodyIsNotDiscarded() {
        withImportedBook("第1章 旧城\n第一次抵达。\n第1章 旧城\n再次抵达。") { book ->
            assertEquals(2, book.chapterCount)
            assertEquals(listOf(0, 1), BookSearchEngine.search(book, "抵达").map { it.chapterIndex })
        }
    }

    @Test
    fun decodingAndHeadingsPreservePrefaceAndDialogues() {
        val text = "前面的几句话。\r\n第一章 初见\r\n“好久不见！”\r\n第二章 归途\r\n再会。"
        for (encoding in listOf(Charsets.UTF_8, Charset.forName("GB18030"), Charsets.UTF_16)) {
            val sink = BookBuilder()
            TextPreprocessor(TextPreprocessor.Options(mergeHardWraps = false))
                .processBytes(text.toByteArray(encoding), sink)
            val book = sink.build()
            assertEquals(encoding.name(), text.replace("\r\n", "\n"), book.text)
            assertEquals(listOf("前言", "第一章 初见", "第二章 归途"), book.chapterTitles)
            assertEquals(listOf(false, true, true), book.chapterHasHeading.toList())
        }
    }

    @Test
    fun searchAtUtf16BoundaryCanBeLocatedAfterReopen() {
        val keyword = "𠀀归来"
        val prefix = "第一章\n"
        val first = prefix + "山".repeat(16_383 - prefix.length) + keyword + "。"
        withImportedBook("$first\n第二章\n又见$keyword。") { book ->
            val hits = BookSearchEngine.search(book, keyword)
            assertEquals(listOf(0, 1), hits.map { it.chapterIndex })
            assertEquals(listOf(16_383, 6), hits.map { it.charOffset })
            for (hit in hits) {
                val offset = book.chapterCharOffset(hit.chapterIndex) + hit.charOffset
                assertEquals(hit.chapterIndex to hit.charOffset, locateGlobalOffset(book, offset))
                assertEquals(keyword, hit.snippet.substring(hit.highlightStart, hit.highlightStart + hit.matchLength))
            }
            assertEquals(listOf(hits.last()), BookSearchEngine.search(book, keyword, chapterRange = 1..1))
        }
    }

    @Test
    fun deterministicPageStartsAndParagraphSeparatorOwnership() {
        val chars = ("第一章\n" + "山".repeat(18) + "\n" + "水".repeat(12)).toCharArray()
        val metrics = PageMetrics(pageHeight = 20f, lineHeight = 10f, widowOrphanControl = false)
        val layouters = Layouters(ParagraphLayouter(
            LayoutConfig(fontSize = 10f, lineWidth = 60f, firstLineIndentEm = 0f),
            GlyphMetrics.fixed(10f) { 10f },
        ))
        val layout = ChapterLayout(0, chars, metrics, layouters, hasTitle = true)
        val starts = listOf(0, 10, 23)
        assertEquals(starts, (0 until layout.pageCount).map { layout.page(it)!!.startOffset })
        assertEquals(starts.size, fastCountPages(chars, metrics, layouters, true))
        // 第 22 位是换行，页归属由下一页起点决定，不能由末尾可见字形推算。
        for (offset in chars.indices) {
            assertEquals("offset=$offset", starts.indexOfLast { it <= offset }, layout.pageOf(offset))
        }
    }

    @Test
    fun correctionKeepsTheSameSearchTargetAndNeighbor() {
        val original = "第一章\n山路通往旧城。"
        val edited = original.replace("山路", "漫长的山路")
        val neighbor = "第二章\n清晨出发。"
        withImportedBook("$original\n$neighbor") { before ->
            val oldOffset = BookSearchEngine.search(before, "旧城").single().charOffset
            val change = checkNotNull(EditDiff.compute(original, edited))
            val after = before.rewriteChapters(mapOf(0 to edited.toCharArray()))
            try {
                val newOffset = BookSearchEngine.search(after, "旧城").single().charOffset
                assertEquals(edited.indexOf("旧城"), newOffset)
                assertEquals(EditDiff.healOffset(oldOffset, change), newOffset)
                assertEquals(neighbor, String(after.readChapter(1)))
                assertEquals("漫长的", EditDiff.extractSnippet(original, edited, change).newSnippet)
            } finally {
                after.close()
            }
        }
    }
}

/** 旧引擎用 SHULI_VERIFY_READER_V3=true 显式复现。切换格式后自动进入默认验收。 */
class ReaderUpgradeAcceptanceTest {
    @Before
    fun requireTargetEngine() {
        assumeTrue("开发期 v3 验收", ChapterFile.FORMAT_VERSION >= 3 || System.getenv("SHULI_VERIFY_READER_V3") == "true")
    }

    private fun verifySingleChapter(length: Int) {
        val heading = "第一章 长夜"
        val text = heading + "\n" + "山".repeat(length - 2) + "归途"
        withImportedBook(text) { book ->
            assertEquals("body=$length", 1, book.chapterCount)
            assertTrue(book.hasHeading(0))
            assertEquals(heading, book.title(0))
            assertEquals(text.length, book.chapterChars(0))
            val hit = BookSearchEngine.search(book, "归途").single()
            assertEquals(0, hit.chapterIndex)
            assertEquals(text.length - 2, hit.charOffset)
        }
    }

    @Test fun oneHeading30k() = verifySingleChapter(30_000)
    @Test fun oneHeading500k() = verifySingleChapter(500_000)
    @Test fun oneHeading2m() = verifySingleChapter(2_000_000)

    @Test
    fun numberAndChapterUnitCanBeSeparatedByWhitespace() {
        val input = "第6949章 晨\n晨光。\n第6950 章 午\n正午。\n第6951　章 暮\n日暮。"
        withImportedBook(input) { book ->
            assertEquals(3, book.chapterCount)
            assertEquals(1, BookSearchEngine.search(book, "正午").single().chapterIndex)
            assertEquals(2, BookSearchEngine.search(book, "日暮").single().chapterIndex)
        }
    }

    @Test
    fun consecutiveHeadingsWithEquivalentSubtitlesDoNotCreateAnEmptyChapter() {
        val input = "第0001章 归途\n第0001章．归途\n山路漫长。\n第0002章 旧城\n到了。"
        withImportedBook(input) { book ->
            assertEquals(2, book.chapterCount)
            assertEquals(0, BookSearchEngine.search(book, "山路").single().chapterIndex)
            assertEquals(1, BookSearchEngine.search(book, "到了").single().chapterIndex)
        }
    }

    @Test
    fun importRetainsTheJoinerInsideAnEmoji() {
        val keyword = "👩\u200D🚀"
        val input = "第一章\n出发" + keyword + "。"
        withImportedBook(input) { book ->
            val matches = BookSearchEngine.search(book, keyword)
            assertEquals(1, matches.size)
            assertEquals(input.indexOf(keyword), matches.single().charOffset)
            assertEquals(keyword.length, matches.single().matchLength)
        }
    }

    @Test
    fun explicitSectioningWorksWithinAnUnpunctuatedParagraph() {
        val byLength = TocRule(1, true, "按字数", "")
        val options = TextPreprocessor.Options(tocRules = listOf(byLength), tocRuleId = byLength.id,
            mergeHardWraps = false, fallbackChapterChars = 10_000)
        withImportedBook("山".repeat(35_000), options) { book ->
            assertEquals(listOf("第1节", "第2节", "第3节", "第4节"), book.titlesSnapshot().toList())
            assertTrue((0 until book.chapterCount).none { book.hasHeading(it) })
            assertEquals(35_000L, book.totalChars)
        }
    }

    @Test
    fun patternMatchingOnlyHeadingPrefixPreviewsTheSameTitlesAsApplied() {
        val input = "第一章 风起\n行路。\n第二章 夜归\n到家。"
        val rule = TocRule(1, true, "仅匹配章号", "^第[一二]章")
        withImportedBook(input) { source ->
            val preview = TocRuleStore.previewOnChapterFile(source, rule.rule)
            assertEquals(2, preview.matchCount)
            val options = TextPreprocessor.Options(tocRules = listOf(rule), tocRuleId = rule.id, mergeHardWraps = false)
            withImportedBook(input, options) { applied ->
                assertEquals(preview.sampleTitles, applied.titlesSnapshot().toList())
            }
        }
    }
}
