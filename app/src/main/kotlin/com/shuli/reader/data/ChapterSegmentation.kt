package com.shuli.reader.data

import reader.layout.ChapterTitles
import reader.layout.SourceRange

data class RecognizedChapter(
    val chapterId: String,
    val ordinal: Int,
    val title: String,
    val headingRange: SourceRange?,
    val range: SourceRange,
    val bodyRange: SourceRange,
    val hasHeading: Boolean,
    val suspectedMissingHeading: Boolean,
)

sealed interface ChapterSegmentationEvent {
    val chapterId: String
}

data class ChapterOpenedEvent(
    override val chapterId: String,
    val ordinal: Int,
    val title: String,
    val rangeStart: Long,
    val headingRange: SourceRange?,
    val hasHeading: Boolean,
) : ChapterSegmentationEvent

data class ChapterClosedEvent(
    val chapter: RecognizedChapter,
) : ChapterSegmentationEvent {
    override val chapterId: String get() = chapter.chapterId
}

/**
 * C03 v3 chapter segmentation from physical-line events. A recognised heading opens one
 * logical chapter immediately (not waiting for the chapter end); the next heading or finish
 * closes it at the exact source offset. No word-count split/continuation chapter is ever
 * invented; a long chapter only carries a suspected-missing-heading hint.
 */
class LongChapterSegmenter(
    private val suspectedGapThreshold: Long = DEFAULT_SUSPECTED_GAP_CHARS,
    private val onEvent: (ChapterSegmentationEvent) -> Unit = {},
) {
    private data class OpenChapter(
        val chapterId: String,
        val ordinal: Int,
        val title: String,
        val headingRange: SourceRange?,
        val start: Long,
        val bodyStart: Long,
        val hasHeading: Boolean,
    )

    private var open: OpenChapter? = null
    private var nextOrdinal = 0
    private var finished = false
    private var openedAny = false
    private var sawNonBlankBeforeFirstHeading = false
    private var sawNonBlankLine = false

    init {
        require(suspectedGapThreshold > 0L) { "suspectedGapThreshold must be positive" }
    }

    fun accept(line: LineEndedEvent) {
        check(!finished) { "LongChapterSegmenter is already finished" }
        if (!line.isBlank) sawNonBlankLine = true
        val title = line.titleEvidence.trim()
        val isHeading = line.titleCandidate && title.isNotEmpty() &&
            ChapterTitles.matches(title.toCharArray(), 0, title.length)
        if (!isHeading) {
            if (!openedAny && !line.isBlank) sawNonBlankBeforeFirstHeading = true
            return
        }
        val headingStart = line.sourceRange.start
        if (open != null) {
            closeOpen(headingStart)
        } else if (!openedAny && sawNonBlankBeforeFirstHeading && headingStart > 0L) {
            // A long preface before the first recognised heading stays its own logical chapter.
            val preface = OpenChapter(
                chapterId = "ch-$nextOrdinal",
                ordinal = nextOrdinal,
                title = "前言",
                headingRange = null,
                start = 0L,
                bodyStart = 0L,
                hasHeading = false,
            )
            nextOrdinal += 1
            openedAny = true
            onEvent(
                ChapterOpenedEvent(
                    chapterId = preface.chapterId,
                    ordinal = preface.ordinal,
                    title = preface.title,
                    rangeStart = preface.start,
                    headingRange = null,
                    hasHeading = false,
                ),
            )
            emitClosed(preface, headingStart, SourceRange(0L, headingStart))
        }
        val chapter = OpenChapter(
            chapterId = "ch-$nextOrdinal",
            ordinal = nextOrdinal,
            title = title,
            headingRange = line.sourceRange,
            start = headingStart,
            bodyStart = line.sourceRange.endExclusive + if (line.terminatedByNewline) 1L else 0L,
            hasHeading = true,
        )
        nextOrdinal += 1
        openedAny = true
        open = chapter
        onEvent(
            ChapterOpenedEvent(
                chapterId = chapter.chapterId,
                ordinal = chapter.ordinal,
                title = chapter.title,
                rangeStart = chapter.start,
                headingRange = chapter.headingRange,
                hasHeading = true,
            ),
        )
    }

    fun finish(endOffset: Long) {
        check(!finished) { "LongChapterSegmenter is already finished" }
        require(endOffset >= 0L) { "endOffset must be non-negative: $endOffset" }
        finished = true
        if (open != null) {
            closeOpen(endOffset)
        } else if (!openedAny && sawNonBlankLine && endOffset > 0L) {
            val preface = OpenChapter(
                chapterId = "ch-$nextOrdinal",
                ordinal = nextOrdinal,
                title = "前言",
                headingRange = null,
                start = 0L,
                bodyStart = 0L,
                hasHeading = false,
            )
            nextOrdinal += 1
            openedAny = true
            onEvent(
                ChapterOpenedEvent(
                    chapterId = preface.chapterId,
                    ordinal = preface.ordinal,
                    title = preface.title,
                    rangeStart = preface.start,
                    headingRange = null,
                    hasHeading = false,
                ),
            )
            emitClosed(preface, endOffset, SourceRange(0L, endOffset))
        }
    }

    private fun closeOpen(endExclusive: Long) {
        val chapter = open ?: return
        open = null
        emitClosed(chapter, endExclusive, SourceRange(chapter.start, endExclusive))
    }

    private fun emitClosed(chapter: OpenChapter, endExclusive: Long, range: SourceRange) {
        val bodyStart = chapter.bodyStart.coerceIn(range.start, endExclusive)
        val recognized = RecognizedChapter(
            chapterId = chapter.chapterId,
            ordinal = chapter.ordinal,
            title = chapter.title,
            headingRange = chapter.headingRange,
            range = range,
            bodyRange = SourceRange(bodyStart, maxOf(bodyStart, endExclusive)),
            hasHeading = chapter.hasHeading,
            suspectedMissingHeading = range.length > suspectedGapThreshold,
        )
        onEvent(ChapterClosedEvent(recognized))
    }

    companion object {
        const val DEFAULT_SUSPECTED_GAP_CHARS: Long = 25_000L
    }
}
