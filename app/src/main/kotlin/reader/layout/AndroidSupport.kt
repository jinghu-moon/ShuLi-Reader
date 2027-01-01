package reader.layout

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import java.util.Locale
import kotlin.math.abs

/**
 * 排版与绘制必须共用同一组 Paint 配置（字体、字号、locale）。
 */
fun readerPaint(sizePx: Float, typeface: Typeface? = null, color: Int = 0xFF000000.toInt()): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = sizePx
        this.typeface = typeface
        this.color = color
        textLocale = Locale.SIMPLIFIED_CHINESE
    }

/**
 * 经过高精度双侧字形探针校准的 Android [GlyphMetrics] 实现（吸收 Chromium Blink `han_kerning.cc` 与 `chws_tool`）：
 * - 在 `PROBE_SIZE = 100f` 高分辨率下测量，消除小字号下整数 `Rect` ±1px 舍入误差；
 * - 校验全角步进宽（`adv >= cjkAdvance * 0.9f`），防止回退西文引号/窄括号被误挤压；
 * - **同时检查左右留白**：居中标点（港台/日文/书法字体）不误做单侧 0.5em 挤压；
 * - 排除 `！`/`？`（`chws_tool` 135/135 样本均排除），并为墨迹保留 `0.04 * adv` 安全间隙；
 * - 基准汉字「国」步进宽作为 `cjkAdvance`。
 *
 * Paint 非线程安全：每个排版线程应持有独立 Paint + AndroidFontMetrics。
 */
