package com.shuli.reader.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.Charset

/**
 * I01 JVM contract: a source may be opened exactly once; the exact probe bytes (even when
 * the sample ends inside a multi-byte character) are replayed ahead of the unread bytes into
 * one decoder, so the first character / newlines / chapter lines are never duplicated or lost.
 */
class SingleOpenImportSourceTest {
    private val text = "第一章 起风\n甲句一。\n甲句二。\n第二章 落雨\n乙句一。\n乙句二。\n"

    private class CountingSource(private val bytes: ByteArray) {
        var opens = 0
        fun open(): InputStream {
            opens += 1
            check(opens == 1) { "provider allows one open only" }
            return ByteArrayInputStream(bytes)
        }
    }

    private data class Case(
        val label: String,
        val charset: Charset,
        val bom: ByteArray,
        val expectedBom: Int,
        val reason: ImportEncodingReason,
    )

    private fun cases(): List<Case> = listOf(
        Case("utf8-no-bom", Charsets.UTF_8, byteArrayOf(), 0, ImportEncodingReason.Utf8Heuristic),
        Case(
            "utf8-bom",
            Charsets.UTF_8,
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()),
            3,
            ImportEncodingReason.BomUtf8,
        ),
        Case("gb18030", Charset.forName("GB18030"), byteArrayOf(), 0, ImportEncodingReason.Gb18030Heuristic),
        Case(
            "utf16le-bom",
            Charsets.UTF_16LE,
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
            2,
            ImportEncodingReason.BomUtf16Le,
        ),
        Case(
            "utf16be-bom",
            Charsets.UTF_16BE,
            byteArrayOf(0xFE.toByte(), 0xFF.toByte()),
            2,
            ImportEncodingReason.BomUtf16Be,
        ),
        Case("utf16le-no-bom", Charsets.UTF_16LE, byteArrayOf(), 0, ImportEncodingReason.Utf16LeHeuristic),
        Case("utf16be-no-bom", Charsets.UTF_16BE, byteArrayOf(), 0, ImportEncodingReason.Utf16BeHeuristic),
    )

    /** Choose a probe limit that cuts a multi-byte character / UTF-16 code unit. */
    private fun probeLimit(case: Case, bytes: ByteArray): Int {
        val start = maxOf(case.expectedBom + 2, bytes.size / 2)
        val multipleOfTwo = if (start % 2 == 0) start + 1 else start
        return when (case.charset.name()) {
            "UTF-16LE", "UTF-16BE", "GB18030" -> multipleOfTwo
            else -> {
                var limit = start.coerceAtLeast(2)
                while (limit < bytes.size && (bytes[limit].toInt() and 0xC0) != 0x80) limit++
                limit
            }
        }
    }

    private fun headings(value: String): List<String> =
        value.lines().map { it.trim() }.filter { it.startsWith("第") && it.contains("章") }

    @Test
    fun singleUseSourceReplaysProbeBytes() {
        for (case in cases()) {
            val bytes = case.bom + text.toByteArray(case.charset)
            val limit = probeLimit(case, bytes)
            assertTrue("probe must cut inside a character for ${case.label}", limit in 1 until bytes.size)
            val counting = CountingSource(bytes)
            val source = SingleUseTextSource({ counting.open() }, probeLimit = limit)
            val probed = source.openProbed()
            assertEquals(case.charset.name(), probed.charset.name())
            assertEquals(case.expectedBom, probed.bomBytes)
            assertEquals(case.reason, probed.encoding.reason)
            assertEquals("probe keeps the exact consumed prefix for ${case.label}", limit, probed.probeBytes.size)
            assertArrayEquals(bytes.copyOfRange(0, limit), probed.probeBytes)
            assertEquals("provider opens once for ${case.label}", 1, counting.opens)

            val decoded = probed.use { it.readAllText() }
            assertEquals("replayed source text for ${case.label}", text, decoded)
            assertTrue("first char is not duplicated or lost for ${case.label}", decoded.startsWith("第一章 起风"))
            assertEquals("newlines for ${case.label}", text.lines(), decoded.lines())
            assertEquals("chapter headings for ${case.label}", headings(text), headings(decoded))
            assertEquals("no hidden second open for ${case.label}", 1, counting.opens)

            assertThrows(IllegalStateException::class.java) { source.openProbed() }
            assertEquals("refused second open must not touch the provider", 1, counting.opens)
        }
    }

    @Test
    fun bomWinsOverContentHeuristicsAndReaderIsSingleUse() {
        val gb = "中文测试".toByteArray(Charset.forName("GB18030"))
        val utf8BomWins = ImportEncodingProbe.detect(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + gb,
        )
        assertEquals("UTF-8", utf8BomWins.charset.name())
        assertEquals(3, utf8BomWins.bomBytes)
        assertEquals(ImportEncodingReason.BomUtf8, utf8BomWins.reason)

        val le = ImportEncodingProbe.detect(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x2C, 0x7B), 4)
        assertEquals("UTF-16LE", le.charset.name())
        assertEquals(2, le.bomBytes)
        assertEquals(ImportEncodingReason.BomUtf16Le, le.reason)

        val be = ImportEncodingProbe.detect(byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x7B, 0x2C), 4)
        assertEquals("UTF-16BE", be.charset.name())
        assertEquals(2, be.bomBytes)
        assertEquals(ImportEncodingReason.BomUtf16Be, be.reason)

        val counting = CountingSource(text.toByteArray(Charsets.UTF_8))
        val probed = SingleUseTextSource({ counting.open() }, probeLimit = 11).openProbed()
        val reader = probed.openReader()
        assertEquals('第', reader.read().toChar())
        assertThrows(IllegalStateException::class.java) { probed.openReader() }
        reader.close()
        probed.close()
        probed.close()
        assertThrows(IllegalStateException::class.java) { probed.openReader() }
    }
}
