package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/**
 * I02 JVM contract: malformed bytes inside a stream are visible problems with source byte
 * positions, a valid half sequence at a chunk tail waits for the next chunk, and an unfinished
 * tail at end of input becomes a truncated-tail issue rather than a clean EOF.
 */
class ImportDecodeSessionTest {
    private val gb18030: Charset = Charset.forName("GB18030")

    @Test
    fun decodeFailureIsNotEof() {
        // 1) A real malformed byte inside the stream is reported immediately with absolute position.
        val valid = "AB中文".toByteArray(Charsets.UTF_8)
        val malformed = valid.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte()) + valid.copyOfRange(2, valid.size)
        val session = SourceDecodeSession(Charsets.UTF_8, baseOffset = 3)
        val chunk = session.feed(malformed, endOfInput = false)
        assertEquals(1, chunk.issues.size)
        val issue = chunk.issues.single()
        assertEquals(DecodeIssueKind.MalformedBytes, issue.kind)
        assertEquals(3L + 2L, issue.byteOffset)
        assertEquals(1, issue.byteCount)
        assertEquals(DecodeIssueHandling.Replaced, issue.handling)
        assertFalse(session.truncatedTail)
        val finished = session.finish()
        assertTrue(finished.issues.isEmpty())
        assertEquals("AB\uFFFD中文", chunk.text + finished.text)
        assertEquals(1, session.invalidByteCount)
        // v2 baseline: the platform String decoder silently substitutes; v3 keeps the error visible.
        assertTrue(String(malformed, Charsets.UTF_8).contains('\uFFFD'))
        val whole = decodeAll(malformed, Charsets.UTF_8)
        assertFalse(whole.isClean)
        assertTrue(whole.hasErrors)
        assertFalse(whole.truncatedTail)
        assertEquals(1, whole.issues.single().byteCount)

        // 2) A valid multi-byte character split at the end of a non-final chunk waits, no issue.
        val utf8Text = "甲\n乙"
        val utf8 = utf8Text.toByteArray(Charsets.UTF_8)
        val cut = utf8.size - 1
        val waiting = SourceDecodeSession(Charsets.UTF_8)
        val first = waiting.feed(utf8.copyOfRange(0, cut), endOfInput = false)
        assertTrue(first.issues.isEmpty())
        assertEquals(2, waiting.pendingBytes)
        assertEquals("甲\n", first.text)
        assertFalse(waiting.truncatedTail)
        val rest = waiting.feed(utf8.copyOfRange(cut, utf8.size), endOfInput = true)
        assertTrue(rest.issues.isEmpty())
        assertEquals("乙", rest.text)
        assertEquals(utf8Text, first.text + rest.text)
        assertEquals(0, waiting.pendingBytes)
        assertFalse(waiting.truncatedTail)
        assertTrue(waiting.issues.isEmpty())

        // 3) Declaring the same half sequence finished is a truncated tail, not a clean EOF.
        val cutSession = SourceDecodeSession(Charsets.UTF_8)
        val cutChunk = cutSession.feed(utf8.copyOfRange(0, cut), endOfInput = false)
        assertTrue(cutChunk.issues.isEmpty())
        assertEquals(2, cutSession.pendingBytes)
        val eof = cutSession.finish()
        assertEquals(1, eof.issues.size)
        val tail = eof.issues.single()
        assertEquals(DecodeIssueKind.TruncatedTail, tail.kind)
        assertEquals(4L, tail.byteOffset)
        assertEquals(2, tail.byteCount)
        assertEquals(DecodeIssueHandling.Replaced, tail.handling)
        assertTrue(cutSession.truncatedTail)
        assertEquals(2, cutSession.invalidByteCount)
        assertEquals("甲\n\uFFFD", cutChunk.text + eof.text)