class AndroidFontMetrics(
    private val paint: Paint,
    private val centeredPunct: Boolean = false,
) : GlyphMetrics {
    override val cjkAdvance: Float
    private val ascii = FloatArray(128) { -1f }
    private val cjkSymAdv = FloatArray(0x40) { -1f }   // U+3000..U+303F
    private val cjkSymLT = FloatArray(0x40)
    private val cjkSymRT = FloatArray(0x40)
    private val fullFormAdv = FloatArray(0x61) { -1f } // U+FF00..U+FF60
    private val fullFormLT = FloatArray(0x61)
    private val fullFormRT = FloatArray(0x61)
    private var dashAdv = -1f
    private var ellipsisAdv = -1f
    private var lSingleQuoteAdv = -1f
    private var lSingleQuoteLT = 0f
    private var rSingleQuoteAdv = -1f
    private var rSingleQuoteRT = 0f
    private var lQuoteAdv = -1f
    private var lQuoteLT = 0f
    private var rQuoteAdv = -1f
    private var rQuoteRT = 0f
    private val other = HashMap<Int, Float>()
    private val otherLeftTrims = HashMap<Int, Float>()
    private val otherRightTrims = HashMap<Int, Float>()
    private val buf = CharArray(2)

    init {
        val measuredHan = paint.measureText("国")
        cjkAdvance = if (measuredHan > 0f && measuredHan.isFinite()) measuredHan else paint.textSize
        probePunctuation()
    }

    private fun storeAdvance(cp: Int, adv: Float) {
        when (cp) {
            in 0x3000..0x303F -> cjkSymAdv[cp - 0x3000] = adv
            in 0xFF00..0xFF60 -> fullFormAdv[cp - 0xFF00] = adv
            CjkRules.DASH -> dashAdv = adv
            CjkRules.ELLIPSIS -> ellipsisAdv = adv
            0x2018 -> lSingleQuoteAdv = adv
            0x2019 -> rSingleQuoteAdv = adv
            0x201C -> lQuoteAdv = adv
            0x201D -> rQuoteAdv = adv
            else -> other[cp] = adv
        }
    }

    private fun storeLeftTrim(cp: Int, trim: Float) {
        when (cp) {
            in 0x3000..0x303F -> cjkSymLT[cp - 0x3000] = trim
            in 0xFF00..0xFF60 -> fullFormLT[cp - 0xFF00] = trim
            0x2018 -> lSingleQuoteLT = trim
            0x201C -> lQuoteLT = trim
            else -> otherLeftTrims[cp] = trim
        }
    }

    private fun storeRightTrim(cp: Int, trim: Float) {
        when (cp) {
            in 0x3000..0x303F -> cjkSymRT[cp - 0x3000] = trim
            in 0xFF00..0xFF60 -> fullFormRT[cp - 0xFF00] = trim
            0x2019 -> rSingleQuoteRT = trim
            0x201D -> rQuoteRT = trim
            else -> otherRightTrims[cp] = trim
        }
    }

    private fun probePunctuation() {
        val targetSize = paint.textSize
        if (targetSize <= 0f) return
        val probePaint = Paint(paint).apply { textSize = PROBE_SIZE }
        val scale = targetSize / PROBE_SIZE
        val probeHanAdv = probePaint.measureText("国").takeIf { it > 0f && it.isFinite() } ?: PROBE_SIZE
        val minFullwidthAdv = probeHanAdv * FULLWIDTH_MIN_RATIO
        val rect = Rect()

        for (ch in CjkRules.OPEN_SET) {
            val s = ch.toString()
            val probeAdv = probePaint.measureText(s)
            if (probeAdv <= 0f) continue
            val adv = probeAdv * scale
            storeAdvance(ch.code, adv)
            if (probeAdv < minFullwidthAdv) continue
            probePaint.getTextBounds(s, 0, s.length, rect)
            val leftSpace = rect.left.toFloat().coerceAtLeast(0f)
            val rightSpace = (probeAdv - rect.right).coerceAtLeast(0f)
            // Blink han_kerning：确认墨迹确实偏右、左侧有充足单侧留白（非居中/非窄字形）
            if (leftSpace >= probeAdv * SIDE_SPACE_MIN_RATIO && rightSpace < probeAdv * OPPOSITE_MAX_RATIO) {
                val trim = minOf(leftSpace - probeAdv * INK_CLEARANCE_RATIO, probeAdv * MAX_TRIM_RATIO).coerceAtLeast(0f)
                if (trim > 0f) storeLeftTrim(ch.code, trim * scale)
            }
        }

        val tails = CjkRules.CLOSE_SET + CjkRules.STOP_SET
        for (ch in tails) {
            val s = ch.toString()
            val probeAdv = probePaint.measureText(s)
            if (probeAdv <= 0f) continue
            val adv = probeAdv * scale
            storeAdvance(ch.code, adv)
            if (CjkRules.isExclamOrQuestion(ch.code) || probeAdv < minFullwidthAdv) continue
            probePaint.getTextBounds(s, 0, s.length, rect)
            val leftSpace = rect.left.toFloat().coerceAtLeast(0f)
            val rightSpace = (probeAdv - rect.right).coerceAtLeast(0f)
            // Blink han_kerning：确认墨迹偏左、右侧有充足单侧留白（自动豁免港台/日文居中标点）
            if (rightSpace >= probeAdv * SIDE_SPACE_MIN_RATIO && leftSpace < probeAdv * OPPOSITE_MAX_RATIO) {
                val trim = minOf(rightSpace - probeAdv * INK_CLEARANCE_RATIO, probeAdv * MAX_TRIM_RATIO).coerceAtLeast(0f)
                if (trim > 0f) storeRightTrim(ch.code, trim * scale)
            }
        }

        storeAdvance(CjkRules.DASH, paint.measureText(CjkRules.DASH.toChar().toString()))
        storeAdvance(CjkRules.ELLIPSIS, paint.measureText(CjkRules.ELLIPSIS.toChar().toString()))
    }

    override fun advance(cp: Int): Float {
        if (cp in 0x4E00..0x9FFF) return cjkAdvance
        if (cp < 128) {
            var w = ascii[cp]
            if (w < 0f) {
                buf[0] = cp.toChar()
                w = paint.measureText(buf, 0, 1)
                ascii[cp] = w
            }
            return w
        }
        when (cp) {
            in 0x3000..0x303F -> {
                val idx = cp - 0x3000
                val cached = cjkSymAdv[idx]
                if (cached >= 0f) return cached
                buf[0] = cp.toChar()
                return paint.measureText(buf, 0, 1).also { cjkSymAdv[idx] = it }
            }
            in 0xFF00..0xFF60 -> {
                val idx = cp - 0xFF00
                val cached = fullFormAdv[idx]
                if (cached >= 0f) return cached
                buf[0] = cp.toChar()
                return paint.measureText(buf, 0, 1).also { fullFormAdv[idx] = it }
            }
            CjkRules.DASH -> if (dashAdv >= 0f) return dashAdv
            CjkRules.ELLIPSIS -> if (ellipsisAdv >= 0f) return ellipsisAdv
            0x2018 -> if (lSingleQuoteAdv >= 0f) return lSingleQuoteAdv
            0x2019 -> if (rSingleQuoteAdv >= 0f) return rSingleQuoteAdv
            0x201C -> if (lQuoteAdv >= 0f) return lQuoteAdv
            0x201D -> if (rQuoteAdv >= 0f) return rQuoteAdv
        }
        if (CjkRules.isIdeographLike(cp)) return cjkAdvance
        return other.getOrPut(cp) {
            val n = Character.toChars(cp, buf, 0)
            paint.measureText(buf, 0, n)
        }
    }

    override fun leftTrim(cp: Int): Float = if (centeredPunct) 0f else when (cp) {
        in 0x3000..0x303F -> cjkSymLT[cp - 0x3000]
        in 0xFF00..0xFF60 -> fullFormLT[cp - 0xFF00]
        0x2018 -> lSingleQuoteLT
        0x201C -> lQuoteLT
        else -> if (otherLeftTrims.isEmpty()) 0f else otherLeftTrims[cp] ?: 0f
    }

    override fun rightTrim(cp: Int): Float = if (centeredPunct) 0f else when (cp) {
        in 0x3000..0x303F -> cjkSymRT[cp - 0x3000]
        in 0xFF00..0xFF60 -> fullFormRT[cp - 0xFF00]
        0x2019 -> rSingleQuoteRT
        0x201D -> rQuoteRT
        else -> if (otherRightTrims.isEmpty()) 0f else otherRightTrims[cp] ?: 0f
    }

    private companion object {
        const val PROBE_SIZE = 100f
        const val FULLWIDTH_MIN_RATIO = 0.90f
        const val SIDE_SPACE_MIN_RATIO = 0.35f
        const val OPPOSITE_MAX_RATIO = 0.25f
        const val INK_CLEARANCE_RATIO = 0.04f
        const val MAX_TRIM_RATIO = 0.50f
    }
}

