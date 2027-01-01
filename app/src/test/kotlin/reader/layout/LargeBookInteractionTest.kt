package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 大文件阅读交互回归：搜索范围/进度、标题批量快照、默认超长章节安全切片。
 */
class LargeBookInteractionTest {

    private fun buildBook(chapters: List<Pair<String, String>>): ChapterFile {
        val tmp = File.createTempFile("large-book-", ".slb")
        tmp.deleteOnExit()
        val (cf, writer) = ChapterFile.startBuilding(tmp, SourceFingerprint.NONE, rulesVersion = 4)
        for ((title, body) in chapters) {
            writer.onChapter(title, hasHeading = true)
            writer.onRawChapter("$title\n$body".toCharArray())
        }
        writer.complete()
        return cf
    }

    @Test
    fun searchHonorsChapterRangeAndReportsScanProgress() {
        val cf = buildBook(
            listOf(
                "第一章" to "杨开走入山谷，杨开回头望去。",
                "第二章" to "山谷中还有杨开的故人。",
                "第三章" to "这一章没有目标人物。",
            ),
        )
        try {
            val all = BookSearchEngine.search(cf, "杨开", maxHits = 50)
            assertEquals(listOf(0, 0, 1), all.map { it.chapterIndex })

            val onlySecond = BookSearchEngine.search(cf, "杨开", chapterRange = 1..1)
            assertEquals(1, onlySecond.size)
            assertEquals(1, onlySecond.single().chapterIndex)

            val progress = ArrayList<Pair<Int, Int>>()
            val none = BookSearchEngine.search(
                cf,
                "绝无此词",
                maxHits = 10,
                onProgress = { scanned, total -> progress += scanned to total },
            )
            assertTrue(none.isEmpty())
            assertTrue(progress.isNotEmpty())
            assertEquals(3 to 3, progress.last())
        } finally {
            cf.close()
            cf.file.delete()
        }
    }

    @Test
    fun unheadedHugeTextIsSafelySlicedByDefault() {
        val paragraph = "这是一个没有目录的长篇段落，用于验证默认兜底切片不会把几十万字塞进单章。"
        // 单个无换行的超长段落，模拟目录正则完全没命中的极端 TXT。
        val text = paragraph.repeat(1600)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val options = TextPreprocessor.Options(detectChapters = true, mergeHardWraps = false)
        val pre = TextPreprocessor(options)
        val profile = pre.analyzeBytes(bytes, bytes.size, truncated = false)

        val tmp = File.createTempFile("fallback-split-", ".slb")
        try {
            val (cf, writer) = ChapterFile.startBuilding(tmp, SourceFingerprint.NONE, rulesVersion = 4)
            pre.process(ByteArrayInputStream(bytes), profile, writer)
            writer.complete()
            assertTrue("Expected multiple fallback sections, got ${cf.chapterCount}", cf.chapterCount >= 3)
            val maxAllowed = options.maxChapterChars
            for (i in 0 until cf.chapterCount) {
                assertTrue(
                    "Chapter $i has ${cf.chapterChars(i)} chars, limit=$maxAllowed",
                    cf.chapterChars(i) <= maxAllowed,
                )
            }
            cf.close()
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun titlesSnapshotReturnsAllTitlesForBulkMissingTitleDetection() {
        val chapters = (1..120).map { "第 $it 章 标题" to "正文$it" }
        val cf = buildBook(chapters)
        try {
            val snapshot = cf.titlesSnapshot()
            assertEquals(120, snapshot.size)
            assertEquals(chapters.map { it.first }, snapshot.toList())
        } finally {
            cf.close()
            cf.file.delete()
        }
    }
}
