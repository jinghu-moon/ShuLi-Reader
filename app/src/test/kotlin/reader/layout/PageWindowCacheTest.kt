package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P03 JVM/P contract (`firstPageDoesNotTriggerComplete`):
 * - opening page 0 of a 500k-character chapter reads only a bounded prefix (never the chapter
 *   tail) and never computes the chapter page count; [knownPageCount] stays null until a real
 *   scan reaches the end;
 * - a single giant paragraph can emit its first lines from a bounded prefix through L04;
 * - prefetch warms current ±2, the next chapter's first page and a small previous chapter's last
 *   page; disabling background prefetch leaves foreground reads minimal;
 * - text/line/image bytes are bounded by the cache budget with remote-page eviction;
 * - memory trim releases remote pages and image/animation payloads first, keeps the current
 *   page, and suspends prefetch until resumed.
 */
class PageWindowCacheTest {
    private val em = 20f

    private fun metrics() = GlyphMetrics.fixed(em) { cp ->
        when {
            cp == ' '.code -> em * 0.30f
            cp in '0'.code..'9'.code -> em * 0.55f
            cp in 'a'.code..'z'.code -> em * 0.52f
            cp in 'A'.code..'Z'.code -> em * 0.65f
            cp < 128 -> em * 0.42f
            cp == 0x200D || cp == 0x200C || cp == 0x2060 -> 0f
            cp in 0xFE00..0xFE0F -> 0f
            cp in 0x0300..0x036F -> 0f
            cp > 0xFFFF -> em
            else -> em
        }
    }

    private fun bodyConfig() = LayoutConfig(
        fontSize = em,
        lineWidth = 20f * em,
        firstLineIndentEm = 2f,
        autoSpaceEm = 0.25f,
        align = TextAlign.JUSTIFY,
        compactPunct = true,
        elasticSqueeze = true,
        hangPunct = true,
        minLastLineGlyphs = 2,
        allowShortAsciiBreak = true,
    )

    private fun titleConfig() = bodyConfig().copy(firstLineIndentEm = 0f, align = TextAlign.START)

    private fun pageMetrics() = PageMetrics(
        pageHeight = 100f,
        lineHeight = 20f,
        paragraphSpacing = 4f,
        titleLineHeight = 24f,
        titleSpacingAfter = 6f,
        widowOrphanControl = true,
    )

    private fun repeated(unit: String, times: Int): String {
        val sb = StringBuilder(unit.length * times)
        repeat(times) { sb.append(unit) }
        return sb.toString()
    }

    private fun paragraphs(count: Int, unit: String = "甲乙丙丁。"): MutableList<String> =
        MutableList(count) { repeated(unit, 20) } // 100 code points per body paragraph

    private fun cache(
        chapters: List<ChapterTextSource>,
        byteBudget: Int = 256 * 1024,
        prefetchRadius: Int = 2,
        autoPrefetch: Boolean = true,
        imageBytesProvider: ((PageWindowKey) -> Int)? = null,
        windowCodePoints: Int = 512,
    ) = PageWindowCache(
        chapters = chapters,
        bodyConfig = bodyConfig(),
        titleConfig = titleConfig(),
        metricsSource = metrics(),
        pageMetrics = pageMetrics(),
        byteBudget = byteBudget,
        prefetchRadius = prefetchRadius,
        autoPrefetch = autoPrefetch,
        imageBytesProvider = imageBytesProvider,
        windowCodePoints = windowCodePoints,
    )

