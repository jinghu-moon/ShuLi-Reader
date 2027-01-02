package com.shuli.reader.ui.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.TextContentFiles
import java.io.File

/**
 * O02 JVM contract (`allReadOnlyConsumersUseRanges`): search summary, search scan, whole-book
 * sampling, title backfill, speech feeding, selection copy, re-chapter scanning and batch export
 * all read through a strict bounded gate over one sealed snapshot. No consumer requests a
 * whole-chapter chunk (the gate rejects and counts such a request), every consumer records its
 * max request / total chars / read calls, sequential scans may read the whole book but retain
 * only a window + title buffer, speech peak stays bounded, oversized selection copy takes the
 * export path without reads, the title snapshot performs zero reads, and cancellation stops
 * before the next read with zero cancel latency.
 */
class ConsumerReadBudgetTest {
    private fun sourceText(): String {
        val sb = StringBuilder()
        for (i in 1..8) {
            sb.append("第${i}章 山桥${i}\n")
            repeat(20) { sb.append("正文段落${i}—测试第${it}段。") }
            sb.append("\n")
        }
        sb.append("第9章 巨段\n")
        sb.append("甲".repeat(60_000)).append("\n")
        return sb.toString()
    }

    @Test
    fun allReadOnlyConsumersUseRanges() = runBlocking {
        val text = sourceText()
        assertTrue("fixture must exceed the inline selection limit", text.length > 20_000)
        val file = File.createTempFile("shuli-o02-", ".slb3").also { it.deleteOnExit() }
        TextContentFiles.write(file, text, ByteArray(32) { (it * 11 + 5).toByte() })
        val snapshot = TextContentFiles.open(file, "o02-rev")
        val report = try {
            ReadOnlyConsumerAudit.audit(snapshot, query = "目标", maxRequestChars = 4096)
        } finally {
            snapshot.close()
        }

        val expectedNames = ReadOnlyConsumerAudit.CONSUMERS + "rechapterScanCancel"
        assertEquals(expectedNames.toSet(), report.records.map { it.name }.toSet())
        assertEquals(4096, report.maxRequestChars)
        assertEquals(text.length.toLong(), report.textLength)
        assertEquals("o02-rev", report.revisionId)
        assertTrue(
            "every consumer stays within the bounded request budget: " +
                report.records.filter { it.maxRequestSeen > 4096 || it.rejectedWholeChapterRequests > 0 },
            report.allWithinBudget,
        )
        for (r in report.records) {
            assertTrue("${r.name} max request ${r.maxRequestSeen} <= 4096", r.maxRequestSeen <= 4096)
            assertEquals("${r.name} must not trigger whole-chapter rejection", 0, r.rejectedWholeChapterRequests)
            assertEquals("${r.name} reads after cancel must be zero", 0, r.readsAfterCancel)
        }
        assertTrue("whole-chapter request must be rejected by the gate", report.wholeChapterProbeRejected)
        assertEquals(1, report.wholeChapterProbeRejections)

        val byName = report.records.associateBy { it.name }

        // Re-chapter streams the whole book sequentially in bounded windows, retaining only a
        // window + title buffer; reads stop at the real end.
        val rechapter = byName.getValue("rechapterScan")
        assertEquals(9, rechapter.notes.substringAfter("chapters=").substringBefore(" ").toInt())
        assertEquals("sequential scan reads every char once", text.length.toLong(), rechapter.totalCharsRead)
        assertEquals(((text.length + 4095) / 4096).toLong(), rechapter.readCalls.toLong())
        assertTrue(
            "retained memory is window + title buffer only: ${rechapter.peakRetainedChars}",
            rechapter.peakRetainedChars <= 4096 + 64 + 32,
        )
        assertTrue(rechapter.maxRequestSeen <= 4096)

        // Search scans in bounded windows; the summary reads only the hit plus context.
        val searchScan = byName.getValue("searchScan")
        assertEquals(text.length.toLong(), searchScan.totalCharsRead)
        assertTrue(searchScan.maxRequestSeen <= 4096)
        val summary = byName.getValue("searchSummary")
        assertTrue("summary reads only hit+context chars: ${summary.totalCharsRead}", summary.totalCharsRead <= 24L + "目标".length + 24L)
        assertTrue(summary.maxRequestSeen <= 24 + 2 + 24)
        assertTrue(summary.notes.contains("contextChars=24"))

        // Sampling reads one fixed window per chapter; title backfill only reads blank titles;
        // the title snapshot performs zero text reads.
        val sampling = byName.getValue("bookSampling")
        assertEquals(9, sampling.readCalls)
        assertEquals(9L * 64L, sampling.totalCharsRead)
        assertTrue(sampling.maxRequestSeen <= 64)
        val backfill = byName.getValue("titleBackfill")
        assertEquals("only five blank titles require reads", 5, backfill.readCalls)
        assertEquals(5L * 64L, backfill.totalCharsRead)
        assertTrue(backfill.notes.contains("blankTitles=5"))
        val titles = byName.getValue("titleSnapshotIndex")
        assertEquals("title snapshot comes from the TOC index without text reads", 0, titles.readCalls)
        assertEquals(0L, titles.totalCharsRead)
        assertTrue(titles.notes.contains("titles=9"))

        // Speech feeds every bounded window into T01's cursor; peak stays maxChars+lookahead.
        val speech = byName.getValue("speechFeed")
        assertTrue("speech window bounded: ${speech.maxRequestSeen}", speech.maxRequestSeen <= 2048)
        assertTrue("speech cursor peak ${speech.peakRetainedChars} is bounded", speech.peakRetainedChars <= 64 + 32)
        assertTrue(speech.readCalls >= 30)
        assertTrue(speech.notes.contains("batches="))

        // Selection copy reads only the selected inline range; oversized copy uses the export
        // path without constructing the whole selection string.
        val selection = byName.getValue("selectionCopy")
        assertTrue("inline selection reads only its 16 chars: ${selection.totalCharsRead}", selection.totalCharsRead <= 16L)
        assertTrue(selection.notes.contains("large=TooLarge"))
        assertTrue("no oversized selection string materialised", selection.totalCharsRead < text.length / 10)

        // Batch export streams all windows through the same gate; bytes equal the UTF-8 golden.
        val export = byName.getValue("batchExport")
        assertEquals(text.length.toLong(), export.totalCharsRead)
        assertEquals(((text.length + 4095) / 4096).toLong(), export.readCalls.toLong())
        assertTrue(export.notes.contains("bytes=${text.toByteArray(Charsets.UTF_8).size}"))
        assertTrue(export.notes.contains("originalGolden=true"))

        // Cancellation: one window read, then cancel; the loop stops before any further read.
        val cancel = byName.getValue("rechapterScanCancel")
        assertTrue(cancel.cancelled)
        assertEquals(1, cancel.readCalls)
        assertEquals(0, cancel.readsAfterCancel)
        assertEquals(0, cancel.cancelLatencyReads)
        assertTrue(cancel.notes.contains("cancelledAfterReads=1"))

        // Static range-only check: the audited consumer layer must not call legacy whole-chapter APIs.
        val sourceFile = listOf(
            File("src/main/kotlin/com/shuli/reader/ui/reader/ConsumerReadAudit.kt"),
            File("app/src/main/kotlin/com/shuli/reader/ui/reader/ConsumerReadAudit.kt"),
        ).firstOrNull { it.isFile }
        assertTrue("ConsumerReadAudit.kt source must be locatable for the whole-chapter API check", sourceFile != null)
        val source = sourceFile!!.readText()
        assertFalse("audited consumers must not call readChapter", source.contains("readChapter("))
        assertFalse("audited consumers must not call readChapterInto", source.contains("readChapterInto("))
        assertFalse("audited consumers must not use readWholeChapter helpers", source.contains("readWholeChapter"))

        println(
            "[O02] records=${report.records.size} maxRequest=${report.records.maxOf { it.maxRequestSeen }} " +
                "rechapterPeak=${rechapter.peakRetainedChars} speechPeak=${speech.peakRetainedChars} " +
                "summaryChars=${summary.totalCharsRead} exportNotes=${export.notes} elapsedMs=${report.elapsedMs}",
        )
    }
}
