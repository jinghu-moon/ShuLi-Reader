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

    /** L06: monotonic peak of [retainedBytes] observed on this scratch (diagnostics only). */
    var peakBytes: Long = 0L
        private set

    /**
     * L06: array payload bytes currently held by this reusable scratch (capacity, not logical
     * length). Object headers and references are not counted because the scratch owns no
     * object arrays; every buffer is a primitive array.
     */
    fun retainedBytes(): Long {
        val ints = cps.size.toLong() + offs.size + runStart.size + tokLen.size +
            lineStarts.size + lineEnds.size + lineHangs.size +
            prefElasticMarks.size + prefGlyphs.size + dpPrev.size +
            dpLineStarts.size + dpLineEnds.size + dpLineHangs.size
        val floats = adv.size.toLong() + lt.size + rt.size + gap.size + extra.size + wgt.size +
            lineElastics.size + prefW.size + prefStretch.size + prefElastic.size + dpLineElastics.size
        val bytes = cls.size.toLong() + dpPrevFit.size
        val doubles = dpDem.size.toLong()
        return ints * 4L + floats * 4L + bytes + doubles * 8L
    }

    private fun recordPeak() {
        val current = retainedBytes()
        if (current > peakBytes) peakBytes = current
    }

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
        recordPeak()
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
        recordPeak()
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
            recordPeak()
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
            recordPeak()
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
            recordPeak()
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

    /**
     * L06: give memory back when the reusable workspace exceeded [budgetBytes]. It is called
     * only after a top-level layout call has frozen all its results, so the logical contents
     * are dropped together with the oversized buffers: result-sized line buffers return to a
     * small base capacity, oversized working arrays return to the reuse cap, and the DP prefix
     * buffers are released only when the budget would otherwise still be exceeded.
     *
     * [peakBytes] is monotonic and survives trimming so callers can observe that a huge
     * paragraph really did allocate a large workspace before it was given back.
     *
     * @return true when buffers were shrunk.
     */
    fun trimToBudget(budgetBytes: Long): Boolean {
        if (retainedBytes() <= budgetBytes) return false
        n = 0
        textLen = 0
        count = 0
        dpCount = 0
        if (lineStarts.size > BASE_LINE_SLOTS) resetLineCapacity(BASE_LINE_SLOTS)
        if (dpLineStarts.size > BASE_LINE_SLOTS) resetDpLineCapacity(BASE_LINE_SLOTS)
        if (cps.size > REUSE_SLOT_CAPACITY) resetWorkingCapacity(REUSE_SLOT_CAPACITY)
        if (retainedBytes() > budgetBytes) dropDpPrefix()
        if (retainedBytes() > budgetBytes && cps.size > MIN_WORKING_SLOTS) {
            resetWorkingCapacity(MIN_WORKING_SLOTS)
        }
        return true
    }

    private fun resetWorkingCapacity(capacity: Int) {
        cps = IntArray(capacity)
        offs = IntArray(capacity)
        cls = ByteArray(capacity)
        adv = FloatArray(capacity)
        lt = FloatArray(capacity)
        rt = FloatArray(capacity)
        gap = FloatArray(capacity)
        runStart = IntArray(capacity)
        tokLen = IntArray(capacity)
        extra = FloatArray(capacity)
        wgt = FloatArray(capacity)
    }

    private fun resetLineCapacity(capacity: Int) {
        lineStarts = IntArray(capacity)
        lineEnds = IntArray(capacity)
        lineHangs = IntArray(capacity)
        lineElastics = FloatArray(capacity)
    }

    private fun resetDpLineCapacity(capacity: Int) {
        dpLineStarts = IntArray(capacity)
        dpLineEnds = IntArray(capacity)
        dpLineHangs = IntArray(capacity)
        dpLineElastics = FloatArray(capacity)
    }

    private fun dropDpPrefix() {
        prefW = FloatArray(0)
        prefStretch = FloatArray(0)
        prefElastic = FloatArray(0)
        prefElasticMarks = IntArray(0)
        prefGlyphs = IntArray(0)
        dpDem = DoubleArray(0)
        dpPrev = IntArray(0)
        dpPrevFit = ByteArray(0)
    }

    private companion object {
        /** Small base capacity kept for result-sized line buffers. */
        const val BASE_LINE_SLOTS = 32

        /** Working capacity kept for a trimmed scratch (one streaming window still fits). */
        const val REUSE_SLOT_CAPACITY = 2048

        /** Last-resort working capacity when a caller configures a very small budget. */
        const val MIN_WORKING_SLOTS = 256
    }
}
