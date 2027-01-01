package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.BookEncodingSelections
import com.shuli.reader.data.DecodeIssueKind
import com.shuli.reader.data.SourceDecodeSession
import com.shuli.reader.data.decodeAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.nio.charset.Charset

/**
 * I02 device evidence: Android charset decoders distinguish a valid half sequence waiting for
 * more bytes from malformed input and from a truncated tail at declared EOF. Problems carry
 * absolute source byte offsets/counts and stay visible instead of looking like clean EOF;
 * a per-book chosen charset can be retried cleanly.
 */
@RunWith(AndroidJUnit4::class)
class ImportDecodeDeviceTest {
    private lateinit var dir: File
    private val gb18030: Charset = Charset.forName("GB18030")

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "i02-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun decodeFailureIsNotEof() {
        // 1) Real chunked file read: an incomplete final character waits without an issue,
        //    and the continuation completes it with no lost/duplicated first character.
        val text = "甲\n乙"
        val utf8 = text.toByteArray(Charsets.UTF_8)
        val wholeFile = File(dir, "chunked-utf8.txt").apply { writeBytes(utf8) }
        val session = SourceDecodeSession(Charsets.UTF_8)
        val output = StringBuilder()
        var sawPending = false
        val buffer = ByteArray(2)
        FileInputStream(wholeFile).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                val chunk = session.feed(buffer, 0, read, endOfInput = false)
                assertTrue("no issue while waiting for continuation", chunk.issues.isEmpty())
                if (chunk.pendingBytes > 0) sawPending = true
                output.append(chunk.text)
            }
        }
        assertTrue("a 2-byte chunk boundary must leave a pending character", sawPending)
        val finished = session.finish()
        assertTrue(finished.issues.isEmpty())
        output.append(finished.text)
        assertEquals(text, output.toString())
        assertFalse(session.truncatedTail)
        assertTrue(session.issues.isEmpty())

        // 2) Same file minus the final continuation byte: finishing is a visible truncated tail.
        val cutFile = File(dir, "truncated-utf8.txt").apply { writeBytes(utf8.copyOfRange(0, utf8.size - 1)) }
        val cutBytes = cutFile.readBytes()
        val truncated = decodeAll(cutBytes, Charsets.UTF_8)
        assertFalse(truncated.isClean)
        assertEquals(1, truncated.issues.size)
        assertEquals(DecodeIssueKind.TruncatedTail, truncated.issues.single().kind)
        assertEquals(4L, truncated.issues.single().byteOffset)
        assertEquals(2, truncated.issues.single().byteCount)
        assertTrue(truncated.truncatedTail)
        assertEquals(2, truncated.invalidByteCount)
        assertEquals("甲\n\uFFFD", truncated.text)

        // 3) Internal malformed byte: visible immediately with source byte position, not EOF.
        val valid = "AB中文".toByteArray(Charsets.UTF_8)
        val malformed = valid.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte()) + valid.copyOfRange(2, valid.size)
        val badFile = File(dir, "malformed-utf8.txt").apply { writeBytes(malformed) }
        val badSession = SourceDecodeSession(Charsets.UTF_8, baseOffset = 3)
        val badChunk = badSession.feed(badFile.readBytes(), endOfInput = false)
        assertEquals(
            badChunk.issues.joinToString { "${it.kind}@${it.byteOffset}+${it.byteCount}" },
            1,
            badChunk.issues.size,
        )
        assertEquals(DecodeIssueKind.MalformedBytes, badChunk.issues.single().kind)
        assertEquals(5L, badChunk.issues.single().byteOffset)
        assertEquals(1, badChunk.issues.single().byteCount)
        assertFalse(badSession.truncatedTail)
        val badFinish = badSession.finish()
        assertTrue(badFinish.issues.isEmpty())
        assertEquals("AB\uFFFD中文", badChunk.text + badFinish.text)
        // v2 replacement-character baseline still exists in the platform decoder.
        assertTrue(String(malformed, Charsets.UTF_8).contains('\uFFFD'))
        // v3 records the error explicitly rather than treating the decode as clean EOF.
        assertTrue(decodeAll(malformed, Charsets.UTF_8).hasErrors)

        // 4) Android's GB18030 decoder: internal illegal byte and a trailing incomplete lead.
        val gbText = "中文"
        val gbBytes = gbText.toByteArray(gb18030)
        assertEquals(gbText, decodeAll(gbBytes, gb18030).text)
        assertTrue(decodeAll(gbBytes, gb18030).isClean)
        val gbBad = gbBytes.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte()) + gbBytes.copyOfRange(2, gbBytes.size)
        val gbBadSession = SourceDecodeSession(gb18030, baseOffset = 2)
        val gbBadChunk = gbBadSession.feed(gbBad, endOfInput = false)
        assertEquals(DecodeIssueKind.MalformedBytes, gbBadChunk.issues.single().kind)
        assertEquals(4L, gbBadChunk.issues.single().byteOffset)
        assertTrue(gbBadChunk.text.startsWith("中\uFFFD"))
        assertTrue(gbBadChunk.text.endsWith("文"))
        assertTrue(gbBadSession.finish().issues.isEmpty())
        assertFalse(gbBadSession.truncatedTail)
        val gbCut = gbBytes.copyOfRange(0, 3)
        val gbCutSession = SourceDecodeSession(gb18030)
        val gbCutChunk = gbCutSession.feed(gbCut, endOfInput = false)
        assertTrue(gbCutChunk.issues.isEmpty())
        assertEquals("中", gbCutChunk.text)
        assertEquals(1, gbCutSession.pendingBytes)
        val gbEof = gbCutSession.finish()
        assertEquals(DecodeIssueKind.TruncatedTail, gbEof.issues.single().kind)
        assertEquals(2L, gbEof.issues.single().byteOffset)
        assertTrue(gbCutSession.truncatedTail)

        // 5) Android UTF-16LE: dangling byte waits then is a truncated tail at declared EOF.
        val le = "A中".toByteArray(Charsets.UTF_16LE) + byteArrayOf(0x2D)
        val leSession = SourceDecodeSession(Charsets.UTF_16LE)
        val leChunk = leSession.feed(le, endOfInput = false)
        assertTrue(leChunk.issues.isEmpty())
        assertEquals("A中", leChunk.text)
        assertEquals(1, leSession.pendingBytes)
        val leEof = leSession.finish()
        assertEquals(DecodeIssueKind.TruncatedTail, leEof.issues.single().kind)
        assertEquals(4L, leEof.issues.single().byteOffset)
        assertTrue(leSession.truncatedTail)

        // 6) Per-book charset selection retries the same bytes cleanly.
        val wrong = decodeAll(gbBytes, Charsets.UTF_8)
        assertFalse(wrong.isClean)
        assertTrue(wrong.hasErrors)
        val selections = BookEncodingSelections()
        assertNull(selections.retry("device-book", gbBytes))
        selections.select("device-book", gb18030)
        val retried = selections.retry("device-book", gbBytes)
        assertNotNull(retried)
        assertTrue(retried!!.isClean)
        assertEquals(gbText, retried.text)
        assertEquals(gb18030, selections.selected("device-book"))
        assertNull(selections.selected("other-book"))
    }
}
