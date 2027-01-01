package com.shuli.reader.data

import reader.layout.SourceRange

enum class ParagraphRole {
    ChapterTitle,
    Body,
    Dialogue,
    SceneBreak,
    AuthorNote,
    Separator,
}

enum class BreakHint { NoBreak, Soft, Hard }

/** F01 projected offset -> original source offset mapping run (1:1 for the cursor). */
data class SourceMapRun(
    val projectedStart: Int,
    val projectedLength: Int,
    val sourceStart: Long,
)

data class ParagraphMeta(
    val paragraphId: Long,
    val role: ParagraphRole,
    val text: String,
    val sourceRange: SourceRange,
    val mapping: List<SourceMapRun>,
    val wrapHints: List<BreakHint>,
)

sealed interface ProjectionEvent {
    val paragraphId: Long
}

data class ParagraphOpenedEvent(
    override val paragraphId: Long,
    val sourceStart: Long,
    val role: ParagraphRole,
) : ProjectionEvent

data class ParagraphContentEvent(
    override val paragraphId: Long,
    val role: ParagraphRole,
    val projectedStart: Int,
    val sourceStart: Long,
    val sourceEnd: Long,
    val text: String,
) : ProjectionEvent

data class ParagraphClosedEvent(
    override val paragraphId: Long,
    val meta: ParagraphMeta,
) : ProjectionEvent

/**
 * F01 reading cursor. It consumes physical text chunks and emits immutable paragraph events.
 * A paragraph ends only on an explicit LF in the input or on [finish] (sealed input); a chunk
 * boundary never invents a paragraph end. Emitted event text is copied, so reusing the input
 * buffer afterwards cannot rewrite earlier results. Open-tail paragraphs publish their opened
 * and content events but no closed event until more input or finish arrives.
 */
class ReadingCursor(
    private val onEvent: (ProjectionEvent) -> Unit,
) {
    private val text = StringBuilder()
    private var paragraphId: Long? = null
    private var paragraphStart = 0L
    private var nextId = 0L
    private var expectedSource: Long? = null
    private var finished = false

    val openParagraphId: Long? get() = paragraphId

    /** Consumes [length] code units; returns the number of code units accepted. */
    fun feed(buffer: CharArray, offset: Int, length: Int, sourceStart: Long): Int {
        check(!finished) { "ReadingCursor is finished" }
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length) {
            "Invalid feed range offset=$offset length=$length size=${buffer.size}"
        }
        val expected = expectedSource
        if (expected != null) {
            require(expected == sourceStart) {
                "Source positions must be contiguous: expected $expected, got $sourceStart"
            }
        }
        var i = 0
        var segmentStart = 0
        var segmentSource = sourceStart
        while (i < length) {
            val c = buffer[offset + i]
            if (c == '\n') {
                if (i > segmentStart) {
                    emitSegment(buffer, offset + segmentStart, i - segmentStart, segmentSource)
                }
                closeParagraph(sourceStart + i.toLong())
                segmentStart = i + 1
                segmentSource = sourceStart + i + 1L
            }
            i += 1
        }
        if (i > segmentStart) {
            emitSegment(buffer, offset + segmentStart, i - segmentStart, segmentSource)
        }
        expectedSource = sourceStart + length.toLong()
        return length
    }

    /** Seals the input: closes any open paragraph that was not terminated by LF. */
    fun finish(endSourceOffset: Long) {
        if (finished) return
        finished = true
        val start = paragraphStart
        if (paragraphId != null) {
            if (endSourceOffset < start + text.length.toLong()) {
                throw IllegalArgumentException(
                    "finish($endSourceOffset) precedes paragraph content end ${start + text.length}",
                )
            }
            closeParagraph(endSourceOffset)
        }
    }

    private fun emitSegment(buffer: CharArray, offset: Int, length: Int, sourceStart: Long) {
        val newlyOpened = paragraphId == null
        if (newlyOpened) {
            val id = nextId
            nextId += 1L
            paragraphId = id
            paragraphStart = sourceStart
            text.setLength(0)
        }
        val id = paragraphId ?: error("Paragraph not opened")
        val projectedStart = text.length
        text.append(buffer, offset, length)
        val role = ParagraphProjection.classify(text.toString())
        if (newlyOpened) onEvent(ParagraphOpenedEvent(id, sourceStart, role))
        onEvent(
            ParagraphContentEvent(
                paragraphId = id,
                role = role,
                projectedStart = projectedStart,
                sourceStart = sourceStart,
                sourceEnd = sourceStart + length.toLong(),
                text = String(buffer, offset, length),
            ),
        )
    }

    private fun closeParagraph(endExclusive: Long) {
        val id = paragraphId ?: return
        val content = text.toString()
        val start = paragraphStart
        paragraphId = null
        text.setLength(0)
        onEvent(
            ParagraphClosedEvent(
                paragraphId = id,
                meta = ParagraphMeta(
                    paragraphId = id,
                    role = ParagraphProjection.classify(content),
                    text = content,
                    sourceRange = SourceRange(start, endExclusive),
                    mapping = listOf(SourceMapRun(0, content.length, start)),
                    wrapHints = ParagraphProjection.wrapHints(content),
                ),
            ),
        )
    }
}

