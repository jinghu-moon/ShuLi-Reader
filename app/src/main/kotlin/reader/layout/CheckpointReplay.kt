package reader.layout

/** Identity material required for a checkpoint to stay valid across reopen/re-layout. */
data class ReplayLayoutKey(
    val textRevision: String,
    val structureRevision: String,
    val layoutKey: String,
)

data class ChapterParagraph(
    val text: String,
    val isTitle: Boolean = false,
    val spacingBefore: Float? = null,
)

data class ChapterReplayDocument(
    val chapterId: String,
    val key: ReplayLayoutKey,
    val paragraphs: List<ChapterParagraph>,
)

data class PlannedLineRef(
    val paragraphIndex: Int,
    val lineInParagraph: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
)

data class ChapterPageInfo(
    val pageIndex: Int,
    val startParagraph: Int,
    val startLine: Int,
    val sourceStart: Int,
    val sourceEnd: Int,
    val lines: List<PlannedLineRef>,
)

/**
 * P04 stable page-boundary checkpoint. It stores every piece of resume state that a page-start
 * source offset alone cannot reconstruct: paragraph/line cursor, paragraph start (safe replay
 * point), total paragraph line count, the last two lines before the cursor (tail context for
 * repair), punctuation-run parity and Latin token state at the cursor, open-paragraph flag and
 * the versioned layout key. Nothing here is guessed from a line number.
 */
data class PageCheckpoint(
    val version: Int,
    val key: ReplayLayoutKey,
    val chapterId: String,
    val pageIndex: Int,
    val paragraphIndex: Int,
    val lineInParagraph: Int,
    val sourceOffset: Int,
    val safeReplayOffset: Int,
    val paragraphLineCount: Int,
    val pendingTail: List<ParagraphLineRange>,
    val punctuationRunParity: Int,
    val latinTokenLength: Int,
    val openParagraph: Boolean,
    val firstLineConsumed: Boolean,
)

sealed class ReplayLookup {
    data class Exact(val checkpoint: PageCheckpoint) : ReplayLookup()
    data class NeedsPlan(val reason: String) : ReplayLookup()
}

sealed class ReplayOutcome {
    data class Success(
        val chapterId: String,
        val fromPage: Int,
        val pages: List<ChapterPageInfo>,
    ) : ReplayOutcome()

    data class Mismatch(val reason: String) : ReplayOutcome()
    data class Stale(val reason: String) : ReplayOutcome()
}

data class ChapterPaginationResult(
    val chapterId: String,
    val key: ReplayLayoutKey,
    val pages: List<ChapterPageInfo>,
    val checkpoints: List<PageCheckpoint>,
    val linePlans: List<List<ParagraphLineRange>>,
    val paragraphStarts: List<Int>,
) {
    val pageCount: Int get() = pages.size

    fun checkpointForPage(pageIndex: Int): PageCheckpoint? =
        checkpoints.firstOrNull { it.pageIndex == pageIndex }

    /** Predecessor by page start source position (greatest page start <= offset). */
    fun checkpointAtOrBeforeSource(offset: Int): PageCheckpoint? =
        checkpoints.lastOrNull { it.sourceOffset <= offset }

    /**
     * Line counts carry no character position. Callers must obtain a plan/replay through
     * [ChapterReplayPager.paginate] or replay; this method deliberately never fabricates an
     * offset from `lineInParagraph * lineWidth`.
     */
    fun lineCountOnlyLookup(paragraphIndex: Int, lineInParagraph: Int): ReplayLookup =
        ReplayLookup.NeedsPlan(
            "line counts only carry paragraph=$paragraphIndex line=$lineInParagraph; " +
                "obtain the line plan or replay from a stable checkpoint before mapping to source",
        )
}

/** Versioned, self-contained text codec so checkpoints survive process restart/reopen. */
object CheckpointCodec {
    const val FORMAT_VERSION: Int = 1