/** 按行顶边与行高计算基线 y，使字形在行高内垂直居中。 */
fun lineBaseline(lineTop: Float, lineHeight: Float, fm: Paint.FontMetrics): Float =
    lineTop + (lineHeight - (fm.descent - fm.ascent)) * 0.5f - fm.ascent

/**
 * 可复用缓冲的行绘制器（无逐行 CharArray 分配）。
 * - 连续未拉伸的 BMP 片段合并成一次 `drawText`，保留字体 kerning 并减少 JNI 调用；
 * - 复杂脚本 / ZWJ Emoji 簇整簇一次交给平台 shaper。
 */
class TextLineRenderer {
    private var buf = CharArray(128)
    private val xrayGuidePaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0x881F75DB.toInt()
            pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
        }
    }
    private val xrayFillPaint by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    }

    private fun ensureBuf(need: Int) {
        if (buf.size < need) buf = CharArray(maxOf(need, buf.size * 2))
    }

    fun draw(canvas: Canvas, line: TextLine, x0: Float, baseline: Float, paint: Paint) {
        val n = line.size
        if (n == 0) return
        ensureBuf(n * 2)
        var k = 0
        while (k < n) {
            val cp = line.codePoints[k]
            if (cp == CjkRules.SPACE || CjkRules.isDefaultIgnorable(cp)) {
                k++
                continue
            }
            if (isComplexOrClusterStart(line, k, cp)) {
                var end = k + 1
                var charLen = Character.toChars(cp, buf, 0)
                while (end < n) {
                    val prevCp = line.codePoints[end - 1]
                    val nextCp = line.codePoints[end]
                    if (nextCp == CjkRules.SPACE) break
                    val keepCluster = prevCp == ZWJ ||
                        isComplexOrJoiner(nextCp) ||
                        isComplexScript(prevCp) && isComplexScript(nextCp)
                    if (!keepCluster) break
                    charLen += Character.toChars(nextCp, buf, charLen)
                    end++
                }
                canvas.drawText(buf, 0, charLen, x0 + line.drawLeft[k], baseline, paint)
                k = end
            } else if (canMergeRun(line, k, cp)) {
                var end = k + 1
                var charLen = Character.toChars(cp, buf, 0)
                while (end < n) {
                    val nextCp = line.codePoints[end]
                    if (!canMergeRun(line, end, nextCp)) break
                    val expectedX = line.boxLeft[end - 1] + line.widths[end - 1]
                    if (abs(line.boxLeft[end] - expectedX) > 0.05f) break
                    charLen += Character.toChars(nextCp, buf, charLen)
                    end++
                }
                canvas.drawText(buf, 0, charLen, x0 + line.drawLeft[k], baseline, paint)
                k = end
            } else {
                val len = Character.toChars(cp, buf, 0)
                canvas.drawText(buf, 0, len, x0 + line.drawLeft[k], baseline, paint)
                k++
            }
        }
    }

    private fun isComplexOrClusterStart(line: TextLine, k: Int, cp: Int): Boolean {
        if (isComplexOrJoiner(cp)) return true
        return k + 1 < line.size && isJoinerOrModifier(line.codePoints[k + 1])
    }

    private fun canMergeRun(line: TextLine, k: Int, cp: Int): Boolean {
        if (cp > 0xFFFF || cp == CjkRules.SPACE || CjkRules.isDefaultIgnorable(cp) || k == line.hangIndex) return false
        return line.drawLeft[k] == line.boxLeft[k]
    }

    /** 排版透视（X-Ray）叠加层：版心虚线 + 挤压(蓝) + 悬挂(琥珀) + 自动间距(绿) + 右缘拉伸坏度热力条。 */
    fun drawPageXRay(
        canvas: Canvas,
        page: Page,
        contentWidthPx: Float,
        heightPx: Float,
        bodyLineHeightPx: Float,
        titleLineHeightPx: Float,
    ) {
        canvas.drawLine(0f, 0f, 0f, heightPx, xrayGuidePaint)
        canvas.drawLine(contentWidthPx, 0f, contentWidthPx, heightPx, xrayGuidePaint)

        for (pl in page.lines) {
            val lh = if (pl.isTitle) titleLineHeightPx else bodyLineHeightPx
            val top = pl.y
            val bottom = top + lh
            val line = pl.line
            var totalExtraGap = 0f
            var gapCount = 0
            for (k in 0 until line.size) {
                if (k == line.hangIndex) {
                    xrayFillPaint.color = 0x55F59E0B
                    canvas.drawRect(
                        line.boxLeft[k],
                        top + 2f,
                        line.boxLeft[k] + lh * 0.45f,
                        bottom - 2f,
                        xrayFillPaint,
                    )
                } else {
                    if (k > 0) {
                        val expectedLeft = line.boxLeft[k - 1] + line.widths[k - 1] + line.autoGap[k]
                        val extra = (line.boxLeft[k] - expectedLeft).coerceAtLeast(0f)
                        if (extra > 0.01f) {
                            totalExtraGap += extra
                            gapCount++
                        }
                    }
                    if (line.squeezeLeft[k] > 0.01f) {
                        xrayFillPaint.color = 0x441F75DB
                        canvas.drawRect(
                            line.drawLeft[k],
                            top + 2f,
                            line.boxLeft[k],
                            bottom - 2f,
                            xrayFillPaint,
                        )
                    }
                    if (line.squeezeRight[k] > 0.01f) {
                        xrayFillPaint.color = 0x441F75DB
                        canvas.drawRect(
                            line.boxLeft[k] + line.widths[k],
                            top + 2f,
                            line.boxLeft[k] + line.widths[k] + line.squeezeRight[k],
                            bottom - 2f,
                            xrayFillPaint,
                        )
                    }
                    if (line.autoGap[k] > 0.01f) {
                        xrayFillPaint.color = 0x4410B981
                        canvas.drawRect(
                            line.boxLeft[k] - line.autoGap[k],
                            top + 4f,
                            line.boxLeft[k],
                            bottom - 4f,
                            xrayFillPaint,
                        )
                    }
                }
            }
            // 右缘拉伸热力条（绿 < 0.05em，琥珀 0.05..0.12em，红 >= 0.12em）
            if (!line.isParagraphEnd && gapCount > 0) {
                val avgStretchEm = (totalExtraGap / gapCount) / (lh / 1.6f).coerceAtLeast(1f)
                xrayFillPaint.color = when {
                    avgStretchEm >= 0.12f -> 0xCCEF4444.toInt()
                    avgStretchEm >= 0.05f -> 0xCCF59E0B.toInt()
                    else -> 0xAA10B981.toInt()
                }
                canvas.drawRect(contentWidthPx + 2f, top + 4f, contentWidthPx + 7f, bottom - 4f, xrayFillPaint)
            }
        }
    }

    companion object {
        private const val ZWJ = 0x200D
        val supportsRunShaper: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        fun isJoinerOrModifier(cp: Int): Boolean {
            if (cp < 0x0300 || cp in 0x4E00..0x9FFF) return false
            return cp == ZWJ ||
                cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 ||
                cp in 0x0300..0x036F ||
                cp in 0x1F3FB..0x1F3FF
        }

        fun isComplexScript(cp: Int): Boolean {
            if (cp < 0x0590 || cp > 0x17FF) return false
            return cp in 0x0590..0x06FF || // Hebrew & Arabic
                cp in 0x0750..0x077F || // Arabic Supplement
                cp in 0x08A0..0x08FF || // Arabic Extended
                cp in 0x0900..0x109F || // Indic / Thai / Tibetan / Myanmar
                cp in 0x1780..0x17FF    // Khmer
        }

        fun isComplexOrJoiner(cp: Int): Boolean {
            if (cp < 0x0300 || cp in 0x4E00..0x9FFF) return false
            return isJoinerOrModifier(cp) || isComplexScript(cp)
        }
    }
}
