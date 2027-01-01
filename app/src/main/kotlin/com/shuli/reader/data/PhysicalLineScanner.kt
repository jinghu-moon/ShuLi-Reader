package com.shuli.reader.data

import reader.layout.CjkRules
import reader.layout.SourceRange

sealed interface PhysicalLineEvent {
    val lineId: Long
}

data class LineStartedEvent(
    override val lineId: Long,
    val startOffset: Long,
) : PhysicalLineEvent

data class LineFragmentEvent(
    override val lineId: Long,
    val sourceRange: SourceRange,
    val text: String,
) : PhysicalLineEvent

/** Whitespace is accumulated as counts and source ranges, never as an unbounded copy. */
data class WhitespaceEvidence(
    val totalCount: Int,
    val leadingCount: Int,
    val leadingRange: SourceRange?,
    val trailingCount: Int,
    val trailingRange: SourceRange?,
)

data class LineEndedEvent(
    override val lineId: Long,
    val sourceRange: SourceRange,
    val terminatedByNewline: Boolean,
    val isBlank: Boolean,
    val width: Int,
    val whitespace: WhitespaceEvidence,
    val titleEvidence: String,
    val titleCandidate: Boolean,
) : PhysicalLineEvent

/**
 * I04 streaming physical-line scanner. Each line emits a start event, fixed-range fragment
 * events and an end event. A fragment flushes as soon as [fragmentChars] code units are
 * buffered, so a 2M-character line (or spaces) flows before its newline; only one bounded
 * fragment, a bounded title-evidence prefix and O(1) counters/ranges are retained.
 */
class PhysicalLineScanner(
    private val fragmentChars: Int = DEFAULT_FRAGMENT_CHARS,
    private val titleEvidenceChars: Int = DEFAULT_TITLE_EVIDENCE_CHARS,
) {
    init {
        require(fragmentChars > 0) { "fragmentChars must be positive: $fragmentChars" }
        require(titleEvidenceChars > 0) { "titleEvidenceChars must be positive: $titleEvidenceChars" }
    }

    private val fragment = StringBuilder()
    private val titleEvidence = StringBuilder()
    private var fragmentStart = 0L
    private var nextOffset = 0L
    private var lineStart = 0L
    private var lineId = 0L
    private var lineOpen = false
    private var finished = false
    private var hasContent = false
    private var width = 0
    private var totalWhitespace = 0
    private var leadingWhitespace = 0
    private var trailingWhitespace = 0
    private var trailingStart: Long? = null
    private var titleTruncated = false

    val consumedUtf16: Long get() = nextOffset
    val bufferedFragmentChars: Int get() = fragment.length
    val currentTitleEvidenceChars: Int get() = titleEvidence.length

    fun accept(text: CharSequence, onEvent: (PhysicalLineEvent) -> Unit) {
        check(!finished) { "PhysicalLineScanner is already finished" }
        for (i in 0 until text.length) {
            val c = text[i]
            val pos = nextOffset
            nextOffset += 1L
            if (c == '\n') {
                endLine(pos, terminatedByNewline = true, onEvent = onEvent)
                continue
            }
            ensureStarted(onEvent)
            if (isLineWhitespace(c)) {
                totalWhitespace += 1
                if (!hasContent) {
                    leadingWhitespace += 1
                } else {
                    trailingWhitespace += 1
                    if (trailingStart == null) trailingStart = pos
                    appendTitle(c)
                }
            } else {
                hasContent = true
                trailingWhitespace = 0
                trailingStart = null
                appendTitle(c)
            }
            width += columnWidth(c)
            if (fragment.isEmpty()) fragmentStart = pos
            fragment.append(c)
            if (fragment.length >= fragmentChars) {
                onEvent(
                    LineFragmentEvent(
                        lineId = lineId,
                        sourceRange = SourceRange(fragmentStart, pos + 1L),
                        text = fragment.toString(),
                    ),
                )
                fragment.setLength(0)
                fragmentStart = pos + 1L
            }
        }
    }

    fun finish(onEvent: (PhysicalLineEvent) -> Unit) {
        check(!finished) { "PhysicalLineScanner is already finished" }
        finished = true
        if (lineOpen) {
            endLine(nextOffset, terminatedByNewline = false, onEvent = onEvent)
        }
    }

    private fun ensureStarted(onEvent: (PhysicalLineEvent) -> Unit) {
        if (lineOpen) return
        lineOpen = true
        onEvent(LineStartedEvent(lineId = lineId, startOffset = lineStart))
    }

    private fun endLine(endExclusive: Long, terminatedByNewline: Boolean, onEvent: (PhysicalLineEvent) -> Unit) {
        ensureStarted(onEvent)
        if (fragment.isNotEmpty()) {
            onEvent(
                LineFragmentEvent(
                    lineId = lineId,
                    sourceRange = SourceRange(fragmentStart, endExclusive),
                    text = fragment.toString(),
                ),
            )
            fragment.setLength(0)
        }
        val leadingRange = if (leadingWhitespace > 0) {
            SourceRange(lineStart, lineStart + leadingWhitespace)
        } else {
            null
        }
        val trailingRange = if (trailingWhitespace > 0) {
            val start = trailingStart
            if (start != null) SourceRange(start, endExclusive) else null
        } else {
            null
        }
        val evidence = titleEvidence.toString().trimEnd()
        onEvent(
            LineEndedEvent(
                lineId = lineId,
                sourceRange = SourceRange(lineStart, endExclusive),
                terminatedByNewline = terminatedByNewline,
                isBlank = !hasContent,
                width = width,
                whitespace = WhitespaceEvidence(
                    totalCount = totalWhitespace,
                    leadingCount = leadingWhitespace,
                    leadingRange = leadingRange,
                    trailingCount = trailingWhitespace,
                    trailingRange = trailingRange,
                ),
                titleEvidence = evidence,
                titleCandidate = hasContent && !titleTruncated && evidence.isNotEmpty(),
            ),
        )
        lineStart = if (terminatedByNewline) endExclusive + 1L else endExclusive
        lineId += 1L
        lineOpen = false
        hasContent = false
        width = 0
        totalWhitespace = 0
        leadingWhitespace = 0
        trailingWhitespace = 0
        trailingStart = null
        titleEvidence.setLength(0)
        titleTruncated = false
        fragment.setLength(0)
        fragmentStart = lineStart
    }

    private fun appendTitle(c: Char) {
        if (titleEvidence.length < titleEvidenceChars) {
            titleEvidence.append(c)
        } else {
            titleTruncated = true
        }
    }

    private fun isLineWhitespace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\u3000' || c == '\u00A0' || Character.isWhitespace(c)

    private fun columnWidth(c: Char): Int = if (CjkRules.isFullWidth(c.code)) 2 else 1

    companion object {
        const val DEFAULT_FRAGMENT_CHARS: Int = 4096
        const val DEFAULT_TITLE_EVIDENCE_CHARS: Int = 64
    }
}