    fun encode(checkpoint: PageCheckpoint): String {
        require(checkpoint.version == FORMAT_VERSION) { "unsupported checkpoint version ${checkpoint.version}" }
        val tail = checkpoint.pendingTail.joinToString(";") { line ->
            listOf(
                line.startOffset.toString(),
                line.endOffset.toString(),
                line.hangOffset.toString(),
                line.lineIndex.toString(),
                if (line.isParagraphEnd) "1" else "0",
                if (line.isFirstLine) "1" else "0",
                java.lang.Float.floatToRawIntBits(line.elasticPerMark).toString(),
            ).joinToString(":")
        }
        return listOf(
            "CP$FORMAT_VERSION",
            hex(checkpoint.key.textRevision),
            hex(checkpoint.key.structureRevision),
            hex(checkpoint.key.layoutKey),
            hex(checkpoint.chapterId),
            checkpoint.pageIndex.toString(),
            checkpoint.paragraphIndex.toString(),
            checkpoint.lineInParagraph.toString(),
            checkpoint.sourceOffset.toString(),
            checkpoint.safeReplayOffset.toString(),
            checkpoint.paragraphLineCount.toString(),
            checkpoint.punctuationRunParity.toString(),
            checkpoint.latinTokenLength.toString(),
            if (checkpoint.openParagraph) "1" else "0",
            if (checkpoint.firstLineConsumed) "1" else "0",
            checkpoint.pendingTail.size.toString(),
            tail,
        ).joinToString("|")
    }

    fun decode(encoded: String): PageCheckpoint {
        val parts = encoded.split("|")
        require(parts.size == 17 && parts[0] == "CP$FORMAT_VERSION") { "unsupported checkpoint encoding" }
        val tailCount = parts[15].toInt()
        val tail = if (tailCount == 0) {
            require(parts[16].isEmpty()) { "empty tail expected" }
            emptyList()
        } else {
            val entries = parts[16].split(";")
            require(entries.size == tailCount) { "pending tail count mismatch" }
            entries.map { entry ->
                val f = entry.split(":")
                require(f.size == 7) { "bad pending tail entry" }
                ParagraphLineRange(
                    startOffset = f[0].toInt(),
                    endOffset = f[1].toInt(),
                    hangOffset = f[2].toInt(),
                    lineIndex = f[3].toInt(),
                    isParagraphEnd = f[4] == "1",
                    isFirstLine = f[5] == "1",
                    elasticPerMark = java.lang.Float.intBitsToFloat(f[6].toInt()),
                )
            }
        }
        return PageCheckpoint(
            version = FORMAT_VERSION,
            key = ReplayLayoutKey(unhex(parts[1]), unhex(parts[2]), unhex(parts[3])),
            chapterId = unhex(parts[4]),
            pageIndex = parts[5].toInt(),
            paragraphIndex = parts[6].toInt(),
            lineInParagraph = parts[7].toInt(),
            sourceOffset = parts[8].toInt(),
            safeReplayOffset = parts[9].toInt(),
            paragraphLineCount = parts[10].toInt(),
            punctuationRunParity = parts[11].toInt(),
            latinTokenLength = parts[12].toInt(),
            openParagraph = parts[13] == "1",
            firstLineConsumed = parts[14] == "1",
            pendingTail = tail,
        )
    }

    private fun hex(text: String): String = buildString(text.length * 4) {
        for (ch in text) {
            val v = ch.code
            append(HEX[(v ushr 12) and 0xF])
            append(HEX[(v ushr 8) and 0xF])
            append(HEX[(v ushr 4) and 0xF])
            append(HEX[v and 0xF])
        }
    }

    private fun unhex(text: String): String {
        require(text.length % 4 == 0) { "bad hex string" }
        return buildString(text.length / 4) {
            var i = 0
            while (i < text.length) {
                var v = 0
                for (k in 0 until 4) {
                    val d = Character.digit(text[i + k], 16)
                    require(d >= 0) { "bad hex digit" }
                    v = (v shl 4) or d
                }
                append(v.toChar())
                i += 4
            }
        }
    }

    private const val HEX = "0123456789abcdef"
}

