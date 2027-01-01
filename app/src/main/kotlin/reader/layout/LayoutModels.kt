package reader.layout

/** 字体测量。只会被问到非全角字符（拉丁字母、数字、空格…）或未命中全角快路的字符。 */
fun interface GlyphMeasurer {
    fun advance(cp: Int): Float
}

/**
 * 经过字体探针校准的度量契约：
 * - [cjkAdvance]：基准汉字（如「国」）的实测步进宽；
 * - [leftTrim] / [rightTrim]：标点字形在左侧/右侧**经实测确认存在**且 ≥ 0.35em 的可挤压留白（不足则返回 0f）；
 * - [advance]：任意码点的实测步进宽。
 */
interface GlyphMetrics {
    val cjkAdvance: Float
    fun advance(cp: Int): Float
    fun leftTrim(cp: Int): Float
    fun rightTrim(cp: Int): Float

    companion object {
        /** 纯 JVM 测试与默认固定度量工厂（假设全角严格 1em，标点留白 0.5em）。 */
        fun fixed(em: Float, measurer: GlyphMeasurer): GlyphMetrics = object : GlyphMetrics {
            override val cjkAdvance: Float = em
            private val half = em * 0.5f
            override fun advance(cp: Int): Float =
                if (CjkRules.isFullWidth(cp)) em else measurer.advance(cp)

            override fun leftTrim(cp: Int): Float =
                if (CjkRules.punctClass(cp) == PunctClass.OPEN) half else 0f

            override fun rightTrim(cp: Int): Float {
                val cls = CjkRules.punctClass(cp)
                return if (cls == PunctClass.CLOSE || cls == PunctClass.STOP) half else 0f
            }
        }
    }
}

/** 段落对齐方式。末行在 JUSTIFY 下按 START 处理（不撑开）。 */
enum class TextAlign { START, CENTER, END, JUSTIFY }

/**
 * 排版配置。
 * 注意：[paginationHash] 只纳入真正影响断行与页数的字段（刻意排除 align/justify/maxStretchEm 与颜色）。
 */
data class LayoutConfig(
    val fontSize: Float,
    val lineWidth: Float,
    val firstLineIndentEm: Float = 2f,
    val autoSpaceEm: Float = 0.25f,
    val letterSpacingEm: Float = 0f,
    val maxStretchEm: Float = 0.15f,
    val align: TextAlign = TextAlign.JUSTIFY,
    val compactPunct: Boolean = true,
    val elasticSqueeze: Boolean = true,
    val hangPunct: Boolean = true,
    val autoSpaceNumberUnits: Boolean = true,
    val minLastLineGlyphs: Int = 2,
    val strictBreakDashEllipsis: Boolean = false,
    val allowShortAsciiBreak: Boolean = true,
) {
    /** 影响断行与行数的配置哈希（不含颜色与仅影响行内拉伸的 maxStretchEm/justify）。 */
    fun lineCountHash(): Int {
        var h = fontSize.toBits()
        h = 31 * h + lineWidth.toBits()
        h = 31 * h + (if (align == TextAlign.START || align == TextAlign.JUSTIFY) firstLineIndentEm else 0f).toBits()
        h = 31 * h + autoSpaceEm.toBits()
        h = 31 * h + letterSpacingEm.toBits()
        h = 31 * h + (if (compactPunct) 1 else 0)
        h = 31 * h + (if (elasticSqueeze) 1 else 0)
        h = 31 * h + (if (hangPunct && (align == TextAlign.JUSTIFY || align == TextAlign.END)) 1 else 0)
        h = 31 * h + (if (autoSpaceNumberUnits) 1 else 0)
        h = 31 * h + minLastLineGlyphs
        h = 31 * h + (if (strictBreakDashEllipsis) 1 else 0)
        h = 31 * h + (if (allowShortAsciiBreak) 1 else 0)
        return h
    }
}

/**
 * 一行排好的结果。用平行数组避免逐字对象分配。
 *
 * - [boxLeft] / [widths]：参与排版的"字面框"，划词选区、点击命中、纠错光标定位用它；
 * - [drawLeft]：传给 drawText 的真实 x（开括号挤掉左半留白时比 boxLeft 小，墨迹仍在框内）；
 * - [squeezeLeft] / [squeezeRight] / [autoGap]：供「排版透视（X-Ray）」调试层精确标注。
 */
class TextLine(
    val offsets: IntArray,
    val codePoints: IntArray,
    val boxLeft: FloatArray,
    val widths: FloatArray,
    val drawLeft: FloatArray,
    val endOffset: Int,
    val isParagraphEnd: Boolean,
    val hangIndex: Int,
    val squeezeLeft: FloatArray = FloatArray(codePoints.size),
    val squeezeRight: FloatArray = FloatArray(codePoints.size),
    val autoGap: FloatArray = FloatArray(codePoints.size),
) {
    val size: Int get() = codePoints.size
    val startOffset: Int get() = offsets[0]
}
