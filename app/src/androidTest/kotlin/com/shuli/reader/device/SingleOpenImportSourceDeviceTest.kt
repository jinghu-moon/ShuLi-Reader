package com.shuli.reader.device

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.ImportEncodingReason
import com.shuli.reader.data.SingleUseTextSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset

/**
 * I01 device evidence: on Android, a single-use source opened through ContentResolver with
 * real UTF-8 / GB18030 / UTF-16 files (with and without BOM) is probed once and the exact
 * probe bytes are replayed to the decoder; no first character, newline or chapter line is lost.
 */
@RunWith(AndroidJUnit4::class)
class SingleOpenImportSourceDeviceTest {
    private lateinit var dir: File
    private val text = "第一章 起风\n甲句一。\n甲句二。\n第二章 落雨\n乙句一。\n乙句二。\n"

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "i01-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun openViaResolver(file: File, opens: IntArray): InputStream {
        opens[0] += 1
        check(opens[0] == 1) { "provider allows one open only" }
        return context.contentResolver.openInputStream(Uri.fromFile(file))
            ?: error("ContentResolver returned no stream for ${file.name}")
    }

    @Test
    fun singleUseSourceReplaysProbeBytes() {
        data class Scenario(
            val name: String,
            val charset: Charset,
            val bom: ByteArray,
            val expectedBom: Int,
            val reason: ImportEncodingReason,
        )

        val scenarios = listOf(
            Scenario("utf8-no-bom", Charsets.UTF_8, byteArrayOf(), 0, ImportEncodingReason.Utf8Heuristic),
            Scenario(
                "utf8-bom",
                Charsets.UTF_8,
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()),
                3,
                ImportEncodingReason.BomUtf8,
            ),
            Scenario("gb18030", Charset.forName("GB18030"), byteArrayOf(), 0, ImportEncodingReason.Gb18030Heuristic),
            Scenario("utf16le-bom", Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte()), 2, ImportEncodingReason.BomUtf16Le),
            Scenario("utf16be-bom", Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte()), 2, ImportEncodingReason.BomUtf16Be),
            Scenario("utf16le-no-bom", Charsets.UTF_16LE, byteArrayOf(), 0, ImportEncodingReason.Utf16LeHeuristic),
            Scenario("utf16be-no-bom", Charsets.UTF_16BE, byteArrayOf(), 0, ImportEncodingReason.Utf16BeHeuristic),
        )

        for (scenario in scenarios) {
            val file = File(dir, scenario.name + ".txt")
            val bytes = scenario.bom + text.toByteArray(scenario.charset)
            file.writeBytes(bytes)
            val start = maxOf(scenario.expectedBom + 2, bytes.size / 2)
            val multipleOfTwo = if (start % 2 == 0) start + 1 else start
            val limit = when (scenario.charset.name()) {
                "UTF-16LE", "UTF-16BE", "GB18030" -> multipleOfTwo
                else -> {
                    var l = start.coerceAtLeast(2)
                    while (l < bytes.size && (bytes[l].toInt() and 0xC0) != 0x80) l++
                    l
                }
            }
            val opens = intArrayOf(0)
            val source = SingleUseTextSource({ openViaResolver(file, opens) }, probeLimit = limit)
            val probed = source.openProbed()
            assertEquals(scenario.charset.name(), probed.charset.name())
            assertEquals(scenario.expectedBom, probed.bomBytes)
            assertEquals(scenario.reason, probed.encoding.reason)
            assertEquals("probe length for ${scenario.name}", limit, probed.probeBytes.size)
            assertArrayEquals(bytes.copyOfRange(0, limit), probed.probeBytes)
            assertEquals("single provider open for ${scenario.name}", 1, opens[0])

            val decoded = probed.use { it.readAllText() }
            assertEquals("decoded text for ${scenario.name}", text, decoded)
            assertEquals("line structure for ${scenario.name}", text.lines(), decoded.lines())
            assertEquals(1, opens[0])
            assertThrows(IllegalStateException::class.java) { source.openProbed() }
            assertEquals("refused second open must not touch ContentResolver", 1, opens[0])
        }
    }

    @Test
    fun repositoryImportUsesSingleProbeEncodingAndKeepsFirstLine() = runBlocking {
        val repository = BookRepository(context)
        data class Scenario(
            val name: String,
            val charset: Charset,
            val bom: ByteArray,
            val expectedCharset: String,
        )

        val scenarios = listOf(
            Scenario("utf8-bom", Charsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), "UTF-8"),
            Scenario("gb18030", Charset.forName("GB18030"), byteArrayOf(), "GB18030"),
            Scenario("utf16le-no-bom", Charsets.UTF_16LE, byteArrayOf(), "UTF-16LE"),
            Scenario("utf16be-bom", Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte()), "UTF-16BE"),
        )
        for (scenario in scenarios) {
            val file = File(dir, "repo-${scenario.name}.txt")
            file.writeBytes(scenario.bom + text.toByteArray(scenario.charset))
            var importedId: String? = null
            try {
                val imported = repository.import(Uri.fromFile(file), mergeHardWraps = false).getOrThrow()
                importedId = imported.id
                assertEquals("detected charset for ${scenario.name}", scenario.expectedCharset, imported.charset)
                val chapterFile = repository.openBook(imported)
                assertNotNull("opened imported book for ${scenario.name}", chapterFile)
                val deadline = System.currentTimeMillis() + 15_000
                while (!chapterFile!!.isComplete && chapterFile.failure == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(10)
                }
                assertNull("import failure for ${scenario.name}", chapterFile.failure)
                assertTrue("import completed for ${scenario.name}", chapterFile.isComplete)
                assertEquals("chapter count for ${scenario.name}", 2, chapterFile.chapterCount)
                assertTrue(chapterFile.title(0).contains("第一章"))
                assertTrue(chapterFile.title(1).contains("第二章"))
                val first = String(chapterFile.readChapter(0))
                val second = String(chapterFile.readChapter(1))
                assertTrue("first chapter text for ${scenario.name}", first.contains("甲句一。"))
                assertTrue("second chapter text for ${scenario.name}", second.contains("乙句二。"))
                assertFalse(first.startsWith("\uFEFF"))
                assertFalse(second.startsWith("\uFEFF"))
            } finally {
                importedId?.let { id -> runCatching { repository.delete(id) } }
            }
        }

        // Batch import (multi-select / folder scan) and the local Wi-Fi handler both end in
        // BookRepository.import; exercise the batch entry with two more encodings.
        val batchA = File(dir, "batch-gb.txt").apply { writeBytes(text.toByteArray(Charset.forName("GB18030"))) }
        val batchB = File(dir, "batch-utf16le.txt").apply { writeBytes(text.toByteArray(Charsets.UTF_16LE)) }
        val batchIds = mutableListOf<String>()
        try {
            val outcome = repository.importBatch(
                listOf(Uri.fromFile(batchA), Uri.fromFile(batchB)),
                mergeHardWraps = false,
            )
            batchIds += outcome.imported.map { it.id }
            assertTrue("batch import failures: ${outcome.failed}", outcome.failed.isEmpty())
            assertEquals(2, outcome.imported.size)
            assertEquals(setOf("GB18030", "UTF-16LE"), outcome.imported.map { it.charset }.toSet())
        } finally {
            batchIds.forEach { id -> runCatching { repository.delete(id) } }
        }
    }
}
