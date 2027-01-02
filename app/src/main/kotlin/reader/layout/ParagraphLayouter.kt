package reader.layout

import reader.layout.CjkRules.DASH
import reader.layout.CjkRules.ELLIPSIS
import reader.layout.CjkRules.SPACE
import reader.layout.PunctClass.CLOSE
import reader.layout.PunctClass.OPEN
import reader.layout.PunctClass.STOP
import java.util.concurrent.CancellationException

/**
 * 单个段落的中文微排版引擎（综合 Blink `han_kerning`、`chws_tool`、Typst、Parley、`franken_markdown`、`emacs-kp`、`justif`）：
 * - 贪心快路径 + 坏度超阈值触发零分配 4 档位局部 Knuth–Plass DP（见 [ParagraphKnuthPlass]）
 * - 复用缓冲池见 [ParagraphScratch]
 * - 零分配 `countLines()` 与完整 `layout()` 共用完全相同的断行源码，保证行数 100% 一致
 *
 * L06 ownership: one instance owns its per-run result state (for example the last-line
 * elastic decisions) and must stay on one layout worker thread; its mutable scratch and font
 * probe are worker-local, and only the frozen [TextLine]/[ParagraphLineRange] results it
 * returns may cross threads. After each top-level call the thread's scratch is shrunk under
 * [DEFAULT_SCRATCH_BUDGET_BYTES] if one huge paragraph grew it beyond that budget.
 */
