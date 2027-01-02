package reader.layout

/**
 * L05 summary of one paragraph line stream. Only a completed stream may claim an exact count;
 * an open segment reports the lines seen so far and is never exact.
 */
data class ParagraphBreakSummary(
    val paragraphId: Int,
    val isTitle: Boolean,
    val lineCount: Int,
    val complete: Boolean,
    val exactCount: Boolean,
    val longPath: Boolean,
)

/** One consumer of the shared line stream. Count-only implementations retain no hit boxes. */
interface ParagraphLineSink {
    val lineCount: Int
    fun onLine(line: ParagraphLineRange)
}

/** Counting consumer: only increments a counter, never keeps offsets or glyph boxes. */
class LineCountSink : ParagraphLineSink {
    override var lineCount: Int = 0
        private set

    override fun onLine(line: ParagraphLineRange) {
        lineCount++
    }
}

/** Plan consumer: keeps the recoverable line-end/hang/elastic plan for later replay. */
class LinePlanSink : ParagraphLineSink {
    private val entries = ArrayList<ParagraphLineRange>()
    override var lineCount: Int = 0
        private set

    override fun onLine(line: ParagraphLineRange) {
        entries += line
        lineCount++
    }

    fun toPlan(paragraphId: Int, isTitle: Boolean, summary: ParagraphBreakSummary): ParagraphBreakPlan =
        ParagraphBreakPlan(
            paragraphId, isTitle, entries.toList(),
            summary.complete, summary.exactCount, summary.longPath,
        )
}

/**
 * Recoverable line plan (05 §2.2): final line ends, hanging punctuation offsets and elastic
 * squeeze decisions plus completion flags. [materialize] replays only the requested lines from
 * these decisions; it never re-runs line breaking.
 */
data class ParagraphBreakPlan(
    val paragraphId: Int,
    val isTitle: Boolean,
    val lines: List<ParagraphLineRange>,
    val complete: Boolean,
    val exactCount: Boolean,
    val longPath: Boolean,
) {
    val lineCount: Int get() = lines.size

    fun materialize(
        text: CharSequence,
        cfg: LayoutConfig,
        metrics: GlyphMetrics,
        lineRange: IntRange = lines.indices,
    ): List<TextLine> {
        val layouter = ParagraphLayouter(cfg, metrics, allowLocalDp = false)
        return layouter.materializePlannedLines(text, lines, lineRange)
    }
}

/**
 * L05 shared line stream. [StreamingParagraphLayouter] (L04) is the only producer of breaks:
 * the count sink, plan sink and visible-line materialisation all consume its identical
 * [ParagraphLineRange] flow. [visibleLines] is the only switch that materialises per-cluster
 * [TextLine] hit boxes, and only for the requested line indices.
 */
class ParagraphLineStreamSession(
    cfg: LayoutConfig,
    metrics: GlyphMetrics,
    private val paragraphId: Int,
    private val isTitle: Boolean,
    private val sink: ParagraphLineSink,
    val windowCodePoints: Int = StreamingParagraphLayouter.DEFAULT_WINDOW_CODE_POINTS,
    val visibleLines: IntRange? = null,
) {
    private val layouter = StreamingParagraphLayouter(
        cfg = cfg,
        metrics = metrics,
        windowCodePoints = windowCodePoints,
        lineConsumer = { sink.onLine(it) },
        retainLines = false,
        visibleLineRange = visibleLines,
    )
    private var finished = false
    private var lastSummary: ParagraphBreakSummary? = null

    /** Materialised hit boxes for [visibleLines] only; empty for count/plan consumers. */
    val displayLines: List<TextLine> get() = layouter.displayLines
    val materializedLineCount: Int get() = layouter.displayLines.size

    fun append(chunk: CharSequence) {
        check(!finished) { "append after finish" }
        layouter.append(chunk)
    }

    /** Open-segment summary: never complete and never claims an exact final count. */
    fun openSummary(): ParagraphBreakSummary {
        lastSummary?.let { return it }
        return ParagraphBreakSummary(
            paragraphId = paragraphId,
            isTitle = isTitle,
            lineCount = sink.lineCount,
            complete = false,
            exactCount = false,
            longPath = layouter.path == ParagraphLayoutPath.BOUNDED_GREEDY,
        )
    }

    fun finish(): ParagraphBreakSummary {
        check(!finished) { "finish already called" }
        layouter.finish()
        finished = true
        val summary = ParagraphBreakSummary(
            paragraphId = paragraphId,
            isTitle = isTitle,
            lineCount = sink.lineCount,
            complete = true,
            exactCount = true,
            longPath = layouter.path == ParagraphLayoutPath.BOUNDED_GREEDY,
        )
        lastSummary = summary
        return summary
    }
}
