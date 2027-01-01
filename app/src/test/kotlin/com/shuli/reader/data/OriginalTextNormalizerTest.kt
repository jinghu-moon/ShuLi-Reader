package com.shuli.reader.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.TextContentFiles

/**
 * I03 JVM contract: only the file-head BOM is removed and CRLF/CR become LF. Indentation,
 * blank lines, internal BOMs, joiners, combining marks and surrogate pairs stay untouched;
 * source offsets count UTF-16 code units and stay identical at every chunk size.
 */
class OriginalTextNormalizerTest {

    private fun normalizeChunks(chunks: List<String>): NormalizedText {
        val normalizer = SourceTextNormalizer()
        val out = StringBuilder()
        for (chunk in chunks) out.append(normalizer.accept(chunk))
        out.append(normalizer.finish())
        return NormalizedText(
            text = out.toString(),
            sourceUtf16Length = normalizer.sourceUtf16Length,
            normalizedUtf16Length = normalizer.normalizedUtf16Length,
            digest = normalizer.digest(),
            strippedLeadingBom = normalizer.strippedLeadingBom,
            offsets = normalizer.offsetMap(),
        )
    }

    @Test
    fun originalTextKeepsJoinersAndWhitespace() {
        val raw = "\uFEFF\u3000\u3000第一章 起风\r\n\r\n\t甲\uFEFF乙 e\u0301\u200Dx\n👩‍🚀 尾\r\n"
        val expected = "\u3000\u3000第一章 起风\n\n\t甲\uFEFF乙 e\u0301\u200Dx\n👩‍🚀 尾\n"
        val result = normalizeOriginalText(raw)

        assertEquals(expected, result.text)
        assertEquals(raw.length.toLong(), result.sourceUtf16Length)
        assertEquals(expected.length, result.normalizedUtf16Length)
        assertTrue(result.strippedLeadingBom)
        assertFalse(result.text.startsWith("\uFEFF"))
        assertTrue("internal BOM must survive", result.text.contains("\uFEFF"))
        assertTrue("zero-width joiner must survive", result.text.contains("\u200D"))
        assertTrue("combining mark must survive", result.text.contains("e\u0301"))
        assertTrue("surrogate-pair emoji sequence must survive", result.text.contains("👩‍🚀"))
        assertTrue("leading indentation must survive", result.text.startsWith("\u3000\u3000第一章"))
        assertTrue("blank line and tab indentation must survive", result.text.contains("\n\n\t"))
        assertArrayEquals(
            TextContentFiles.sha256(expected.toByteArray(Charsets.UTF_16LE)),
            result.digest,
        )

        // UTF-16 code units: the emoji sequence makes raw.length larger than its code point count.
        assertTrue(raw.length > raw.codePointCount(0, raw.length))
        assertEquals(raw.length.toLong(), result.sourceUtf16Length)

        // Absolute source offsets after the removed head BOM / collapsed CRLF.
        assertEquals(raw.indexOf("甲").toLong(), result.offsets.sourceOffsetAt(expected.indexOf("甲")))
        val normalizedRocket = expected.indexOf("🚀")
        val sourceRocket = raw.indexOf("🚀")
        assertEquals(sourceRocket.toLong(), result.offsets.sourceOffsetAt(normalizedRocket))
        assertEquals(sourceRocket + 1L, result.offsets.sourceOffsetAt(normalizedRocket + 1))
        assertEquals(raw.length.toLong(), result.offsets.sourceOffsetAt(expected.length))
    }

