package com.shuli.reader.ui.reader

import android.graphics.Typeface
import androidx.compose.animation.core.CubicBezierEasing
import com.shuli.reader.data.BodyAlign
import com.shuli.reader.data.ChineseConversion
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.HeaderFooterMode
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.data.PunctStyle
import com.shuli.reader.data.ReaderFontFamily
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.SlotContent
import com.shuli.reader.data.TitleAlign
import reader.layout.ChapterLayout
import reader.layout.LayoutConfig
import reader.layout.Page
import reader.layout.TextAlign as LayoutTextAlign
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/** 点击翻页缓动：柔和起步、平稳滑行、轻柔落位，消除首帧突兀闪跳。 */
internal val PageTurnEasing = CubicBezierEasing(0.33f, 0.0f, 0.22f, 1f)

/** 拖动释放/惯性翻页缓动：衔接手指滑动速度后平稳减速收尾。 */
internal val PageTurnDragEasing = CubicBezierEasing(0.25f, 0.78f, 0.30f, 1f)

internal fun settleDirection(
    fraction: Float,
    velocityPxPerSec: Float,
    flingThresholdPxPerSec: Float,
    distanceThreshold: Float = 0.22f,
): Int {
    if (fraction < 0f && velocityPxPerSec < -flingThresholdPxPerSec) return -1
    if (fraction > 0f && velocityPxPerSec > flingThresholdPxPerSec) return 1
    if (fraction <= -distanceThreshold) return -1
    if (fraction >= distanceThreshold) return 1
    return 0
}

internal fun rubberBandFraction(rawFraction: Float, maxPull: Float = 0.14f): Float {
    if (rawFraction == 0f) return 0f
    return sign(rawFraction) * maxPull * (1f - exp(-abs(rawFraction) * 2.5f))
}

/**
 * 是否进入跨章预读窗口：
 * 当前已是本章最后一页，或下一页已是本章最后一页（即倒数第 2 页）。
 * 预读结果只放入独立缓存，不提前替换 nextSlot，确保不会跳过本章最后一页。
 */
internal fun shouldPrefetchNextChapter(
    hasNextPageInChapter: Boolean,
    hasPageAfterNext: Boolean,
): Boolean = !hasNextPageInChapter || !hasPageAfterNext

internal fun settleDurationMs(
    remainingFraction: Float,
    isFling: Boolean,
    speed: PageTurnSpeed = PageTurnSpeed.Medium,
    isChainTap: Boolean = false,
): Int {
    if (isChainTap) {
        return (remainingFraction.coerceIn(0f, 1f) * 200f).toInt().coerceIn(130, 210)
    }
    val base = if (isFling) speed.baseFlingMs else speed.baseDragMs
    val minMs = if (isFling) speed.minFlingMs else speed.minDragMs
    val maxMs = if (isFling) speed.maxFlingMs else speed.maxDragMs
    return (remainingFraction.coerceIn(0f, 1f) * base).toInt().coerceIn(minMs, maxMs)
}

/** 跨轴方向锁：主轴位移必须明显大于副轴（防止单手弧线轻触误触发翻页）。 */
internal fun isPrimaryAxisDrag(primaryDeltaAbs: Float, crossDeltaAbs: Float): Boolean =
    primaryDeltaAbs > crossDeltaAbs * 1.15f

