package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * F05 JVM + P contract: common two-space indentation is recomputed by rule; only derived
 * exceptions and sparse replay points are cached, bounded by 65,536 entries or 2 MiB. Deleting
 * the cache must not change display, mapping or manual corrections; over-limit entries are
 * replayed on demand. FormatSpec overrides global per book and includes simplified/word-list/
 * rules versions in the key; day/night switching does not change the key or conversion; manual
 * corrections are not lost; original export is unchanged.
 */
class ProjectionIndexCacheTest {
    private fun sourceFor(count: Int): String {
        val builder = StringBuilder("第1章 起风\n")
        for (i in 0 until count) {
            builder.append(if (i % 10 == 5) "　　“对白${i}。”" else "\u3000\u3000正文第${i}段。").append('\n')
        }
        return builder.toString()
    }

    private fun linesFor(count: Int): List<RawProjectionLine> {
        val out = ArrayList<RawProjectionLine>()
        var offset = 0L
        fun add(text: String) {
            out += RawProjectionLine(text, SourceRange(offset, offset + text.length))
            offset += text.length + 1
        }
        add("第1章 起风")
        for (i in 0 until count) {
            add(if (i % 10 == 5) "　　“对白${i}。”" else "\u3000\u3000正文第${i}段。")
        }
        return out
    }

