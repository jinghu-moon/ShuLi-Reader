package reader.layout

internal const val EPS = 0.01f
internal const val LONG_TOKEN = 16
internal const val ELASTIC_MAX_FACTOR = 0.22f
internal const val TRIGGER_STRETCH_EM = 0.15f
internal const val TRIGGER_ELASTIC_EM = 0.14f
internal const val STRETCH_UNIT_EM = 0.125f
internal const val MAX_DP_GLYPHS = 600

internal const val INF_PENALTY = 10_000.0
internal const val SOFT_BREAK_PENALTY = 50.0
internal const val NEAR_PROHIBITIVE_PENALTY = 9_999.0
internal const val LINE_PENALTY = 10.0
internal const val ADJ_DEMERITS = 3_000.0
internal const val INF_DEM = 1e18

internal const val CLS_NONE: Byte = 0
internal const val CLS_OPEN: Byte = 1
internal const val CLS_CLOSE: Byte = 2
internal const val CLS_STOP: Byte = 3

/**
 * 段落排版复用缓冲池（按线程 `ThreadLocal` 持有，热路径零对象分配）。
 */
internal class ParagraphScratch {
    var n = 0
    var textLen = 0
    var cps = IntArray(256)
    var offs = IntArray(256)
    var cls = ByteArray(256)
    var adv = FloatArray(256)
    var lt = FloatArray(256)
    var rt = FloatArray(256)
    var gap = FloatArray(256)
    var runStart = IntArray(256)
    var tokLen = IntArray(256)
    var extra = FloatArray(256)
    var wgt = FloatArray(256)

    var hangAt = -1
    var elasticPerMark = 0f
    var elasticMarks = 0
    var elasticCap = 0f
    var segNat = 0f
    var segStretch = 0f
    var segElasticCap = 0f
    var segElasticMarks = 0
    var ldBaseDem = 0.0
    var ldDem = 0.0
    var ldFit = 1

    var lineStarts = IntArray(32)
    var lineEnds = IntArray(32)
    var lineHangs = IntArray(32)
    var lineElastics = FloatArray(32)
    var count = 0

    // 局部 Knuth-Plass DP 复用缓冲（仅异常坏段触发时按需分配，零逐段对象分配）
    var prefW = FloatArray(0)
    var prefStretch = FloatArray(0)
    var prefElastic = FloatArray(0)
    var prefElasticMarks = IntArray(0)
    var prefGlyphs = IntArray(0)
    var dpDem = DoubleArray(0)
    var dpPrev = IntArray(0)
    var dpPrevFit = ByteArray(0)
    var dpLineStarts = IntArray(32)
    var dpLineEnds = IntArray(32)
    var dpLineHangs = IntArray(32)
    var dpLineElastics = FloatArray(32)
    var dpCount = 0

    fun ensure(cap: Int) {
        if (cps.size >= cap) return
        val next = maxOf(cap, cps.size * 2)
        cps = IntArray(next)
        offs = IntArray(next)
        cls = ByteArray(next)
        adv = FloatArray(next)
        lt = FloatArray(next)
        rt = FloatArray(next)
        gap = FloatArray(next)
        runStart = IntArray(next)
        tokLen = IntArray(next)
        extra = FloatArray(next)
        wgt = FloatArray(next)
    }

    fun ensureDp(n: Int) {
        val len = n + 1
        if (prefW.size >= len) return
        val next = maxOf(len, 128)
        prefW = FloatArray(next)
        prefStretch = FloatArray(next)
        prefElastic = FloatArray(next)
        prefElasticMarks = IntArray(next)
        prefGlyphs = IntArray(next)
        dpDem = DoubleArray(next * 4)
        dpPrev = IntArray(next * 4)
        dpPrevFit = ByteArray(next * 4)
    }

    fun resetLines() {
        count = 0
    }

    fun addLine(start: Int, end: Int, hang: Int, elastic: Float) {
        if (count == lineStarts.size) {
            val next = count * 2
            lineStarts = lineStarts.copyOf(next)
            lineEnds = lineEnds.copyOf(next)
            lineHangs = lineHangs.copyOf(next)
            lineElastics = lineElastics.copyOf(next)
        }
        lineStarts[count] = start
        lineEnds[count] = end
        lineHangs[count] = hang
        lineElastics[count] = elastic
        count++
    }

    fun addDpLine(start: Int, end: Int, hang: Int, elastic: Float) {
        if (dpCount == dpLineStarts.size) {
            val next = dpCount * 2
            dpLineStarts = dpLineStarts.copyOf(next)
            dpLineEnds = dpLineEnds.copyOf(next)
            dpLineHangs = dpLineHangs.copyOf(next)
            dpLineElastics = dpLineElastics.copyOf(next)
        }
        dpLineStarts[dpCount] = start
        dpLineEnds[dpCount] = end
        dpLineHangs[dpCount] = hang
        dpLineElastics[dpCount] = elastic
        dpCount++
    }

    fun adoptDpLines() {
        if (lineStarts.size < dpCount) {
            lineStarts = IntArray(dpCount)
            lineEnds = IntArray(dpCount)
            lineHangs = IntArray(dpCount)
            lineElastics = FloatArray(dpCount)
        }
        for (k in 0 until dpCount) {
            val src = dpCount - 1 - k
            lineStarts[k] = dpLineStarts[src]
            lineEnds[k] = dpLineEnds[src]
            lineHangs[k] = dpLineHangs[src]
            lineElastics[k] = dpLineElastics[src]
        }
        count = dpCount
    }
}