class ParagraphLayouter(
    internal val cfg: LayoutConfig,
    internal val metrics: GlyphMetrics,
    /** L04: windowed huge-paragraph layouts must not trigger the whole-paragraph local DP. */
    internal val allowLocalDp: Boolean = true,
    /** L06: cooperative cancellation polled on the worker thread while this paragraph lays out. */
    internal val cancelSignal: LayoutCancelSignal? = null,
) {
    /** 兼容纯 JVM 测试的便捷构造器（假定全角严格 1em，标点留白 0.5em）。 */
    constructor(cfg: LayoutConfig, measurer: GlyphMeasurer) :
        this(cfg, GlyphMetrics.fixed(cfg.fontSize, measurer))

    internal val em = cfg.fontSize
    private val letterGapPx = cfg.letterSpacingEm * em
    internal val elasticMaxPx = em * ELASTIC_MAX_FACTOR
    private val indentApplies = cfg.align == TextAlign.START || cfg.align == TextAlign.JUSTIFY
    internal val hangAllowed = cfg.hangPunct && (cfg.align == TextAlign.JUSTIFY || cfg.align == TextAlign.END)

    /** L06: this layouter's own copy of its last run's per-line elastic decisions. */
    private var lastLineElastics = FloatArray(0)

    /** L02: number of local Knuth-Plass DP triggers observed (greedy fast path still used first). */
    var knuthPlassTriggerCount: Long = 0L
        private set

    internal fun recordKnuthPlassTrigger() {
        knuthPlassTriggerCount += 1L
    }

    /** L03: number of lines that hold a single grapheme cluster wider than the line width. */
    var overwideClusterCount: Long = 0L
        private set

    /** L03: code-point range of the last over-wide cluster placed alone on its line. */
    var lastOverwideClusterStart: Int = -1
        private set
    var lastOverwideClusterEnd: Int = -1
        private set

    /**
     * L06 cooperative cancellation point, polled on the worker thread while a large paragraph
     * is converted to code points and while its lines are broken. A cancelled or interrupted
     * layout throws [CancellationException]; the finally block of every top-level entry then
     * returns oversized scratch buffers instead of leaving them on the thread.
     */
    private fun checkCancelled() {
        val signal = cancelSignal
        if ((signal != null && signal.isCancelled()) || Thread.currentThread().isInterrupted) {
            throw CancellationException("paragraph layout cancelled")
        }
    }

    fun layout(text: CharSequence, baseOffset: Int = 0): List<TextLine> {
        if (text.isEmpty()) return emptyList()
        val sc = localScratch.get()!!
        try {
            prepare(text, 0, text.length, sc)
            if (sc.n == 0) return emptyList()
            breakLines(sc)
            return List(sc.count) { li ->
                val start = sc.lineStarts[li]
                val end = sc.lineEnds[li]
                val hang = sc.lineHangs[li]
                val elastic = sc.lineElastics[li]
                val indent = indentAt(start)
                buildLine(sc, baseOffset, start, end, hang, elastic, indent, cfg.lineWidth - indent)
            }
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /** 零 String 复制切片排版入口（供 [ChapterLayout] 等直接传章内 `CharArray`）。 */
    fun layout(text: CharArray, startIndex: Int, endIndex: Int, baseOffset: Int = 0): List<TextLine> {
        if (endIndex <= startIndex) return emptyList()
        val sc = localScratch.get()!!
        try {
            prepareChars(text, startIndex, endIndex, sc)
            if (sc.n == 0) return emptyList()
            breakLines(sc)
            return List(sc.count) { li ->
                val start = sc.lineStarts[li]
                val end = sc.lineEnds[li]
                val hang = sc.lineHangs[li]
                val elastic = sc.lineElastics[li]
                val indent = indentAt(start)
                buildLine(sc, baseOffset, start, end, hang, elastic, indent, cfg.lineWidth - indent)
            }
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /** 零分配极速行数统计，与 [layout] 共用完全相同的断行逻辑。 */
    fun countLines(text: CharSequence): Int {
        if (text.isEmpty()) return 0
        val sc = localScratch.get()!!
        try {
            prepare(text, 0, text.length, sc)
            if (sc.n == 0) return 0
            breakLines(sc)
            return sc.count
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /** 零 String 复制、零对象分配切片行数统计（供 [fastCountPages] 直接扫章内 `CharArray`）。 */
    fun countLines(text: CharArray, startIndex: Int, endIndex: Int): Int {
        if (endIndex <= startIndex) return 0
        val sc = localScratch.get()!!
        try {
            prepareChars(text, startIndex, endIndex, sc)
            if (sc.n == 0) return 0
            breakLines(sc)
            return sc.count
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /** L05: lightweight line-end plan; never materialises per-cluster hit boxes. */
    internal fun layoutRanges(text: CharSequence, baseOffset: Int = 0): List<ParagraphLineRange> {
        if (text.isEmpty()) return emptyList()
        val sc = localScratch.get()!!
        try {
            prepare(text, 0, text.length, sc)
            if (sc.n == 0) return emptyList()
            breakLines(sc)
            return List(sc.count) { li ->
                val start = sc.lineStarts[li]
                val end = sc.lineEnds[li]
                val hang = sc.lineHangs[li]
                ParagraphLineRange(
                    startOffset = baseOffset + sc.offs[start],
                    endOffset = baseOffset + (if (end < sc.n) sc.offs[end] else sc.textLen),
                    hangOffset = if (hang >= 0) baseOffset + sc.offs[hang] else -1,
                    lineIndex = li,
                    isParagraphEnd = end >= sc.n,
                    isFirstLine = li == 0,
                    elasticPerMark = sc.lineElastics[li],
                )
            }
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /**
     * L06: elastic squeeze used by line [index] of the most recent line-breaking run of THIS
     * layouter. The decisions are copied out of the thread scratch when the run finishes, so a
     * later paragraph on the same worker cannot change them and scratch trimming cannot lose
     * them.
     */
    internal fun lastLineElastic(index: Int): Float = lastLineElastics[index]

    /**
     * L05 plan replay: materialise only [requested] line indices from recorded line ends,
     * hanging offsets and elastic decisions. No line breaking is performed, so a corrupted
     * plan visibly changes the replay instead of being silently repaired.
     */
    internal fun materializePlannedLines(
        text: CharSequence,
        lines: List<ParagraphLineRange>,
        requested: IntRange,
        baseOffset: Int = 0,
    ): List<TextLine> {
        if (text.isEmpty() || lines.isEmpty()) return emptyList()
        val from = requested.first.coerceAtLeast(0)
        val to = requested.last.coerceAtMost(lines.size - 1)
        if (from > to) return emptyList()
        val sc = localScratch.get()!!
        try {
            prepare(text, 0, text.length, sc)
            if (sc.n == 0) return emptyList()
            fun cpIndexAt(charOffset: Int): Int {
                val rel = charOffset - baseOffset
                if (rel >= sc.textLen) return sc.n
                var lo = 0
                var hi = sc.n
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    if (sc.offs[mid] < rel) lo = mid + 1 else hi = mid
                }
                return lo
            }
            val out = ArrayList<TextLine>(to - from + 1)
            for (i in from..to) {
                val plan = lines[i]
                val start = cpIndexAt(plan.startOffset)
                if (start >= sc.n) continue
                val end = cpIndexAt(plan.endOffset).coerceAtMost(sc.n)
                if (end <= start) continue
                val hang = if (plan.hangOffset >= 0) cpIndexAt(plan.hangOffset) else -1
                val indent = indentAt(start)
                out += buildLine(
                    sc, baseOffset, start, end, hang, plan.elasticPerMark,
                    indent, cfg.lineWidth - indent,
                )
            }
            return out
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    /**
     * L04 bounded-window entry. [text] starts with a small context prefix (for pair squeeze,
     * auto-spacing, word length and dash/ellipsis parity) followed by the uncommitted content
     * starting at [contentStartChar]. Lines are broken only from the content start, offsets are
     * reported relative to the paragraph origin ([baseOffset] is the paragraph offset of
     * `text[0]`), and the window tail is never treated as a paragraph end when
     * [paragraphEnd] is false (no last-line repair, no local DP).
     */
    internal fun layoutWindow(
        text: CharSequence,
        contentStartChar: Int,
        baseOffset: Int,
        paragraphEnd: Boolean,
        leadingRunParity: Int,
    ): List<TextLine> {
        if (text.isEmpty()) return emptyList()
        val sc = localScratch.get()!!
        try {
            prepare(text, 0, text.length, sc)
            if (sc.n == 0) return emptyList()
            var from = 0
            while (from < sc.n && sc.offs[from] < contentStartChar) from++
            if (from >= sc.n) return emptyList()
            if (from > 0 && sc.cps[from] == sc.cps[from - 1]) {
                // Carry the parity of an arbitrarily long identical run across windows.
                sc.runStart[from] = if (leadingRunParity != 0) from - 1 else from
            }
            breakLines(sc, from = from, repairLastLine = paragraphEnd)
            return List(sc.count) { li ->
                val start = sc.lineStarts[li]
                val end = sc.lineEnds[li]
                val hang = sc.lineHangs[li]
                val elastic = sc.lineElastics[li]
                val indent = indentAt(start)
                buildLine(sc, baseOffset, start, end, hang, elastic, indent, cfg.lineWidth - indent)
            }
        } finally {
            sc.trimToBudget(DEFAULT_SCRATCH_BUDGET_BYTES)
        }
    }

    internal fun indentAt(start: Int): Float =
        if (start == 0 && indentApplies) cfg.firstLineIndentEm * em else 0f

    private fun pairSqueeze(prevCp: Int, prevCls: Byte, curCp: Int, curCls: Byte): Int {
        val prevTail = prevCls == CLS_STOP || prevCls == CLS_CLOSE
        val prevCtx = prevCls == CLS_OPEN || CjkRules.isMiddleContext(prevCp) || CjkRules.isFullwidthSpace(prevCp)
        val curCtx = curCls == CLS_OPEN || CjkRules.isMiddleContext(curCp) || CjkRules.isFullwidthSpace(curCp)
        return when {
            prevTail && curCtx -> SQUEEZE_PREV_RIGHT
            prevCtx && curCls == CLS_OPEN -> SQUEEZE_NEXT_LEFT
            cfg.compactPunct && prevTail && (curCls == CLS_STOP || curCls == CLS_CLOSE) -> SQUEEZE_PREV_RIGHT
            else -> SQUEEZE_NONE
        }
    }

    private fun clsByte(cp: Int): Byte = when (CjkRules.punctClass(cp)) {
        OPEN -> CLS_OPEN
        CLOSE -> CLS_CLOSE
        STOP -> CLS_STOP
        PunctClass.NONE -> CLS_NONE
    }

    private fun prepare(text: CharSequence, startIndex: Int, endIndex: Int, sc: ParagraphScratch) {
        val textLen = endIndex - startIndex
        sc.ensure(textLen)
        val cp = sc.cps
        val offs = sc.offs
        var k = 0
        var i = startIndex
        while (i < endIndex) {
            val c = text[i]
            val code = if (c in '\uD800'..'\uDBFF' && i + 1 < endIndex) {
                Character.codePointAt(text, i)
            } else {
                c.code
            }
            cp[k] = code
            offs[k] = i - startIndex
            k++
            i += if (code > 0xFFFF) 2 else 1
        }
        finishPrepare(sc, k, textLen)
    }

    private fun prepareChars(text: CharArray, startIndex: Int, endIndex: Int, sc: ParagraphScratch) {
        val textLen = endIndex - startIndex
        sc.ensure(textLen)
        val cp = sc.cps
        val offs = sc.offs
        var k = 0
        var i = startIndex
        while (i < endIndex) {
            val c = text[i]
            val code = if (c in '\uD800'..'\uDBFF' && i + 1 < endIndex) {
                val lo = text[i + 1]
                if (lo in '\uDC00'..'\uDFFF') Character.toCodePoint(c, lo) else c.code
            } else {
                c.code
            }
            cp[k] = code
            offs[k] = i - startIndex
            k++
            i += if (code > 0xFFFF) 2 else 1
        }
        finishPrepare(sc, k, textLen)
    }

    private fun finishPrepare(sc: ParagraphScratch, k: Int, textLen: Int) {
        sc.n = k
        sc.textLen = textLen
        val cp = sc.cps
        val klass = sc.cls
        val adv = sc.adv
        val lt = sc.lt
        val rt = sc.rt
        val gap = sc.gap
        val rs = sc.runStart
        val tl = sc.tokLen
        val cjkAdv = metrics.cjkAdvance

        for (j in 0 until k) {
            if ((j and CANCEL_CHECK_MASK) == 0) checkCancelled()
            val ch = cp[j]
            if (ch in 0x4E00..0x9FFF) {
                klass[j] = CLS_NONE
                adv[j] = cjkAdv
            } else if (CjkRules.isDefaultIgnorable(ch)) {
                klass[j] = CLS_NONE
                adv[j] = 0f
            } else {
                klass[j] = clsByte(ch)
                adv[j] = metrics.advance(if (ch == CjkRules.NBSP) SPACE else ch)
            }
            lt[j] = 0f
            rt[j] = 0f
            gap[j] = 0f
            tl[j] = 0
        }

        var s = 0
        while (s < k) {
            if (CjkRules.isLatinish(cp[s])) {
                var e = s
                while (e < k && CjkRules.isLatinish(cp[e])) e++
                val len = e - s
                for (m in s until e) tl[m] = len
                s = e
            } else {
                s++
            }
        }

        val autoSpacePx = cfg.autoSpaceEm * em
        for (j in 0 until k) {
            if ((j and CANCEL_CHECK_MASK) == 0) checkCancelled()
            rs[j] = if (j > 0 && cp[j] == cp[j - 1]) rs[j - 1] else j
            if (j == 0) continue
            val prevCp = cp[j - 1]
            val curCp = cp[j]
            val prevCls = klass[j - 1]
            val curCls = klass[j]
            if (prevCls != CLS_NONE || curCls != CLS_NONE) {
                when (pairSqueeze(prevCp, prevCls, curCp, curCls)) {
                    SQUEEZE_PREV_RIGHT -> rt[j - 1] = metrics.rightTrim(prevCp)
                    SQUEEZE_NEXT_LEFT -> lt[j] = metrics.leftTrim(curCp)
                }
            }
            if (autoSpacePx > 0f) {
                val pHan = prevCp in 0x4E00..0x9FFF
                val qHan = curCp in 0x4E00..0x9FFF
                if (pHan && qHan) continue
                val qLeads = CjkRules.isLatinAlnum(curCp) ||
                    (CjkRules.isCurrency(curCp) && j + 1 < k && CjkRules.isDigit(cp[j + 1]))
                val pTrails = CjkRules.isLatinAlnum(prevCp) ||
                    (CjkRules.isNumberSuffix(prevCp) && j >= 2 && CjkRules.isLatinAlnum(cp[j - 2]))
                val mixed = ((pHan || CjkRules.isIdeographLike(prevCp)) && qLeads) ||
                    (pTrails && (qHan || CjkRules.isIdeographLike(curCp)))
                if (mixed) {
                    val skipUnit = !cfg.autoSpaceNumberUnits &&
                        ((CjkRules.isDigit(curCp) && CjkRules.isNumberUnit(prevCp)) ||
                            (CjkRules.isDigit(prevCp) && CjkRules.isNumberUnit(curCp)))
                    if (!skipUnit) gap[j] = autoSpacePx
                }
            }
        }
    }

    internal fun isTail(sc: ParagraphScratch, i: Int): Boolean {
        val c = sc.cls[i]
        return c == CLS_STOP || c == CLS_CLOSE
    }

    internal fun widthAt(sc: ParagraphScratch, i: Int, start: Int): Float {
        val startTrim = if (i == start && sc.cls[i] == CLS_OPEN && sc.lt[i] == 0f) metrics.leftTrim(sc.cps[i]) else 0f
        return (sc.adv[i] - sc.lt[i] - sc.rt[i] - startTrim).coerceAtLeast(0f)
    }

    internal fun endTrimOf(sc: ParagraphScratch, i: Int): Float =
        if (isTail(sc, i) && sc.rt[i] == 0f) metrics.rightTrim(sc.cps[i]) else 0f

    internal fun charGap(sc: ParagraphScratch, i: Int, start: Int): Float {
        if (i <= start) return 0f
        val base = sc.gap[i]
        if (letterGapPx == 0f) return base
        val prev = sc.cps[i - 1]
        val cur = sc.cps[i]
        val squeezedPair = sc.rt[i - 1] > 0f || sc.lt[i] > 0f
        return if (!squeezedPair && !(prev == cur && (prev == DASH || prev == ELLIPSIS))) {
            base + letterGapPx
        } else {
            base
        }
    }

    internal fun absorbSpaces(sc: ParagraphScratch, end: Int): Int {
        var e = end
        while (e < sc.n) {
            val cp = sc.cps[e]
            if (cp == SPACE) {
                e++
            } else if (CjkRules.isDefaultIgnorable(cp) && cp != WORD_JOINER) {
                e++
            } else {
                break
            }
        }
        return e
    }

    /** True when a code point extends the previous grapheme cluster (never starts a line). */
    internal fun isGraphemeExtend(cp: Int): Boolean {
        if (cp == ZWJ || cp == ZWNJ) return true
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        if (cp in 0x1F3FB..0x1F3FF) return true // emoji skin tone modifiers
        if (cp in 0xE0020..0xE007F) return true // emoji tag sequences
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    /**
     * L03: true when a cluster boundary may exist before code point [index]. Surrogate pairs
     * are already single code points; combining marks, variation selectors, ZWJ/ZWNJ, emoji
     * modifiers/tags and a ZWJ-joined continuation never start a new cluster. Regional
     * indicator pairs (flags) stay together.
     */
    internal fun isGraphemeBoundary(sc: ParagraphScratch, index: Int): Boolean {
        if (index <= 0 || index >= sc.n) return true
        val prev = sc.cps[index - 1]
        val cur = sc.cps[index]
        if (prev == ZWJ) return false
        if (isGraphemeExtend(cur)) return false
        if (isRegionalIndicator(prev) && isRegionalIndicator(cur)) {
            var count = 0
            var i = index - 1
            while (i >= 0 && isRegionalIndicator(sc.cps[i])) {
                count++
                i--
            }
            if (count % 2 == 1) return false
        }
        return true
    }

    internal fun canBreakBefore(sc: ParagraphScratch, b: Int): Boolean {
        val a = sc.cps[b - 1]
        val c = sc.cps[b]
        if (!isGraphemeBoundary(sc, b)) return false
        if (a == WORD_JOINER || c == WORD_JOINER) return false
        if (CjkRules.isNoBreakSpace(a) || CjkRules.isNoBreakSpace(c)) return false
        if (CjkRules.isNoBreakDash(a) || CjkRules.isNoBreakDash(c)) return false
        if (CjkRules.isNoEnd(a)) return false
        if (CjkRules.isDigit(a) && CjkRules.isNumberUnit(c)) return false
        if (a == '第'.code && CjkRules.isDigit(c)) return false
        if (c == SPACE) {
            val e = absorbSpaces(sc, b)
            return e >= sc.n || !CjkRules.isNoStart(sc.cps[e], cfg.strictBreakDashEllipsis)
        }
        if (CjkRules.isNoStart(c, cfg.strictBreakDashEllipsis)) return false
        if (a == c && (a == DASH || a == ELLIPSIS) && (b - sc.runStart[b]) % 2 == 1) return false
        if (CjkRules.isLatinish(a) && CjkRules.isLatinish(c)) {
            if (sc.tokLen[b] >= LONG_TOKEN && CjkRules.isSoftBreakAfter(a) && !CjkRules.isSoftBreakAfter(c)) {
                return true
            }
            if (cfg.allowShortAsciiBreak && CjkRules.isShortAsciiBreakAfter(a) && !CjkRules.isShortAsciiBreakAfter(c)) {
                if (a == '/'.code && c == '/'.code) return false
                if (a == '-'.code && c == '-'.code) return false
                if (a == '-'.code && CjkRules.isDigit(c)) {
                    return b >= 2 && CjkRules.isLatinAlnum(sc.cps[b - 2])
                }
                if (a == ','.code && CjkRules.isLatinAlnum(c)) return true
                if (a == '/'.code && sc.tokLen[b] >= 8) return true
            }
            return false
        }
        return true
    }

    /**
     * L03 relaxed break: word-boundary restrictions (Latin token break rules) are ignored,
     * while grapheme clusters, no-break spaces/joiners/dashes, head/tail punctuation rules and
     * punctuation pairing remain enforced. Used only when no legal soft break fits.
     */
    internal fun canBreakRelaxed(sc: ParagraphScratch, b: Int): Boolean {
        val a = sc.cps[b - 1]
        val c = sc.cps[b]
        if (!isGraphemeBoundary(sc, b)) return false
        if (a == WORD_JOINER || c == WORD_JOINER) return false
        if (CjkRules.isNoBreakSpace(a) || CjkRules.isNoBreakSpace(c)) return false
        if (CjkRules.isNoBreakDash(a) || CjkRules.isNoBreakDash(c)) return false
        if (CjkRules.isNoEnd(a)) return false
        if (CjkRules.isDigit(a) && CjkRules.isNumberUnit(c)) return false
        if (a == '第'.code && CjkRules.isDigit(c)) return false
        if (c == SPACE) {
            val e = absorbSpaces(sc, b)
            return e >= sc.n || !CjkRules.isNoStart(sc.cps[e], cfg.strictBreakDashEllipsis)
        }
        if (CjkRules.isNoStart(c, cfg.strictBreakDashEllipsis)) return false
        if (a == c && (a == DASH || a == ELLIPSIS) && (b - sc.runStart[b]) % 2 == 1) return false
        return true
    }

    internal fun breakPenalty(sc: ParagraphScratch, b: Int): Double {
        if (b <= 0 || b >= sc.n) return 0.0
        if (!canBreakBefore(sc, b)) return INF_PENALTY
        val a = sc.cps[b - 1]
        val c = sc.cps[b]
        if (CjkRules.isLatinish(a) && CjkRules.isLatinish(c)) {
            if (a == '-'.code && CjkRules.isDigit(c) && b >= 2 && CjkRules.isDigit(sc.cps[b - 2])) {
                return NEAR_PROHIBITIVE_PENALTY
            }
            return SOFT_BREAK_PENALTY
        }
        return 0.0
    }

    private fun computeElasticBudget(sc: ParagraphScratch, start: Int, exclusiveEnd: Int) {
        var marks = 0
        var totalCap = 0f
        for (idx in start until exclusiveEnd) {
            if (isTail(sc, idx) && sc.rt[idx] == 0f) {
                val cap = minOf(metrics.rightTrim(sc.cps[idx]), elasticMaxPx)
                if (cap > 0.01f) {
                    marks++
                    totalCap += cap
                }
            }
        }
        sc.elasticMarks = marks
        sc.elasticCap = totalCap
    }

    internal fun findEnd(sc: ParagraphScratch, start: Int, maxW: Float): Int {
        sc.hangAt = -1
        sc.elasticPerMark = 0f
        var x = 0f
        var i = start
        val n = sc.n
        val cps = sc.cps
        while (i < n) {
            val g = charGap(sc, i, start)
            if (cps[i] == SPACE) {
                if (x + g <= maxW + EPS) {
                    x += g + sc.adv[i]
                    i++
                    continue
                } else {
                    break
                }
            }
            val w = widthAt(sc, i, start)
            val trimEnd = endTrimOf(sc, i)
            if (x + g + w - trimEnd <= maxW + EPS) {
                x += g + w
                i++
            } else {
                break
            }
        }
        if (i >= n) return n

        if (hangAllowed && isTail(sc, i) && x <= maxW + EPS) {
            val e = i + 1
            if (e >= n || canBreakBefore(sc, e)) {
                sc.hangAt = i
                return absorbSpaces(sc, e)
            }
        }

        if (cfg.elasticSqueeze && i > start && !canBreakBefore(sc, i)) {
            val g = charGap(sc, i, start)
            val w = widthAt(sc, i, start)
            val trimEnd = endTrimOf(sc, i)
            val overflow = (x + g + w - trimEnd) - maxW
            if (overflow > 0f) {
                computeElasticBudget(sc, start, i)
                val marks = sc.elasticMarks
                val cap = sc.elasticCap
                if (marks > 0 && overflow <= cap + EPS) {
                    val e = i + 1
                    if (e >= n || canBreakBefore(sc, e)) {
                        sc.elasticPerMark = (overflow / marks).coerceAtMost(elasticMaxPx)
                        return absorbSpaces(sc, e)
                    }
                }
            }
        }

        var b = i
        while (b > start && !canBreakBefore(sc, b)) b--
        if (b > start) return absorbSpaces(sc, b)

        // L03 fallback order: no legal soft break -> relax word boundaries at the largest
        // allowed grapheme boundary that fits -> put the whole first unbreakable unit alone.
        var bestBoundary = start
        var pos = start
        while (pos < n) {
            var next = pos + 1
            while (next < n && !isGraphemeBoundary(sc, next)) next++
            if (next > i) break
            if (canBreakRelaxed(sc, next)) bestBoundary = next
            pos = next
        }
        if (bestBoundary > start) return absorbSpaces(sc, bestBoundary)
        var clusterEnd = start + 1
        while (clusterEnd < n && !(isGraphemeBoundary(sc, clusterEnd) && canBreakRelaxed(sc, clusterEnd))) {
            clusterEnd++
        }
        overwideClusterCount += 1L
        lastOverwideClusterStart = start
        lastOverwideClusterEnd = clusterEnd
        return absorbSpaces(sc, clusterEnd)
    }

    private fun breakLines(sc: ParagraphScratch, from: Int = 0, repairLastLine: Boolean = true) {
        sc.resetLines()
        var start = from
        val n = sc.n
        while (start < n) {
            if ((sc.count and CANCEL_LINE_MASK) == 0) checkCancelled()
            val end = findEnd(sc, start, cfg.lineWidth - indentAt(start))
            sc.addLine(start, end, sc.hangAt, sc.elasticPerMark)
            start = end
        }
        if (repairLastLine) avoidShortLastLine(sc)
        if (repairLastLine && allowLocalDp && shouldTryLocalDp(sc)) {
            tryLocalKnuthPlass(sc)
            avoidShortLastLine(sc)
        }
        // L06: the line-plan elastic decisions are result state of this layouter, not of the
        // reusable thread scratch. Capture them before the scratch may be trimmed.
        val elasticCount = sc.count
        if (lastLineElastics.size < elasticCount) {
            lastLineElastics = FloatArray(maxOf(elasticCount, 32))
        }
        System.arraycopy(sc.lineElastics, 0, lastLineElastics, 0, elasticCount)
    }

    internal fun stretchWeight(sc: ParagraphScratch, a: Int, c: Int): Float {
        val ca = sc.cps[a]
        val cc = sc.cps[c]
        if (cc == SPACE || CjkRules.isDefaultIgnorable(ca) || CjkRules.isDefaultIgnorable(cc)) return 0f
        if (ca == SPACE) return 3f
        if (sc.cls[a] == CLS_OPEN) return 0f
        val ccCls = sc.cls[c]
        if (ccCls == CLS_STOP || ccCls == CLS_CLOSE) return 0f
        if (ca == cc && (ca == DASH || ca == ELLIPSIS)) return 0f
        if (CjkRules.isLatinish(ca) && CjkRules.isLatinish(cc)) return 0f
        if (isTail(sc, a)) return 2f
        return 1f
    }

    private fun buildLine(
        sc: ParagraphScratch,
        base: Int,
        start: Int,
        end: Int,
        hangIdx: Int,
        elasticPerMark: Float,
        indent: Float,
        maxW: Float,
    ): TextLine {
        val size = end - start
        val isLast = end >= sc.n
        var lastIdx = end - 1
        while (lastIdx > start && (sc.cps[lastIdx] == SPACE || CjkRules.isDefaultIgnorable(sc.cps[lastIdx]))) lastIdx--

        val ew = FloatArray(size)
        val el = FloatArray(size)
        val er = FloatArray(size)
        val ag = FloatArray(size)

        for (k in 0 until size) {
            val i = start + k
            if (i > lastIdx || i == hangIdx) continue
            var l = sc.lt[i]
            var right = sc.rt[i]
            if (i == start && sc.cls[i] == CLS_OPEN && l == 0f) l = metrics.leftTrim(sc.cps[i])
            if (i == lastIdx && hangIdx < 0 && isTail(sc, i) && right == 0f) {
                right = metrics.rightTrim(sc.cps[i])
            } else if (elasticPerMark > 0f && isTail(sc, i) && sc.rt[i] == 0f) {
                right = minOf(metrics.rightTrim(sc.cps[i]), elasticPerMark)
            }
            el[k] = l
            er[k] = right
            ew[k] = (sc.adv[i] - l - right).coerceAtLeast(0f)
            if (k > 0) ag[k] = sc.gap[i]
        }

        val contentEnd = (if (hangIdx >= 0) hangIdx else lastIdx + 1) - start
        var nat = 0f
        for (k in 0 until contentEnd) {
            nat += ew[k] + (if (k > 0) charGap(sc, start + k, start) else 0f)
        }

        val extra = sc.extra
        val justifyActive = cfg.align == TextAlign.JUSTIFY && !isLast
        if (justifyActive) {
            var leftover = maxW - nat
            if (leftover > EPS) {
                var totalRelax = 0f
                for (k in 0 until contentEnd) {
                    val i = start + k
                    totalRelax += sc.lt[i] + sc.rt[i]
                }
                if (totalRelax > EPS) {
                    val relaxRatio = minOf(1f, leftover / totalRelax)
                    var restored = 0f
                    for (k in 0 until contentEnd) {
                        val i = start + k
                        val rl = sc.lt[i] * relaxRatio
                        val rr = sc.rt[i] * relaxRatio
                        if (rl > 0f || rr > 0f) {
                            el[k] = (el[k] - rl).coerceAtLeast(0f)
                            er[k] = (er[k] - rr).coerceAtLeast(0f)
                            ew[k] += rl + rr
                            restored += rl + rr
                        }
                    }
                    leftover = (leftover - restored).coerceAtLeast(0f)
                }
            }
            val wgt = sc.wgt
            var total = 0f
            for (k in 1 until contentEnd) {
                val wk = stretchWeight(sc, start + k - 1, start + k)
                wgt[k] = wk
                total += wk
            }
            if (total > 0f && leftover > 0f) {
                val per = minOf(leftover / total, cfg.maxStretchEm * em)
                for (k in 1 until contentEnd) extra[k] = per * wgt[k]
            } else {
                for (k in 1 until contentEnd) extra[k] = 0f
            }
        }

        val boxLeft = FloatArray(size)
        val drawLeft = FloatArray(size)
        var pos = indent
        for (k in 0 until size) {
            if (k > 0) {
                pos += charGap(sc, start + k, start)
                if (justifyActive && k < contentEnd) pos += extra[k]
            }
            boxLeft[k] = pos
            drawLeft[k] = pos - el[k]
            pos += ew[k]
        }

        val shift = when (cfg.align) {
            TextAlign.END, TextAlign.CENTER -> {
                val contentRight = if (contentEnd > 0) boxLeft[contentEnd - 1] + ew[contentEnd - 1] else indent
                val free = cfg.lineWidth - contentRight
                if (cfg.align == TextAlign.END) free else free / 2f
            }
            else -> 0f
        }
        if (shift > 0f) {
            for (k in 0 until size) {
                boxLeft[k] += shift
                drawLeft[k] += shift
            }
        }

        return TextLine(
            offsets = IntArray(size) { base + sc.offs[start + it] },
            codePoints = IntArray(size) { sc.cps[start + it] },
            boxLeft = boxLeft,
            widths = ew,
            drawLeft = drawLeft,
            endOffset = base + (if (end < sc.n) sc.offs[end] else sc.textLen),
            isParagraphEnd = isLast,
            hangIndex = if (hangIdx >= 0) hangIdx - start else -1,
            squeezeLeft = el,
            squeezeRight = er,
            autoGap = ag,
        )
    }

    companion object {
        private const val SQUEEZE_NONE = 0
        private const val SQUEEZE_PREV_RIGHT = 1
        private const val SQUEEZE_NEXT_LEFT = 2
        private const val ZWJ = 0x200D
        private const val ZWNJ = 0x200C
        private const val WORD_JOINER = 0x2060
        private const val CANCEL_CHECK_MASK = 0xFFFF
        private const val CANCEL_LINE_MASK = 63

        private val localScratch = object : ThreadLocal<ParagraphScratch>() {
            override fun initialValue(): ParagraphScratch = ParagraphScratch()
        }

        /** L06: array payload bytes currently retained by the calling thread's reusable scratch. */
        @JvmStatic
        fun retainedScratchBytes(): Long = localScratch.get()!!.retainedBytes()

        /** L06: peak bytes observed by the calling thread's reusable scratch since creation. */
        @JvmStatic
        fun peakScratchBytes(): Long = localScratch.get()!!.peakBytes
    }
}