/** F01 role classification and break-hint computation shared by the cursor and tests. */
object ParagraphProjection {
    private val SPECIAL_TITLES = listOf("序章", "序言", "楔子", "引子", "前言", "后记", "尾声", "终章", "番外", "大结局")
    private val OPENING_QUOTES = "“「『‘\""
    private val CLOSING_PUNCTUATION = "。，、；：！？）】》」』”’…,.!?;:)]}"
    private val OPENING_PUNCTUATION = "（【《「『“‘([{"
    private val SEPARATOR_CHARS = "-—─=_*~·.。…"
    private val SCENE_CHARS = "※◇◆☆★"
    private val AUTHOR_MARKERS = listOf("（作者", "(作者", "作者留言", "作者的话", "作者有话说", "ps:", "ps：", "PS:", "PS：")

    fun classifyChars(buf: CharArray, length: Int): ParagraphRole =
        classify(String(buf, 0, length))

    fun classify(text: String): ParagraphRole {
        val trimmed = trimTrimmable(text)
        if (trimmed.isEmpty()) return ParagraphRole.Body
        if (isChapterTitle(trimmed)) return ParagraphRole.ChapterTitle
        if (isSeparator(trimmed)) return ParagraphRole.Separator
        if (isSceneBreak(trimmed)) return ParagraphRole.SceneBreak
        if (isAuthorNote(trimmed)) return ParagraphRole.AuthorNote
        if (trimmed.first() in OPENING_QUOTES) return ParagraphRole.Dialogue
        return ParagraphRole.Body
    }

    private fun isChapterTitle(trimmed: String): Boolean {
        if (trimmed.length > 40) return false
        if (trimmed.startsWith("第")) {
            var i = 1
            while (i < trimmed.length && (trimmed[i] == ' ' || trimmed[i] == '\u3000' || trimmed[i] == '\u00A0' || trimmed[i] == '\t')) i++
            val start = i
            while (i < trimmed.length && (trimmed[i] in '0'..'9' || trimmed[i] in "零〇一二两三四五六七八九十百千０１２３４５６７８９")) i++
            if (i == start) return false
            while (i < trimmed.length && (trimmed[i] == ' ' || trimmed[i] == '\u3000' || trimmed[i] == '\u00A0' || trimmed[i] == '\t')) i++
            if (i >= trimmed.length || trimmed[i] !in "章节回卷集部篇") return false
            val after = i + 1
            if (after >= trimmed.length) return true
            return !(trimmed.endsWith("。") || trimmed.endsWith("."))
        }
        return SPECIAL_TITLES.any { trimmed.startsWith(it) }
    }

    private fun isSeparator(trimmed: String): Boolean {
        val compact = trimmed.filterNot { it.isWhitespace() }
        return compact.length >= 3 && compact.all { it in SEPARATOR_CHARS }
    }

    private fun isSceneBreak(trimmed: String): Boolean {
        val compact = trimmed.filterNot { it.isWhitespace() }
        return compact.length >= 2 && compact.all { it in SCENE_CHARS }
    }

    private fun isAuthorNote(trimmed: String): Boolean {
        val lower = trimmed.lowercase()
        if (AUTHOR_MARKERS.any { lower.startsWith(it.lowercase()) }) return true
        return trimmed.startsWith("（") && trimmed.contains("作者")
    }

    private fun trimTrimmable(text: String): String {
        var s = 0
        var e = text.length
        while (s < e && (text[s] == ' ' || text[s] == '\u3000' || text[s] == '\u00A0' || text[s] == '\t' || text[s] == '\uFEFF')) s++
        while (e > s && (text[e - 1] == ' ' || text[e - 1] == '\u3000' || text[e - 1] == '\u00A0' || text[e - 1] == '\t' || text[e - 1] == '\uFEFF')) e--
        return text.substring(s, e)
    }

    fun wrapHints(text: String): List<BreakHint> {
        val hints = ArrayList<BreakHint>(text.length + 1)
        hints += BreakHint.Hard
        for (i in 1 until text.length) {
            hints += if (canBreakBefore(text, i)) BreakHint.Soft else BreakHint.NoBreak
        }
        if (text.isNotEmpty()) hints += BreakHint.Hard else hints[0] = BreakHint.Hard
        return hints
    }

    private fun canBreakBefore(text: String, i: Int): Boolean {
        if (i <= 0 || i >= text.length) return false
        val prev = text[i - 1]
        val next = text[i]
        if (prev.isHighSurrogate() || next.isLowSurrogate()) return false
        if (prev == '\u200D' || next == '\u200D' || next == '\u200C') return false
        val type = Character.getType(next.code)
        if (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        ) return false
        if (next in '\uFE00'..'\uFE0F') return false
        if (next in CLOSING_PUNCTUATION) return false
        if (prev in OPENING_PUNCTUATION) return false
        return true
    }
}
