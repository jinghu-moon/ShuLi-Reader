package seeyuer.miuix.component

import android.util.LruCache
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.miuix.foundation.shape.SmoothRoundedCornerShape
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 实体书封面配色方案。
 * 默认配色与微调后的 300×400「雾青」SVG 保持一致。
 */
@Immutable
data class BookCoverPalette(
    val coverTop: Color,
    val coverBottom: Color,
    val backCover: Color = deriveBackCover(coverBottom),
    val progressFill: Color = deriveProgressFill(coverBottom),
    val ink: Color = Color(0xFF33302A),
    val highlight: Color = Color.White,
    val watermarkInkAlpha: Float = 0.10f,
    val name: String = "",
) {
    /** 进度条底轨：复用同色系填充色并压至 15% 透明度，贴底时自然融入纸面而不显重。 */
    val progressTrack: Color get() = progressFill.copy(alpha = 0.15f)
}

private fun deriveBackCover(bottom: Color): Color = Color(
    red = (bottom.red * 0.67f).coerceIn(0f, 1f),
    green = (bottom.green * 0.67f).coerceIn(0f, 1f),
    blue = (bottom.blue * 0.67f).coerceIn(0f, 1f),
    alpha = bottom.alpha,
)

private fun deriveProgressFill(bottom: Color): Color = Color(
    red = (bottom.red * 0.46f).coerceIn(0f, 1f),
    green = (bottom.green * 0.46f).coerceIn(0f, 1f),
    blue = (bottom.blue * 0.46f).coerceIn(0f, 1f),
    alpha = bottom.alpha,
)

/**
 * 20 组低饱和「雾 / 土」质感色板：
 * 灰白 4 组、暖色 5 组、绿青 6 组、蓝紫 5 组。
 * 每组均配有与底色对比度约 3.5:1~4.0:1 的同色系深调进度填充色；
 * 对偏深的 #11 青苔、#13 松灰、#15 雾青将水印墨色透明度提升至 14% 以维持可读层次。
 */
object BookCoverPalettes {
    // 灰白（4 组）
    val MoonWhite = BookCoverPalette(
        coverTop = Color(0xFFE1E0D8),
        coverBottom = Color(0xFFCCCBC3),
        progressFill = Color(0xFF5E5D56),
        name = "月白",
    )
    val Oat = BookCoverPalette(
        coverTop = Color(0xFFDAD4C4),
        coverBottom = Color(0xFFC4BFAE),
        progressFill = Color(0xFF615B4C),
        name = "燕麦",
    )
    val CloudGray = BookCoverPalette(
        coverTop = Color(0xFFC3C8CE),
        coverBottom = Color(0xFFAEB3BA),
        progressFill = Color(0xFF4E555E),
        name = "云灰",
    )
    val Limestone = BookCoverPalette(
        coverTop = Color(0xFFC2B9AE),
        coverBottom = Color(0xFFADA599),
        progressFill = Color(0xFF4F483F),
        name = "石灰",
    )

    // 暖色（5 组）
    val BeanPink = BookCoverPalette(
        coverTop = Color(0xFFE7CACE),
        coverBottom = Color(0xFFD4B5B6),
        progressFill = Color(0xFF734D50),
        name = "豆沙粉",
    )
    val RougeGray = BookCoverPalette(
        coverTop = Color(0xFFD3B1B0),
        coverBottom = Color(0xFFC09C98),
        progressFill = Color(0xFF654442),
        name = "胭脂灰",
    )
    val Terracotta = BookCoverPalette(
        coverTop = Color(0xFFDEBCAD),
        coverBottom = Color(0xFFCAA794),
        progressFill = Color(0xFF6D4D3E),
        name = "陶土",
    )
    val ApricotClay = BookCoverPalette(
        coverTop = Color(0xFFE3CBB1),
        coverBottom = Color(0xFFCEB799),
        progressFill = Color(0xFF6E583F),
        name = "杏土",
    )
    val Wheat = BookCoverPalette(
        coverTop = Color(0xFFC7BE9D),
        coverBottom = Color(0xFFB0AB86),
        progressFill = Color(0xFF555035),
        name = "麦黄",
    )

