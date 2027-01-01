package reader.layout

/**
 * 分页与快路径计数的唯一规则源：
 * - [ChapterLayout] 按需逐页惰性排版，每页释放一次锁；
 * - [fastCountPages] 复用完全相同的装页、对称孤/寡行、3 行防拆与标题防落单规则，
 *   保证 `fastCountPages(...) == ChapterLayout(...).pageCount` 严格一致。
 */
data class PageMetrics(
    val pageHeight: Float,
    val lineHeight: Float,
    val paragraphSpacing: Float = 0f,
    val titleLineHeight: Float = lineHeight,
    val titleSpacingAfter: Float = paragraphSpacing,
    val widowOrphanControl: Boolean = true,
) {
    fun hashCodeForPages(): Int {
        var h = pageHeight.toBits()
        h = 31 * h + lineHeight.toBits()
        h = 31 * h + paragraphSpacing.toBits()
        h = 31 * h + titleLineHeight.toBits()
        h = 31 * h + titleSpacingAfter.toBits()
        h = 31 * h + (if (widowOrphanControl) 1 else 0)
        return h
    }
}

class Layouters(val body: ParagraphLayouter, val title: ParagraphLayouter = body)

class PageLine(val paragraph: Int, val line: TextLine, val y: Float, val isTitle: Boolean = false)

class Page(val index: Int, val lines: List<PageLine>) {
    val startOffset: Int get() = lines.first().line.startOffset
    val endOffset: Int get() = lines.last().line.endOffset

    /**
     * 将版心相对坐标 `(x, y)` 精确映射到章内 UTF-16 字符偏移（供长按划词/段内纠错光标定位使用）。
     */
    fun hitTestCharOffset(
        x: Float,
        y: Float,
        bodyLineHeightPx: Float,
        titleLineHeightPx: Float,
    ): Int {
        if (lines.isEmpty()) return 0
        var chosen = lines.first()
        var bestDist = Float.MAX_VALUE
        for (pl in lines) {
            val lh = if (pl.isTitle) titleLineHeightPx else bodyLineHeightPx
            if (y >= pl.y && y <= pl.y + lh) {
                chosen = pl
                break
            }
            val center = pl.y + lh * 0.5f
            val dist = kotlin.math.abs(y - center)
            if (dist < bestDist) {
                bestDist = dist
                chosen = pl
            }
        }
        return chosen.line.hitTestOffset(x)
    }
}

/** 按字面框 `boxLeft`/`widths` 将行内 `x` 映射到最接近的 UTF-16 偏移。 */
fun TextLine.hitTestOffset(x: Float): Int {
    if (size == 0) return 0
    if (x <= boxLeft[0]) return offsets[0]
    for (k in 0 until size) {
        val left = boxLeft[k]
        val right = left + widths[k]
        if (x <= right) {
            val mid = left + widths[k] * 0.5f
            return if (x < mid) offsets[k] else if (k + 1 < size) offsets[k + 1] else endOffset
        }
    }
    return endOffset
}

/** 单行选区高亮矩形（页面正文坐标系，相对于 `bodyTopPx` 与 `horizontalPadding`）。 */
data class SelectionRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * 命中单个字形对应的 `[startOffset, endOffset)` 区间，供长按起始选中单字使用（避免零宽选区）。
 */
fun Page.hitTestGlyphRange(
    x: Float,
    y: Float,
    bodyLineHeightPx: Float,
    titleLineHeightPx: Float,
): Pair<Int, Int>? {
    if (lines.isEmpty()) return null
    var chosen = lines.first()
    var bestDist = Float.MAX_VALUE
    for (pl in lines) {
        val lh = if (pl.isTitle) titleLineHeightPx else bodyLineHeightPx
        if (y >= pl.y && y <= pl.y + lh) {
            chosen = pl
            break
        }
        val dist = kotlin.math.abs(y - (pl.y + lh * 0.5f))
        if (dist < bestDist) {
            bestDist = dist
            chosen = pl
        }
    }
    val line = chosen.line
    if (line.size == 0) return null
    var picked = line.size - 1
    if (x <= line.boxLeft[0]) {
        picked = 0
    } else {
        for (k in 0 until line.size) {
            if (x <= line.boxLeft[k] + line.widths[k]) {
                picked = k
                break
            }
        }
    }
    val s = line.offsets[picked]
    val e = if (picked + 1 < line.size) line.offsets[picked + 1] else line.endOffset
    return if (e > s) s to e else s to (s + 1)
}

/**
 * 计算章节内 UTF-16 选区 `[selStart, selEnd)` 在当前页上各行的精确字形高亮矩形。
 */
