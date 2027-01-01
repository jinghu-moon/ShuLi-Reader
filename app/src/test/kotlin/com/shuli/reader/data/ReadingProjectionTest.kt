package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.SourceRange

/**
 * F01 JVM contract: the reading cursor emits immutable paragraph events with role, source
 * range, mapping and wrap hints. A chunk boundary never invents a paragraph end; reusing the
 * input buffer cannot rewrite earlier events; an open tail gets no closed event until more
 * input or finish arrives. Roles distinguish title, body, dialogue, scene break, author note
 * and separator.
 */
class ReadingProjectionTest {
    private class Recorder {
        val events = ArrayList<ProjectionEvent>()
        val opened = ArrayList<ParagraphOpenedEvent>()
        val content = ArrayList<ParagraphContentEvent>()
        val closed = ArrayList<ParagraphMeta>()
        fun onEvent(event: ProjectionEvent) {
            events += event
            when (event) {
                is ParagraphOpenedEvent -> opened += event
                is ParagraphContentEvent -> content += event
                is ParagraphClosedEvent -> closed += event.meta
            }
        }
    }

    @Test
    fun cursorDoesNotInventParagraphEnd() {
        val rec = Recorder()
        val cursor = ReadingCursor(rec::onEvent)
        val buffer = CharArray(512)

        // First chunk ends at a fragment boundary with no LF: opened + content, never closed.
        "第一段正文".toCharArray().copyInto(buffer, 0)
        assertEquals(5, cursor.feed(buffer, 0, 5, 100L))
        assertEquals(1, rec.opened.size)
        assertEquals(1, rec.content.size)
        assertTrue("a chunk boundary must not emit ParagraphClosed", rec.closed.isEmpty())
        assertEquals("第一段正文", rec.content[0].text)
        assertEquals(0, rec.content[0].projectedStart)
        assertEquals(100L, rec.content[0].sourceStart)
        assertEquals(105L, rec.content[0].sourceEnd)
        assertEquals(ParagraphRole.Body, rec.content[0].role)

        // Reuse the buffer with different content: earlier emitted events stay immutable.
        "XYZXYZ".toCharArray().copyInto(buffer, 0)
        assertEquals("第一段正文", rec.content[0].text)
        assertEquals("XYZXYZ", String(buffer, 0, 6))
        assertTrue(rec.closed.isEmpty())
        assertEquals(1, rec.opened.size)

        // The continuation closes the paragraph only when LF arrives.
        "继续。\n".toCharArray().copyInto(buffer, 0)
        cursor.feed(buffer, 0, 4, 105L)
        assertEquals(1, rec.closed.size)
        val first = rec.closed[0]
        assertEquals(0L, first.paragraphId)
        assertEquals("第一段正文继续。", first.text)
        assertEquals(ParagraphRole.Body, first.role)
        assertEquals(SourceRange(100L, 108L), first.sourceRange)
        assertEquals(listOf(SourceMapRun(0, 8, 100L)), first.mapping)
        assertEquals(2, rec.content.size)
        assertEquals("继续。", rec.content[1].text)
        assertEquals(5, rec.content[1].projectedStart)
        assertEquals(105L, rec.content[1].sourceStart)
        assertEquals(108L, rec.content[1].sourceEnd)
        val hints = first.wrapHints
        assertEquals(9, hints.size)
        assertEquals(BreakHint.Hard, hints[0])
        assertEquals(BreakHint.Hard, hints[8])
        assertEquals(BreakHint.NoBreak, hints[7]) // before closing 。
        assertEquals(BreakHint.Soft, hints[1]) // between CJK chars
        assertEquals(BreakHint.Soft, hints[4]) // between two CJK body chars

        // Second paragraph: partial chunks stay open; finish (sealed) closes it.
        "第二段".toCharArray().copyInto(buffer, 0)
        cursor.feed(buffer, 0, 3, 109L)
        assertEquals(2, rec.opened.size)
        assertTrue(rec.closed.size == 1)
        "尾巴".toCharArray().copyInto(buffer, 0)
        cursor.feed(buffer, 0, 2, 112L)
        assertTrue("open tail must not close before finish", rec.closed.size == 1)
        cursor.finish(114L)
        assertEquals(2, rec.closed.size)
        val second = rec.closed[1]
        assertEquals(1L, second.paragraphId)
        assertEquals("第二段尾巴", second.text)
        assertEquals(SourceRange(109L, 114L), second.sourceRange)
        assertEquals(listOf(SourceMapRun(0, 5, 109L)), second.mapping)

        // Finishing an empty cursor emits nothing.
        val emptyRec = Recorder()
        val emptyCursor = ReadingCursor(emptyRec::onEvent)
        emptyCursor.finish(0L)
        assertTrue(emptyRec.events.isEmpty())

        // Roles + chunked source: title, body, dialogue, scene break, author note, separator.
        val rolesRec = Recorder()
        val roles = ReadingCursor(rolesRec::onEvent)
        val source = "第1章 起风\n正文一句。\n“对白。”\n※※※\n（作者留言：明天见。）\n———\n"
        val chars = source.toCharArray()
        var pos = 0
        while (pos < chars.size) {
            val n = minOf(7, chars.size - pos)
            assertEquals(n, roles.feed(chars, pos, n, pos.toLong()))
            pos += n
        }
        roles.finish(chars.size.toLong())
        assertEquals(6, rolesRec.opened.size)
        assertEquals(
            listOf(
                ParagraphRole.ChapterTitle,
                ParagraphRole.Body,
                ParagraphRole.Dialogue,
                ParagraphRole.SceneBreak,
                ParagraphRole.AuthorNote,
                ParagraphRole.Separator,
            ),
            rolesRec.closed.map { it.role },
        )
        assertEquals(
            listOf(
                "第1章 起风",
                "正文一句。",
                "“对白。”",
                "※※※",
                "（作者留言：明天见。）",
                "———",
            ),
            rolesRec.closed.map { it.text },
        )
        for (meta in rolesRec.closed) {
            assertEquals(meta.text.length + 1, meta.wrapHints.size)
            assertEquals(BreakHint.Hard, meta.wrapHints.first())
            assertEquals(BreakHint.Hard, meta.wrapHints.last())
            assertEquals(listOf(SourceMapRun(0, meta.text.length, meta.sourceRange.start)), meta.mapping)
        }
        val dialogue = rolesRec.closed[2]
        assertEquals(BreakHint.NoBreak, dialogue.wrapHints[1]) // after opening “
        assertEquals(BreakHint.NoBreak, dialogue.wrapHints[3]) // before 。
        assertEquals(BreakHint.NoBreak, dialogue.wrapHints[4]) // before closing ”
        // Emoji sequence is not split by a soft break inside the surrogate pair / ZWJ sequence.
        val emoji = ParagraphProjection.wrapHints("甲👩‍🚀乙")
        assertEquals(8, emoji.size) // 甲(1)+👩(2)+ZWJ(1)+🚀(2)+乙(1)=7 code units → 8 hints
        assertEquals(BreakHint.Soft, emoji[1]) // before the emoji cluster
        assertEquals(BreakHint.NoBreak, emoji[2]) // between high/low surrogate of 👩
        assertEquals(BreakHint.NoBreak, emoji[3]) // after 👩 before ZWJ
        assertEquals(BreakHint.NoBreak, emoji[4]) // after ZWJ before 🚀
        assertEquals(BreakHint.NoBreak, emoji[5]) // between surrogates of 🚀
        assertEquals(BreakHint.Soft, emoji[6]) // after the emoji cluster, before 乙
    }
}