/**
 * P04 sequential chapter pagination + checkpoint replay. Paragraph lines are produced by the
 * L04/L05 stream (ordinary <=600 code points, bounded greedy above). Sequential pagination uses
 * the P01 page assembler. Replay starts at the checkpoint cursor, re-lays out only the current
 * and following paragraphs with the same stream, verifies the stored resume state, assembles
 * pages from the checkpoint with P01 and maps page starts through the verified line plan; it
 * never reads or reuses the sequential pages that precede the checkpoint.
 */
class ChapterReplayPager(
    private val bodyConfig: LayoutConfig,
    private val titleConfig: LayoutConfig,
    private val metrics: PageMetrics,
    private val metricsSource: GlyphMetrics,
    private val windowCodePoints: Int = StreamingParagraphLayouter.DEFAULT_WINDOW_CODE_POINTS,
) {
    private data class VisibleParagraph(
        val paragraphIndex: Int,
        val lines: List<ParagraphLineRange>,
    )

    fun paginate(chapter: ChapterReplayDocument): ChapterPaginationResult {
        val starts = paragraphStarts(chapter)
        val chapterEnd = chapterEnd(chapter)
        val linePlans = List(chapter.paragraphs.size) { i ->
            layoutParagraph(chapter.paragraphs[i])
        }
        val visible = ArrayList<VisibleParagraph>()
        for (i in chapter.paragraphs.indices) {
            if (linePlans[i].isNotEmpty()) visible += VisibleParagraph(i, linePlans[i])
        }
        val blocks = visible.map { vp ->
            val paragraph = chapter.paragraphs[vp.paragraphIndex]
            PageBlock(
                role = if (paragraph.isTitle) PageBlockRole.TITLE else PageBlockRole.BODY,
                lineCount = vp.lines.size,
                spacingBefore = paragraph.spacingBefore,
            )
        }
        val assembly = PageAssembler(metrics).assemble(blocks)
        val pages = mapSlices(
            chapter, starts, chapterEnd, linePlans, visible, assembly,
            firstBlockLineBase = 0, firstBlockParagraphRemaining = null, pageIndexBase = 0,
        )
        val checkpoints = pages.map { page ->
            checkpointFor(chapter, starts, linePlans, page)
        }
        return ChapterPaginationResult(
            chapterId = chapter.chapterId,
            key = chapter.key,
            pages = pages,
            checkpoints = checkpoints,
            linePlans = linePlans,
            paragraphStarts = starts,
        )
    }

    fun replay(chapter: ChapterReplayDocument, checkpoint: PageCheckpoint): ReplayOutcome {
        if (checkpoint.version != CheckpointCodec.FORMAT_VERSION) {
            return ReplayOutcome.Stale("checkpoint version ${checkpoint.version} != ${CheckpointCodec.FORMAT_VERSION}")
        }
        if (checkpoint.key != chapter.key) return ReplayOutcome.Stale("layout/text/structure key changed")
        if (checkpoint.chapterId != chapter.chapterId) return ReplayOutcome.Stale("chapter changed")
        if (checkpoint.paragraphIndex !in chapter.paragraphs.indices) {
            return ReplayOutcome.Mismatch("paragraph ${checkpoint.paragraphIndex} out of range")
        }
        val starts = paragraphStarts(chapter)
        val chapterEnd = chapterEnd(chapter)
        val paragraph = chapter.paragraphs[checkpoint.paragraphIndex]
        val currentPlan = layoutParagraph(paragraph)
        val line = checkpoint.lineInParagraph
        if (line !in currentPlan.indices) {
            return ReplayOutcome.Mismatch("line cursor $line outside paragraph plan ${currentPlan.size}")
        }
        val expectedSource = starts[checkpoint.paragraphIndex] + currentPlan[line].startOffset
        if (checkpoint.sourceOffset != expectedSource) {
            return ReplayOutcome.Mismatch(
                "source offset ${checkpoint.sourceOffset} does not match line $line start $expectedSource",
            )
        }
        if (checkpoint.safeReplayOffset != starts[checkpoint.paragraphIndex]) {
            return ReplayOutcome.Mismatch(
                "safe replay offset ${checkpoint.safeReplayOffset} is not the paragraph start " +
                    "${starts[checkpoint.paragraphIndex]}",
            )
        }
        if (checkpoint.paragraphLineCount != currentPlan.size) {
            return ReplayOutcome.Mismatch(
                "paragraph line count ${checkpoint.paragraphLineCount} != ${currentPlan.size}",
            )
        }
        val expectedTail = currentPlan.subList(maxOf(0, line - 2), line)
        if (checkpoint.pendingTail != expectedTail) {
            return ReplayOutcome.Mismatch("pending tail lines do not match the line plan before the cursor")
        }
        val expectedParity = punctuationRunParity(paragraph.text, currentPlan[line].startOffset)
        if (checkpoint.punctuationRunParity != expectedParity) {
            return ReplayOutcome.Mismatch("punctuation run parity changed")
        }
        val expectedToken = latinTokenLengthBefore(paragraph.text, currentPlan[line].startOffset)
        if (checkpoint.latinTokenLength != expectedToken) {
            return ReplayOutcome.Mismatch("latin token state changed")
        }
        if (checkpoint.pageIndex < 0) return ReplayOutcome.Mismatch("negative page index")

        // Re-layout only the current and following paragraphs, starting from the cursor line.
        val linePlans = HashMap<Int, List<ParagraphLineRange>>()
        linePlans[checkpoint.paragraphIndex] = currentPlan
        val visible = ArrayList<VisibleParagraph>()
        val first = VisibleParagraph(checkpoint.paragraphIndex, currentPlan)
        visible += first
        for (i in checkpoint.paragraphIndex + 1 until chapter.paragraphs.size) {
            val plan = layoutParagraph(chapter.paragraphs[i])
            linePlans[i] = plan
            if (plan.isNotEmpty()) visible += VisibleParagraph(i, plan)
        }
        val blocks = visible.mapIndexed { index, vp ->
            val p = chapter.paragraphs[vp.paragraphIndex]
            PageBlock(
                role = if (p.isTitle) PageBlockRole.TITLE else PageBlockRole.BODY,
                lineCount = if (index == 0) vp.lines.size - line else vp.lines.size,
                spacingBefore = p.spacingBefore,
            )
        }
        val assembly = PageAssembler(metrics).assemble(blocks)
        val pages = mapSlices(
            chapter, starts, chapterEnd,
            List(chapter.paragraphs.size) { i -> linePlans[i] ?: emptyList() },
            visible, assembly,
            firstBlockLineBase = line,
            firstBlockParagraphRemaining = currentPlan.size - line,
            pageIndexBase = checkpoint.pageIndex,
        )
        return ReplayOutcome.Success(chapterId = chapter.chapterId, fromPage = checkpoint.pageIndex, pages = pages)
    }

    private fun mapSlices(
        chapter: ChapterReplayDocument,
        starts: List<Int>,
        chapterEnd: Int,
        linePlans: List<List<ParagraphLineRange>>,
        visible: List<VisibleParagraph>,
        assembly: PageAssembly,
        firstBlockLineBase: Int,
        firstBlockParagraphRemaining: Int?,
        pageIndexBase: Int,
    ): List<ChapterPageInfo> {
        val pages = arrayListOf<ChapterPageInfo>()
        for (slice in assembly.pages) {
            val startVp = visible[slice.startBlock]
            val startLine = slice.startLine + (if (slice.startBlock == 0) firstBlockLineBase else 0)
            val endVp = visible[slice.endBlock]
            val endLine = slice.endLine + (if (slice.endBlock == 0) firstBlockLineBase else 0)
            val refs = ArrayList<PlannedLineRef>()
            for (blockIndex in slice.startBlock..slice.endBlock) {
                val vp = visible[blockIndex]
                val originalBase = if (blockIndex == 0) firstBlockLineBase else 0
                val blockLineCount = if (blockIndex == 0) {
                    firstBlockParagraphRemaining ?: vp.lines.size
                } else {
                    vp.lines.size
                }
                val from = if (blockIndex == slice.startBlock) slice.startLine else 0
                val to = if (blockIndex == slice.endBlock) slice.endLine else blockLineCount - 1
                for (k in from..to) {
                    val originalLine = k + originalBase
                    val line = vp.lines[originalLine]
                    refs += PlannedLineRef(
                        paragraphIndex = vp.paragraphIndex,
                        lineInParagraph = originalLine,
                        sourceStart = starts[vp.paragraphIndex] + line.startOffset,
                        sourceEnd = starts[vp.paragraphIndex] + line.endOffset,
                    )
                }
            }
            val sourceStart = refs.first().sourceStart
            pages += ChapterPageInfo(
                pageIndex = pageIndexBase + slice.pageIndex,
                startParagraph = startVp.paragraphIndex,
                startLine = startLine,
                sourceStart = sourceStart,
                sourceEnd = 0, // filled below once the next page start is known
                lines = refs,
            )
            // Keep endBlock/endLine usage explicit for lint/readability.
            check(endVp.paragraphIndex >= 0 && endLine >= 0)
        }
        val finished = pages.mapIndexed { i, page ->
            val end = if (i + 1 < pages.size) pages[i + 1].sourceStart else chapterEnd
            page.copy(sourceEnd = end)
        }
        return finished
    }

    private fun checkpointFor(
        chapter: ChapterReplayDocument,
        starts: List<Int>,
        linePlans: List<List<ParagraphLineRange>>,
        page: ChapterPageInfo,
    ): PageCheckpoint {
        val p = page.startParagraph
        val line = page.startLine
        val plan = linePlans[p]
        val paragraph = chapter.paragraphs[p]
        val text = paragraph.text
        val lastRef = page.lines.last()
        val openParagraph = lastRef.paragraphIndex == p && lastRef.lineInParagraph + 1 < plan.size
        return PageCheckpoint(
            version = CheckpointCodec.FORMAT_VERSION,
            key = chapter.key,
            chapterId = chapter.chapterId,
            pageIndex = page.pageIndex,
            paragraphIndex = p,
            lineInParagraph = line,
            sourceOffset = page.sourceStart,
            safeReplayOffset = starts[p],
            paragraphLineCount = plan.size,
            pendingTail = plan.subList(maxOf(0, line - 2), line).toList(),
            punctuationRunParity = punctuationRunParity(text, plan[line].startOffset),
            latinTokenLength = latinTokenLengthBefore(text, plan[line].startOffset),
            openParagraph = openParagraph,
            firstLineConsumed = p > 0 || line > 0,
        )
    }

    private fun layoutParagraph(paragraph: ChapterParagraph): List<ParagraphLineRange> {
        if (paragraph.text.isEmpty()) return emptyList()
        val cfg = if (paragraph.isTitle) titleConfig else bodyConfig
        val layouter = StreamingParagraphLayouter(cfg, metricsSource, windowCodePoints)
        layouter.append(paragraph.text)
        layouter.finish()
        return layouter.lines.toList()
    }

    private fun paragraphStarts(chapter: ChapterReplayDocument): List<Int> {
        val starts = ArrayList<Int>(chapter.paragraphs.size)
        var cursor = 0
        for (p in chapter.paragraphs) {
            starts += cursor
            cursor += p.text.length + 1 // newline separator between paragraphs
        }
        return starts
    }

    private fun chapterEnd(chapter: ChapterReplayDocument): Int {
        if (chapter.paragraphs.isEmpty()) return 0
        return paragraphStarts(chapter).last() + chapter.paragraphs.last().text.length
    }

    private fun punctuationRunParity(text: String, offset: Int): Int {
        if (offset <= 0 || offset >= text.length) return 0
        val cp = Character.codePointAt(text, offset)
        var i = offset
        var count = 0
        while (i > 0) {
            val prev = Character.codePointBefore(text, i)
            if (prev != cp) break
            count++
            i -= Character.charCount(prev)
        }
        return count and 1
    }

    private fun latinTokenLengthBefore(text: String, offset: Int): Int {
        var i = offset
        var count = 0
        while (i > 0 && count < LONG_TOKEN) {
            val prev = Character.codePointBefore(text, i)
            if (!CjkRules.isLatinish(prev)) break
            count++
            i -= Character.charCount(prev)
        }
        return count
    }
}