    // 绿青（6 组）
    val TeaGreen = BookCoverPalette(
        coverTop = Color(0xFFC9CEAF),
        coverBottom = Color(0xFFB1BB9A),
        progressFill = Color(0xFF4E5A3E),
        name = "茶绿",
    )
    val Moss = BookCoverPalette(
        coverTop = Color(0xFFAABEA6),
        coverBottom = Color(0xFF92AB93),
        progressFill = Color(0xFF354C38),
        watermarkInkAlpha = 0.14f,
        name = "青苔",
    )
    val Bamboo = BookCoverPalette(
        coverTop = Color(0xFFBBD8C6),
        coverBottom = Color(0xFFA2C4B3),
        progressFill = Color(0xFF3F6152),
        name = "竹青",
    )
    val PineGray = BookCoverPalette(
        coverTop = Color(0xFF9BBBB2),
        coverBottom = Color(0xFF84A7A1),
        progressFill = Color(0xFF2F4B47),
        watermarkInkAlpha = 0.14f,
        name = "松灰",
    )
    val DistantMountain = BookCoverPalette(
        coverTop = Color(0xFFB0D2D4),
        coverBottom = Color(0xFF99BEC2),
        progressFill = Color(0xFF3B5B60),
        name = "远山",
    )
    val MistCyan = BookCoverPalette(
        coverTop = Color(0xFF9EBBC7),
        coverBottom = Color(0xFF89A7B6),
        backCover = Color(0xFF5B717D),
        progressFill = Color(0xFF334C5A),
        watermarkInkAlpha = 0.14f,
        name = "雾青",
    )

    // 蓝紫（5 组）
    val MistBlue = BookCoverPalette(
        coverTop = Color(0xFFBCD1E3),
        coverBottom = Color(0xFFA8BBD1),
        progressFill = Color(0xFF43576E),
        name = "雾蓝",
    )
    val IndigoGray = BookCoverPalette(
        coverTop = Color(0xFFACB8D1),
        coverBottom = Color(0xFF99A2BE),
        progressFill = Color(0xFF3E4661),
        name = "靛灰",
    )
    val LotusPurple = BookCoverPalette(
        coverTop = Color(0xFFCAC7E0),
        coverBottom = Color(0xFFB7B1CC),
        progressFill = Color(0xFF534D69),
        name = "藕紫",
    )
    val SmokePurple = BookCoverPalette(
        coverTop = Color(0xFFBFB1C8),
        coverBottom = Color(0xFFAE9CB3),
        progressFill = Color(0xFF514056),
        name = "烟紫",
    )
    val PlumGray = BookCoverPalette(
        coverTop = Color(0xFFD8BFCF),
        coverBottom = Color(0xFFC6A9B8),
        progressFill = Color(0xFF624755),
        name = "梅灰",
    )

    val All = listOf(
        MoonWhite, Oat, CloudGray, Limestone,
        BeanPink, RougeGray, Terracotta, ApricotClay, Wheat,
        TeaGreen, Moss, Bamboo, PineGray, DistantMountain, MistCyan,
        MistBlue, IndigoGray, LotusPurple, SmokePurple, PlumGray,
    )

    /** 根据书名哈希稳定选取一套配色，保证同一本书配色恒定。 */
    fun forTitle(title: String): BookCoverPalette {
        if (title.isBlank()) return MistCyan
        val index = (title.hashCode() and 0x7FFFFFFF) % All.size
        return All[index]
    }
}

private data class PageSliceSpec(
    val dx: Float,
    val dy: Float,
    val fill: Color,
    val hasStroke: Boolean = false,
)

/** 同一尺寸下所有封面共享的 Bloss 轮廓几何，避免滚动时每本新进入视口的书重复计算路径。 */
private data class CoverGeometryKey(
    val width: Int,
    val height: Int,
    val radiusDp: Float,
    val minBlossRadiusDp: Float,
    val ltr: Boolean,
    val density: Float,
)

