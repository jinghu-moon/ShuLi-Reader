package com.shuli.reader.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import reader.layout.TextContentFiles
import reader.layout.TextSnapshot
import java.io.File
import java.nio.charset.Charset

/**
 * O01 JVM contract (`exportSnapshotIsByteStable`): one pinned immutable revision exports either
 * the semantic original text or the reading version; the reading version leaves real titles
 * unindented, applies the two-cell indent exactly once to body paragraphs, preserves dialogue,
 * scene breaks, separators and author notes, collapses double blank lines, keeps LF or converts
 * to CRLF, never emits virtual C04 section titles, falls back completely to UTF-8 when the
 * requested charset cannot encode a character, and reads the pinned TextSnapshot in bounded
 * windows — a re-chapter/new revision published during the export cannot mix into its bytes.
 */
class TxtExportGoldenTest {
    private val source =
        "第一章 山桥灯火\n\n\n" +
            "\u3000\u3000第一段正文，含双空行后段落。\n" +
            "  第二段缩进两个空格。\n" +
            "\t第三段Tab缩进。\n" +
            "\u3000“你好。”\n" +
            "※※※\n" +
            "（作者的话：感谢阅读，番外稍后更新。）\n\n" +
            "第二章 江面归舟\n\n" +
            "\u3000\u3000尾段正文👩\u200D🚀，含表情与双空行。\n\n\n"

    private val readingGolden =
        "第一章 山桥灯火\n\n" +
            "\u3000\u3000第一段正文，含双空行后段落。\n" +
            "\u3000\u3000第二段缩进两个空格。\n" +
            "\u3000\u3000第三段Tab缩进。\n" +
            "\u3000“你好。”\n\n" +
            "※※※\n\n" +
            "（作者的话：感谢阅读，番外稍后更新。）\n\n" +
            "第二章 江面归舟\n\n" +
            "\u3000\u3000尾段正文👩\u200D🚀，含表情与双空行。\n"

    private val secondStart = source.indexOf("第二章 江面归舟").toLong()

    private val structure = TxtExportStructure(
        structureId = "st-1",
        chapters = listOf(
            TxtExportChapter(
                chapterId = "c1", title = "第一章 山桥灯火", start = 0L, endExclusive = secondStart,
                headingStart = 0L, headingEndExclusive = 8L,
            ),
            TxtExportChapter(
                chapterId = "c2", title = "第二章 江面归舟", start = secondStart, endExclusive = source.length.toLong(),
                headingStart = secondStart, headingEndExclusive = secondStart + 8L,
            ),
        ),
    )

    private fun contentFile(text: String): File {
        val file = File.createTempFile("shuli-o01-", ".slb3").also { it.deleteOnExit() }
        TextContentFiles.write(file, text, ByteArray(32) { (it * 3 + 1).toByte() })
        return file
    }

