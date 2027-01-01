package com.shuli.reader.ui.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import reader.layout.hitTestOffset
import reader.layout.selectionRects
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/** 当前阅读页上的精准字符选区（章内 UTF-16 偏移 `[startOffset, endOffset)`）。 */
data class ReaderTextSelection(
    val chapterIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
) {
    val start: Int get() = minOf(startOffset, endOffset)
    val end: Int get() = maxOf(startOffset, endOffset)
}

/**
 * 原生级页内选词叠加层：
 * - 基于真实字形坐标绘制跨行半透明选区高亮；
 * - 左右两侧竖线 + 圆球水滴把手，支持跨字/跨行拖拽并自动交换起止点；
 * - 锚定在选区正上方的气泡菜单（带小三角指向选区中心，顶边空间不足时自动翻转至下方）：
 *   `替换` | `删除` | `查找相同` | `复制`。
 */
@Composable
internal fun ReaderSelectionOverlay(
    selection: ReaderTextSelection,
    slot: PageSlot,
    horizontalPaddingPx: Float,
    bodyTopPx: Float,
    bodyGlyphHeightPx: Float,
    titleGlyphHeightPx: Float,
    palette: ReaderPalette,
    onSelectionChange: (ReaderTextSelection) -> Unit,
    onDismiss: () -> Unit,
    onReplace: () -> Unit,
    onDelete: () -> Unit,
    onFindSame: () -> Unit,
    onCopy: () -> Unit,
) {
    if (selection.chapterIndex != slot.chapter.chapterIndex) return
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val accent = MiuixTheme.colorScheme.primary
    val accentSoftBg = if (palette.isDark) Color(0xFF1A3C67) else Color(0xFFEAF2FF)
    val accentText = if (palette.isDark) Color(0xFF93C1FF) else Color(0xFF125FB8)
    val highlightColor = accent.copy(alpha = if (palette.isDark) 0.30f else 0.18f)

    val rects = remember(
        slot.page,
        selection.start,
        selection.end,
        slot.chapter.bodyLineHeightPx,
        slot.chapter.titleLineHeightPx,
        bodyGlyphHeightPx,
        titleGlyphHeightPx,
    ) {
        slot.page.selectionRects(
            selStart = selection.start,
            selEnd = selection.end,
            bodyLineHeightPx = slot.chapter.bodyLineHeightPx,
            titleLineHeightPx = slot.chapter.titleLineHeightPx,
            bodyGlyphHeightPx = bodyGlyphHeightPx,
            titleGlyphHeightPx = titleGlyphHeightPx,
        )
    }
    if (rects.isEmpty()) return

    val firstRect = rects.first()
    val lastRect = rects.last()
    val latestSelection by rememberUpdatedState(selection)
    val latestOnChange by rememberUpdatedState(onSelectionChange)

    // 把手拖拽时使用容器绝对累计坐标（避免 offset 改变反过来影响 change.position 造成抖动）
    var startHandleDragging by remember { mutableStateOf(false) }
    var endHandleDragging by remember { mutableStateOf(false) }
    var startAnchorOffset by remember { mutableIntStateOf(selection.end) }
    var endAnchorOffset by remember { mutableIntStateOf(selection.start) }
    var dragFingerX by remember { mutableStateOf(0f) }
    var dragFingerY by remember { mutableStateOf(0f) }
    var bubbleSize by remember { mutableStateOf(IntSize.Zero) }

    val isDraggingHandle = startHandleDragging || endHandleDragging
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isDraggingHandle) 0f else 1f,
        animationSpec = tween(if (isDraggingHandle) 90 else 160),
        label = "selectionBubbleAlpha",
    )
    val bubbleScale by animateFloatAsState(
        targetValue = if (isDraggingHandle) 0.94f else 1f,
        animationSpec = tween(if (isDraggingHandle) 90 else 160),
        label = "selectionBubbleScale",
    )
    val startBallScale by animateFloatAsState(
        targetValue = if (startHandleDragging) 1.28f else 1f,
        animationSpec = tween(110),
        label = "startHandleScale",
    )
    val endBallScale by animateFloatAsState(
        targetValue = if (endHandleDragging) 1.28f else 1f,
        animationSpec = tween(110),
        label = "endHandleScale",
    )

    val handleStemPx = with(density) { 2.dp.toPx() }
    val handleBallRadiusPx = with(density) { 6.dp.toPx() }
    val handleExtendPx = with(density) { 8.dp.toPx() }
    val handleTouchWidthPx = with(density) { 40.dp.toPx() }
    val handleTouchHeightPx = with(density) { 46.dp.toPx() }
    val cornerPx = with(density) { 3.dp.toPx() }
    val pointerWidthPx = with(density) { 14.dp.toPx() }
    val pointerHeightPx = with(density) { 7.dp.toPx() }
    val bubbleGapPx = with(density) { 10.dp.toPx() }
    val screenMarginPx = with(density) { 12.dp.toPx() }
    val topSafePx = with(density) { 52.dp.toPx() }

    fun mapPointToCharOffset(pageX: Float, pageY: Float, isEndEdge: Boolean): Int {
        val localX = pageX - horizontalPaddingPx
        val localY = pageY - bodyTopPx
        val lines = slot.page.lines
        if (lines.isEmpty()) return latestSelection.start
        var chosen = lines.first()
        var bestDist = Float.MAX_VALUE
        for (pl in lines) {
            val lh = if (pl.isTitle) slot.chapter.titleLineHeightPx else slot.chapter.bodyLineHeightPx
            if (localY >= pl.y && localY <= pl.y + lh) {
                chosen = pl
                break
            }
            val dist = abs(localY - (pl.y + lh * 0.5f))
            if (dist < bestDist) {
                bestDist = dist
                chosen = pl
            }
        }
        val raw = chosen.line.hitTestOffset(localX)
        return if (isEndEdge) raw.coerceAtLeast(chosen.line.offsets.firstOrNull() ?: raw) else raw
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val containerWidthPx = constraints.maxWidth.toFloat()
        val containerHeightPx = constraints.maxHeight.toFloat()

        // 1. 点击空白处收起选区（并阻止穿透触发翻页）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { onDismiss() }
                },
        )

        // 2. 跨行选区高亮 + 两侧把手线条与水滴圆球（纯 GPU 绘制）
        Canvas(modifier = Modifier.fillMaxSize()) {
            for (r in rects) {
                drawRoundRect(
                    color = highlightColor,
                    topLeft = Offset(horizontalPaddingPx + r.left, bodyTopPx + r.top),
                    size = Size(r.right - r.left, r.bottom - r.top),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                )
            }

            // 左侧起始把手
            val sx = horizontalPaddingPx + firstRect.left
            val sTop = bodyTopPx + firstRect.top
            val sBottom = bodyTopPx + firstRect.bottom + handleExtendPx
            drawLine(
                color = accent,
                start = Offset(sx, sTop),
                end = Offset(sx, sBottom),
                strokeWidth = handleStemPx,
            )
            drawCircle(
                color = accent,
                radius = handleBallRadiusPx * startBallScale,
                center = Offset(sx, sBottom + handleBallRadiusPx * 0.25f),
            )

            // 右侧结束把手
            val ex = horizontalPaddingPx + lastRect.right
            val eTop = bodyTopPx + lastRect.top
            val eBottom = bodyTopPx + lastRect.bottom + handleExtendPx
            drawLine(
                color = accent,
                start = Offset(ex, eTop),
                end = Offset(ex, eBottom),
                strokeWidth = handleStemPx,
            )
            drawCircle(
                color = accent,
                radius = handleBallRadiusPx * endBallScale,
                center = Offset(ex, eBottom + handleBallRadiusPx * 0.25f),
            )
        }

        // 3. 左把手热区（支持跨字、跨行拖拽）
        val startHandleX = horizontalPaddingPx + firstRect.left
        val startHandleBottom = bodyTopPx + firstRect.bottom + handleExtendPx
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (startHandleX - handleTouchWidthPx * 0.55f).roundToInt(),
                        y = (startHandleBottom - handleTouchHeightPx * 0.35f).roundToInt(),
                    )
                }
                .size(with(density) { handleTouchWidthPx.toDp() }, with(density) { handleTouchHeightPx.toDp() })
                .pointerInput(slot.page) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            startHandleDragging = true
                            startAnchorOffset = latestSelection.end
                            val curLeft = horizontalPaddingPx + rects.first().left
                            val curBottom = bodyTopPx + rects.first().bottom + handleExtendPx
                            dragFingerX = curLeft - handleTouchWidthPx * 0.55f + offset.x
                            dragFingerY = curBottom - handleTouchHeightPx * 0.35f + offset.y - bodyGlyphHeightPx * 0.55f
                        },
                        onDragEnd = { startHandleDragging = false },
                        onDragCancel = { startHandleDragging = false },
                        onDrag = { change, _ ->
                            val pc = change.positionChange()
                            change.consume()
                            dragFingerX += pc.x
                            dragFingerY += pc.y
                            val next = mapPointToCharOffset(dragFingerX, dragFingerY, isEndEdge = false)
                            val anchor = startAnchorOffset
                            if (next != anchor) {
                                val ns = minOf(next, anchor)
                                val ne = maxOf(next, anchor)
                                val cur = latestSelection
                                if (ns != cur.start || ne != cur.end) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestOnChange(cur.copy(startOffset = ns, endOffset = ne))
                                }
                            }
                        },
                    )
                },
        )

        // 4. 右把手热区（支持跨字、跨行拖拽）
        val endHandleX = horizontalPaddingPx + lastRect.right
        val endHandleBottom = bodyTopPx + lastRect.bottom + handleExtendPx
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = (endHandleX - handleTouchWidthPx * 0.45f).roundToInt(),
                        y = (endHandleBottom - handleTouchHeightPx * 0.35f).roundToInt(),
                    )
                }
                .size(with(density) { handleTouchWidthPx.toDp() }, with(density) { handleTouchHeightPx.toDp() })
                .pointerInput(slot.page) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            endHandleDragging = true
                            endAnchorOffset = latestSelection.start
                            val curRight = horizontalPaddingPx + rects.last().right
                            val curBottom = bodyTopPx + rects.last().bottom + handleExtendPx
                            dragFingerX = curRight - handleTouchWidthPx * 0.45f + offset.x
                            dragFingerY = curBottom - handleTouchHeightPx * 0.35f + offset.y - bodyGlyphHeightPx * 0.55f
                        },
                        onDragEnd = { endHandleDragging = false },
                        onDragCancel = { endHandleDragging = false },
                        onDrag = { change, _ ->
                            val pc = change.positionChange()
                            change.consume()
                            dragFingerX += pc.x
                            dragFingerY += pc.y
                            val next = mapPointToCharOffset(dragFingerX, dragFingerY, isEndEdge = true)
                            val anchor = endAnchorOffset
                            if (next != anchor) {
                                val ns = minOf(anchor, next)
                                val ne = maxOf(anchor, next)
                                val cur = latestSelection
                                if (ns != cur.start || ne != cur.end) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestOnChange(cur.copy(startOffset = ns, endOffset = ne))
                                }
                            }
                        },
                    )
                },
        )

        // 5. 锚定气泡菜单（拖拽把手时平滑淡出缩微，不挡视线；空间不足自动翻转至下方）
        val targetCenterX = if (rects.size == 1) {
            horizontalPaddingPx + (firstRect.left + firstRect.right) * 0.5f
        } else {
            horizontalPaddingPx + (firstRect.left + lastRect.right) * 0.5f
        }
        val bW = bubbleSize.width.toFloat()
        val bH = bubbleSize.height.toFloat()
        val aboveY = bodyTopPx + firstRect.top - bubbleGapPx - pointerHeightPx - bH
        val placeBelow = bH > 0f && aboveY < topSafePx
        val bubbleTopY = if (placeBelow) {
            (bodyTopPx + lastRect.bottom + handleExtendPx + handleBallRadiusPx * 2f + bubbleGapPx)
                .coerceAtMost((containerHeightPx - bH - screenMarginPx).coerceAtLeast(topSafePx))
        } else {
            aboveY.coerceAtLeast(topSafePx)
        }
        val bubbleLeftX = if (bW > 0f) {
            (targetCenterX - bW * 0.5f).coerceIn(screenMarginPx, (containerWidthPx - bW - screenMarginPx).coerceAtLeast(screenMarginPx))
        } else {
            screenMarginPx
        }
        val arrowCenterX = targetCenterX.coerceIn(
            bubbleLeftX + with(density) { 20.dp.toPx() },
            (bubbleLeftX + bW - with(density) { 20.dp.toPx() }).coerceAtLeast(bubbleLeftX + with(density) { 20.dp.toPx() }),
        )

        if (bubbleAlpha > 0.01f) {
            // 气泡小三角（复用 Path 与 Stroke，零逐帧分配）
            if (bW > 0f && bH > 0f) {
                val fillPath = remember { Path() }
                val strokePath = remember { Path() }
                val strokeStyle = remember(density) { Stroke(width = with(density) { 0.75.dp.toPx() }) }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = bubbleAlpha },
                ) {
                    fillPath.reset()
                    strokePath.reset()
                    if (placeBelow) {
                        val tipY = bubbleTopY - pointerHeightPx
                        fillPath.moveTo(arrowCenterX, tipY)
                        fillPath.lineTo(arrowCenterX - pointerWidthPx * 0.5f, bubbleTopY + 1.5f)
                        fillPath.lineTo(arrowCenterX + pointerWidthPx * 0.5f, bubbleTopY + 1.5f)
                        fillPath.close()

                        strokePath.moveTo(arrowCenterX - pointerWidthPx * 0.5f, bubbleTopY + 0.5f)
                        strokePath.lineTo(arrowCenterX, tipY)
                        strokePath.lineTo(arrowCenterX + pointerWidthPx * 0.5f, bubbleTopY + 0.5f)
                    } else {
                        val baseY = bubbleTopY + bH - 1.5f
                        val tipY = baseY + pointerHeightPx
                        fillPath.moveTo(arrowCenterX, tipY)
                        fillPath.lineTo(arrowCenterX - pointerWidthPx * 0.5f, baseY)
                        fillPath.lineTo(arrowCenterX + pointerWidthPx * 0.5f, baseY)
                        fillPath.close()

                        val strokeBaseY = bubbleTopY + bH - 0.5f
                        val strokeTipY = strokeBaseY + pointerHeightPx
                        strokePath.moveTo(arrowCenterX - pointerWidthPx * 0.5f, strokeBaseY)
                        strokePath.lineTo(arrowCenterX, strokeTipY)
                        strokePath.lineTo(arrowCenterX + pointerWidthPx * 0.5f, strokeBaseY)
                    }
                    drawPath(path = fillPath, color = palette.thumb)
                    drawPath(
                        path = strokePath,
                        color = palette.line,
                        style = strokeStyle,
                    )
                }
            }

            // 气泡本体：替换（高亮） | 删除 | 查找相同 | 复制
            Row(
                modifier = Modifier
                    .offset { IntOffset(bubbleLeftX.roundToInt(), bubbleTopY.roundToInt()) }
                    .graphicsLayer {
                        alpha = bubbleAlpha
                        scaleX = bubbleScale
                        scaleY = bubbleScale
                    }
                    .onSizeChanged { bubbleSize = it }
                    .shadow(
                        elevation = 12.dp,
                        shape = RoundedCornerShape(16.dp),
                        ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.45f else 0.16f),
                        spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.45f else 0.18f),
                    )
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.thumb)
                    .border(0.75.dp, palette.line, RoundedCornerShape(16.dp))
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(11.dp))
                        .background(accentSoftBg)
                        .clickable(enabled = !isDraggingHandle, onClick = onReplace)
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "替换",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        color = accentText,
                    )
                }
                BubbleActionItem("删除", palette.content, onDelete)
                BubbleActionItem("查找相同", palette.content, onFindSame)
                BubbleActionItem("复制", palette.content, onCopy)
            }
        }
    }
}

@Composable
private fun BubbleActionItem(
    label: String,
    color: Color,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        style = MiuixTheme.textStyles.body2,
        fontWeight = FontWeight.Medium,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}