private class CoverGeometry(
    val outer: Outline,
    val inner: Outline,
    val clipPath: Path,
)

private val coverGeometryCache = object : LruCache<CoverGeometryKey, CoverGeometry>(16) {}

/** 已渲染封面位图的键：进度按 2% 分桶（0 与 100% 独立），大幅降低滑读微小变化时的重绘与缓存抖动。 */
private data class CoverBitmapKey(
    val title: String,
    val progressBucket: Int,
    val palette: BookCoverPalette,
    val fontFamily: FontFamily,
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val fontScale: Float,
    val ltr: Boolean,
    val minBlossRadiusDp: Float,
    val watermark: String?,
    val coverStyle: String,
)

/** 按字节预算（24 MB）管理的封面位图 LRU，避免固定 24 张在 30+ 本书架与合集缩略图间频繁抖动。 */
private val coverBitmapCache = object : LruCache<CoverBitmapKey, ImageBitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: CoverBitmapKey, value: ImageBitmap): Int =
        value.width * value.height * 4
}

private val WHITESPACE_REGEX = Regex("\\s+")

private object BookCoverDesign {
    const val CanvasWidth = 300f
    const val CanvasHeight = 400f
    const val CoverWidth = 292f
    const val CoverHeight = 394f
    const val NominalCornerRadius = 12f
    const val BlossShoulderDeg = 24f

    const val BackCoverDx = 8f
    const val BackCoverDy = 6f

    // 纸页切口从外到内叠放，靠近封底与封面两端微暗、中间微亮
    val PageSlices = listOf(
        PageSliceSpec(dx = 6.00f, dy = 4.00f, fill = Color(0xFFDDD7C9)),
        PageSliceSpec(dx = 5.00f, dy = 3.33f, fill = Color(0xFFE6E1D5)),
        PageSliceSpec(dx = 4.00f, dy = 2.67f, fill = Color(0xFFE3DED1), hasStroke = true),
        PageSliceSpec(dx = 3.00f, dy = 2.00f, fill = Color(0xFFEAE5D9)),
        PageSliceSpec(dx = 2.00f, dy = 1.33f, fill = Color(0xFFE0DBCE), hasStroke = true),
        PageSliceSpec(dx = 1.00f, dy = 0.67f, fill = Color(0xFFD6D0C2)),
    )

    val PageStrokeColor = Color(0xFF9E9584)
    const val PageStrokeAlpha = 0.4f
    const val PageStrokeWidth = 0.6f

    // 封面边缘投射到书页切口上的三层过渡阴影
    val EdgeShadowWidths = floatArrayOf(12f, 7f, 3f)
    val EdgeShadowAlphas = floatArrayOf(0.04f, 0.05f, 0.08f)

    // 排版基线与比例（对应 300×400 设计画布）
    const val TitleLeftX = 38.0f
    const val TitleRightMargin = 26.0f
    const val TitleMaxWidth = CoverWidth - TitleLeftX - TitleRightMargin
    const val TitleBaselineY = 126.0f
    const val TitleBaseFontSize = 53.8f
    const val TitleMinFontSize = 26.0f
    const val TitleLetterSpacing = 3.2f
    const val TitleHighlightDy = 1.0f
    // 多行书名：行距倍数（相对字号）与书名块允许的最低基线（再往下会压到水印）
    const val TitleLineStep = 1.18f
    const val TitleBlockBottomY = 250.0f

    // 进度条紧贴封面底边，水印恢复至原 369.5 基线
    const val WatermarkCenterX = 214.5f
    const val WatermarkBaselineY = 369.5f
    const val WatermarkFontSize = 140.0f
    const val WatermarkHighlightOffset = 1.5f

    // 紧贴封面底边的通栏进度条（y = 388..394），经外层 Bloss clipPath 自然收边
    const val ProgressHeight = 6.0f
    const val ProgressTopY = CoverHeight - ProgressHeight
    // 非零进度最小填充宽度，越过左下 Bloss 圆角主转折区，防止 1%–3% 切出尖角
    const val ProgressMinFillWidth = 12.0f
    const val ProgressCompleteAlpha = 0.75f
}