/** 与配色解耦的排版参数签名（包含正文/标题独立属性、页眉页脚占高与微排版参数）。 */
data class TypographySpec(
    val fontSizeSp: Float,
    val lineHeight: Float,
    val letterSpacingEm: Float,
    val paragraphSpacing: Float,
    val bodyFontId: String,
    val bodyFontWeight: Int,
    val horizontalPaddingDp: Int,
    val bodyPaddingTopDp: Int,
    val bodyPaddingBottomDp: Int,
    val firstLineIndentEm: Float,
    val bodyAlign: BodyAlign,
    val titleFontSizeSp: Float,
    val titleLineHeight: Float,
    val titleLetterSpacingEm: Float,
    val titleSpacingAfterEm: Float,
    val titleFontId: String,
    val titleFontWeight: Int,
    val titleAlign: TitleAlign,
    val compactPunct: Boolean,
    val elasticSqueeze: Boolean,
    val effectiveHangPunct: Boolean,
    val autoSpace: Boolean,
    val autoSpaceNumberUnits: Boolean,
    val minLastLineGlyphs: Int,
    val strictBreakDashEllipsis: Boolean,
    val allowShortAsciiBreak: Boolean,
    val widowOrphanControl: Boolean,
    val chineseConversion: ChineseConversion,
    val punctStyle: PunctStyle,
    val headerReserveDp: Float,
    val footerReserveDp: Float,
) {
    /** 仅纳入真正影响行数/页数的参数（包含对齐引起的缩进/悬挂变化、自定义字体 ID/字重与标点风格）。 */
    fun paginationHash(contentWidthPx: Float, contentHeightPx: Float, bodySizePx: Float): Int {
        val indentEffective = if (bodyAlign == BodyAlign.Start || bodyAlign == BodyAlign.Justify) firstLineIndentEm else 0f
        val hangEffective = effectiveHangPunct && (bodyAlign == BodyAlign.Justify || bodyAlign == BodyAlign.End)
        var h = bodySizePx.toBits()
        h = 31 * h + lineHeight.toBits()
        h = 31 * h + letterSpacingEm.toBits()
        h = 31 * h + paragraphSpacing.toBits()
        h = 31 * h + bodyFontId.hashCode()
        h = 31 * h + bodyFontWeight
        h = 31 * h + indentEffective.toBits()
        h = 31 * h + titleFontSizeSp.toBits()
        h = 31 * h + titleLineHeight.toBits()
        h = 31 * h + titleLetterSpacingEm.toBits()
        h = 31 * h + titleSpacingAfterEm.toBits()
        h = 31 * h + titleFontId.hashCode()
        h = 31 * h + titleFontWeight
        h = 31 * h + contentWidthPx.toBits()
        h = 31 * h + contentHeightPx.toBits()
        h = 31 * h + (if (compactPunct) 1 else 0)
        h = 31 * h + (if (elasticSqueeze) 1 else 0)
        h = 31 * h + (if (hangEffective) 1 else 0)
        h = 31 * h + (if (autoSpace) 1 else 0)
        h = 31 * h + (if (autoSpaceNumberUnits) 1 else 0)
        h = 31 * h + minLastLineGlyphs
        h = 31 * h + (if (strictBreakDashEllipsis) 1 else 0)
        h = 31 * h + (if (allowShortAsciiBreak) 1 else 0)
        h = 31 * h + (if (widowOrphanControl) 1 else 0)
        h = 31 * h + punctStyle.ordinal
        return h
    }
}

internal fun ReaderSettings.toTypographySpec(): TypographySpec {
    val headerActive = headerFooterMode == HeaderFooterMode.Always &&
        (headerLeft != SlotContent.Empty || headerCenter != SlotContent.Empty || headerRight != SlotContent.Empty)
    val footerActive = headerFooterMode == HeaderFooterMode.Always &&
        (footerLeft != SlotContent.Empty || footerCenter != SlotContent.Empty || footerRight != SlotContent.Empty)
    val reserveHeader = if (headerActive) headerPaddingTopDp + headerContentHeightDp + headerPaddingBottomDp else 0f
    val reserveFooter = if (footerActive) footerPaddingTopDp + footerContentHeightDp + footerPaddingBottomDp else 0f

    return TypographySpec(
        fontSizeSp = fontSizeSp,
        lineHeight = lineHeight,
        letterSpacingEm = letterSpacingEm,
        paragraphSpacing = paragraphSpacing,
        bodyFontId = bodyFontId,
        bodyFontWeight = bodyFontWeight,
        horizontalPaddingDp = horizontalPaddingDp,
        bodyPaddingTopDp = bodyPaddingTopDp,
        bodyPaddingBottomDp = bodyPaddingBottomDp,
        firstLineIndentEm = firstLineIndentEm,
        bodyAlign = bodyAlign,
        titleFontSizeSp = titleFontSizeSp,
        titleLineHeight = titleLineHeight,
        titleLetterSpacingEm = titleLetterSpacingEm,
        titleSpacingAfterEm = titleSpacingAfterEm,
        titleFontId = titleFontId,
        titleFontWeight = titleFontWeight,
        titleAlign = titleAlign,
        compactPunct = compactPunct,
        elasticSqueeze = elasticSqueeze,
        effectiveHangPunct = effectiveHangPunct,
        autoSpace = autoSpace,
        autoSpaceNumberUnits = autoSpaceNumberUnits,
        minLastLineGlyphs = minLastLineGlyphs,
        strictBreakDashEllipsis = strictBreakDashEllipsis,
        allowShortAsciiBreak = allowShortAsciiBreak,
        widowOrphanControl = widowOrphanControl,
        chineseConversion = chineseConversion,
        punctStyle = punctStyle,
        headerReserveDp = reserveHeader,
        footerReserveDp = reserveFooter,
    )
}

