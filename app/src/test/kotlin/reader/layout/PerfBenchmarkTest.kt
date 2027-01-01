package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.Locale

/**
 * 性能基准与回归对比测试。
 * 运行方式：
 *   $env:SHULI_BENCH = 'true'
 *   .\gradlew.bat :app:testDebugUnitTest --tests "reader.layout.PerfBenchmarkTest" --rerun --info
 */
class PerfBenchmarkTest {

    private val threadMx = runCatching {
        ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
    }.getOrNull()

    private fun allocatedBytes(): Long = runCatching {
        threadMx?.getThreadAllocatedBytes(Thread.currentThread().id) ?: -1L
    }.getOrDefault(-1L)

    private inline fun <T> measure(label: String, block: () -> T): T {
        val allocBefore = allocatedBytes()
        val t0 = System.nanoTime()
        val result = block()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val allocMb = if (allocBefore >= 0) (allocatedBytes() - allocBefore) / (1024.0 * 1024.0) else -1.0
        val allocStr = if (allocMb >= 0) String.format(Locale.ROOT, "%.2f MB", allocMb) else "n/a"
        println(String.format(Locale.ROOT, "[BENCH] %-42s %9.2f ms | alloc %s", label, elapsedMs, allocStr))
        return result
    }

    private fun novelFile(): File {
        val override = System.getenv("SHULI_BENCH_FILE")?.takeIf { it.isNotBlank() }
        val root = if (File("settings.gradle.kts").isFile) File(".") else File("..")
        val source = override?.let { File(it) } ?: File(root, "benchmark-fixtures/校花的贴身高手_鱼人二代.txt")
        require(source.isFile) { "未找到 ${source.absolutePath}，可用 SHULI_BENCH_FILE 指定实书 TXT" }
        return source
    }

    private fun sampleRules(): List<TocRule> = listOf(
        TocRule(1, true, "vol", "^第[0-9一二三四五六七八九十百千万]+卷.*$", "", 1),
        TocRule(2, true, "num", "^[0-9]{1,5}[、.．\\s]+.*$", "", 2),
        TocRule(3, true, "sec", "^第[0-9一二三四五六七八九十百千万]+节.*$", "", 3),
        TocRule(4, true, "hua", "^第[0-9一二三四五六七八九十百千万]+回.*$", "", 4),
        TocRule(5, true, "act", "^第[0-9一二三四五六七八九十百千万]+幕.*$", "", 5),
        TocRule(6, true, "eng", "^Chapter\\s+[0-9]+.*$", "", 6),
        TocRule(7, true, "star", "^\\*{3,}.*$", "", 7),
        TocRule(8, true, "eq", "^={3,}.*$", "", 8),
        TocRule(9, true, "dash", "^-{3,}.*$", "", 9),
        TocRule(10, true, "chap", "^\\s*第[0-9一二三四五六七八九十百千万零两〇]+章.*$", "", 10),
    )

    private fun realisticMetrics(em: Float = 20f): GlyphMetrics = object : GlyphMetrics {
        private val ascii = FloatArray(128) { i ->
            when {
                i == ' '.code -> em * 0.30f
                i in '0'.code..'9'.code -> em * 0.55f
                i in 'a'.code..'z'.code -> em * 0.52f
                i in 'A'.code..'Z'.code -> em * 0.65f
                else -> em * 0.42f
            }
        }
        private val punctCache = HashMap<Int, Float>()
        override val cjkAdvance: Float = em
        override fun advance(cp: Int): Float = when {
            cp < 128 -> ascii[cp]
            CjkRules.isIdeographLike(cp) -> em
            else -> punctCache.getOrPut(cp) { em }
        }
        override fun leftTrim(cp: Int): Float = when (CjkRules.punctClass(cp)) {
            PunctClass.OPEN -> em * 0.5f
            else -> 0f
        }
        override fun rightTrim(cp: Int): Float = when (CjkRules.punctClass(cp)) {
            PunctClass.CLOSE, PunctClass.STOP -> em * 0.5f
            else -> 0f
        }
    }