/**
 * 基于 Bloss 90° 平滑圆角的程序化实体书封面组件。
 *
 * - 使用 [SmoothRoundedCornerShape] 生成 24° 四段 Bloss 轮廓及 0.5 单位同心内描边。
 * - 书名固定单行左对齐：4 字以内保持原比例字号，更长书名按可用宽度自适应缩放并末尾省略。
 * - 阅读进度条紧贴封面主体底边并随 Bloss 圆角自然裁切；未读（`progress <= 0f`）时自动隐藏保持纸面干净。
 * - 所有轮廓、路径、渐变与文字排版均在 [drawWithCache] 内按尺寸缓存，滚动列表零重复计算。
 * - 文字尺寸按画布比例直接换算像素，不受系统字体缩放干扰导致封面爆框。
 *
 * @param title 书名文本，单行左对齐绘制。
 * @param modifier 外部修饰符；默认维持 3:4 书本比例。
 * @param progress 阅读进度，范围 `0f..1f`；小于等于 `0f` 或非有限值时隐藏进度条。
 * @param palette 封面配色方案，默认使用 #15 雾青 [BookCoverPalettes.MistCyan]。
 * @param fontFamily 封面衬线字体，建议传入项目内置思源宋体，未传时回退系统 [FontFamily.Serif]。
 * @param watermarkChar 右下角压印大字；为 null 时自动取书名首个有效字符。
 * @param showWatermark 是否绘制右下角压印大字；列表缩略封面可关闭以保持干净。
 * @param minBlossRadius 小尺寸网格缩略图时的 Bloss 退化阈值；设为 `0.dp` 可在任意尺寸强制使用 Bloss。
 */
