package com.shuli.reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.SlotContent
import reader.layout.BookPageCounts
import reader.layout.ChapterFile
import reader.layout.ProgressMath
import reader.layout.TextLineRenderer
import reader.layout.lineBaseline
import kotlin.math.floor

private fun resolveSlotText(
    slot: SlotContent,
    pageSlot: PageSlot,
    chapterFile: ChapterFile,
    totalChars: Long,
    readyChapterCount: Int,
    bookPageCounts: BookPageCounts?,
    estimatedBookPages: Int,
    hfMeta: HeaderFooterMeta,
): String {
    if (slot == SlotContent.Empty) return ""
    val ch = pageSlot.chapter
    val chPages = if (ch.layout.isComplete) ch.layout.pageCount else maxOf(ch.layout.computedPages, pageSlot.pageIndex + 1)
    val chChars = ch.layout.charCount.coerceAtLeast(1)
    val isLastPageOfBook = ch.chapterIndex >= (readyChapterCount - 1) &&
        chapterFile.isComplete &&
        pageSlot.pageIndex >= chPages - 1 &&
        ch.layout.isComplete

    return when (slot) {
        SlotContent.Empty -> ""
        SlotContent.ChapterTitle -> ch.chapterTitle
        SlotContent.BookTitle -> hfMeta.bookTitle
        SlotContent.Time -> hfMeta.timeText
        SlotContent.Date -> hfMeta.dateText
        SlotContent.Battery -> hfMeta.batteryText
        SlotContent.ChapterPage -> "${pageSlot.pageIndex + 1}/$chPages"
        SlotContent.ChapterPercent -> {
            val r = (pageSlot.page.endOffset.toDouble() / chChars).coerceIn(0.0, 1.0)
            val pct = floor(r * 100.0).toInt().coerceIn(0, 100)
            "$pct%"
        }
        SlotContent.BookPage -> when {
            bookPageCounts != null -> "${bookPageCounts.globalPage(ch.chapterIndex, pageSlot.pageIndex)}/${bookPageCounts.totalPages}"
            estimatedBookPages > 0 -> {
                val ratio = ProgressMath.bookRatio(
                    ch.chapterIndex, pageSlot.pageIndex, pageSlot.page.endOffset,
                    chapterFile.chapterCharOffset(ch.chapterIndex), totalChars, isLastPageOfBook,
                )
                "~${(ratio * estimatedBookPages).toInt().coerceAtLeast(1)}/$estimatedBookPages"
            }
            else -> "${pageSlot.pageIndex + 1}/$chPages"
        }
        SlotContent.BookPercent -> {
            val ratio = ProgressMath.bookRatio(
                ch.chapterIndex, pageSlot.pageIndex, pageSlot.page.endOffset,
                chapterFile.chapterCharOffset(ch.chapterIndex), totalChars, isLastPageOfBook,
            )
            ProgressMath.formatPercent(ratio)
        }
    }
}

