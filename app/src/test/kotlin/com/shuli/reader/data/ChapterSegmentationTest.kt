package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.BookBuilder
import reader.layout.SourceRange
import reader.layout.TextPreprocessor

/**
 * C03 JVM contract: a recognised heading bounds one logical chapter regardless of its length.
 * Long chapters only carry a suspected-missing-heading hint; no continuation chapter is
 * invented and the open first chapter is announced before its body/end arrives.
 */
class ChapterSegmentationTest {
    private class Harness(threshold: Long = LongChapterSegmenter.DEFAULT_SUSPECTED_GAP_CHARS) {
        val events = ArrayList<ChapterSegmentationEvent>()
        val opened = ArrayList<ChapterOpenedEvent>()
        val closed = ArrayList<RecognizedChapter>()
        val scanner = PhysicalLineScanner()
        val segmenter = LongChapterSegmenter(threshold) { event ->
            events += event
            when (event) {
                is ChapterOpenedEvent -> opened += event
                is ChapterClosedEvent -> closed += event.chapter
            }
        }

        fun acceptChunk(chunk: CharSequence) {
            scanner.accept(chunk) { event -> if (event is LineEndedEvent) segmenter.accept(event) }
        }

        fun feed(text: CharSequence, chunkSize: Int = 4096) {
            var i = 0
            while (i < text.length) {
                val j = minOf(text.length, i + chunkSize)
                acceptChunk(text.substring(i, j))
                i = j
            }
        }

        fun finish(): List<RecognizedChapter> {
            scanner.finish { event -> if (event is LineEndedEvent) segmenter.accept(event) }
            segmenter.finish(scanner.consumedUtf16)
            return closed
        }
    }

    private fun chaptersFor(text: String, chunkSize: Int = 4096): List<RecognizedChapter> {
        val harness = Harness()
        harness.feed(text, chunkSize)
        return harness.finish()
    }

