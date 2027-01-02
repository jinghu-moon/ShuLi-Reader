package reader.layout

enum class ParagraphLayoutPath { ORDINARY, BOUNDED_GREEDY }

/** One committed line range of a paragraph, in paragraph-relative UTF-16 offsets. */
data class ParagraphLineRange(
    val startOffset: Int,
    val endOffset: Int,
    /** Absolute paragraph offset of the hanging punctuation code point, or -1. */
    val hangOffset: Int,
    val lineIndex: Int,
    val isParagraphEnd: Boolean,
    val isFirstLine: Boolean,
    /** L05: per-mark elastic squeeze used by this line (part of the replayable plan). */
    val elasticPerMark: Float = 0f,
)

/**
 * L04/L05 chunk-fed paragraph layout.
 *
 * Paragraphs of at most [MAX_DP_GLYPHS] code points (the v2 code-point threshold) take the
 * ordinary v2 path unchanged, including local Knuth–Plass. Once the paragraph is known to be
 * longer, lines are produced by a bounded greedy window: only [windowCodePoints] uncommitted
 * code points are ever buffered (plus a small constant context prefix), at least the last two
 * lines stay pending so the real paragraph-end repair is applied only at [finish], and the
 * input chunk boundaries cannot change a single line range.
 *
 * L05: the engine is also the single producer behind [ParagraphLineStreamSession]. When
 * [retainLines] is false the range list is not accumulated (count-only consumers), and only
 * when [visibleLineRange] is set are per-cluster [TextLine] hit boxes materialised, and only
 * for those line indices.
 */