@Composable
fun BookCoverTemplate(
    title: String,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    palette: BookCoverPalette = BookCoverPalettes.MistCyan,
    fontFamily: FontFamily = FontFamily.Serif,
    watermarkChar: String? = null,
    showWatermark: Boolean = true,
    minBlossRadius: Dp = 6.dp,
    coverStyle: String = "solid",
) {
    val textMeasurer = rememberTextMeasurer()
    val titleLines = remember(title) { formatBookCoverLines(title) }
    val watermark = remember(title, showWatermark, watermarkChar) {
        if (showWatermark) {
            watermarkChar?.takeIf { it.isNotBlank() } ?: extractWatermarkChar(title)
        } else {
            null
        }
    }
    val clampedProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val progressBucket = when {
        clampedProgress <= 0f -> 0
        clampedProgress >= 1f -> 50
        else -> (clampedProgress * 50f).roundToInt().coerceIn(1, 49)
    }

    Box(
        modifier = modifier
            .aspectRatio(BookCoverDesign.CanvasWidth / BookCoverDesign.CanvasHeight)
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }

                val bitmapWidth = size.width.roundToInt().coerceAtLeast(1)
                val bitmapHeight = size.height.roundToInt().coerceAtLeast(1)
                val bitmapKey = CoverBitmapKey(
                    title = title,
                    progressBucket = progressBucket,
                    palette = palette,
                    fontFamily = fontFamily,
                    widthPx = bitmapWidth,
                    heightPx = bitmapHeight,
                    density = density,
                    fontScale = fontScale,
                    ltr = layoutDirection == LayoutDirection.Ltr,
                    minBlossRadiusDp = minBlossRadius.value,
                    watermark = watermark,
                    coverStyle = coverStyle,
                )
                coverBitmapCache.get(bitmapKey)?.let { cached ->
                    return@drawWithCache onDrawBehind { drawImage(cached) }
                }

                // 保持 3:4 严格比例并在容器内居中，避免异常父约束拉扁封面
                val unit = min(
                    size.width / BookCoverDesign.CanvasWidth,
                    size.height / BookCoverDesign.CanvasHeight,
                )
                val originX = (size.width - BookCoverDesign.CanvasWidth * unit) * 0.5f
                val originY = (size.height - BookCoverDesign.CanvasHeight * unit) * 0.5f

                val coverSize = Size(
                    width = BookCoverDesign.CoverWidth * unit,
                    height = BookCoverDesign.CoverHeight * unit,
                )
                val nominalRadiusDp = (BookCoverDesign.NominalCornerRadius * unit).toDp()
                val coverShape = SmoothRoundedCornerShape(
                    radius = nominalRadiusDp,
                    maxShoulderDeg = BookCoverDesign.BlossShoulderDeg,
                    minRadius = minBlossRadius,
                )

                // 利用同心嵌套能力一次性解出主轮廓与 0.5 单位内缩描边轮廓；
                // 相同尺寸的封面共享一份几何缓存，滚动时只做绘制不再重复构建路径。
                val strokeWidthPx = 1f * unit
                val strokeInsetPx = 0.5f * unit
                val geometryKey = CoverGeometryKey(
                    width = (size.width * 10f).roundToInt(),
                    height = (size.height * 10f).roundToInt(),
                    radiusDp = nominalRadiusDp.value,
                    minBlossRadiusDp = minBlossRadius.value,
                    ltr = layoutDirection == LayoutDirection.Ltr,
                    density = density,
                )
                val geometry = coverGeometryCache.get(geometryKey) ?: run {
                    val nested = coverShape.createNestedOutlines(
                        outerSize = coverSize,
                        insetPx = strokeInsetPx,
                        layoutDirection = layoutDirection,
                        density = this,
                    )
                    CoverGeometry(
                        outer = nested.outer,
                        inner = nested.inner,
                        clipPath = nested.outer.toPath(),
                    ).also { coverGeometryCache.put(geometryKey, it) }
                }
                val coverOutline = geometry.outer
                val innerStrokeOutline = geometry.inner
                val coverClipPath = geometry.clipPath

                // 渐变与画笔全部在尺寸变化时构建并缓存
                val bgBrush = Brush.linearGradient(
                    colors = listOf(palette.coverTop, palette.coverBottom),
                    start = Offset.Zero,
                    end = Offset(BookCoverDesign.CanvasWidth * unit, BookCoverDesign.CanvasHeight * unit),
                )
                val sheenBrush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.00f to Color.White.copy(alpha = 0.14f),
                        0.45f to Color.White.copy(alpha = 0.00f),
                        1.00f to Color.Black.copy(alpha = 0.09f),
                    ),
                    start = Offset.Zero,
                    end = Offset(coverSize.width, coverSize.height),
                )
                val hingeBrush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.00f to Color.Black.copy(alpha = 0.00f),
                        0.18f to Color.Black.copy(alpha = 0.10f),
                        0.28f to Color.Black.copy(alpha = 0.16f),
                        0.35f to Color.White.copy(alpha = 0.18f),
                        0.54f to Color.White.copy(alpha = 0.04f),
                        1.00f to Color.White.copy(alpha = 0.00f),
                    ),
                    start = Offset(10f * unit, 0f),
                    end = Offset(46f * unit, 0f),
                )

                val pageStrokeStyle = Stroke(width = BookCoverDesign.PageStrokeWidth * unit)
                val innerBorderStroke = Stroke(width = strokeWidthPx)

                // 多行左对齐自适应测量：先按 53.8 设计字号探测最宽行，等比收缩到
                // 既放得下最宽行、又不越过书名块底部基线；仍超宽的行末尾省略。
                val maxTitleWidthPx = (BookCoverDesign.TitleMaxWidth * unit).roundToInt().coerceAtLeast(1)
                fun titleStyle(scale: Float) = TextStyle(
                    fontFamily = fontFamily,
                    fontSize = pxToUnscaledSp(BookCoverDesign.TitleBaseFontSize * scale * unit),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = pxToUnscaledSp(BookCoverDesign.TitleLetterSpacing * scale * unit),
                )

                val minScale = BookCoverDesign.TitleMinFontSize / BookCoverDesign.TitleBaseFontSize
                var titleScale = 1f
                val titleLayouts: List<TextLayoutResult> = if (titleLines.isEmpty()) {
                    emptyList()
                } else {
                    val probe = runCatching {
                        titleLines.map { line ->
                            textMeasurer.measure(
                                text = line,
                                style = titleStyle(1f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }.getOrNull()

                    if (probe == null) {
                        emptyList()
                    } else {
                        val widest = (probe.maxOfOrNull { it.size.width } ?: 0).toFloat().coerceAtLeast(1f)
                        var scale = (maxTitleWidthPx.toFloat() / widest).coerceAtMost(1f)
                        // 收缩时留 4% 余量，避免刚好贴边时因像素舍入被截出省略号
                        if (scale < 1f) scale *= 0.96f
                        // 垂直预算：多行时行距不得把最后一行推过 TitleBlockBottomY
                        if (titleLines.size > 1) {
                            val baseStepPx =
                                BookCoverDesign.TitleBaseFontSize * BookCoverDesign.TitleLineStep * unit
                            val maxStepPx = (BookCoverDesign.TitleBlockBottomY * unit -
                                BookCoverDesign.TitleBaselineY * unit) / (titleLines.size - 1).toFloat()
                            if (baseStepPx > 0f) scale = minOf(scale, maxStepPx / baseStepPx)
                        }
                        titleScale = scale.coerceAtLeast(minScale)
                        val style = titleStyle(titleScale)
                        titleLines.mapNotNull { line ->
                            runCatching {
                                textMeasurer.measure(
                                    text = line,
                                    style = style,
                                    overflow = TextOverflow.Ellipsis,
                                    maxLines = 1,
                                    softWrap = false,
                                    constraints = Constraints(maxWidth = maxTitleWidthPx),
                                )
                            }.getOrNull()
                        }
                    }
                }
                val titleLineStepPx =
                    BookCoverDesign.TitleBaseFontSize * titleScale * BookCoverDesign.TitleLineStep * unit

                val watermarkLayout: TextLayoutResult? = watermark?.let { glyph ->
                    val watermarkStyle = TextStyle(
                        fontFamily = fontFamily,
                        fontSize = pxToUnscaledSp(BookCoverDesign.WatermarkFontSize * unit),
                        fontWeight = FontWeight.Black,
                    )
                    runCatching {
                        textMeasurer.measure(text = glyph, style = watermarkStyle, maxLines = 1)
                    }.getOrNull()
                }

                val drawCover: DrawScope.() -> Unit = {
                    withTransform({ translate(left = originX, top = originY) }) {
                        // 1. 封底 + 书页叠层（直接绘制，避免每个封面每帧 saveLayer 带来的离屏合成开销）
                        withTransform({
                            translate(
                                left = BookCoverDesign.BackCoverDx * unit,
                                top = BookCoverDesign.BackCoverDy * unit,
                            )
                        }) {
                            drawOutline(outline = coverOutline, color = palette.backCover)
                        }

                        for (slice in BookCoverDesign.PageSlices) {
                            withTransform({
                                translate(left = slice.dx * unit, top = slice.dy * unit)
                            }) {
                                drawOutline(outline = coverOutline, color = slice.fill)
                                if (slice.hasStroke) {
                                    drawOutline(
                                        outline = coverOutline,
                                        color = BookCoverDesign.PageStrokeColor,
                                        alpha = BookCoverDesign.PageStrokeAlpha,
                                        style = pageStrokeStyle,
                                    )
                                }
                            }
                        }

                        // 2. 封面主体内容（沿 Bloss 平滑轮廓裁剪）
                        clipPath(coverClipPath) {
                            drawRect(brush = bgBrush, size = coverSize)
                            // 封面质感样式（底色之上、文字之下）
                            when (coverStyle) {
                                "linen" -> {
                                    val line = Color.White.copy(alpha = 0.045f)
                                    var lx = 0f
                                    while (lx < coverSize.width) {
                                        drawRect(
                                            color = line,
                                            topLeft = Offset(lx, 0f),
                                            size = Size(1f * unit, coverSize.height),
                                        )
                                        lx += 7f * unit
                                    }
                                    var ly = 0f
                                    while (ly < coverSize.height) {
                                        drawRect(
                                            color = line,
                                            topLeft = Offset(0f, ly),
                                            size = Size(coverSize.width, 1f * unit),
                                        )
                                        ly += 7f * unit
                                    }
                                }
                                "frame" -> {
                                    val inset = 22f * unit
                                    drawRoundRect(
                                        color = palette.highlight.copy(alpha = 0.42f),
                                        topLeft = Offset(inset, inset),
                                        size = Size(
                                            (coverSize.width - inset * 2).coerceAtLeast(0f),
                                            (coverSize.height - inset * 2).coerceAtLeast(0f),
                                        ),
                                        cornerRadius = CornerRadius(2f * unit),
                                        style = Stroke(width = 1.4f * unit),
                                    )
                                }
                                "mist" -> {
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            colors = listOf(
                                                Color.White.copy(alpha = 0.10f),
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.06f),
                                            ),
                                            startY = 0f,
                                            endY = coverSize.height,
                                        ),
                                        size = coverSize,
                                    )
                                }
                            }

                            // 右下角压印大字（先绘微偏移亮边，再绘暗色凹印主体）
                            if (watermarkLayout != null) {
                                val wmX = BookCoverDesign.WatermarkCenterX * unit - watermarkLayout.size.width * 0.5f
                                val wmY = BookCoverDesign.WatermarkBaselineY * unit - watermarkLayout.firstBaseline
                                val hlOffset = BookCoverDesign.WatermarkHighlightOffset * unit
                                drawText(
                                    textLayoutResult = watermarkLayout,
                                    color = palette.highlight.copy(alpha = 0.35f),
                                    topLeft = Offset(wmX + hlOffset, wmY + hlOffset),
                                )
                                drawText(
                                    textLayoutResult = watermarkLayout,
                                    color = palette.ink.copy(alpha = palette.watermarkInkAlpha),
                                    topLeft = Offset(wmX, wmY),
                                )
                            }

                            // 多行左对齐书名（微浮雕底光 + 墨色正字，按每行基线依次下排）
                            if (titleLayouts.isNotEmpty()) {
                                val titleX = BookCoverDesign.TitleLeftX * unit
                                val highlightDy = BookCoverDesign.TitleHighlightDy * unit
                                titleLayouts.forEachIndexed { index, layout ->
                                    val baselineY = BookCoverDesign.TitleBaselineY * unit + titleLineStepPx * index
                                    val topY = baselineY - layout.firstBaseline
                                    drawText(
                                        textLayoutResult = layout,
                                        color = palette.highlight.copy(alpha = 0.40f),
                                        topLeft = Offset(titleX, topY + highlightDy),
                                    )
                                    drawText(
                                        textLayoutResult = layout,
                                        color = palette.ink,
                                        topLeft = Offset(titleX, topY),
                                    )
                                }
                            }

                            // 紧贴底边的阅读进度条（未读时隐藏；置于质感与书脊层之下，自然融入纸面光影与 Bloss 底部圆角）
                            if (clampedProgress > 0f) {
                                val barTop = BookCoverDesign.ProgressTopY * unit
                                val barWidth = coverSize.width
                                val barHeight = BookCoverDesign.ProgressHeight * unit

                                // 同色系轻底轨
                                drawRect(
                                    color = palette.progressTrack,
                                    topLeft = Offset(0f, barTop),
                                    size = Size(barWidth, barHeight),
                                )
                                // 进度填充（非零进度至少保留 12u 宽越过左下圆角；100% 读完略降透明度避免抢眼）
                                val minFillWidth = BookCoverDesign.ProgressMinFillWidth * unit
                                val fillWidth = (barWidth * clampedProgress).coerceIn(minFillWidth, barWidth)
                                val fillAlpha = if (clampedProgress >= 1f) {
                                    BookCoverDesign.ProgressCompleteAlpha
                                } else {
                                    1f
                                }
                                drawRect(
                                    color = palette.progressFill,
                                    alpha = fillAlpha,
                                    topLeft = Offset(0f, barTop),
                                    size = Size(fillWidth, barHeight),
                                )
                            }

                            // 封面质感层：整体漫反光、左脊暗区、书脊压痕高光、顶部 1u 亮边
                            drawRect(brush = sheenBrush, size = coverSize)
                            drawRect(
                                color = Color.Black.copy(alpha = 0.05f),
                                topLeft = Offset.Zero,
                                size = Size(14f * unit, coverSize.height),
                            )
                            drawRect(
                                brush = hingeBrush,
                                topLeft = Offset(10f * unit, 0f),
                                size = Size(36f * unit, coverSize.height),
                            )
                            drawRect(
                                color = Color.White.copy(alpha = 0.50f),
                                topLeft = Offset.Zero,
                                size = Size(coverSize.width, 1f * unit),
                            )

                            // 同心内描边（复用 createNestedOutlines 输出的 R₀ = 11.5u 轮廓）
                            withTransform({ translate(left = strokeInsetPx, top = strokeInsetPx) }) {
                                drawOutline(
                                    outline = innerStrokeOutline,
                                    color = palette.ink,
                                    alpha = 0.14f,
                                    style = innerBorderStroke,
                                )
                            }
                        }
                    }
                }
                val bitmap = ImageBitmap(bitmapWidth, bitmapHeight)
                CanvasDrawScope().draw(
                    density = this,
                    layoutDirection = layoutDirection,
                    canvas = Canvas(bitmap),
                    size = Size(bitmapWidth.toFloat(), bitmapHeight.toFloat()),
                ) {
                    drawCover()
                }
                coverBitmapCache.put(bitmapKey, bitmap)
                onDrawBehind { drawImage(bitmap) }
            },
    )
}