    @Test
    fun mappingCacheCanBeDiscarded() {
        val store = BookProjectionConfigStore(ProjectionConfig(mode = ProjectionMode.Basic, userIndent = "\u3000\u3000"))
        val global = store.effective("book-a")
        assertEquals(ProjectionMode.Basic, global.mode)

        // Per-book override takes precedence over global and can be cleared.
        val override = ProjectionConfig(
            mode = ProjectionMode.Original,
            userIndent = "\u2002",
            simplifiedChinese = false,
            wordListVersion = 2,
            rulesVersion = 3,
        )
        store.overrideFor("book-a", override)
        assertEquals(override, store.effective("book-a"))
        assertEquals(global, store.effective("book-b"))
        assertTrue(store.hasOverride("book-a"))
        store.clearOverride("book-a")
        assertFalse(store.hasOverride("book-a"))
        assertEquals(global, store.effective("book-a"))

        val global2 = global.copy(userIndent = "  ")
        store.updateGlobal(global2)
        assertEquals(global2, store.effective("book-b"))

        // Key includes mode, indent, simplified switch, word-list version and rules version.
        val keyBase = store.cacheKey("book-b", "r1", "s1")
        store.overrideFor("book-b", global2.copy(mode = ProjectionMode.Original))
        assertNotEquals(keyBase, store.cacheKey("book-b", "r1", "s1"))
        store.overrideFor("book-b", global2.copy(simplifiedChinese = true))
        assertNotEquals(keyBase, store.cacheKey("book-b", "r1", "s1"))
        store.overrideFor("book-b", global2.copy(wordListVersion = 9))
        assertNotEquals(keyBase, store.cacheKey("book-b", "r1", "s1"))
        store.overrideFor("book-b", global2.copy(rulesVersion = 9))
        assertNotEquals(keyBase, store.cacheKey("book-b", "r1", "s1"))
        assertNotEquals(
            store.manualScopeKey("book-b", "r1", "s1"),
            store.cacheKey("book-b", "r1", "s1"),
        )

        // Day/night is display-only: theme does not change the key or effective spec.
        store.clearOverride("book-b")
        store.setTheme("night")
        assertEquals(keyBase, store.cacheKey("book-b", "r1", "s1"))
        assertEquals(global2, store.effective("book-b"))
        assertEquals("night", store.theme)
        store.setTheme("day")

        // Common indentation + exceptions + sparse replay points.
        store.updateGlobal(ProjectionConfig(mode = ProjectionMode.Basic, userIndent = "\u3000\u3000"))
        val spec = BasicFormatSpec(store.effective("book-a").mode, store.effective("book-a").userIndent)
        val cacheKey = store.cacheKey("book-a", "r1", "s1")
        val scopeKey = store.manualScopeKey("book-a", "r1", "s1")
        val count = 10_000
        val lines = linesFor(count)
        val index = ProjectionIndexCache(maxEntries = 50, maxBytes = 2L * 1024 * 1024, sparseReplayEvery = 512)
        val manualRange = lines[6].sourceRange // lines[0] is title, lines[1+5] is body 5
        index.setManualCorrection(scopeKey, manualRange, "人工修正：原文仍保留。")

        val first = index.resolve(cacheKey, scopeKey, lines, spec)
        assertEquals(count + 1, first.size)
        assertEquals("第1章 起风", first[0].text)
        for (i in 0 until count) {
            val paragraph = first[1 + i]
            if (i == 5) {
                assertEquals("人工修正：原文仍保留。", paragraph.text)
                continue
            }
            if (i % 10 == 5) {
                assertEquals("　　“对白${i}。”", paragraph.text)
                assertFalse(paragraph.indentApplied)
            } else {
                assertEquals("\u3000\u3000正文第${i}段。", paragraph.text)
                assertTrue(paragraph.indentApplied)
                assertEquals(2, paragraph.hiddenIndentChars)
                assertEquals("user indent applied exactly once", 2, paragraph.text.count { it == '\u3000' })
            }
        }
        val stats1 = index.stats()
        assertEquals(50, stats1.entries)
        assertTrue(stats1.bytes <= 2L * 1024 * 1024)
        assertTrue("over-limit derived entries are rejected and replayed", stats1.rejected > 0)
        assertFalse(first.any { it.text.contains("\u3000\u3000\u3000\u3000正文") })

        // Second resolve hits cached entries and produces identical output.
        val second = index.resolve(cacheKey, scopeKey, lines, spec)
        assertEquals(first.map { it.text }, second.map { it.text })
        assertEquals(first.map { it.sourceRange }, second.map { it.sourceRange })
        assertEquals(first.map { it.gapBefore }, second.map { it.gapBefore })
        assertEquals(first.map { it.indentApplied }, second.map { it.indentApplied })
        val stats2 = index.stats()
        assertEquals(50, stats2.hits)
        assertTrue(stats2.hitRate > 0.0)
        assertTrue(stats2.lookups == (count + 1) * 2L)

        // Byte limit (2 MiB-equivalent experiment with a small bound) stops persisting and replays.
        val byteIndex = ProjectionIndexCache(maxEntries = 100_000, maxBytes = 2048, sparseReplayEvery = 1)
        byteIndex.setManualCorrection(scopeKey, manualRange, "人工修正：原文仍保留。")
        val byteResult = byteIndex.resolve(cacheKey, scopeKey, lines, spec)
        val byteStats = byteIndex.stats()
        assertTrue(byteStats.bytes <= 2048)
        assertTrue(byteStats.entries < 100_000)
        assertTrue(byteStats.rejected > 0)
        assertEquals(first.map { it.text }, byteResult.map { it.text })
        assertEquals(first.map { it.sourceRange }, byteResult.map { it.sourceRange })

        // Discarding the derived cache: same display/mapping/manual correction, only stats reset.
        index.discardDerived()
        val cleared = index.stats()
        assertEquals(0, cleared.entries)
        assertEquals(0L, cleared.bytes)
        assertEquals(0L, cleared.hits)
        assertEquals(0L, cleared.misses)
        assertEquals(1, index.manualCorrectionCount())
        val afterDiscard = index.resolve(cacheKey, scopeKey, lines, spec)
        assertEquals(first.map { it.text }, afterDiscard.map { it.text })
        assertEquals(first.map { it.sourceRange }, afterDiscard.map { it.sourceRange })
        assertEquals(first.map { it.gapBefore }, afterDiscard.map { it.gapBefore })
        assertEquals(first.map { it.role }, afterDiscard.map { it.role })
        assertEquals("人工修正：原文仍保留。", afterDiscard[6].text)
        assertEquals(1, index.manualCorrectionCount())
        assertTrue(index.stats().misses > 0)

        // Theme toggle does not change the cache key or the projection.
        store.setTheme("night")
        val night = index.resolve(cacheKey, scopeKey, lines, spec)
        assertEquals(afterDiscard.map { it.text }, night.map { it.text })
        assertEquals(cacheKey, store.cacheKey("book-a", "r1", "s1"))
        store.setTheme("day")

        // Simplified/traditional conversion is applied once and keyed by the simplified flag.
        val simplifiedConfig = ProjectionConfig(
            mode = ProjectionMode.Basic,
            userIndent = "\u3000\u3000",
            simplifiedChinese = true,
        )
        store.overrideFor("book-simp", simplifiedConfig)
        val simpKey = store.cacheKey("book-simp", "r1", "s1")
        assertNotEquals(store.cacheKey("book-simp", "r2", "s1"), simpKey)
        assertNotEquals(store.cacheKey("book-simp", "r1", "s2"), simpKey)
        val simpSpec = BasicFormatSpec(simplifiedConfig.mode, simplifiedConfig.userIndent)
        val simpLines = listOf(
            RawProjectionLine("汉书", SourceRange(0L, 2L)),
            RawProjectionLine("\u3000\u3000汉书正文。", SourceRange(3L, 10L)),
        )
        val converterCalls = intArrayOf(0)
        val converter: (String) -> String = { text ->
            converterCalls[0] += 1
            text.map { when (it) {
                '汉' -> '漢'
                '书' -> '書'
                else -> it
            } }.joinToString("")
        }
        val simpIndex = ProjectionIndexCache(sparseReplayEvery = 1)
        val simpScope = store.manualScopeKey("book-simp", "r1", "s1")
        val simp1 = simpIndex.resolve(simpKey, simpScope, simpLines, simpSpec, converter)
        assertEquals(listOf("\u3000\u3000漢書", "\u3000\u3000漢書正文。"), simp1.map { it.text })
        val callsAfterFirst = converterCalls[0]
        val simp2 = simpIndex.resolve(simpKey, simpScope, simpLines, simpSpec, converter)
        assertEquals(simp1.map { it.text }, simp2.map { it.text })
        assertEquals("cached conversion must not call the converter again", callsAfterFirst, converterCalls[0])
        assertEquals("converter is idempotent on already-traditional text", "漢書", converter("漢書"))

        // Toggling simplified off uses the original text; toggling back reuses converted cache.
        store.overrideFor("book-simp", simplifiedConfig.copy(simplifiedChinese = false))
        val offKey = store.cacheKey("book-simp", "r1", "s1")
        assertNotEquals(simpKey, offKey)
        val off = simpIndex.resolve(offKey, simpScope, simpLines, simpSpec, null)
        assertEquals(listOf("\u3000\u3000汉书", "\u3000\u3000汉书正文。"), off.map { it.text })
        store.overrideFor("book-simp", simplifiedConfig)
        val back = simpIndex.resolve(simpKey, simpScope, simpLines, simpSpec, converter)
        assertEquals(simp1.map { it.text }, back.map { it.text })

        // Manual correction survives format/simplified changes because its scope is the source.
        simpIndex.setManualCorrection(simpScope, simpLines[0].sourceRange, "人工：漢書")
        assertEquals("人工：漢書", simpIndex.resolve(offKey, simpScope, simpLines, simpSpec, null)[0].text)
        assertEquals("人工：漢書", simpIndex.resolve(simpKey, simpScope, simpLines, simpSpec, converter)[0].text)
        simpIndex.discardDerived()
        assertEquals(1, simpIndex.manualCorrectionCount())
        assertEquals("人工：漢書", simpIndex.resolve(offKey, simpScope, simpLines, simpSpec, null)[0].text)

        // Original export stays unchanged and formatting toggles never accumulate indentation.
        assertEquals(sourceFor(count).dropLast(1), BasicReadingFormatter.renderOriginal(lines))
        println(
            "F05 perf paragraphs=${first.size} sparseEntries=${stats1.entries} sparseBytes=${stats1.bytes} " +
                "rejected=${stats1.rejected} hits=${stats2.hits} hitRate=${stats2.hitRate} " +
                "byteEntries=${byteStats.entries} byteRejected=${byteStats.rejected} bytes=${byteStats.bytes}",
        )
    }
}