@Composable
internal fun PageSlotView(
    slot: PageSlot,
    chapterFile: ChapterFile,
    totalChars: Long,
    readyChapterCount: Int,
    bookPageCounts: BookPageCounts?,
    estimatedBookPages: Int,
    settings: ReaderSettings,
    hfMeta: HeaderFooterMeta,
    showHeaderFooter: Boolean,
    bodyPaint: android.graphics.Paint,
    titlePaint: android.graphics.Paint,
    headerPaint: android.graphics.Paint,
    footerPaint: android.graphics.Paint,
    bodyTextColor: Int,
    titleTextColor: Int,
    headerTextColor: Int,
    footerTextColor: Int,
    headerDividerColor: Int,
    footerDividerColor: Int,
    lineRenderer: TextLineRenderer,
    horizontalPadding: Dp,
    headerReserve: Dp,
    footerReserve: Dp,
    background: Color,
) {
    // 预计算页眉页脚六槽位文本，避免在 Canvas.onDraw 每帧重复计算
    val hfTexts = remember(
        showHeaderFooter,
        slot,
        chapterFile,
        totalChars,
        readyChapterCount,
        bookPageCounts,
        estimatedBookPages,
        settings.headerLeft,
        settings.headerCenter,
        settings.headerRight,
        settings.footerLeft,
        settings.footerCenter,
        settings.footerRight,
        hfMeta,
    ) {
        if (!showHeaderFooter) null
        else arrayOf(
            resolveSlotText(settings.headerLeft, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
            resolveSlotText(settings.headerCenter, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
            resolveSlotText(settings.headerRight, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
            resolveSlotText(settings.footerLeft, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
            resolveSlotText(settings.footerCenter, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
            resolveSlotText(settings.footerRight, slot, chapterFile, totalChars, readyChapterCount, bookPageCounts, estimatedBookPages, hfMeta),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(background),
    ) {
        if (settings.paperTexture != com.shuli.reader.data.PaperTexture.None || settings.warmthTintAlpha > 0.005f) {
            PaperBackgroundOverlay(
                texture = settings.paperTexture,
                imagePath = settings.paperImagePath,
                dimAlpha = settings.paperImageDimAlpha,
                warmthAlpha = settings.warmthTintAlpha,
                isDark = background.red * 0.299f + background.green * 0.587f + background.blue * 0.114f < 0.5f,
            )
        }
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizontalPadding),
        ) {
            val w = size.width
            val h = size.height
            val headerTopPadPx = settings.headerPaddingTopDp.dp.toPx()
            val headerBottomPadPx = settings.headerPaddingBottomDp.dp.toPx()
            val headerLinePx = settings.headerContentHeightDp.dp.toPx()
            val footerTopPadPx = settings.footerPaddingTopDp.dp.toPx()
            val footerBottomPadPx = settings.footerPaddingBottomDp.dp.toPx()
            val footerLinePx = settings.footerContentHeightDp.dp.toPx()
            val headerZonePx = if (showHeaderFooter) headerTopPadPx + headerLinePx + headerBottomPadPx else 0f
            val footerZonePx = if (showHeaderFooter) footerTopPadPx + footerLinePx + footerBottomPadPx else 0f
            val effectiveHeaderPx = headerReserve.toPx()
            val effectiveFooterPx = footerReserve.toPx()
            val bodyTopPx = effectiveHeaderPx + settings.bodyPaddingTopDp.dp.toPx()
            val bodyBottomPx = effectiveFooterPx + settings.bodyPaddingBottomDp.dp.toPx()
            val bodyHeightPx = (h - bodyTopPx - bodyBottomPx).coerceAtLeast(0f)

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas

                // 页眉与页脚（独立字体/字号/字距/行距/颜色/透明度 + 上下边距 + 三槽位内容）
                if (hfTexts != null) {
                    headerPaint.color = headerTextColor
                    val headerFm = headerPaint.fontMetrics
                    val headerBase = lineBaseline(headerTopPadPx, headerLinePx, headerFm)
                    drawSlotRow(native, hfTexts[0], hfTexts[1], hfTexts[2], w, headerBase, headerPaint)
                    if (settings.showHeaderDivider) {
                        headerPaint.color = headerDividerColor
                        native.drawLine(0f, headerZonePx, w, headerZonePx, headerPaint)
                    }

                    footerPaint.color = footerTextColor
                    val footerFm = footerPaint.fontMetrics
                    val footerZoneTop = h - footerZonePx
                    if (settings.showFooterDivider) {
                        footerPaint.color = footerDividerColor
                        native.drawLine(0f, footerZoneTop, w, footerZoneTop, footerPaint)
                        footerPaint.color = footerTextColor
                    }
                    val footerBase = lineBaseline(footerZoneTop + footerTopPadPx, footerLinePx, footerFm)
                    drawSlotRow(native, hfTexts[3], hfTexts[4], hfTexts[5], w, footerBase, footerPaint)
                }

                // 正文区域
                native.save()
                native.translate(0f, bodyTopPx)

                if (settings.xrayDebug) {
                    lineRenderer.drawPageXRay(
                        canvas = native,
                        page = slot.page,
                        contentWidthPx = w,
                        heightPx = bodyHeightPx,
                        bodyLineHeightPx = slot.chapter.bodyLineHeightPx,
                        titleLineHeightPx = slot.chapter.titleLineHeightPx,
                    )
                }

                bodyPaint.color = bodyTextColor
                titlePaint.color = titleTextColor
                val bodyFm = bodyPaint.fontMetrics
                val titleFm = titlePaint.fontMetrics
                val bodyLh = slot.chapter.bodyLineHeightPx
                val titleLh = slot.chapter.titleLineHeightPx
                for (pageLine in slot.page.lines) {
                    val paint = if (pageLine.isTitle) titlePaint else bodyPaint
                    val fm = if (pageLine.isTitle) titleFm else bodyFm
                    val lh = if (pageLine.isTitle) titleLh else bodyLh
                    val baseline = lineBaseline(pageLine.y, lh, fm)
                    lineRenderer.draw(native, pageLine.line, 0f, baseline, paint)
                }

                native.restore()
            }
        }
    }
}

private fun drawSlotRow(
    canvas: android.graphics.Canvas,
    left: String,
    center: String,
    right: String,
    width: Float,
    baseline: Float,
    paint: android.graphics.Paint,
) {
    val maxLeft = width * 0.55f
    if (left.isNotEmpty()) {
        val text = ellipsize(left, maxLeft, paint)
        paint.textAlign = android.graphics.Paint.Align.LEFT
        canvas.drawText(text, 0f, baseline, paint)
    }
    if (center.isNotEmpty()) {
        val text = ellipsize(center, width * 0.5f, paint)
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(text, width * 0.5f, baseline, paint)
    }
    if (right.isNotEmpty()) {
        val text = ellipsize(right, width * 0.4f, paint)
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        canvas.drawText(text, width, baseline, paint)
    }
    paint.textAlign = android.graphics.Paint.Align.LEFT
}

private fun ellipsize(text: String, maxWidth: Float, paint: android.graphics.Paint): String {
    if (paint.measureText(text) <= maxWidth) return text
    val ellipsis = "…"
    val avail = (maxWidth - paint.measureText(ellipsis)).coerceAtLeast(0f)
    var lo = 0
    var hi = text.length
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (paint.measureText(text, 0, mid) <= avail) lo = mid else hi = mid - 1
    }
    return text.substring(0, lo) + ellipsis
}

/** 双层柔和纸边投影：38dp 宽柔影 + 1.5dp 紧贴纸边细暗线，深色底降低对比避免发脏。 */
@Composable
internal fun EdgeShadowVertical(xFraction: () -> Float, alpha: () -> Float, isDark: Boolean = false) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val wideW = 38.dp.toPx()
                val edgeW = 1.5.dp.toPx()
                val wideBrush = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Black,
                        0.28f to Color.Black.copy(alpha = if (isDark) 0.45f else 0.50f),
                        0.68f to Color.Black.copy(alpha = 0.12f),
                        1.0f to Color.Transparent,
                    ),
                    startX = 0f,
                    endX = wideW,
                )
                onDrawBehind {
                    val xf = xFraction()
                    val a = alpha().coerceIn(0f, 1f)
                    if (a <= 0.001f) return@onDrawBehind
                    val x = xf * size.width
                    if (x >= size.width || x + wideW <= 0f) return@onDrawBehind
                    drawContext.canvas.save()
                    drawContext.canvas.translate(x, 0f)
                    drawRect(
                        brush = wideBrush,
                        alpha = a,
                        topLeft = Offset.Zero,
                        size = Size(wideW, size.height),
                    )
                    drawRect(
                        color = Color.Black,
                        alpha = (a * if (isDark) 0.72f else 0.55f).coerceIn(0f, 0.55f),
                        topLeft = Offset.Zero,
                        size = Size(edgeW, size.height),
                    )
                    drawContext.canvas.restore()
                }
            },
    )
}