fun Page.selectionRects(
    selStart: Int,
    selEnd: Int,
    bodyLineHeightPx: Float,
    titleLineHeightPx: Float,
    bodyGlyphHeightPx: Float = bodyLineHeightPx * 0.68f,
    titleGlyphHeightPx: Float = titleLineHeightPx * 0.72f,
): List<SelectionRect> {
    val start = minOf(selStart, selEnd)
    val end = maxOf(selStart, selEnd)
    if (end <= start || lines.isEmpty()) return emptyList()
    val result = ArrayList<SelectionRect>(4)
    for (pl in lines) {
        val line = pl.line
        if (line.size == 0) continue
        if (line.endOffset <= start || line.offsets[0] >= end) continue
        var minLeft = Float.MAX_VALUE
        var maxRight = Float.MIN_VALUE
        for (k in 0 until line.size) {
            val gs = line.offsets[k]
            val ge = if (k + 1 < line.size) line.offsets[k + 1] else line.endOffset
            if (ge > start && gs < end) {
                val l = line.boxLeft[k]
                val r = l + line.widths[k]
                if (l < minLeft) minLeft = l
                if (r > maxRight) maxRight = r
            }
        }
        if (minLeft < maxRight) {
            val lh = if (pl.isTitle) titleLineHeightPx else bodyLineHeightPx
            val gh = (if (pl.isTitle) titleGlyphHeightPx else bodyGlyphHeightPx).coerceIn(1f, lh)
            val padY = ((lh - gh) * 0.5f).coerceAtLeast(0f)
            result.add(
                SelectionRect(
                    left = minLeft,
                    top = pl.y + padY,
                    right = maxRight,
                    bottom = pl.y + lh - padY,
                ),
            )
        }
    }
    return result
}

private const val PAGE_EPS = 0.01f

/**
 * 吸收 Typst `LineChild.need` 模型的统一「孤行 / 3 行防拆 / 标题 keep-with-next」决策函数：
 * 只有在下一页确实能放下 `need` 时才提前换页，绝不造成无限推页。
 */
private fun shouldBreakBeforeLine(
    metrics: PageMetrics,
    y: Float,
    gap: Float,
    lh: Float,
    linesOnPage: Int,
    curIdx: Int,
    paraLineCount: Int,
    isTitle: Boolean,
    hasFollowingParagraph: Boolean,
): Boolean {
    if (!metrics.widowOrphanControl || linesOnPage <= 0 || curIdx != 0) return false
    val need = when {
        isTitle && hasFollowingParagraph ->
            paraLineCount * lh + metrics.titleSpacingAfter + metrics.lineHeight
        !isTitle && paraLineCount == 3 -> 3f * lh
        !isTitle && paraLineCount >= 2 -> 2f * lh
        else -> return false
    }
    return y + gap + need > metrics.pageHeight + PAGE_EPS && need <= metrics.pageHeight + PAGE_EPS
}

/** 寡行决策：若仅剩 1 行会孤零零掉到下一页，回带本页末行（前提本页至少保留 2 行）。 */
private fun shouldPullLastLineToNextPage(
    metrics: PageMetrics,
    linesOnPage: Int,
    remainingInParagraph: Int,
    isTitle: Boolean,
): Boolean {
    if (!metrics.widowOrphanControl || isTitle) return false
    return linesOnPage >= 2 && remainingInParagraph == 1
}

/** 极速统计一章总页数（零 String/IntArray/TextLine 分配，与 [ChapterLayout.pageCount] 严格一致）。 */
fun fastCountPages(
    text: CharArray,
    metrics: PageMetrics,
    layouters: Layouters,
    hasTitle: Boolean,
    length: Int = text.size,
): Int {
    if (length <= 0) return 0
    val n = minOf(length, text.size)
    var pages = 0
    var scanPos = 0
    var hasMoreParas = true
    var curPara = -1
    var curLineCount = 0
    var curIdx = 0

    var linesInPage = 0
    var y = 0f

    while (true) {
        if (curIdx >= curLineCount) {
            if (!hasMoreParas) break
            curPara++
            val s = scanPos
            var e = s
            while (e < n && text[e] != '\n') e++
            if (e < n) {
                scanPos = e + 1
            } else {
                scanPos = n
                hasMoreParas = false
            }
            if (e <= s) {
                curLineCount = 0
                curIdx = 0
                continue
            }
            val layouter = if (hasTitle && curPara == 0) layouters.title else layouters.body
            curLineCount = layouter.countLines(text, s, e)
            curIdx = 0
            if (curLineCount == 0) continue
        }

        val isTitle = hasTitle && curPara == 0
        val lh = if (isTitle) metrics.titleLineHeight else metrics.lineHeight
        val gap = when {
            linesInPage == 0 || curIdx > 0 -> 0f
            hasTitle && curPara == 1 -> metrics.titleSpacingAfter
            else -> metrics.paragraphSpacing
        }

        if (shouldBreakBeforeLine(metrics, y, gap, lh, linesInPage, curIdx, curLineCount, isTitle, hasMoreParas)) {
            pages++
            linesInPage = 0
            y = 0f
            continue
        }

        if (linesInPage > 0 && y + gap + lh > metrics.pageHeight + PAGE_EPS) {
            val remaining = curLineCount - curIdx
            if (curIdx > 0 && shouldPullLastLineToNextPage(metrics, linesInPage, remaining, isTitle)) {
                curIdx--
            }
            pages++
            linesInPage = 0
            y = 0f
            continue
        }

        y += gap + lh
        linesInPage++
        curIdx++
    }
    if (linesInPage > 0) pages++
    return pages
}