    @Test
    fun recognizedLongChapterKeepsIdentity() {
        // Single heading across the old 25k word-count threshold: one identity, no continuation.
        for (bodySize in listOf(10_000, 30_000, 500_000, 2_000_000)) {
            val text = "第1章 巨章\n" + "甲".repeat(bodySize)
            val harness = Harness()
            harness.feed(text)
            val chapters = harness.finish()
            assertEquals("bodySize=$bodySize must stay one chapter", 1, chapters.size)
            val chapter = chapters.single()
            assertEquals("ch-0", chapter.chapterId)
            assertEquals(0, chapter.ordinal)
            assertTrue(chapter.hasHeading)
            assertTrue(chapter.title.contains("第1章 巨章"))
            assertEquals(SourceRange(0L, text.length.toLong()), chapter.range)
            assertEquals(text.length.toLong() - 1L, chapter.range.endExclusive - 1L)
            assertEquals(text.length.toLong() > 25_000L, chapter.suspectedMissingHeading)
            assertEquals(1, harness.opened.size)
            assertTrue(harness.events.first() is ChapterOpenedEvent)
            assertTrue(harness.events.last() is ChapterClosedEvent)
            assertFalse("no continuation chapter id for bodySize=$bodySize", chapters.any { it.chapterId != "ch-0" })
        }

        // Short — long — short around a long preface; ranges tile the whole source exactly.
        val preface = "甲".repeat(30_000) + "\n"
        val shortBody = "乙".repeat(100) + "\n"
        val longBody = "丙".repeat(30_000) + "\n"
        val shortBody2 = "丁".repeat(50) + "\n"
        val heading1 = "第1章 短\n"
        val heading2 = "第2章 长\n"
        val heading3 = "第3章 短二\n"
        val text = preface + heading1 + shortBody + heading2 + longBody + heading3 + shortBody2
        val starts = listOf(
            0L,
            preface.length.toLong(),
            preface.length.toLong() + heading1.length + shortBody.length,
            preface.length.toLong() + heading1.length + shortBody.length + heading2.length + longBody.length,
            text.length.toLong(),
        )
        for (chunkSize in listOf(1, 17, 4096, text.length)) {
            val chapters = chaptersFor(text, chunkSize)
            assertEquals("chapter count at chunk=$chunkSize", 4, chapters.size)
            assertEquals(listOf("ch-0", "ch-1", "ch-2", "ch-3"), chapters.map { it.chapterId })
            assertEquals(listOf(0, 1, 2, 3), chapters.map { it.ordinal })
            assertEquals(listOf(false, true, true, true), chapters.map { it.hasHeading })
            assertTrue(chapters[0].title == "前言")
            assertTrue(chapters[1].title.contains("第1章 短"))
            assertTrue(chapters[2].title.contains("第2章 长"))
            assertTrue(chapters[3].title.contains("第3章 短二"))
            assertEquals(listOf(true, false, true, false), chapters.map { it.suspectedMissingHeading })
            for (i in chapters.indices) {
                assertEquals(SourceRange(starts[i], starts[i + 1]), chapters[i].range)
                assertEquals(starts[i + 1] - 1L, chapters[i].range.endExclusive - 1L)
                if (i > 0) assertEquals(chapters[i - 1].range.endExclusive, chapters[i].range.start)
            }
            assertEquals(text.length.toLong(), chapters.sumOf { it.range.length })
            assertEquals(text.length.toLong() - 1L, chapters.last().range.endExclusive - 1L)
        }

        // The open first chapter is announced immediately after its heading line, before body/end.
        val incremental = Harness()
        incremental.acceptChunk("第1章 风起\n")
        assertEquals(1, incremental.opened.size)
        assertTrue(incremental.closed.isEmpty())
        assertEquals("ch-0", incremental.opened.single().chapterId)
        assertTrue(incremental.opened.single().title.contains("第1章 风起"))
        incremental.acceptChunk("正文开头还没有结束")
        assertTrue("first chapter must stay open until a next heading or finish", incremental.closed.isEmpty())
        val finished = incremental.finish()
        assertEquals(1, finished.size)
        assertEquals(SourceRange(0L, "第1章 风起\n正文开头还没有结束".length.toLong()), finished.single().range)

        // The legacy v2 entry is isolated and still splits an oversized chapter by word count.
        val legacyOptions = TextPreprocessor.Options(
            normalizePunctuation = false,
            detectChapters = true,
            mergeHardWraps = false,
            fallbackChapterChars = 0,
            maxChapterChars = 25_000,
        )
        val sink = BookBuilder()
        TextPreprocessor(legacyOptions).processBytes(
            ("第1章 巨章\n" + "甲".repeat(30_000)).toByteArray(Charsets.UTF_8),
            sink,
        )
        val legacy = sink.build()
        assertTrue("legacy v2 still splits oversized chapters", legacy.chapterTitles.size > 1)
        assertEquals("legacy still has one real heading", 1, legacy.chapterHasHeading.count { it })
    }

    @Test
    fun massiveSingleChapterStreamsWithoutSplitting() {
        val heading = "第1章 巨章\n"
        val chunk = "甲".repeat(8192)
        val t0 = System.nanoTime()
        for (bodyChars in listOf(13_000_000, 28_500_000)) {
            val harness = Harness()
            harness.acceptChunk(heading)
            var fed = 0
            while (fed < bodyChars) {
                val n = minOf(chunk.length, bodyChars - fed)
                harness.acceptChunk(if (n == chunk.length) chunk else chunk.substring(0, n))
                fed += n
            }
            assertEquals(1, harness.opened.size)
            assertTrue(harness.closed.isEmpty())
            val chapters = harness.finish()
            assertEquals("bodyChars=$bodyChars must stay one chapter", 1, chapters.size)
            val chapter = chapters.single()
            val total = heading.length.toLong() + bodyChars.toLong()
            assertEquals(SourceRange(0L, total), chapter.range)
            assertEquals(total - 1L, chapter.range.endExclusive - 1L)
            assertTrue(chapter.suspectedMissingHeading)
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        println(
            "C03 perf massive-chapters elapsedMs=$elapsedMs syntheticChars=41500000 " +
                "approxUtf8MB=39-and-85.5",
        )
        assertTrue("massive single chapters must stay linear (elapsedMs=$elapsedMs)", elapsedMs < 30_000)
    }
}