internal fun TypographySpec.baseTypeface(fontManager: CustomFontManager? = null): Typeface =
    fontManager?.resolveTypeface(bodyFontId, bodyFontWeight)
        ?: (ReaderFontFamily.fromId(bodyFontId) ?: ReaderFontFamily.Default).toTypeface(bodyFontWeight)

internal fun TypographySpec.titleTypeface(fontManager: CustomFontManager? = null): Typeface =
    fontManager?.resolveTypeface(titleFontId, titleFontWeight)
        ?: (ReaderFontFamily.fromId(titleFontId) ?: ReaderFontFamily.Default).toTypeface(titleFontWeight)

internal fun TypographySpec.bodyLayoutConfig(fontSizePx: Float, lineWidthPx: Float) = LayoutConfig(
    fontSize = fontSizePx,
    lineWidth = lineWidthPx,
    firstLineIndentEm = firstLineIndentEm,
    autoSpaceEm = if (autoSpace) 0.25f else 0f,
    letterSpacingEm = letterSpacingEm,
    maxStretchEm = 0.15f,
    align = when (bodyAlign) {
        BodyAlign.Justify -> LayoutTextAlign.JUSTIFY
        BodyAlign.Start -> LayoutTextAlign.START
        BodyAlign.Center -> LayoutTextAlign.CENTER
        BodyAlign.End -> LayoutTextAlign.END
    },
    compactPunct = compactPunct,
    elasticSqueeze = elasticSqueeze,
    hangPunct = effectiveHangPunct,
    autoSpaceNumberUnits = autoSpaceNumberUnits,
    minLastLineGlyphs = minLastLineGlyphs,
    strictBreakDashEllipsis = strictBreakDashEllipsis,
    allowShortAsciiBreak = allowShortAsciiBreak,
)

internal fun TypographySpec.titleLayoutConfig(titleSizePx: Float, lineWidthPx: Float) = LayoutConfig(
    fontSize = titleSizePx,
    lineWidth = lineWidthPx,
    firstLineIndentEm = 0f,
    autoSpaceEm = if (autoSpace) 0.25f else 0f,
    letterSpacingEm = titleLetterSpacingEm,
    maxStretchEm = 0.15f,
    align = when (titleAlign) {
        TitleAlign.Start -> LayoutTextAlign.START
        TitleAlign.Center -> LayoutTextAlign.CENTER
        TitleAlign.End -> LayoutTextAlign.END
    },
    compactPunct = compactPunct,
    elasticSqueeze = false,
    hangPunct = false,
    autoSpaceNumberUnits = autoSpaceNumberUnits,
    minLastLineGlyphs = 0,
    strictBreakDashEllipsis = strictBreakDashEllipsis,
    allowShortAsciiBreak = allowShortAsciiBreak,
)

data class HeaderFooterMeta(
    val bookTitle: String,
    val timeText: String,
    val dateText: String,
    val batteryText: String,
    val showMenu: Boolean,
)

internal data class LayoutKey(
    val spec: TypographySpec,
    val contentWidthPx: Float,
    val contentHeightPx: Float,
    val bodySizePx: Float,
    val reloadToken: Int,
) {
    fun paginationHash(): Int = spec.paginationHash(contentWidthPx, contentHeightPx, bodySizePx)
}

internal class ActiveChapter(
    val chapterIndex: Int,
    val chapterTitle: String,
    val layout: ChapterLayout,
    val key: LayoutKey,
    val bodyLineHeightPx: Float,
    val titleLineHeightPx: Float,
)

internal data class PageSlot(
    val chapter: ActiveChapter,
    val pageIndex: Int,
    val page: Page,
)
