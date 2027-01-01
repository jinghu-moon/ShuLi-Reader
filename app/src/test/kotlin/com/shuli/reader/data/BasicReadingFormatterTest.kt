package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * F02 JVM contract (04 §1 sample): ordinary paragraphs are indented exactly once (their
 * original full-width indentation is hidden, never stacked with the user indent); blank runs
 * collapse and blank lines after a title become one title-body interval; independent
 * dialogue, scene breaks, separators and letter/chat lines are kept as their own lines;
 * original mode keeps original indentation; formatting is idempotent and original export is
 * unchanged.
 */
class BasicReadingFormatterTest {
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

        val title = basic[0]
        assertEquals(ParagraphRole.ChapterTitle, title.role)
        assertEquals("第6950 章 归途", title.text)
        assertFalse(title.indentApplied)
        assertEquals(1, title.originalBlankLines) // leading blank line before the title
        assertEquals(0, title.gapBefore)

        val body1 = basic[1]
        assertEquals(ParagraphRole.Body, body1.role)
        assertEquals("\u3000\u3000雨停了。", body1.text)
        assertTrue(body1.indentApplied)
        assertEquals("two original full-width spaces must be hidden, not stacked", 2, body1.hiddenIndentChars)
        assertEquals(2, body1.originalIndentChars)
        assertEquals("two blank lines after the title collapse to one interval", 1, body1.gapBefore)
        assertEquals(2, body1.originalBlankLines)
        assertEquals(2, body1.text.count { it == '\u3000' })

        val body2 = basic[2]
        assertEquals("\u3000\u3000她看了一眼 Android 16 的时间。", body2.text)
        assertEquals(2, body2.hiddenIndentChars)
        assertTrue(body2.indentApplied)
        assertEquals(0, body2.gapBefore)
        assertEquals(0, body2.originalBlankLines)
        assertEquals("Android 16 spacing is kept", true, body2.text.contains("Android 16"))

        // 100 blank lines between ordinary paragraphs collapse; no blank paragraphs are emitted.
        val hundred = "\u3000\u3000甲段。\n" + "\n".repeat(100) + "\u3000\u3000乙段。\n"
        val hundredRaw = linesOf(hundred)
        assertEquals(true, hundredRaw.count { it.isBlank } >= 99)
        val hundredBasic = BasicReadingFormatter.format(hundredRaw)
        assertEquals(2, hundredBasic.size)
        assertEquals("\u3000\u3000甲段。", hundredBasic[0].text)
        assertEquals("\u3000\u3000乙段。", hundredBasic[1].text)
        assertEquals("100 blank lines must not create extra spacing pages", 0, hundredBasic[1].gapBefore)
        assertEquals(100, hundredBasic[1].originalBlankLines)
        assertEquals(2, hundredBasic[1].hiddenIndentChars)
        assertEquals(2, hundredBasic[1].text.count { it == '\u3000' })

        // Original mode keeps original indentation and blank line counts; no user indent added.
        val original = BasicReadingFormatter.format(hundredRaw, BasicFormatSpec(ProjectionMode.Original))
        assertEquals(2, original.size)
        assertEquals("\u3000\u3000甲段。", original[0].text)
        assertEquals("\u3000\u3000乙段。", original[1].text)
        assertFalse(original[1].indentApplied)
        assertEquals(0, original[1].hiddenIndentChars)
        assertEquals(100, original[1].originalBlankLines)
        assertEquals("original export is unchanged", hundred, BasicReadingFormatter.renderOriginal(hundredRaw))
        // Original export of the 04 §1 sample is byte-for-byte the input.
        assertEquals(sample, BasicReadingFormatter.renderOriginal(raw))

        // Scene breaks, separators, independent dialogue, author note and letter/chat lines are
        // never merged: each stays its own paragraph with at most one preserved interval.
        val mixed = "正文一。\n\u3000\u3000“独立对白。”\n\n※※※\n\n———\n\n“又一段对白。”\n\n亲爱的朋友：\n　　见字如面。\n（作者留言：明天见。）\n"
        val mixedRaw = linesOf(mixed)
        val mixedBasic = BasicReadingFormatter.format(mixedRaw)
        val roles = mixedBasic.map { it.role }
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
            roles,
        )
        assertEquals(8, mixedBasic.size)
        val dialogue = mixedBasic[1]
        assertEquals("\u3000\u3000“独立对白。”", dialogue.text)
        assertFalse(dialogue.indentApplied)
        assertEquals(0, dialogue.hiddenIndentChars)
        val scene = mixedBasic[2]
        assertEquals("※※※", scene.text)
        assertEquals("one interval before a scene break", 1, scene.gapBefore)
        assertFalse(scene.indentApplied)
        val separator = mixedBasic[3]
        assertEquals("———", separator.text)
        assertEquals(1, separator.gapBefore)
        val dialogue2 = mixedBasic[4]
        assertEquals(1, dialogue2.gapBefore)
        // Letter/chat lines stay separate paragraphs and keep their line breaks (never merged).
        assertEquals("亲爱的朋友：", mixedBasic[5].text.trim())
        assertEquals(1, mixedBasic[5].gapBefore) // blank separation around uncertain/dialogue lines preserved
        val letterBody = mixedBasic[6]
        assertEquals("\u3000\u3000见字如面。", letterBody.text) // body line indented once
        assertEquals(0, letterBody.gapBefore)
        assertNotEquals(mixedBasic[5].index, mixedBasic[6].index)
        val note = mixedBasic[7]
        assertEquals(ParagraphRole.AuthorNote, note.role)
        assertEquals("（作者留言：明天见。）", note.text)
        assertEquals(0, note.gapBefore)

        // Idempotent: formatting the Basic output again does not stack indentation.
        val again = BasicReadingFormatter.format(basic.map { RawProjectionLine(it.text, it.sourceRange, it.role) })
        assertEquals(basic.map { it.text }, again.map { it.text })
        assertEquals(basic.map { it.indentApplied }, again.map { it.indentApplied })
        for ((index, paragraph) in again.withIndex()) {
            if (paragraph.role == ParagraphRole.Body) {
                assertEquals("hidden indent must stay at two for paragraph $index", 2, paragraph.hiddenIndentChars)
            }
        }
        val mixedAgain = BasicReadingFormatter.format(mixedBasic.map { RawProjectionLine(it.text, it.sourceRange, it.role) })
        assertEquals(mixedBasic.map { it.text }, mixedAgain.map { it.text })
        assertEquals(mixedBasic.map { it.indentApplied }, mixedAgain.map { it.indentApplied })

        // Toggle Basic -> Original -> Basic returns to the same display text with no accumulation.
        val toggledOriginal = BasicReadingFormatter.format(raw, BasicFormatSpec(ProjectionMode.Original))
        val toggledBack = BasicReadingFormatter.format(toggledOriginal.map { RawProjectionLine(it.text, it.sourceRange, it.role) })
        assertEquals(basic.map { it.text }, toggledBack.map { it.text })
        assertEquals(basic.map { it.role }, toggledBack.map { it.role })
        // Repeated open/format of the same raw input gives identical output.
        assertTrue(basic == BasicReadingFormatter.format(raw))
    }
}