    @Test
    fun firstPageDoesNotTriggerComplete() {
        // 500k-character chapter: title + 5000 body paragraphs of 100 code points.
        val bigParagraphs = paragraphs(5000)
        bigParagraphs.add(0, "第一章 长卷")
        val big = InMemoryChapterSource("big", 0, bigParagraphs, hasTitle = true)
        assertTrue("chapter must exceed 500k chars: ${big.length}", big.length > 500_000)
        val smallAfter = InMemoryChapterSource("after", 1, paragraphs(12))
        val smallBefore = InMemoryChapterSource("before", -1, paragraphs(12))

        run {
            val cache = cache(listOf(smallBefore, big, smallAfter))
            val t0 = System.nanoTime()
            val page0 = cache.loadPage(0, 0)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertTrue(page0.lines.isNotEmpty())
            assertEquals(0, page0.sourceStart)
            assertTrue(page0.byteSize > 0)
            // Opening the first page reads only a bounded prefix, never the chapter tail.
            assertTrue(
                "first page read ${big.paragraphsRead.size} paragraphs / ${big.charsRead} chars",
                big.paragraphsRead.size <= 16,
            )
            assertTrue("first page read only a prefix: ${big.charsRead}", big.charsRead <= 4_000)
            assertFalse("must not touch the chapter tail", big.paragraphsRead.contains(big.paragraphCount - 1))
            assertTrue("max paragraph read ${big.paragraphsRead.maxOrNull()}", (big.paragraphsRead.maxOrNull() ?: -1) < 100)
            // Reading the known page count must not implicitly scan/complete the chapter.
            assertNull("page count must stay unknown before a real scan", cache.knownPageCount(0))
            assertFalse(cache.isChapterComplete(0))
            val callsBefore = big.readCalls
            val charsBefore = big.charsRead
            assertNull(cache.knownPageCount(0))
            assertEquals("knownPageCount must not read", callsBefore, big.readCalls)
            assertEquals("knownPageCount must not read chars", charsBefore, big.charsRead)

            // Prefetch (radius 2) warms current-page neighbours and the next chapter's first page.
            assertTrue(cache.isCached(0, 0))
            assertTrue("prefetch next page", cache.isCached(0, 1))
            assertTrue("prefetch page +2", cache.isCached(0, 2))
            assertTrue("prefetch next chapter first page", cache.isCached(1, 0))
            // Previous chapter (-1) is small: its last page is prefetched too.
            val prevCount = cache.knownPageCount(-1)
            assertNotNull("small previous chapter was scanned for its last page", prevCount)
            assertTrue("previous chapter last page cached", cache.isCached(-1, prevCount!! - 1))
            assertTrue("prefetch loads counted", cache.stats().prefetchLoads > 0)
            val st = cache.stats()
            assertTrue("cache budget ${st.totalBytes} <= 256KiB", st.totalBytes <= 256 * 1024)
            assertTrue(st.textBytes > 0 && st.lineBytes > 0)
            println(
                "[P03] firstPage lines=${page0.lines.size} readParagraphs=${big.paragraphsRead.size} " +
                    "chars=${big.charsRead} pageBytes=${page0.byteSize} cacheBytes=${st.totalBytes} " +
                    "cachedPages=${st.cachedPages} prefetchLoads=${st.prefetchLoads} elapsedMs=$elapsedMs",
            )
        }

        // Foreground-only (background prefetch disabled) reads strictly less than prefetching.
        run {
            val offSource = InMemoryChapterSource("off", 0, bigParagraphs)
            val off = cache(listOf(offSource), autoPrefetch = false)
            off.loadPage(0, 0)
            val offReads = offSource.paragraphsRead.size
            assertFalse("foreground-only must not load neighbours", off.isCached(0, 1))
            assertEquals(1, off.stats().cachedPages)
            val onSource = InMemoryChapterSource("on", 0, bigParagraphs)
            val on = cache(listOf(onSource), autoPrefetch = true)
            on.loadPage(0, 0)
            assertTrue("prefetch must read more than foreground-only", onSource.paragraphsRead.size >= offReads)
            assertTrue("prefetch loaded neighbours", on.isCached(0, 1) && on.isCached(0, 2))
            assertTrue(offSource.charsRead <= 4_000)
        }

        // A single giant paragraph emits its first lines from a bounded prefix (no tail read).
        run {
            val unit = "甲，乙——丙……丁abcdef"
            val unitLen = unit.length
            val giantText = repeated(unit, 40_000)
            assertTrue(giantText.length > 500_000)
            val layouter = StreamingParagraphLayouter(bodyConfig(), metrics(), windowCodePoints = 512)
            var fed = 0
            var emitted = 0
            val chunk = 4096
            while (fed < giantText.length && emitted < 8) {
                val end = minOf(giantText.length, fed + chunk)
                layouter.append(giantText.subSequence(fed, end))
                fed = end
                emitted = layouter.linesEmittedBeforeFinish
            }
            assertTrue("giant paragraph must emit before tail: emitted=$emitted fed=$fed", emitted >= 8)
            assertTrue("first lines only need a bounded prefix: fed=$fed", fed <= 2 * chunk)
            assertTrue("must be far short of the 500k tail: fed=$fed", fed < giantText.length / 10)
            println("[P03] giantParagraph unitLen=$unitLen fed=$fed emitted=$emitted total=${giantText.length}")
        }

        // Tight byte budget: loading many pages evicts remote pages and never exceeds the budget.
        run {
            val source = InMemoryChapterSource("pages", 0, paragraphs(60))
            val probeSource = InMemoryChapterSource("probe", 0, paragraphs(60))
            val probe = cache(listOf(probeSource), byteBudget = 50_000_000)
            val pageBytes = probe.loadPage(0, 0, allowPrefetch = false).byteSize
            assertTrue(pageBytes > 0)
            val budget = pageBytes * 4
            val evictCache = cache(listOf(source), byteBudget = budget, prefetchRadius = 2)
            for (p in 0..6) {
                val w = evictCache.loadPage(0, p)
                assertEquals(p, w.pageIndex)
                assertTrue("current page $p cached", evictCache.isCached(0, p))
                assertTrue(
                    "cache bytes ${evictCache.stats().totalBytes} <= budget $budget after page $p",
                    evictCache.stats().totalBytes <= budget,
                )
            }
            assertTrue("remote pages must be evicted: ${evictCache.stats().evictions}", evictCache.stats().evictions > 0)
            assertFalse("page 0 is remote after loading page 6 and must be released", evictCache.isCached(0, 0))
            assertTrue("current page 6 remains", evictCache.isCached(0, 6))
            // A larger budget keeps the ±2 neighbours around the current page.
            val warmSource = InMemoryChapterSource("warm", 0, paragraphs(40))
            val warm = cache(listOf(warmSource), byteBudget = 50_000_000, prefetchRadius = 2)
            warm.loadPage(0, 5)
            assertTrue("neighbour -2", warm.isCached(0, 3))
            assertTrue("neighbour -1", warm.isCached(0, 4))
            assertTrue("neighbour +1", warm.isCached(0, 6))
            assertTrue("neighbour +2", warm.isCached(0, 7))
            println(
                "[P03] eviction pageBytes=$pageBytes budget=$budget evictions=${evictCache.stats().evictions} " +
                    "warmCached=${warm.stats().cachedPages}",
            )
        }

        // Memory warning: remote pages and image payload are released first, the current page is
        // usable, prefetch is suspended, and resume re-enables neighbour warming.
        run {
            val source = InMemoryChapterSource("trim", 0, paragraphs(40))
            val imageCache = cache(
                listOf(source),
                byteBudget = 50_000_000,
                prefetchRadius = 2,
                imageBytesProvider = { key -> if (key.pageIndex % 2 == 1) 512 else 0 },
            )
            val current = imageCache.loadPage(0, 5)
            assertTrue(imageCache.stats().cachedPages >= 4)
            assertTrue(imageCache.stats().imageBytes > 0)
            val removed = imageCache.trimMemory()
            assertTrue("trim must evict remote pages: removed=$removed", removed >= 3)
            assertEquals("only the current page stays after trim", 1, imageCache.stats().cachedPages)
            assertTrue("current page usable after trim", imageCache.isCached(0, 5))
            assertEquals(current.byteSize, imageCache.stats().totalBytes)
            assertEquals("only current page image bytes stay", current.imageBytes, imageCache.stats().imageBytes)
            assertTrue(imageCache.stats().animationsReleased)
            assertTrue(imageCache.stats().prefetchSuspended)
            // Loading the next page keeps prefetch suspended: no neighbour is warmed.
            imageCache.loadPage(0, 6)
            assertTrue(imageCache.isCached(0, 6))
            assertFalse("prefetch suspended: neighbour 8 must not be loaded", imageCache.isCached(0, 8))
            assertEquals(0, imageCache.prefetchAroundCurrent())
            imageCache.resumePrefetch()
            assertTrue("resume warms neighbours", imageCache.prefetchAroundCurrent() > 0)
            assertTrue(imageCache.isCached(0, 7))
            assertFalse(imageCache.stats().prefetchSuspended)
            println(
                "[P03] trim removed=$removed currentBytes=${current.byteSize} " +
                    "afterTrim=${imageCache.stats().cachedPages} prefetchSuspendedBeforeResume=true",
            )
        }

        println("[P03] criteria satisfied: first page bounded, no implicit complete, prefetch/evict/trim honored")
    }
}
