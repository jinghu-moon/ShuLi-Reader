package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.ui.reader.ReadOnlyConsumerAudit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import reader.layout.TextContentFiles
import java.io.File

/**
 * O02 D/P evidence (`allReadOnlyConsumersUseRanges`) on a real device over a real `.slb3` file:
 * the same read-budget audit runs every audited read-only consumer through the strict gate and
 * verifies bounded max requests, zero whole-chapter requests, bounded retained chars for the
 * sequential re-chapter/speech paths, zero-read title snapshot, export-only oversized selection,
 * streaming batch export bytes, cancellation latency zero and the rejected whole-chapter probe.
 */
@RunWith(AndroidJUnit4::class)
class ConsumerReadBudgetDeviceTest {
    @get:Rule
    val globalTimeout: Timeout = Timeout.seconds(120)

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "o02-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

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
        val file = File(dir, "content.slb3")
        TextContentFiles.write(file, text, ByteArray(32) { (it * 13 + 7).toByte() })
        val snapshot = TextContentFiles.open(file, "o02-device-rev")
        val report = try {
            ReadOnlyConsumerAudit.audit(snapshot, query = "目标", maxRequestChars = 4096)
        } finally {
            snapshot.close()
        }

        val expectedNames = ReadOnlyConsumerAudit.CONSUMERS + "rechapterScanCancel"
        assertEquals(expectedNames.toSet(), report.records.map { it.name }.toSet())
        assertEquals("o02-device-rev", report.revisionId)
        assertEquals(text.length.toLong(), report.textLength)
        assertTrue("all consumers within 4096 budget: ${report.records.filter { it.maxRequestSeen > 4096 }}", report.allWithinBudget)
        assertTrue("whole-chapter request must be rejected", report.wholeChapterProbeRejected)
        assertEquals(1, report.wholeChapterProbeRejections)
        for (record in report.records) {
            assertTrue("${record.name} max request ${record.maxRequestSeen} <= 4096", record.maxRequestSeen <= 4096)
            assertEquals("${record.name} rejected whole-chapter requests", 0, record.rejectedWholeChapterRequests)
            assertEquals("${record.name} reads after cancel", 0, record.readsAfterCancel)
        }

        val byName = report.records.associateBy { it.name }
        val rechapter = byName.getValue("rechapterScan")
        assertEquals(text.length.toLong(), rechapter.totalCharsRead)
        assertEquals(((text.length + 4095) / 4096).toLong(), rechapter.readCalls.toLong())
        assertTrue("re-chapter retains only window + title prefix: ${rechapter.peakRetainedChars}", rechapter.peakRetainedChars <= 4096 + 64 + 32)
        assertTrue("nine headings detected: ${rechapter.notes}", rechapter.notes.contains("chapters=9"))

        val summary = byName.getValue("searchSummary")
        assertTrue("summary reads only hit + 24-char context: ${summary.totalCharsRead}", summary.totalCharsRead <= 24L + 2L + 24L)
        val sampling = byName.getValue("bookSampling")
        assertEquals(9, sampling.readCalls)
        assertEquals(9L * 64L, sampling.totalCharsRead)
        val backfill = byName.getValue("titleBackfill")
        assertEquals("only five blank titles need reads", 5, backfill.readCalls)
        assertEquals(5L * 64L, backfill.totalCharsRead)
        val titles = byName.getValue("titleSnapshotIndex")
        assertEquals("structure title snapshot performs zero reads", 0, titles.readCalls)
        assertEquals(0L, titles.totalCharsRead)

        val speech = byName.getValue("speechFeed")
        assertTrue("speech cursor peak bounded: ${speech.peakRetainedChars}", speech.peakRetainedChars <= 64 + 32)
        assertTrue(speech.readCalls >= 30)
        assertTrue(speech.maxRequestSeen <= 2048)

        val selection = byName.getValue("selectionCopy")
        assertTrue("inline copy reads only its range: ${selection.totalCharsRead}", selection.totalCharsRead <= 16L)
        assertTrue("oversized copy routed to export: ${selection.notes}", selection.notes.contains("large=TooLarge"))

        val export = byName.getValue("batchExport")
        assertEquals(text.length.toLong(), export.totalCharsRead)
        assertEquals(((text.length + 4095) / 4096).toLong(), export.readCalls.toLong())
        assertTrue("export bytes match the original golden: ${export.notes}", export.notes.contains("originalGolden=true"))
        assertTrue(export.notes.contains("bytes=${text.toByteArray(Charsets.UTF_8).size}"))
        assertTrue(export.maxRequestSeen <= 4096)

        val cancel = byName.getValue("rechapterScanCancel")
        assertTrue(cancel.cancelled)
        assertEquals(1, cancel.readCalls)
        assertEquals(0, cancel.readsAfterCancel)
        assertEquals(0, cancel.cancelLatencyReads)
        assertTrue(cancel.notes.contains("cancelledAfterReads=1"))

        println(
            "[O02-device] records=${report.records.size} maxRequest=${report.records.maxOf { it.maxRequestSeen }} " +
                "rechapterPeak=${rechapter.peakRetainedChars} speechPeak=${speech.peakRetainedChars} " +
                "summaryChars=${summary.totalCharsRead} exportNotes=${export.notes} " +
                "cancelReads=${cancel.readCalls} elapsedMs=${report.elapsedMs}",
        )
    }
}
