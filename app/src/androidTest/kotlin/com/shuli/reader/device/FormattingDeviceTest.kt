package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.BasicFormatSpec
import com.shuli.reader.data.BasicReadingFormatter
import com.shuli.reader.data.ParagraphRole
import com.shuli.reader.data.ProjectionMode
import com.shuli.reader.data.RawProjectionLine
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.SourceRange
import java.io.File

/**
 * F02 device evidence: on-device basic formatting of the 04 §1 short sample indents ordinary
 * paragraphs exactly once, collapses 100 blank lines and two title blank lines, preserves
 * dialogue/scene/separator lines, keeps original mode indentation and original export bytes
 * unchanged, and is idempotent across format toggles/reopen.
 */
@RunWith(AndroidJUnit4::class)
class FormattingDeviceTest {
    private lateinit var dir: File
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "f02-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun linesOf(source: String): List<RawProjectionLine> {
        val out = ArrayList<RawProjectionLine>()
        var start = 0
        for (line in source.split('\n')) {
            val end = start + line.length
            out += RawProjectionLine(line, SourceRange(start.toLong(), end.toLong()))
            start = end + 1
        }
        return out
    }

    @Test
    fun basicFormatIndentsExactlyOnce() {
        val sample = "\n第6950 章 归途\n\n\n\u3000\u3000雨停了。\n\u3000\u3000她看了一眼 Android 16 的时间。\n"
        val raw = linesOf(sample)
        val basic = BasicReadingFormatter.format(raw, BasicFormatSpec(ProjectionMode.Basic, "\u3000\u3000"))
        assertEquals(3, basic.size)
        assertEquals(ParagraphRole.ChapterTitle, basic[0].role)
        assertEquals("第6950 章 归途", basic[0].text)
        assertEquals("\u3000\u3000雨停了。", basic[1].text)
        assertTrue(basic[1].indentApplied)
        assertEquals(2, basic[1].hiddenIndentChars)
        assertEquals(2, basic[1].text.count { it == '\u3000' })
        assertEquals(1, basic[1].gapBefore)
        assertEquals(2, basic[1].originalBlankLines)
        assertEquals("\u3000\u3000她看了一眼 Android 16 的时间。", basic[2].text)
        assertEquals(0, basic[2].gapBefore)
        assertTrue(basic[2].text.contains("Android 16"))

        // 100 blank lines collapse to no interstitial interval; no blank paragraphs emitted.
        val hundred = "\u3000\u3000甲段。\n" + "\n".repeat(100) + "\u3000\u3000乙段。\n"
        val hundredRaw = linesOf(hundred)
        val hundredBasic = BasicReadingFormatter.format(hundredRaw)
        assertEquals(2, hundredBasic.size)
        assertEquals(0, hundredBasic[1].gapBefore)
        assertEquals(100, hundredBasic[1].originalBlankLines)
        assertEquals("\u3000\u3000乙段。", hundredBasic[1].text)
        assertEquals(2, hundredBasic[1].text.count { it == '\u3000' })

        // Original mode keeps indentation; original export bytes stay unchanged in a real file.
        val original = BasicReadingFormatter.format(raw, BasicFormatSpec(ProjectionMode.Original))
        assertEquals(sample, BasicReadingFormatter.renderOriginal(raw))
        assertEquals(raw.filter { !it.isBlank }.map { it.text }, original.map { it.text })
        val exportFile = File(dir, "original-export.txt")
        exportFile.writeText(BasicReadingFormatter.renderOriginal(raw), Charsets.UTF_8)
        val before = exportFile.readBytes()
        assertFalse(original.any { it.indentApplied || it.hiddenIndentChars > 0 })
        assertEquals("\u3000\u3000乙段。", BasicReadingFormatter.format(hundredRaw, BasicFormatSpec(ProjectionMode.Original))[1].text)

        // Scene break, separator, dialogue and letter/chat lines are never merged.
        val mixed = "正文一。\n\u3000\u3000“独立对白。”\n\n※※※\n\n———\n\n“又一段对白。”\n\n亲爱的朋友：\n　　见字如面。\n（作者留言：明天见。）\n"
        val mixedBasic = BasicReadingFormatter.format(linesOf(mixed))
        assertEquals(
            listOf(
                ParagraphRole.Body,
                ParagraphRole.Dialogue,
                ParagraphRole.SceneBreak,
                ParagraphRole.Separator,
                ParagraphRole.Dialogue,
                ParagraphRole.Body,
                ParagraphRole.Body,
                ParagraphRole.AuthorNote,
            ),
            mixedBasic.map { it.role },
        )
        assertEquals(8, mixedBasic.size)
        assertEquals("\u3000\u3000“独立对白。”", mixedBasic[1].text)
        assertFalse(mixedBasic[1].indentApplied)
        assertEquals(1, mixedBasic[2].gapBefore)
        assertEquals(1, mixedBasic[3].gapBefore)
        assertEquals(1, mixedBasic[4].gapBefore)
        assertEquals(8, mixedBasic.map { it.index }.distinct().size)

        // Idempotent across repeated formatting and Basic -> Original -> Basic toggles.
        val again = BasicReadingFormatter.format(basic.map { RawProjectionLine(it.text, it.sourceRange, it.role) })
        assertEquals(basic.map { it.text }, again.map { it.text })
        assertEquals(basic.map { it.indentApplied }, again.map { it.indentApplied })
        val toggledOriginal = BasicReadingFormatter.format(raw, BasicFormatSpec(ProjectionMode.Original))
        val toggledBack = BasicReadingFormatter.format(toggledOriginal.map { RawProjectionLine(it.text, it.sourceRange, it.role) })
        assertEquals(basic.map { it.text }, toggledBack.map { it.text })
        assertEquals(basic, BasicReadingFormatter.format(raw))
        assertArrayEquals("formatting must not change the original export bytes", before, exportFile.readBytes())
    }
}