    @Test
    fun lineEndingsAndOffsetsAreStableAcrossChunkSizes() {
        val raw = "\uFEFF第一章\r\n甲\r\n\r乙\r丙\n\r\n丁\r"
        val expected = "第一章\n甲\n\n乙\n丙\n\n丁\n"
        val whole = normalizeOriginalText(raw)
        assertEquals(expected, whole.text)
        assertEquals(raw.length.toLong(), whole.sourceUtf16Length)
        assertEquals(expected.length, whole.normalizedUtf16Length)
        assertArrayEquals(
            TextContentFiles.sha256(expected.toByteArray(Charsets.UTF_16LE)),
            whole.digest,
        )
        assertEquals(raw.indexOf("乙").toLong(), whole.offsets.sourceOffsetAt(expected.indexOf("乙")))
        assertEquals(raw.indexOf("丁").toLong(), whole.offsets.sourceOffsetAt(expected.indexOf("丁")))
        assertEquals(raw.length.toLong(), whole.offsets.sourceOffsetAt(expected.length))

        for (size in listOf(1, 2, 3, 5, raw.length)) {
            val fromChunks = normalizeChunks(raw.chunked(size))
            assertEquals("text size=$size", whole.text, fromChunks.text)
            assertEquals("source length size=$size", whole.sourceUtf16Length, fromChunks.sourceUtf16Length)
            assertEquals("normalized length size=$size", whole.normalizedUtf16Length, fromChunks.normalizedUtf16Length)
            assertEquals("BOM flag size=$size", whole.strippedLeadingBom, fromChunks.strippedLeadingBom)
            assertArrayEquals("digest size=$size", whole.digest, fromChunks.digest)
            for (offset in 0..whole.normalizedUtf16Length) {
                assertEquals(
                    "absolute offset $offset at chunk size $size",
                    whole.offsets.sourceOffsetAt(offset),
                    fromChunks.offsets.sourceOffsetAt(offset),
                )
            }
        }

        // A CR at a chunk boundary is held; the next LF completes one line break, not two.
        val pending = SourceTextNormalizer()
        assertEquals("a", pending.accept("a\r"))
        assertEquals("\nb", pending.accept("\nb"))
        assertEquals("", pending.finish())
        assertEquals(4L, pending.sourceUtf16Length)
        assertEquals(3, pending.normalizedUtf16Length)
        assertEquals("a\nb", normalizeOriginalText("a\r\nb").text)
        assertEquals("a\nb", normalizeOriginalText("a\rb").text)

        // A trailing lone CR is flushed as one LF only at finish.
        val trailing = SourceTextNormalizer()
        assertEquals("x", trailing.accept("x\r"))
        assertEquals("\n", trailing.finish())
        assertEquals(2L, trailing.sourceUtf16Length)
        assertEquals(2, trailing.normalizedUtf16Length)
        assertEquals("x\n", normalizeOriginalText("x\r").text)
    }

    @Test
    fun onlyLeadingBomIsStripped() {
        val withHead = "\uFEFFA\uFEFFB"
        val result = normalizeOriginalText(withHead)
        assertEquals("A\uFEFFB", result.text)
        assertTrue(result.strippedLeadingBom)
        assertEquals(4L, result.sourceUtf16Length)
        assertEquals(3, result.normalizedUtf16Length)
        assertEquals(1L, result.offsets.sourceOffsetAt(0)) // A follows the removed head BOM
        assertEquals(2L, result.offsets.sourceOffsetAt(1)) // internal BOM is preserved
        assertEquals(3L, result.offsets.sourceOffsetAt(2)) // B
        assertEquals(4L, result.offsets.sourceOffsetAt(3)) // end maps to source length

        val withoutHead = normalizeOriginalText("A\uFEFFB")
        assertEquals("A\uFEFFB", withoutHead.text)
        assertFalse(withoutHead.strippedLeadingBom)
        assertEquals(3L, withoutHead.sourceUtf16Length)

        val onlyBom = normalizeOriginalText("\uFEFF")
        assertEquals("", onlyBom.text)
        assertTrue(onlyBom.strippedLeadingBom)
        assertEquals(1L, onlyBom.sourceUtf16Length)
        assertEquals(0, onlyBom.normalizedUtf16Length)
        assertArrayEquals(TextContentFiles.sha256(ByteArray(0)), onlyBom.digest)
        assertEquals(1L, onlyBom.offsets.sourceOffsetAt(0))

        // Empty chunks before the first code unit do not consume the "first character" slot.
        val fromEmpty = normalizeChunks(listOf("", "\uFEFF", "", "A"))
        assertEquals("A", fromEmpty.text)
        assertTrue(fromEmpty.strippedLeadingBom)
        assertEquals(2L, fromEmpty.sourceUtf16Length)
    }
}
