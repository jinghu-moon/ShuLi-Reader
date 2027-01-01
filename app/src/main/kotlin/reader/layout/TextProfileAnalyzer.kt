package reader.layout

import java.util.regex.Pattern

private const val STRONG_MATCHES = 8
private const val MAX_ANALYZE_LINES = 30_000

internal class TocChoice(
    val rule: TocRule?,
    val pattern: Pattern?,
    val candidates: List<TextPreprocessor.TocCandidate>,
    val fallback: Boolean,
)

private class StringSentinelSlice(private val src: String) : CharSequence {
    private var start = 0
    private var end = 0
    fun setRange(s: Int, e: Int) {
        start = s
        end = e
    }
    override val length: Int get() = end - start + 1
    override fun get(index: Int): Char = if (index == 0) '\n' else src[start + index - 1]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
        val sb = StringBuilder(endIndex - startIndex)
        for (k in startIndex until endIndex) sb.append(get(k))
        return sb
    }
    override fun toString(): String = subSequence(0, length).toString()
}

internal fun compileTocRule(r: TocRule): Pattern? =
    try { Pattern.compile(r.rule, Pattern.MULTILINE) } catch (_: Exception) { null }

internal fun pickWrapWidth(hist: IntArray, total: Int, minW: Int, tol: Int): Pair<Int, Double> {
    if (total < 30) return 0 to 0.0
    var bestW = 0
    var bestC = 0
    for (w in minW until hist.size) {
        val c = hist[w] + hist[w - 1]
        if (c > bestC) {
            bestC = c
            bestW = w
        }
    }
    if (bestW == 0 || bestC < total * 0.2) return 0 to 0.0
    var over = 0
    for (w in bestW + tol + 1 until hist.size) over += hist[w]
    if (over > total * 0.05) return 0 to 0.0
    return bestW to bestC.toDouble() / total
}

internal fun chooseTocRule(
    text: String,
    truncated: Boolean,
    options: TextPreprocessor.Options,
): TocChoice {
    val rules = options.tocRules ?: return TocChoice(null, null, emptyList(), false)
    val none = TocChoice(null, null, emptyList(), true)

    options.tocRuleId?.let { id ->
        val r = rules.firstOrNull { it.id == id } ?: return none
        if (r.rule.isEmpty()) return TocChoice(r, null, emptyList(), true)
        val p = compileTocRule(r) ?: return none
        return TocChoice(r, p, emptyList(), false)
    }

    // C01: evaluate every rule on the same 1:1 matching view as title detection.
    val normalized = ChapterMatchView.normalizeText(text)
    // 动态扩容替代无条件 240 KB 预分配（小文件/早期命中省内存）
    var cap = 1024
    var lineStarts = IntArray(cap)
    var lineEnds = IntArray(cap)
    var lineCount = 0
    val n = normalized.length
    var pos = 0
    while (pos < n && lineCount < MAX_ANALYZE_LINES) {
        var e = pos
        while (e < n && normalized[e] != '\n' && normalized[e] != '\r') e++
        if (e >= n && truncated) break
        var te = e
        while (te > pos && trimmable(normalized[te - 1])) te--
        var s = pos
        while (s < te && trimmable(normalized[s])) s++
        if (s < te) {
            if (lineCount == cap) {
                cap = minOf(cap * 2, MAX_ANALYZE_LINES)
                lineStarts = lineStarts.copyOf(cap)
                lineEnds = lineEnds.copyOf(cap)
            }
            lineStarts[lineCount] = s
            lineEnds[lineCount] = te
            lineCount++
        }
        pos = e
        if (pos < n) pos += if (normalized[pos] == '\r' && pos + 1 < n && normalized[pos + 1] == '\n') 2 else 1
    }

    val total = lineCount
    val candidates = ArrayList<TextPreprocessor.TocCandidate>()
    var best: TextPreprocessor.TocCandidate? = null
    var bestPattern: Pattern? = null
    val slice = StringSentinelSlice(normalized)
    for (r in rules.filter { it.enable && it.rule.isNotEmpty() }.sortedBy { it.serialNumber }) {
        val p = compileTocRule(r) ?: continue
        val m = p.matcher(slice)
        var count = 0
        for (li in 0 until total) {
            val ls = lineStarts[li]
            val le = lineEnds[li]
            if (le - ls > options.maxTitleLength) continue
            slice.setRange(ls, le)
            m.reset(slice)
            if (m.find()) count++
        }
        candidates += TextPreprocessor.TocCandidate(r, count)
        val minMatches = if (total < 60) 1 else 3
        if (count < minMatches || count > total * 0.35) continue
        val b = best
        if (b == null || count > b.matches * 1.5 + 2) {
            best = candidates.last()
            bestPattern = p
        }
        if (best.matches >= STRONG_MATCHES) break
    }
    return if (best != null) TocChoice(best.rule, bestPattern, candidates, false)
    else TocChoice(null, null, candidates, true)
}