        // 4) GB18030: an internal illegal byte is malformed, a trailing lead byte is truncated.
        val gbBytes = "中文".toByteArray(gb18030)
        val gbBad = gbBytes.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte()) + gbBytes.copyOfRange(2, gbBytes.size)
        val gbSession = SourceDecodeSession(gb18030, baseOffset = 2)
        val gbChunk = gbSession.feed(gbBad, endOfInput = false)
        assertEquals(1, gbChunk.issues.size)
        assertEquals(DecodeIssueKind.MalformedBytes, gbChunk.issues.single().kind)
        assertEquals(4L, gbChunk.issues.single().byteOffset)
        assertFalse(gbSession.truncatedTail)
        assertTrue(gbChunk.text.startsWith("中\uFFFD"))
        assertTrue(gbChunk.text.endsWith("文"))
        val gbEnd = gbSession.finish()
        assertTrue(gbEnd.issues.isEmpty())
        assertFalse(gbSession.truncatedTail)

        val gbCut = gbBytes.copyOfRange(0, 3) // complete 中 plus the lead byte of 文
        val gbCutSession = SourceDecodeSession(gb18030)
        val gbCutChunk = gbCutSession.feed(gbCut, endOfInput = false)
        assertTrue(gbCutChunk.issues.isEmpty())
        assertEquals(1, gbCutSession.pendingBytes)
        assertEquals("中", gbCutChunk.text)
        val gbEof = gbCutSession.finish()
        assertEquals(DecodeIssueKind.TruncatedTail, gbEof.issues.single().kind)
        assertEquals(2L, gbEof.issues.single().byteOffset)
        assertEquals(1, gbEof.issues.single().byteCount)
        assertTrue(gbCutSession.truncatedTail)

        // 5) UTF-16LE: a dangling byte after complete code units waits, then is a truncated tail.
        val le = "A中".toByteArray(Charsets.UTF_16LE) + byteArrayOf(0x2D)
        val leSession = SourceDecodeSession(Charsets.UTF_16LE)
        val leChunk = leSession.feed(le, endOfInput = false)
        assertTrue(leChunk.issues.isEmpty())
        assertEquals("A中", leChunk.text)
        assertEquals(1, leSession.pendingBytes)
        val leEof = leSession.finish()
        assertEquals(DecodeIssueKind.TruncatedTail, leEof.issues.single().kind)
        assertEquals(4L, leEof.issues.single().byteOffset)
        assertEquals(1, leEof.issues.single().byteCount)
        assertTrue(leSession.truncatedTail)

        // 6) A complete stream decodes cleanly and exactly.
        val clean = decodeAll(utf8, Charsets.UTF_8)
        assertTrue(clean.isClean)
        assertFalse(clean.truncatedTail)
        assertEquals(utf8Text, clean.text)
        assertEquals(0, clean.invalidByteCount)
    }

    @Test
    fun lowConfidenceCandidatesShowTestSnippets() {
        val utf8Text = "第一章 测试\n正文内容。\n"
        val utf8 = utf8Text.toByteArray(Charsets.UTF_8)
        val utfCandidates = ImportEncodingCandidates.candidates(utf8, sampleChars = 16)
        assertEquals("UTF-8", utfCandidates.first().charset.name())
        assertEquals(ImportConfidence.Low, utfCandidates.first().confidence)
        assertTrue(utfCandidates.first().sample.startsWith("第一章"))
        assertFalse(utfCandidates.first().sample.startsWith("\uFEFF"))
        assertTrue(utfCandidates.any { it.charset.name() == "GB18030" && it.sample.isNotEmpty() })

        val gbText = "中文正文"
        val gb = gbText.toByteArray(gb18030)
        val gbCandidates = ImportEncodingCandidates.candidates(gb)
        assertEquals("GB18030", gbCandidates.first().charset.name())
        assertEquals(ImportConfidence.Low, gbCandidates.first().confidence)
        assertEquals(gbText, gbCandidates.first().sample)
        val utf8Guess = gbCandidates.first { it.charset.name() == "UTF-8" }
        assertTrue("garbled alternative preview uses replacement for test input", utf8Guess.sample.contains('\uFFFD'))

        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + utf8
        val bomCandidates = ImportEncodingCandidates.candidates(utf8Bom)
        assertEquals(1, bomCandidates.size)
        assertEquals(ImportConfidence.High, bomCandidates.single().confidence)
        assertEquals("UTF-8", bomCandidates.single().charset.name())
        assertTrue(bomCandidates.single().sample.startsWith("第一章"))
        assertFalse(bomCandidates.single().sample.startsWith("\uFEFF"))

        val leText = "第一章 测试\n正文内容\n第二行。\n"
        val le = leText.toByteArray(Charsets.UTF_16LE)
        val leCandidates = ImportEncodingCandidates.candidates(le)
        assertEquals("UTF-16LE", leCandidates.first().charset.name())
        assertEquals(ImportConfidence.Low, leCandidates.first().confidence)
        assertTrue(leCandidates.first().sample.startsWith("第一章"))
        assertTrue(leCandidates.any { it.charset.name() == "UTF-8" })
    }

    @Test
    fun perBookEncodingSelectionRetriesCleanly() {
        val text = "中文正文"
        val gbBytes = text.toByteArray(gb18030)
        val firstAttempt = decodeAll(gbBytes, Charsets.UTF_8)
        assertFalse(firstAttempt.isClean)
        assertTrue(firstAttempt.invalidByteCount > 0)

        val selections = BookEncodingSelections()
        assertNull(selections.selected("book-1"))
        assertNull(selections.retry("book-1", gbBytes))

        selections.select("book-1", gb18030)
        assertEquals(gb18030, selections.selected("book-1"))
        val retried = selections.retry("book-1", gbBytes)
        assertNotNull(retried)
        assertTrue(retried!!.isClean)
        assertEquals(text, retried.text)
        assertFalse(retried.hasErrors)
        // Another book keeps its own (unset) choice.
        assertNull(selections.selected("book-2"))

        selections.select("book-2", Charsets.UTF_8)
        val other = selections.retry("book-2", "中文".toByteArray(Charsets.UTF_8))
        assertNotNull(other)
        assertTrue(other!!.isClean)
        assertEquals("中文", other.text)
        assertEquals(gb18030, selections.selected("book-1"))

        selections.clear("book-1")
        assertNull(selections.selected("book-1"))
        assertNull(selections.retry("book-1", gbBytes))
        assertEquals(Charsets.UTF_8, selections.selected("book-2"))
    }
}