/**
 * 将设计像素值换算为不受系统 fontScale 影响的 [TextUnit]，
 * 保证不同手机字体档位下封面图文比例严格一致。
 */
private fun Density.pxToUnscaledSp(px: Float): TextUnit =
    (px / (density * fontScale)).sp

/** 将原始书名规整为干净的单行文本（移除换行与多余连续空白）。 */
internal fun formatSingleLineTitle(rawTitle: String): String {
    val trimmed = rawTitle.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.replace(WHITESPACE_REGEX, " ")
}

/**
 * 书名多行拆分：
 * - 含手动换行符时尊重原分行（最多 3 行）；
 * - 1–4 字保持单行；
 * - 5–12 字均衡拆 2 行（单行不超过 6 字）；
 * - 13 字以上截到 14 字并加省略号，按 5 + 5 + 剩余 拆 3 行。
 */
internal fun formatBookCoverLines(rawTitle: String): List<String> {
    val trimmed = rawTitle.trim()
    if (trimmed.isEmpty()) return emptyList()

    if ('\n' in trimmed) {
        return trimmed.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
    }

    val compact = trimmed.replace(WHITESPACE_REGEX, "")
    val length = compact.length
    return when {
        length <= 4 -> listOf(compact)

        length <= 12 -> {
            val split = ((length + 1) / 2).coerceAtMost(6)
            listOf(compact.substring(0, split), compact.substring(split))
        }

        else -> {
            val clipped = compact.take(14) + "…"
            listOf(
                clipped.substring(0, 5),
                clipped.substring(5, 10),
                clipped.substring(10),
            )
        }
    }
}

/** 提取书名中首个有效字符（优先跳过标点、空白与前导数字）作为右下角压印底纹。 */
private fun extractWatermarkChar(title: String): String? {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return null
    val letter = trimmed.firstOrNull { ch -> ch.isLetter() }
    if (letter != null) {
        return if (letter in 'a'..'z') letter.uppercaseChar().toString() else letter.toString()
    }
    val fallback = trimmed.firstOrNull { ch -> ch.isLetterOrDigit() } ?: trimmed.first()
    return fallback.toString()
}

private fun Outline.toPath(): Path = when (this) {
    is Outline.Generic -> path
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
    is Outline.Rectangle -> Path().apply { addRect(rect) }
}
