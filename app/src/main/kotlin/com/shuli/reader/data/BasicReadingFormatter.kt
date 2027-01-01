package com.shuli.reader.data

import reader.layout.SourceRange

enum class ProjectionMode { Basic, Original }

data class BasicFormatSpec(
    val mode: ProjectionMode = ProjectionMode.Basic,
    /** User first-line indent applied exactly once to ordinary body paragraphs. */
    val userIndent: String = "\u3000\u3000",
)

data class RawProjectionLine(
    val text: String,
    val sourceRange: SourceRange,
    val role: ParagraphRole = ParagraphProjection.classify(text),
) {
    val isBlank: Boolean get() = text.isBlank()
}

data class FormattedParagraph(
    val index: Int,
    val text: String,
    val role: ParagraphRole,
    val sourceRange: SourceRange,
    val originalIndentChars: Int,
    val hiddenIndentChars: Int,
    val indentApplied: Boolean,
    /** Semantic interval (0 or 1) before this paragraph in Basic mode; 0 in Original mode. */
    val gapBefore: Int,
    /** Original blank-line count before this paragraph, preserved for original rendering. */
    val originalBlankLines: Int,
)

/**
 * F02 basic reading formatter (04 §1). In Basic mode ordinary body paragraphs hide their
 * original leading indentation and receive the user indent exactly once; blank runs collapse
 * and two or more blank lines after a title become one semantic title-body interval. Scene
 * breaks, separators, independent dialogue, author notes and any other uncertain line are
 * never merged or deleted and keep their original text/indentation with at most one interval.
 * Original mode keeps every line's text/indentation untouched. Formatting is stateless and
 * idempotent: applying Basic formatting to its own output does not stack indentation.
 */
object BasicReadingFormatter {
    fun format(
        lines: List<RawProjectionLine>,
        spec: BasicFormatSpec = BasicFormatSpec(),
    ): List<FormattedParagraph> {
        val result = ArrayList<FormattedParagraph>()
        var pendingBlanks = 0
        var previous: FormattedParagraph? = null
        var previousRole: ParagraphRole? = null
        for (line in lines) {
            if (line.isBlank) {
                pendingBlanks += 1
                continue
            }
            val originalIndent = leadingIndentChars(line.text)
            val role = line.role
            if (spec.mode == ProjectionMode.Original) {
                val paragraph = FormattedParagraph(
                    index = result.size,
                    text = line.text,
                    role = role,
                    sourceRange = line.sourceRange,
                    originalIndentChars = originalIndent,
                    hiddenIndentChars = 0,
                    indentApplied = false,
                    gapBefore = 0,
                    originalBlankLines = pendingBlanks,
                )
                result += paragraph
                previous = paragraph
                previousRole = role
                pendingBlanks = 0
                continue
            }
            val ordinary = role == ParagraphRole.Body
            val hidden = if (ordinary) originalIndent else 0
            val text = when (role) {
                ParagraphRole.ChapterTitle -> line.text.trim()
                ParagraphRole.Body -> spec.userIndent + line.text.trim()
                else -> line.text.trimEnd()
            }
            val gap = when {
                previous == null -> 0
                role == ParagraphRole.SceneBreak || role == ParagraphRole.Separator -> 1
                previousRole == ParagraphRole.SceneBreak || previousRole == ParagraphRole.Separator -> 1
                previousRole == ParagraphRole.ChapterTitle -> 1
                pendingBlanks > 0 && isUncertain(role) -> 1
                pendingBlanks > 0 && isUncertain(previousRole) -> 1
                else -> 0
            }
            val paragraph = FormattedParagraph(
                index = result.size,
                text = text,
                role = role,
                sourceRange = line.sourceRange,
                originalIndentChars = originalIndent,
                hiddenIndentChars = hidden,
                indentApplied = ordinary,
                gapBefore = gap,
                originalBlankLines = pendingBlanks,
            )
            result += paragraph
            previous = paragraph
            previousRole = role
            pendingBlanks = 0
        }
        return result
    }

    /** Original-mode export: exact input line text with original line breaks, nothing hidden. */
    fun renderOriginal(lines: List<RawProjectionLine>): String = lines.joinToString("\n") { it.text }

    private fun isUncertain(role: ParagraphRole?): Boolean = when (role) {
        ParagraphRole.Dialogue, ParagraphRole.AuthorNote, ParagraphRole.SceneBreak, ParagraphRole.Separator -> true
        null, ParagraphRole.ChapterTitle, ParagraphRole.Body -> false
    }

    private fun isIndentChar(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\u3000' || c == '\u00A0' || c == '\u2007' || c == '\u202F'

    private fun leadingIndentChars(text: String): Int {
        var i = 0
        while (i < text.length && isIndentChar(text[i])) i += 1
        return i
    }
}