    @Test
    fun benchmarkRealNovelPipeline() {
        val enabled = System.getProperty("shuli.bench") == "true" || System.getenv("SHULI_BENCH") == "true"
        if (!enabled) return
        val src = novelFile()
        println("[BENCH] source=${src.name} size=${src.length()} bytes")
        val dir = Files.createTempDirectory("shuli-bench").toFile()
        try {
            val rules = sampleRules()
            val preWithRules = TextPreprocessor(TextPreprocessor.Options(tocRules = rules))
            val pre = TextPreprocessor()

            // 1. analyzeBytes with 10 rules (forces late match on rule 10)
            val head = ByteArray(TextPreprocessor.SAMPLE_LIMIT)
            val got = src.inputStream().use { it.read(head) }
            val profile = measure("1. analyzeBytes (1MB, 10 TOC rules)") {
                preWithRules.analyzeBytes(head, got, truncated = got == head.size)
            }
            println("[BENCH]    charset=${profile.charset.name()} wrapWidth=${profile.wrapWidth} tocRule=${profile.tocRule?.name}")

            // 2. Cold build to .slb
            val slb = File(dir, "benchmark.slb")
            val fp = SourceFingerprint.of(src)
            val built = measure("2. cold build (processFile + Writer)") {
                val (cf, writer) = ChapterFile.startBuilding(slb, fp, rulesVersion = 1)
                pre.processFile(src, writer)
                writer.complete()
                cf
            }
            val chCount = built.chapterCount
            val totalChars = built.totalChars
            println("[BENCH]    chapters=$chCount totalChars=$totalChars slbBytes=${slb.length()}")
            built.close()

            // 3. Warm open
            val warm = measure("3. warm open (ChapterFile.openComplete)") {
                ChapterFile.openComplete(slb, rulesVersion = 1, expectedFp = fp)!!
            }
            assertEquals(chCount, warm.chapterCount)
            val titles = warm.titlesSnapshot()
            val indices = titles.indices
            val headings = indices.count { warm.hasHeading(it) }
            val continuation = Regex(".*（续[0-9]+）$")
            val continuations = indices.filter { !warm.hasHeading(it) && continuation.matches(titles[it]) }
            val headingOnly = indices.count { warm.hasHeading(it) && warm.chapterChars(it) == titles[it].length &&
                String(warm.readChapter(it)) == titles[it] }
            val longest = indices.maxBy { warm.chapterChars(it) }
            println("[BENCH]    headings=$headings nonHeading=${chCount - headings} headingOnly=$headingOnly")
            println("[BENCH]    continuations=${continuations.size} first=${continuations.take(3).map { titles[it] }}")
            println("[BENCH]    maxChapterChars=${warm.chapterChars(longest)} index=$longest title=${titles[longest]}")
            for (i in listOf(0, 1, chCount / 2, chCount - 1).distinct().filter { it in 0 until chCount }) {
                println("[BENCH]    index=$i offset=${warm.chapterCharOffset(i)} chars=${warm.chapterChars(i)} title=${warm.title(i)}")
            }

            // 4. Full-book readChapter + fastCountPages (font resize path)
            val metrics = realisticMetrics(20f)
            val bodyCfg = LayoutConfig(
                fontSize = 20f,
                lineWidth = 340f,
                firstLineIndentEm = 2f,
                autoSpaceEm = 0.25f,
                align = TextAlign.JUSTIFY,
                compactPunct = true,
                elasticSqueeze = true,
                hangPunct = true,
                allowShortAsciiBreak = true,
            )
            val titleCfg = bodyCfg.copy(fontSize = 24f, firstLineIndentEm = 0f, align = TextAlign.START)
            val layouters = Layouters(
                body = ParagraphLayouter(bodyCfg, metrics),
                title = ParagraphLayouter(titleCfg, metrics),
            )
            val pageMetrics = PageMetrics(
                pageHeight = 680f,
                lineHeight = 34f,
                paragraphSpacing = 12f,
                titleLineHeight = 42f,
                titleSpacingAfter = 18f,
                widowOrphanControl = true,
            )

            // Warmup JIT lightly
            for (i in 0 until minOf(50, chCount)) {
                fastCountPages(warm.readChapter(i), pageMetrics, layouters, warm.hasHeading(i))
            }

            val totalPagesRead = measure("4a. readChapter all ($chCount ch)") {
                var sum = 0L
                for (i in 0 until chCount) sum += warm.readChapter(i).size
                sum
            }
            assertEquals(totalChars, totalPagesRead)

            val totalPages = measure("4b. readChapter + fastCountPages (all)") {
                var pages = 0L
                for (i in 0 until chCount) {
                    pages += fastCountPages(warm.readChapter(i), pageMetrics, layouters, warm.hasHeading(i))
                }
                pages
            }
            println("[BENCH]    totalPages=$totalPages")

            // Sampled layout throughput
            val sampleChapters = (0 until minOf(300, chCount)).map { warm.readChapter(it) }
            val lineCount = measure("5. ParagraphLayouter.layout (300 ch)") {
                var lines = 0L
                for (text in sampleChapters) {
                    var s = 0
                    val n = text.size
                    while (s < n) {
                        var e = s
                        while (e < n && text[e] != '\n') e++
                        if (e > s) lines += layouters.body.layout(String(text, s, e - s), s).size
                        s = e + 1
                    }
                }
                lines
            }
            println("[BENCH]    laidOutLines=$lineCount")

            // Parity check on 40 chapters (including fastCountPages slice length overload)
            for (i in 0 until minOf(40, chCount)) {
                val idx = (i * 137) % chCount
                val chars = warm.readChapter(idx)
                val padded = chars.copyOf(chars.size + 64)
                val fast = fastCountPages(padded, pageMetrics, layouters, warm.hasHeading(idx), chars.size)
                val full = ChapterLayout(idx, chars, pageMetrics, layouters, warm.hasHeading(idx)).pageCount
                assertEquals("parity mismatch at ch=$idx", full, fast)
            }

            // 6. TextCleaner normalizePunct throughput on ~10M chars
            val cleanBuf = buildString(10_000_000) {
                var i = 0
                while (length < 10_000_000 && i < chCount) {
                    append(warm.readChapter(i++))
                }
            }.toCharArray()
            measure("6. TextCleaner.normalizePunct (${cleanBuf.size / 1_000_000}M ch)") {
                TextCleaner.normalizePunct(cleanBuf, cleanBuf.size)
            }

            // 7. Single-char edit in middle chapter (rewriteChapters)
            val mid = chCount / 2
            val origMid = warm.readChapter(mid)
            val controlIndex = if (mid > 0) mid - 1 else null
            val control = controlIndex?.let { warm.readChapter(it) }
            val editedMid = origMid.copyOf().also { it[it.size - 1] = if (it.last() == '。') '！' else '。' }
            val updated = measure("7. rewriteChapters (1-ch edit, $chCount ch)") {
                warm.rewriteChapters(mapOf(mid to editedMid))
            }
            assertNotNull(updated)
            assertEquals(String(editedMid), String(updated.readChapter(mid)))
            if (controlIndex != null && control != null) {
                assertTrue("编辑不应改变相邻章", control.contentEquals(updated.readChapter(controlIndex)))
            }
            assertEquals(chCount, updated.chapterCount)
            assertEquals(totalChars, updated.totalChars)
            assertTrue(slb.isFile)

            // 8. Single-chapter page-count cache refresh (incremental prefix update)
            val pageCounts = BookPageCounts(paginationHash = 1, counts = IntArray(chCount) { 10 })
            val updateRuns = 10_000
            val updateStart = System.nanoTime()
            for (k in 0 until updateRuns) {
                pageCounts.updateChapter(mid, 11 + (k % 3))
            }
            val updateAvgUs = (System.nanoTime() - updateStart) / 1000.0 / updateRuns
            println(
                String.format(
                    Locale.ROOT,
                    "[BENCH] %-42s %9.3f us/次（%d 章前缀和增量刷新）",
                    "8. updateChapter (single edit)",
                    updateAvgUs,
                    chCount,
                ),
            )
            val oneChapterRuns = 50
            val oneChapterStart = System.nanoTime()
            var oneChapterPages = 0
            for (k in 0 until oneChapterRuns) {
                oneChapterPages = fastCountPages(
                    updated.readChapter(mid),
                    pageMetrics,
                    layouters,
                    updated.hasHeading(mid),
                )
            }
            val oneChapterAvgMs = (System.nanoTime() - oneChapterStart) / 1_000_000.0 / oneChapterRuns
            println(
                String.format(
                    Locale.ROOT,
                    "[BENCH] %-42s %9.3f ms/章（页数=%d）",
                    "8b. readChapter + fastCountPages (1 ch)",
                    oneChapterAvgMs,
                    oneChapterPages,
                ),
            )

            // 9. Bulk title snapshot vs per-title lock loop (chapter list missing-title scan)
            val snapshot = measure("9a. titlesSnapshot (all)") { updated.titlesSnapshot(chCount) }
            val perTitle = measure("9b. per-title title() lock loop") {
                var acc = 0
                for (i in 0 until chCount) acc += updated.title(i).length
                acc
            }
            assertEquals(snapshot.sumOf { it.length }, perTitle)

            // 10. Full-book rare search: Horspool scan + progress callback
            val progressMarks = ArrayList<Pair<Int, Int>>()
            val hits = measure("10. search full book (Horspool + progress)") {
                BookSearchEngine.search(
                    updated,
                    "绝无此词_ZZZ",
                    maxHits = 1,
                    onProgress = { scanned, total ->
                        if (progressMarks.isEmpty() || progressMarks.last().first != scanned) {
                            progressMarks += scanned to total
                        }
                    },
                )
            }
            assertTrue(hits.isEmpty())
            assertEquals(chCount to chCount, progressMarks.last())

            // 11. Current-chapter scoped search
            val scoped = measure("11. search current chapter only") {
                BookSearchEngine.search(updated, "林逸", maxHits = 150, chapterRange = mid..mid)
            }
            val midText = String(editedMid)
            val expectedOffsets = Regex("林逸").findAll(midText).take(150).map { it.range.first }.toList()
            assertEquals(expectedOffsets, scoped.map { it.charOffset })
            assertTrue(scoped.all { it.chapterIndex == mid })
            println("[BENCH]    林逸 scopedHits=${scoped.size} firstOffset=${scoped.firstOrNull()?.charOffset}")

            updated.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
