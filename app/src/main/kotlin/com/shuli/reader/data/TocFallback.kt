package com.shuli.reader.data

import reader.layout.SourceRange

enum class NoTocMode { WholeBook, Sections }

data class FallbackSection(
    val index: Int,
    val range: SourceRange,
    val virtual: Boolean = true,
) {
    val exported: Boolean get() = !virtual
}

data class NoTocDecision(
    val headingsFound: Int,
    val sealed: Boolean,
    val mode: NoTocMode?,
    val sections: List<FallbackSection>,
    val decided: Boolean,
    val replacingExistingTocRequiresConfirmation: Boolean = false,
)

/**
 * C04 no-TOC fallback. The automatic decision waits for the full scan / seal; a late heading
 * wins over any early zero-hit guess. Only after sealing with zero headings may the reader
 * choose the whole book or explicit virtual sections. Section cuts prefer a paragraph end,
 * then a sentence end, then a safe grapheme boundary; virtual sections are never exported.
 */
object NoTocFallback {
    const val DEFAULT_SECTION_CHARS: Int = 10_000

    fun decide(
        headingsFound: Int,
        sealed: Boolean,
        textLength: Long,
        requestedMode: NoTocMode? = null,
        sectionTargetChars: Int = DEFAULT_SECTION_CHARS,
        text: CharSequence? = null,
    ): NoTocDecision {
        require(headingsFound >= 0) { "headingsFound must be non-negative" }
        require(textLength >= 0L) { "textLength must be non-negative" }
        if (headingsFound > 0) {
            return NoTocDecision(
                headingsFound = headingsFound,
                sealed = sealed,
                mode = null,
                sections = emptyList(),
                decided = true,
                replacingExistingTocRequiresConfirmation = requestedMode != null,
            )
        }
        if (!sealed) {
            return NoTocDecision(
                headingsFound = 0,
                sealed = false,
                mode = null,
                sections = emptyList(),
                decided = false,
            )
        }
        val mode = requestedMode ?: NoTocMode.WholeBook
        if (mode == NoTocMode.WholeBook) {
            return NoTocDecision(
                headingsFound = 0,
                sealed = true,
                mode = mode,
                sections = emptyList(),
                decided = true,
            )
        }
        val source = text ?: throw IllegalArgumentException("Sections mode requires the sealed text")
        require(source.length.toLong() == textLength) {
            "text length ${source.length} does not match sealed length $textLength"
        }
        val sections = planSections(source, sectionTargetChars)
        return NoTocDecision(
            headingsFound = 0,
            sealed = true,
            mode = mode,
            sections = sections,
            decided = true,
        )
    }

    fun planSections(
        text: CharSequence,
        targetChars: Int = DEFAULT_SECTION_CHARS,
    ): List<FallbackSection> {
        require(targetChars > 0) { "targetChars must be positive: $targetChars" }
        val n = text.length
        if (n == 0) return emptyList()
        val sections = ArrayList<FallbackSection>()
        var cursor = 0
        var index = 0
        while (cursor < n) {
            val target = minOf(n, cursor + targetChars)
            val cut = if (target == n) n else chooseCut(text, cursor, target, n)
            sections += FallbackSection(
                index = index,
                range = SourceRange(cursor.toLong(), cut.toLong()),
                virtual = true,
            )
            cursor = cut
            index += 1
        }
        return sections
    }

    private fun chooseCut(text: CharSequence, cursor: Int, target: Int, length: Int): Int {
        // 1) paragraph end: last newline before the target, keeping the newline in this section.
        var i = target - 1
        while (i >= cursor) {
            if (text[i] == '\n') return i + 1
            i -= 1
        }
        // 2) sentence end (including trailing closing punctuation within the target).
        i = target - 1
        while (i >= cursor) {
            if (isSentenceEnd(text[i])) {
                var end = i + 1
                while (end < target && isClosing(text[end])) end += 1
                return end
            }
            i -= 1
        }
        // 3) safe grapheme boundary at or before the target.
        i = target
        while (i > cursor) {
            if (isSafeBoundary(text, i)) return i
            i -= 1
        }
        // 4) a single overlong grapheme cluster may require going past the target.
        i = target + 1
        while (i < length) {
            if (isSafeBoundary(text, i)) return i
            i += 1
        }
        return length
    }

    private fun isSentenceEnd(c: Char): Boolean =
        c == '。' || c == '！' || c == '？' || c == '…' || c == '.' || c == '!' || c == '?' ||
            c == '；' || c == ';'

    private fun isClosing(c: Char): Boolean =
        c == '”' || c == '’' || c == '」' || c == '』' || c == '）' || c == '】' || c == '》' ||
            c == ')' || c == ']' || c == '"' || c == '\'' || c == '〉'

    private fun isCombiningMark(c: Char): Boolean {
        val type = Character.getType(c.code)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isSafeBoundary(text: CharSequence, index: Int): Boolean {
        if (index <= 0 || index >= text.length) return true
        val previous = text[index - 1]
        val next = text[index]
        if (previous.isHighSurrogate() && next.isLowSurrogate()) return false
        if (next.isLowSurrogate() || previous.isHighSurrogate()) return false
        if (previous == '\u200D' || next == '\u200D' || next == '\u200C') return false
        if (next in '\uFE00'..'\uFE0F') return false
        if (isCombiningMark(next)) return false
        return true
    }
}