    private class TrackingSnapshot(
        private val delegate: TextSnapshot,
        private val onFirstRead: () -> Unit,
    ) : TextSnapshot {
        var reads: Int = 0
            private set
        override val revisionId: String get() = delegate.revisionId
        override val readableEnd: Long get() = delegate.readableEnd
        override val sealed: Boolean get() = delegate.sealed
        override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
            val n = delegate.readInto(start, dest, offset, count)
            reads++
            if (reads == 1) onFirstRead()
            return n
        }
        override fun close() = delegate.close()
    }

    @Test
    fun exportSnapshotIsByteStable() = runBlocking {
        val content = contentFile(source)
        val rev = "rev-golden"

        // 1. READING LF golden: real titles unindented, body indented exactly once, dialogue /
        //    scene break / author note preserved, double blank lines collapsed.
        val readingSink = ByteArrayTxtExportSinkFactory()
        val readingResult = TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            expectedRevisionId = rev,
            structure = structure,
            options = TxtExportOptions(
                version = TxtExportVersion.READING,
                charsetName = "UTF-8",
                newline = TxtExportNewline.LF,
                windowChars = 23,
            ),
            sinkFactory = readingSink,
        )
        val readingBytes = readingSink.lastSink!!.toByteArray()
        assertArrayEquals("reading golden bytes", readingGolden.toByteArray(Charsets.UTF_8), readingBytes)
        assertEquals(readingBytes.size.toLong(), readingResult.bytesWritten)
        assertEquals(rev, readingResult.revisionId)
        assertEquals("st-1", readingResult.structureId)
        assertEquals(TxtExportVersion.READING, readingResult.version)
        assertEquals("UTF-8", readingResult.charsetUsed)
        assertFalse(readingResult.fallbackToUtf8)
        assertEquals(TxtExportNewline.LF, readingResult.newlineUsed)
        assertEquals("all source chars read once", source.length.toLong(), readingResult.charsRead)
        assertTrue("bounded windows are actually used: ${readingResult.readCalls}", readingResult.readCalls > 1)
        assertTrue("max request bounded by windowChars: ${readingResult.maxRequest}", readingResult.maxRequest <= 23)
        assertEquals(1, readingSink.attempts)
        assertEquals(0, readingResult.virtualHeadingsSkipped)
        assertFalse(readingGolden.contains("\n\n\n"))

        // 2. ORIGINAL LF golden: exact semantic source text (whitespace/indentation/blanks kept),
        //    no title indentation rules and no BOM (semantic text, not raw-byte restoration).
        val originalSink = ByteArrayTxtExportSinkFactory()
        val originalResult = TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            expectedRevisionId = rev,
            structure = structure,
            options = TxtExportOptions(
                version = TxtExportVersion.ORIGINAL,
                charsetName = "UTF-8",
                newline = TxtExportNewline.LF,
                windowChars = 17,
            ),
            sinkFactory = originalSink,
        )
        val originalBytes = originalSink.lastSink!!.toByteArray()
        assertArrayEquals("original golden bytes", source.toByteArray(Charsets.UTF_8), originalBytes)
        assertFalse("no UTF-8 BOM invented", originalBytes.size >= 3 && originalBytes[0] == 0xEF.toByte() &&
            originalBytes[1] == 0xBB.toByte() && originalBytes[2] == 0xBF.toByte())
        assertEquals(source.length.toLong(), originalResult.charsRead)
        assertEquals(originalBytes.size.toLong(), originalResult.bytesWritten)
        assertTrue(originalResult.readCalls > 1)
        assertTrue(originalResult.maxRequest <= 17)
        assertEquals(TxtExportNewline.LF, originalResult.newlineUsed)
        assertEquals(0, originalResult.virtualHeadingsSkipped)

        // 3. CRLF conversion applies uniformly to both versions (bytes, not just summary text).
        val crlfReadingSink = ByteArrayTxtExportSinkFactory()
        TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            rev, structure,
            TxtExportOptions(TxtExportVersion.READING, "UTF-8", TxtExportNewline.CRLF, windowChars = 19),
            crlfReadingSink,
        )
        val crlfReading = readingGolden.replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
        assertArrayEquals(crlfReading, crlfReadingSink.lastSink!!.toByteArray())
        val crlfOriginalSink = ByteArrayTxtExportSinkFactory()
        TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            rev, structure,
            TxtExportOptions(TxtExportVersion.ORIGINAL, "UTF-8", TxtExportNewline.CRLF, windowChars = 19),
            crlfOriginalSink,
        )
        assertArrayEquals(source.replace("\n", "\r\n").toByteArray(Charsets.UTF_8), crlfOriginalSink.lastSink!!.toByteArray())

        // 4. UTF-16LE encodes the same characters without a BOM and without fallback.
        val utf16Sink = ByteArrayTxtExportSinkFactory()
        val utf16Result = TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            rev, structure,
            TxtExportOptions(TxtExportVersion.READING, "UTF-16LE", TxtExportNewline.LF, windowChars = 31),
            utf16Sink,
        )
        assertArrayEquals(readingGolden.toByteArray(Charsets.UTF_16LE), utf16Sink.lastSink!!.toByteArray())
        assertFalse(utf16Result.fallbackToUtf8)
        assertEquals("UTF-16LE", utf16Result.charsetUsed)
        assertEquals(1, utf16Sink.attempts)

        // 5. GBK cannot encode the ZWJ emoji: the whole output falls back to UTF-8 on a fresh sink.
        val gbkSink = ByteArrayTxtExportSinkFactory()
        val gbkResult = TxtExporter.export(
            { TextContentFiles.open(content, rev) },
            rev, structure,
            TxtExportOptions(TxtExportVersion.ORIGINAL, "GBK", TxtExportNewline.LF, windowChars = 21),
            gbkSink,
        )
        assertTrue("GBK with emoji must report the UTF-8 fallback", gbkResult.fallbackToUtf8)
        assertEquals("UTF-8", gbkResult.charsetUsed)
        assertEquals(2, gbkSink.attempts)
        assertArrayEquals("fallback output is the complete UTF-8 golden", source.toByteArray(Charsets.UTF_8), gbkSink.lastSink!!.toByteArray())

        // 6. A text fully representable in GBK is exported in GBK with no fallback.
        val gbkText = "第一章 测试\n正文内容。\n"
        val gbkContent = contentFile(gbkText)
        val gbkStructure = TxtExportStructure(
            "st-gbk",
            listOf(TxtExportChapter("c1", "第一章 测试", 0L, gbkText.length.toLong(), 0L, 5L)),
        )
        val gbkOkSink = ByteArrayTxtExportSinkFactory()
        val gbkOk = TxtExporter.export(
            { TextContentFiles.open(gbkContent, "rev-gbk") },
            "rev-gbk", gbkStructure,
            TxtExportOptions(TxtExportVersion.READING, "GBK", TxtExportNewline.LF, windowChars = 8),
            gbkOkSink,
        )
        val gbkGolden = "第一章 测试\n\n\u3000\u3000正文内容。\n".toByteArray(Charset.forName("GBK"))
        assertArrayEquals(gbkGolden, gbkOkSink.lastSink!!.toByteArray())
        assertFalse(gbkOk.fallbackToUtf8)
        assertEquals("GBK", gbkOk.charsetUsed)
        assertEquals(1, gbkOkSink.attempts)

        // 7. C04 virtual sections: no virtual title is ever inserted into READING or ORIGINAL.
        val noTocText = "\u3000\u3000第一段内容。\n\n\u3000\u3000第二段内容。\n\u3000\u3000第三段内容。\n"
        val decision = NoTocFallback.decide(
            headingsFound = 0, sealed = true, textLength = noTocText.length.toLong(),
            requestedMode = NoTocMode.Sections, sectionTargetChars = 10, text = noTocText,
        )
        assertTrue("fallback sections are virtual", decision.sections.isNotEmpty() && decision.sections.all { it.virtual })
        val virtualStructure = TxtExportStructure(
            "st-virtual",
            decision.sections.mapIndexed { i, s ->
                TxtExportChapter(
                    chapterId = "v${i + 1}", title = "第${i + 1}节", start = s.range.start,
                    endExclusive = s.range.endExclusive, virtual = s.virtual,
                )
            },
        )
        val virtualContent = contentFile(noTocText)
        val virtualReadingSink = ByteArrayTxtExportSinkFactory()
        val virtualReading = TxtExporter.export(
            { TextContentFiles.open(virtualContent, "rev-virtual") },
            "rev-virtual", virtualStructure,
            TxtExportOptions(TxtExportVersion.READING, "UTF-8", windowChars = 7),
            virtualReadingSink,
        )
        val virtualReadingGolden = "\u3000\u3000第一段内容。\n\u3000\u3000第二段内容。\n\u3000\u3000第三段内容。\n"
        val virtualReadingText = String(virtualReadingSink.lastSink!!.toByteArray(), Charsets.UTF_8)
        assertEquals(virtualReadingGolden, virtualReadingText)
        assertEquals(decision.sections.size, virtualReading.virtualHeadingsSkipped)
        assertFalse("no virtual section title leaks into reading export", virtualReadingText.contains("节"))
        val virtualOriginalSink = ByteArrayTxtExportSinkFactory()
        TxtExporter.export(
            { TextContentFiles.open(virtualContent, "rev-virtual") },
            "rev-virtual", virtualStructure,
            TxtExportOptions(TxtExportVersion.ORIGINAL, "UTF-8", windowChars = 7),
            virtualOriginalSink,
        )
        assertArrayEquals(noTocText.toByteArray(Charsets.UTF_8), virtualOriginalSink.lastSink!!.toByteArray())
        assertFalse("no virtual section title leaks into original export", String(virtualOriginalSink.lastSink!!.toByteArray(), Charsets.UTF_8).contains("节"))

        // 8. Pinned revision/structure: a new revision and re-chapter published right after the
        //    first snapshot window cannot change or mix into the in-flight export.
        val pinContent = contentFile(source)
        var liveRevision = rev
        var liveText = source
        var liveStructureId = structure.structureId
        var tracking: TrackingSnapshot? = null
        val pinSink = ByteArrayTxtExportSinkFactory()
        val pinResult = TxtExporter.export(
            {
                TrackingSnapshot(TextContentFiles.open(pinContent, rev)) {
                    liveRevision = "rev-new"
                    liveText = source + "第三章 新增\n新增内容。\n"
                    liveStructureId = "st-2"
                }.also { tracking = it }
            },
            expectedRevisionId = rev,
            structure = structure,
            options = TxtExportOptions(TxtExportVersion.READING, "UTF-8", windowChars = 23),
            sinkFactory = pinSink,
        )
        assertArrayEquals("bytes stay the pinned golden", readingGolden.toByteArray(Charsets.UTF_8), pinSink.lastSink!!.toByteArray())
        assertEquals(rev, pinResult.revisionId)
        assertEquals("st-1", pinResult.structureId)
        assertEquals("rev-new", liveRevision)
        assertTrue(liveText.contains("新增内容"))
        assertEquals("st-2", liveStructureId)
        assertTrue("snapshot was actually read in several windows", (tracking?.reads ?: 0) > 1)
        assertFalse(String(pinSink.lastSink!!.toByteArray(), Charsets.UTF_8).contains("新增内容"))
        assertFalse(String(pinSink.lastSink!!.toByteArray(), Charsets.UTF_8).contains("第三章 新增"))

        // 9. A snapshot of any other revision is rejected rather than silently exported.
        try {
            TxtExporter.export(
                { TextContentFiles.open(pinContent, rev) },
                expectedRevisionId = "another-revision",
                structure = structure,
                options = TxtExportOptions(),
                sinkFactory = ByteArrayTxtExportSinkFactory(),
            )
            fail("mismatched snapshot revision must be rejected")
        } catch (e: IllegalArgumentException) {
            assertTrue("message names the revision mismatch: ${e.message}", e.message?.contains("revision") == true)
        }

        println(
            "[O01] readingBytes=${readingBytes.size} originalBytes=${originalBytes.size} " +
                "readingReads=${readingResult.readCalls} originalReads=${originalResult.readCalls} " +
                "gbkFallback=${gbkResult.fallbackToUtf8} gbkCharset=${gbkResult.charsetUsed} " +
                "virtualSkipped=${virtualReading.virtualHeadingsSkipped} pinned=${pinResult.revisionId}",
        )
    }
}