class ChapterLayout(
    val chapter: Int,
    private val text: CharArray,
    private val metrics: PageMetrics,
    private val layouters: Layouters,
    val hasTitle: Boolean,
) {
    private val starts = ChapterText.paragraphStarts(text)
    private val pages = ArrayList<Page>()
    private var nextPara = 0
    private var curPara = -1
    private var curLines: List<TextLine> = emptyList()
    private var curIdx = 0

    @Volatile var isComplete = false
        private set

    val charCount: Int get() = text.size

    val computedPages: Int get() = synchronized(this) { pages.size }

    fun page(i: Int): Page? {
        if (i < 0) return null
        while (true) {
            synchronized(this) {
                if (i < pages.size) return pages[i]
                if (isComplete) return null
                nextPage()
            }
        }
    }

    fun complete(): ChapterLayout {
        while (true) {
            val done = synchronized(this) {
                if (isComplete) true else { nextPage(); isComplete }
            }
            if (done) break
        }
        return this
    }

    val pageCount: Int
        get() {
            complete()
            return synchronized(this) { pages.size }
        }

    fun pageOf(charOffset: Int): Int {
        while (true) {
            val result = synchronized(this) {
                if (!isComplete && (pages.isEmpty() || pages[pages.size - 1].startOffset <= charOffset)) {
                    nextPage()
                    null
                } else if (pages.isEmpty()) {
                    0
                } else {
                    var lo = 0
                    var hi = pages.size - 1
                    while (lo < hi) {
                        val mid = (lo + hi + 1) ushr 1
                        if (pages[mid].startOffset <= charOffset) lo = mid else hi = mid - 1
                    }
                    lo
                }
            }
            if (result != null) return result
        }
    }

    private fun layoutParagraph(p: Int): List<TextLine> {
        val s = starts[p]
        val e = if (p + 1 < starts.size) starts[p + 1] - 1 else text.size
        if (e <= s) return emptyList()
        val layouter = if (hasTitle && p == 0) layouters.title else layouters.body
        return layouter.layout(text, s, e, baseOffset = s)
    }

    private fun nextPage() {
        val lines = ArrayList<PageLine>()
        var y = 0f
        while (true) {
            if (curIdx >= curLines.size) {
                if (nextPara >= starts.size) {
                    isComplete = true
                    break
                }
                curPara = nextPara++
                curLines = layoutParagraph(curPara)
                curIdx = 0
                if (curLines.isEmpty()) continue
            }
            val titleLine = hasTitle && curPara == 0
            val lh = if (titleLine) metrics.titleLineHeight else metrics.lineHeight
            val gap = when {
                lines.isEmpty() || curIdx > 0 -> 0f
                hasTitle && curPara == 1 -> metrics.titleSpacingAfter
                else -> metrics.paragraphSpacing
            }
            if (shouldBreakBeforeLine(metrics, y, gap, lh, lines.size, curIdx, curLines.size, titleLine, nextPara < starts.size)) {
                break
            }
            if (lines.isNotEmpty() && y + gap + lh > metrics.pageHeight + PAGE_EPS) {
                val remaining = curLines.size - curIdx
                if (curIdx > 0 && shouldPullLastLineToNextPage(metrics, lines.size, remaining, titleLine)) {
                    lines.removeAt(lines.lastIndex)
                    curIdx--
                }
                break
            }
            y += gap
            lines += PageLine(curPara, curLines[curIdx], y, isTitle = titleLine)
            y += lh
            curIdx++
        }
        if (lines.isNotEmpty()) pages += Page(pages.size, lines)
    }
}
