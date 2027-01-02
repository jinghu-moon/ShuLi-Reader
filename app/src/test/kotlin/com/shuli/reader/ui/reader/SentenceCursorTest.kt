package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T01 JVM/P contract (`sentenceBatchesOwnWholeSource`): a bounded cursor emits batches whose
 * concatenation equals every source char and whose source spans are contiguous/own the whole
 * range; punctuation + trailing quotes are kept together across chunk boundaries; a 2M-code-unit
 * unpunctuated paragraph is processed with peak buffered chars bounded by maxChars+lookahead;
 * grapheme clusters (combining, ZWJ, flags, emoji modifiers, variation selectors) are never
 * split when a fake engine sets an extremely short batch limit; an overlong unbreakable cluster
 * is emitted alone as an explicit degraded batch.
 */
class SentenceCursorTest {
    private fun repeated(unit: String, codePoints: Int): String {
        val sb = StringBuilder(codePoints + 8)
        var count = 0
        while (count < codePoints) {
            var i = 0
            while (i < unit.length && count < codePoints) {
                val cp = unit.codePointAt(i)
                sb.appendCodePoint(cp)
                i += Character.charCount(cp)
                count++
            }
        }
        return sb.toString()
    }

    private fun codePoints(text: CharSequence): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            out += cp
            i += Character.charCount(cp)
        }
        return out.toIntArray()
    }

    private fun isExtend(cp: Int): Boolean {
        if (cp == 0x200D || cp == 0x200C) return true
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isRegional(cp: Int) = cp in 0x1F1E6..0x1F1FF

    /** Independent cluster boundary set (UTF-16 offsets). */
    private fun clusterBoundaries(text: CharSequence): Set<Int> {
        val cps = codePoints(text)
        if (cps.isEmpty()) return setOf(0)
        val out = HashSet<Int>()
        out += 0
        var utf16 = 0
        for (i in cps.indices) {
            if (i > 0) {
                val prev = cps[i - 1]
                val cur = cps[i]
                var ok = true
                if (prev == 0x200D) ok = false
                if (isExtend(cur)) ok = false
                if (ok && isRegional(prev) && isRegional(cur)) {
                    var count = 0
                    var j = i - 1
                    while (j >= 0 && isRegional(cps[j])) {
                        count++
                        j--
                    }
                    if (count % 2 == 1) ok = false
                }
                if (ok) out += utf16
            }
            utf16 += Character.charCount(cps[i])
        }
        out += text.length
        return out
    }

    private fun feed(
        text: CharSequence,
        chunkSize: Int,
        maxChars: Int,
        startOffset: Long = 0L,
    ): Pair<List<SentenceBatch>, SentenceCursorStats> {
        val batches = ArrayList<SentenceBatch>()
        val cursor = SentenceCursor(maxChars, startOffset) { batches += it }
        var i = 0
        while (i < text.length) {
            val end = minOf(text.length, i + chunkSize)
            cursor.append(text.subSequence(i, end))
            i = end
        }
        cursor.finish()
        return batches to cursor.stats()
    }

    private fun assertOwnsWholeSource(text: String, batches: List<SentenceBatch>, startOffset: Long = 0L) {
        assertTrue("at least one batch", batches.isNotEmpty())
        assertEquals("batch concatenation equals source", text, batches.joinToString("") { it.text })
        var expectedSource = startOffset
        for ((idx, b) in batches.withIndex()) {
            assertTrue("batch $idx must not be empty", b.text.isNotEmpty())
            assertEquals("batch $idx contiguous source start", expectedSource, b.sourceStart)
            assertEquals("batch $idx source span owns its text", b.text.length.toLong(), b.sourceEndExclusive - b.sourceStart)
            expectedSource = b.sourceEndExclusive
        }
        assertEquals("last batch ends at source end", startOffset + text.length, expectedSource)
        val boundaries = clusterBoundaries(text)
        var rel = 0
        for ((idx, b) in batches.withIndex()) {
            rel += b.text.length
            assertTrue("batch $idx end $rel must be a grapheme boundary", rel in boundaries)
        }
    }

    @Test
    fun sentenceBatchesOwnWholeSource() {
        // 1) Sentence punctuation + trailing quotes split across every kind of chunk boundary.
        val quoted = "第一句。”第二句！第三句？『尾注』最后一句。"
        for (chunk in listOf(1, 2, 3, 5, quoted.length)) {
            val (batches, stats) = feed(quoted, chunk, maxChars = 64, startOffset = 1000L)
            assertOwnsWholeSource(quoted, batches, startOffset = 1000L)
            assertEquals(
                "chunk=$chunk batches must keep trailing quotes with their sentence: ${batches.map { it.text }}",
                listOf("第一句。”", "第二句！", "第三句？", "『尾注』最后一句。"),
                batches.map { it.text },
            )
            assertTrue("chunk=$chunk sentence batches completed", batches.all { it.completedSentence })
            assertEquals(4, stats.batchCount)
            assertEquals(quoted.length.toLong(), stats.totalChars)
        }
        // Closing quote is the very first char of the next chunk after the terminator.
        val batches = ArrayList<SentenceBatch>()
        val cursor = SentenceCursor(64, startSourceOffset = 50L) { batches += it }
        cursor.append("甲说：“你好。") // terminator in first chunk
        cursor.append("”然后走了。")
        cursor.finish()
        assertOwnsWholeSource("甲说：“你好。”然后走了。", batches, startOffset = 50L)
        assertEquals(listOf("甲说：“你好。”", "然后走了。"), batches.map { it.text })
        assertTrue(batches.all { it.completedSentence })

        // 2) Emoji ZWJ/combining/flags/variation/keycap clusters never split at any chunk size.
        val mixed = "甲👩\u200D🚀e\u0301。乙🇨🇳！丙👍🏽？丁❤️。戊1\uFE0F\u20E3。"
        for (chunk in 1..7) {
            for (maxChars in 1..12) {
                val (b, st) = feed(mixed, chunk, maxChars, startOffset = 700L)
                assertOwnsWholeSource(mixed, b, startOffset = 700L)
                assertTrue("chunk=$chunk max=$maxChars no empty batches", b.all { it.text.isNotEmpty() })
                assertTrue("chunk=$chunk max=$maxChars peak ${st.peakBufferedChars}", st.peakBufferedChars <= maxChars + 25)
                // A limit below a ZWJ/flag cluster length may explicitly degrade that cluster,
                // but it must still be emitted whole at grapheme boundaries.
                assertTrue("chunk=$chunk max=$maxChars emits batches", b.isNotEmpty())
            }
        }
        // With a roomy limit the sentence grouping keeps the emoji clusters in their sentence.
        val (roomy, _) = feed(mixed, 1, maxChars = 64)
        assertEquals(
            listOf("甲👩\u200D🚀e\u0301。", "乙🇨🇳！", "丙👍🏽？", "丁❤️。", "戊1\uFE0F\u20E3。"),
            roomy.map { it.text },
        )

        // 3) Fake engine extremely short limits: 1..8 char batches remain safe/complete.
        val shortText = "风吹过山桥，船灯照着江面。路人抬头，看见满天的星子。".repeat(12)
        for (limit in 1..8) {
            val (b, st) = feed(shortText, chunkSize = 3, maxChars = limit)
            assertOwnsWholeSource(shortText, b)
            assertTrue("limit=$limit no empty", b.all { it.text.isNotEmpty() })
            assertTrue("limit=$limit peak ${st.peakBufferedChars} <= ${limit + 25}", st.peakBufferedChars <= limit + 25)
            assertEquals(shortText.length.toLong(), st.totalChars)
            assertTrue("limit=$limit must emit many batches: ${st.batchCount}", st.batchCount > 10)
        }

        // 4) Overlong unbreakable cluster is kept whole, emitted alone and explicitly degraded.
        val longCluster = "a" + "\u0301".repeat(80)
        val degradeText = "前$longCluster" + "后。"
        val (degradedBatches, degradedStats) = feed(degradeText, chunkSize = 7, maxChars = 8)
        assertOwnsWholeSource(degradeText, degradedBatches)
        assertTrue("overlong cluster must be reported: ${degradedStats}", degradedStats.degradedOverlongClusters >= 1)
        assertTrue(
            "the long combining cluster must stay in one batch",
            degradedBatches.any { it.text == longCluster && it.degradedOverlongCluster },
        )
        assertTrue("degraded batch exceeds the normal limit", degradedBatches.any { it.text.length > 8 })
        assertEquals("前", degradedBatches.first().text)
        assertEquals("后。", degradedBatches.last().text)

        // 5) 2M code points with no punctuation: bounded cursor, complete reconstruction.
        val giant = repeated("甲乙丙丁", 2_000_000)
        assertEquals(2_000_000, giant.length)
        val hugeBuilder = StringBuilder(giant.length)
        var hugeBatches = 0
        var hugeBufferPeak = 0
        val t0 = System.nanoTime()
        val hugeCursor = SentenceCursor(maxChars = 64) { batch ->
            hugeBuilder.append(batch.text)
            hugeBatches++
            assertTrue("huge batch must not be empty", batch.text.isNotEmpty())
            assertTrue("huge batch must be bounded: ${batch.text.length}", batch.text.length <= 64)
        }
        var at = 0
        while (at < giant.length) {
            val end = minOf(giant.length, at + 4096)
            hugeCursor.append(giant.subSequence(at, end))
            at = end
        }
        hugeCursor.finish()
        val hugeMs = (System.nanoTime() - t0) / 1_000_000
        val hugeStats = hugeCursor.stats()
        hugeBufferPeak = hugeStats.peakBufferedChars
        assertEquals("2M no-punctuation reconstruction", giant, hugeBuilder.toString())
        assertEquals(2_000_000L, hugeStats.totalChars)
        assertTrue("2M must emit many bounded batches: $hugeBatches", hugeBatches >= 2_000_000 / 64)
        assertTrue("peak buffered ${hugeBufferPeak} must stay near maxChars=64", hugeBufferPeak <= 65)
        assertEquals(0, hugeStats.degradedOverlongClusters)
        assertTrue("2M synthetic chars processed in ${hugeMs}ms", hugeMs < 15_000)

        println(
            "[T01] quotedBatches=$batches hugeBatches=$hugeBatches hugePeak=$hugeBufferPeak " +
                "hugeMs=$hugeMs degraded=${degradedStats.degradedOverlongClusters} " +
                "quotedPeak=${feed(quoted, 1, 64).second.peakBufferedChars}",
        )
    }
}