/** 横向平移模式两页之间的 1dp 细接缝线。 */
@Composable
internal fun SeamLineVertical(xFraction: () -> Float, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val w = 1.dp.toPx()
                onDrawBehind {
                    val x = xFraction() * size.width
                    drawRect(color = color, topLeft = Offset(x - w * 0.5f, 0f), size = Size(w, size.height))
                }
            },
    )
}

/** 纵向平移模式两页之间的 1dp 细接缝线。 */
@Composable
internal fun SeamLineHorizontal(yFraction: () -> Float, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val h = 1.dp.toPx()
                onDrawBehind {
                    val y = yFraction() * size.height
                    drawRect(color = color, topLeft = Offset(0f, y - h * 0.5f), size = Size(size.width, h))
                }
            },
    )
}

/** 左右覆盖下层页贴近上层纸边的渐变阴影（比均匀平铺遮罩更有叠层深度）。 */
@Composable
internal fun CoverUnderShadow(xFraction: () -> Float, alpha: () -> Float) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val brush = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Black,
                        0.45f to Color.Black.copy(alpha = 0.52f),
                        1.0f to Color.Black.copy(alpha = 0.22f),
                    ),
                )
                onDrawBehind {
                    val a = alpha().coerceIn(0f, 1f)
                    if (a <= 0.001f) return@onDrawBehind
                    val startX = (xFraction() * size.width).coerceIn(0f, size.width)
                    if (startX >= size.width) return@onDrawBehind
                    drawContext.canvas.save()
                    drawContext.canvas.translate(startX, 0f)
                    drawRect(
                        brush = brush,
                        alpha = a,
                        topLeft = Offset.Zero,
                        size = Size((size.width - startX).coerceAtLeast(1f), size.height),
                    )
                    drawContext.canvas.restore()
                }
            },
    )
}
