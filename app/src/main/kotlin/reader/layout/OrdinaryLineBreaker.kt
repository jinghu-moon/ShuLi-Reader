package reader.layout

data class LineBreak(
    val width: Int,
    val paragraphIndex: Int,
    val isTitle: Boolean,
    val lineIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
)

data class LineDivergence(
    val width: Int,
    val paragraphIndex: Int,
    val isTitle: Boolean,
    val lineIndex: Int,
    val expectedStart: Int?,
    val expectedEnd: Int?,
    val actualStart: Int?,
    val actualEnd: Int?,
    val detail: String,
)

/**
 * L02 ordinary paragraph line breaker. It reuses the v2 greedy fast path, last-line repair,
 * trigger check and local Knuth-Plass DP ([ParagraphLayouter]) with the same alignment,
 * punctuation trimming/squeezing, hanging and number-unit spacing, and records DP trigger
 * counts. [firstDivergence] compares break sequences by width/paragraph/line and reports the
 * first differing line even when total line counts are equal.
 */
object OrdinaryLineBreaker {
    data class ProjectedParagraph(val text: String, val isTitle: Boolean)

    data class BreakResult(val lines: List<LineBreak>, val triggers: Long)

    fun breakProjected(
        projected: List<ProjectedParagraph>,
        bodyConfig: LayoutConfig,
        titleConfig: LayoutConfig,
        metrics: GlyphMetrics,
        width: Int,
    ): BreakResult {
        val body = ParagraphLayouter(bodyConfig, metrics)
        val title = ParagraphLayouter(titleConfig, metrics)
        val before = body.knuthPlassTriggerCount + title.knuthPlassTriggerCount
        val lines = ArrayList<LineBreak>()
        var chapterOffset = 0
        var lineSeq = 0
        for ((paragraphIndex, paragraph) in projected.withIndex()) {
            val layouter = if (paragraph.isTitle) title else body
            val laid = layouter.layout(paragraph.text, chapterOffset)
            for (line in laid) {
                val start = line.startOffset - chapterOffset
                val end = line.endOffset - chapterOffset
                lines += LineBreak(
                    width = width,
                    paragraphIndex = paragraphIndex,
                    isTitle = paragraph.isTitle,
                    lineIndex = lineSeq++,
                    startOffset = line.startOffset,
                    endOffset = line.endOffset,
                    text = paragraph.text.substring(start, end),
                )
            }
            chapterOffset += paragraph.text.length + 1
        }
        val triggers = body.knuthPlassTriggerCount + title.knuthPlassTriggerCount - before
        return BreakResult(lines, triggers)
    }

    fun firstDivergence(width: Int, expected: List<LineBreak>, actual: List<LineBreak>): LineDivergence? {
        val max = maxOf(expected.size, actual.size)
        for (i in 0 until max) {
            val e = expected.getOrNull(i)
            val a = actual.getOrNull(i)
            if (e == null) {
                return LineDivergence(
                    width, a!!.paragraphIndex, a.isTitle, a.lineIndex, null, null,
                    a.startOffset, a.endOffset,
                    "unexpected extra line[width=$width,paragraph=${a.paragraphIndex},line=${a.lineIndex}]",
                )
            }
            if (a == null) {
                return LineDivergence(
                    width, e.paragraphIndex, e.isTitle, e.lineIndex, e.startOffset, e.endOffset,
                    null, null,
                    "missing line[width=$width,paragraph=${e.paragraphIndex},line=${e.lineIndex}]",
                )
            }
            if (e.paragraphIndex != a.paragraphIndex || e.isTitle != a.isTitle || e.lineIndex != a.lineIndex) {
                return LineDivergence(
                    width, e.paragraphIndex, e.isTitle, e.lineIndex, e.startOffset, e.endOffset,
                    a.startOffset, a.endOffset,
                    "line identity differs at sequence $i: expected paragraph ${e.paragraphIndex} line ${e.lineIndex}, " +
                        "actual paragraph ${a.paragraphIndex} line ${a.lineIndex}",
                )
            }
            if (e.startOffset != a.startOffset || e.endOffset != a.endOffset || e.text != a.text) {
                return LineDivergence(
                    width, e.paragraphIndex, e.isTitle, e.lineIndex, e.startOffset, e.endOffset,
                    a.startOffset, a.endOffset,
                    "line[width=$width,paragraph=${e.paragraphIndex},line=${e.lineIndex}].endOffset " +
                        "expected ${e.endOffset} actual ${a.endOffset} (start ${e.startOffset}/${a.startOffset})",
                )
            }
        }
        return null
    }

    /** L01 effective inputs -> ordinary body LayoutConfig (same parameters as the v2 path). */
    fun bodyLayoutConfig(
        inputs: EffectiveLayoutInputs,
        firstLineIndentEm: Float = 2f,
        align: TextAlign = TextAlign.JUSTIFY,
    ): LayoutConfig = LayoutConfig(
        fontSize = inputs.bodyFontSizePx,
        lineWidth = inputs.contentWidthPx,
        firstLineIndentEm = firstLineIndentEm,
        autoSpaceEm = if (inputs.autoSpace) 0.25f else 0f,
        letterSpacingEm = if (inputs.bodyFontSizePx > 0f) inputs.bodyLetterSpacingPx / inputs.bodyFontSizePx else 0f,
        align = align,
        compactPunct = inputs.compactPunct,
        elasticSqueeze = inputs.elasticSqueeze,
        hangPunct = inputs.effectiveHangPunct,
        autoSpaceNumberUnits = inputs.autoSpace,
    )

    fun titleLayoutConfig(
        inputs: EffectiveLayoutInputs,
        align: TextAlign = TextAlign.START,
    ): LayoutConfig = LayoutConfig(
        fontSize = inputs.titleFontSizePx,
        lineWidth = inputs.contentWidthPx,
        firstLineIndentEm = 0f,
        autoSpaceEm = if (inputs.autoSpace) 0.25f else 0f,
        letterSpacingEm = if (inputs.titleFontSizePx > 0f) inputs.titleLetterSpacingPx / inputs.titleFontSizePx else 0f,
        align = align,
        compactPunct = inputs.compactPunct,
        elasticSqueeze = inputs.elasticSqueeze,
        hangPunct = inputs.effectiveHangPunct,
        autoSpaceNumberUnits = inputs.autoSpace,
    )
}