class StreamingParagraphLayouter(
    private val cfg: LayoutConfig,
    private val metrics: GlyphMetrics,
    val windowCodePoints: Int = DEFAULT_WINDOW_CODE_POINTS,
    private val lineConsumer: ((ParagraphLineRange) -> Unit)? = null,
    private val retainLines: Boolean = true,
    private val visibleLineRange: IntRange? = null,
) {
    init {
        require(windowCodePoints >= 8) { "windowCodePoints must be at least 8: $windowCodePoints" }
    }

    private val buffer = StringBuilder()
    private var bufferStartOffset = 0
    private var contentStartChar = 0
    private var activeCodePoints = 0
    private var longPath = false
    private var finished = false
    private var pendingHighSurrogate: Char? = null
    private var nextProcessAt = windowCodePoints
    private var carryRepeatParity = 0
    private var lineIndex = 0

    private val emitted = ArrayList<ParagraphLineRange>()
    val lines: List<ParagraphLineRange> get() = emitted

    private val materialized = ArrayList<TextLine>()

    /** L05: only the explicitly requested visible lines are materialised here. */
    val displayLines: List<TextLine> get() = materialized

    var path: ParagraphLayoutPath = ParagraphLayoutPath.ORDINARY
        private set

    /** Lines already emitted through the incremental window before [finish] was called. */
    var linesEmittedBeforeFinish: Int = 0
        private set

    /** Peak uncommitted code points held at once (bounded by the selected window). */
    var peakBufferedCodePoints: Int = 0
        private set

    /** Peak code points in the working buffer including the constant context prefix. */
    var peakWorkingCodePoints: Int = 0
        private set

    fun append(chunk: CharSequence) {
        check(!finished) { "append after finish" }
        var i = 0
        while (i < chunk.length) {
            val c = chunk[i]
            val held = pendingHighSurrogate
            if (held != null) {
                pendingHighSurrogate = null
                if (c in '\uDC00'..'\uDFFF') {
                    buffer.append(held)
                    buffer.append(c)
                    activeCodePoints += 1
                    observeActive()
                    maybeProcess()
                    i++
                    continue
                }
                buffer.append(held)
                activeCodePoints += 1
                observeActive()
                maybeProcess()
            }
            if (c in '\uD800'..'\uDBFF') {
                if (i + 1 < chunk.length) {
                    val lo = chunk[i + 1]
                    if (lo in '\uDC00'..'\uDFFF') {
                        buffer.append(c)
                        buffer.append(lo)
                        activeCodePoints += 1
                        observeActive()
                        maybeProcess()
                        i += 2
                        continue
                    }
                } else {
                    // Wait for the following chunk before deciding this is a lone surrogate.
                    pendingHighSurrogate = c
                    i++
                    continue
                }
            }
            buffer.append(c)
            activeCodePoints += 1
            observeActive()
            maybeProcess()
            i++
        }
    }

    fun finish() {
        check(!finished) { "finish already called" }
        pendingHighSurrogate?.let {
            buffer.append(it)
            activeCodePoints += 1
            pendingHighSurrogate = null
            observeActive()
        }
        if (!longPath) {
            path = ParagraphLayoutPath.ORDINARY
            finished = true
            linesEmittedBeforeFinish = 0
            emitOrdinary()
            return
        }
        path = ParagraphLayoutPath.BOUNDED_GREEDY
        linesEmittedBeforeFinish = lineIndex
        val working = codePointCount(buffer, 0, buffer.length)
        if (working > peakWorkingCodePoints) peakWorkingCodePoints = working
        finished = true
        processWindow(paragraphEnd = true)
    }

    private fun observeActive() {
        if (activeCodePoints > peakBufferedCodePoints) peakBufferedCodePoints = activeCodePoints
    }

    private fun maybeProcess() {
        if (finished) return
        if (!longPath) {
            if (activeCodePoints <= MAX_DP_GLYPHS) return
            longPath = true
            path = ParagraphLayoutPath.BOUNDED_GREEDY
            nextProcessAt = windowCodePoints
        }
        if (activeCodePoints >= nextProcessAt) {
            val committed = processWindow(paragraphEnd = false)
            nextProcessAt = if (committed > 0) windowCodePoints else activeCodePoints + windowCodePoints
        }
    }

    private fun emitLine(range: ParagraphLineRange) {
        if (retainLines) emitted += range
        lineConsumer?.invoke(range)
    }

    private fun emitOrdinary() {
        val text = buffer.substring(contentStartChar)
        val cp = codePointCount(text, 0, text.length)
        if (cp > peakBufferedCodePoints) peakBufferedCodePoints = cp
        val working = codePointCount(buffer, 0, buffer.length)
        if (working > peakWorkingCodePoints) peakWorkingCodePoints = working
        if (text.isEmpty()) return
        val layouter = ParagraphLayouter(cfg, metrics)
        if (visibleLineRange == null) {
            // Counting/plan path: ranges only, no per-cluster TextLine arrays.
            for (range in layouter.layoutRanges(text)) {
                emitLine(range.copy(lineIndex = lineIndex, isFirstLine = lineIndex == 0))
                lineIndex++
            }
            return
        }
        // Display path for an ordinary paragraph: materialise, but retain only requested lines.
        val laid = layouter.layout(text)
        laid.forEachIndexed { index, line ->
            if (index in visibleLineRange) materialized += line
            val range = ParagraphLineRange(
                startOffset = line.startOffset,
                endOffset = line.endOffset,
                hangOffset = if (line.hangIndex >= 0) line.offsets[line.hangIndex] else -1,
                lineIndex = lineIndex,
                isParagraphEnd = line.isParagraphEnd,
                isFirstLine = lineIndex == 0,
                elasticPerMark = layouter.lastLineElastic(index),
            )
            emitLine(range)
            lineIndex++
        }
    }

    private fun processWindow(paragraphEnd: Boolean): Int {
        if (contentStartChar >= buffer.length) return 0
        val parity = leadingRepeatParity()
        val working = codePointCount(buffer, 0, buffer.length)
        if (working > peakWorkingCodePoints) peakWorkingCodePoints = working
        val layouter = ParagraphLayouter(cfg, metrics, allowLocalDp = false)
        val laid = layouter.layoutWindow(
            text = buffer,
            contentStartChar = contentStartChar,
            baseOffset = bufferStartOffset,
            paragraphEnd = paragraphEnd,
            leadingRunParity = parity,
        )
        val commitCount = when {
            paragraphEnd -> laid.size
            laid.size >= 3 -> laid.size - 2 // keep the last two lines for real paragraph-end repair
            else -> 0
        }
        if (commitCount <= 0) return 0
        for (k in 0 until commitCount) {
            val line = laid[k]
            val globalIndex = lineIndex
            val range = ParagraphLineRange(
                startOffset = line.startOffset,
                endOffset = line.endOffset,
                hangOffset = if (line.hangIndex >= 0) line.offsets[line.hangIndex] else -1,
                lineIndex = globalIndex,
                isParagraphEnd = paragraphEnd && k == commitCount - 1,
                isFirstLine = globalIndex == 0,
                elasticPerMark = layouter.lastLineElastic(k),
            )
            lineIndex++
            if (visibleLineRange != null && globalIndex in visibleLineRange) materialized += line
            emitLine(range)
        }
        if (!paragraphEnd) {
            linesEmittedBeforeFinish = lineIndex
            trimTo(laid[commitCount - 1].endOffset)
        }
        return commitCount
    }

    private fun trimTo(committedAbs: Int) {
        val old = buffer
        var relStart = maxOf(0, committedAbs - CONTEXT_CHARS) - bufferStartOffset
        relStart = relStart.coerceIn(0, old.length)
        if (relStart in 1 until old.length &&
            old[relStart] in '\uDC00'..'\uDFFF' && old[relStart - 1] in '\uD800'..'\uDBFF'
        ) {
            relStart-- // never split a surrogate pair at the context start
        }
        val newStartAbs = bufferStartOffset + relStart
        var carryCount = 0
        if (relStart < old.length) {
            val targetCp = old.codePointAt(relStart)
            var i = relStart
            while (i > 0) {
                val cp = old.codePointBefore(i)
                if (cp != targetCp) break
                carryCount++
                i -= Character.charCount(cp)
            }
            if (i == 0) carryCount += carryRepeatParity
        }
        val newContentRel = (committedAbs - newStartAbs).coerceIn(0, old.length - relStart)
        val next = old.substring(relStart)
        old.setLength(0)
        old.append(next)
        bufferStartOffset = newStartAbs
        carryRepeatParity = carryCount and 1
        contentStartChar = newContentRel
        activeCodePoints = codePointCount(old, contentStartChar, old.length)
    }

    /** Parity of the number of identical code points immediately before [contentStartChar]. */
    private fun leadingRepeatParity(): Int {
        if (contentStartChar <= 0) return 0
        val buf = buffer
        val firstCp = buf.codePointAt(contentStartChar)
        val prevCp = buf.codePointBefore(contentStartChar)
        if (prevCp != firstCp) return 0
        var count = 0
        var i = contentStartChar
        while (i > 0) {
            val cp = buf.codePointBefore(i)
            if (cp != firstCp) break
            count++
            i -= Character.charCount(cp)
        }
        if (i == 0) count += carryRepeatParity
        return count and 1
    }

    private fun codePointCount(text: CharSequence, from: Int, to: Int): Int {
        var count = 0
        var i = from
        while (i < to) {
            val c = text[i]
            i += if (c in '\uD800'..'\uDBFF' && i + 1 < to && text[i + 1] in '\uDC00'..'\uDFFF') 2 else 1
            count++
        }
        return count
    }

    companion object {
        const val DEFAULT_WINDOW_CODE_POINTS = 2048
        internal const val CONTEXT_CHARS = 64
    }
}
