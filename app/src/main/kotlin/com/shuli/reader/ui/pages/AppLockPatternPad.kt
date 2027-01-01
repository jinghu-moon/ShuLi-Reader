package com.shuli.reader.ui.pages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.PrivacyLockStore
import kotlin.math.hypot

internal enum class PatternVisualState {
    Idle,
    Active,
    Error,
    Success,
}

/**
 * 可复用九宫格图案锁组件（参考 `code_artifact (6).html`）：
 * - 拖拽时实时绘制跟手半透明尾线与指尖光点；
 * - 跨点直连自动吸附中途节点（如 0→2 自动纳入 1）；
 * - 支持蓝/红/绿三态圆环、触觉反馈与错误水平抖动。
 */
@Composable
internal fun AppLockPatternPad(
    pattern: List<Int>,
    visualState: PatternVisualState,
    isDark: Boolean,
    enabled: Boolean = true,
    shakeTrigger: Int = 0,
    padSize: Dp = 276.dp,
    onPatternChange: (List<Int>) -> Unit,
    onPatternComplete: (List<Int>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnChange by rememberUpdatedState(onPatternChange)
    val currentOnComplete by rememberUpdatedState(onPatternComplete)

    var dragPoint by remember { mutableStateOf<Offset?>(null) }
    var isDragging by remember { mutableStateOf(false) }

    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger > 0) {
            val frames = listOf(-12f, 12f, -9f, 9f, -5f, 4f, 0f)
            for (f in frames) {
                shakeOffset.animateTo(f, tween(48))
            }
        }
    }

    val blue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)
    val blueHalo = if (isDark) Color(0xFF1F4E8A).copy(alpha = 0.55f) else Color(0xFFE4EEFC)
    val blueBorder = if (isDark) Color(0xFF69A9F8).copy(alpha = 0.65f) else Color(0xFF9AC1F2)

    val red = if (isDark) Color(0xFFF06E62) else Color(0xFFDC5A4E)
    val redHalo = if (isDark) Color(0xFF5A2520).copy(alpha = 0.65f) else Color(0xFFFCEAE8)
    val redBorder = if (isDark) Color(0xFFE9756A).copy(alpha = 0.72f) else Color(0xFFF2B6B0)

    val green = if (isDark) Color(0xFF64AE82) else Color(0xFF28A76E)
    val greenHalo = if (isDark) Color(0xFF1B3F2B).copy(alpha = 0.7f) else Color(0xFFE6F6EE)
    val greenBorder = if (isDark) Color(0xFF64AE82).copy(alpha = 0.75f) else Color(0xFF96D8B8)

    val idleNodeBg = if (isDark) Color(0xFF22262C) else Color.White.copy(alpha = 0.94f)
    val idleNodeBorder = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE6E8EC)
    val idleDot = if (isDark) Color(0xFF5F6875) else Color(0xFFC4C8CE)

    val lineStrokePx = with(density) { 5.2.dp.toPx() }
    val ringBorderPx = with(density) { 1.5.dp.toPx() }
    val nodeRadiusPx = with(density) { 29.dp.toPx() }
    val idleDotRadiusPx = with(density) { 5.5.dp.toPx() }
    val activeDotRadiusPx = with(density) { 9.dp.toPx() }
    val hitRadiusPx = with(density) { 35.dp.toPx() }
    val fingerRadiusPx = with(density) { 14.dp.toPx() }

    val lineColor = when (visualState) {
        PatternVisualState.Error -> red
        PatternVisualState.Success -> green
        else -> blue
    }

    Canvas(
        modifier = modifier
            .size(padSize)
            .graphicsLayer {
                translationX = shakeOffset.value * density.density
                alpha = if (enabled) 1f else 0.45f
            }
            .pointerInput(padSize) {
                fun centerOf(idx: Int): Offset {
                    val col = idx % 3
                    val row = idx / 3
                    val step = size.width / 3f
                    return Offset(step * (col + 0.5f), step * (row + 0.5f))
                }

                fun hitNode(pos: Offset): Int {
                    for (idx in 0..8) {
                        val c = centerOf(idx)
                        if (hypot(pos.x - c.x, pos.y - c.y) <= hitRadiusPx) return idx
                    }
                    return -1
                }

                var activeSeq = ArrayList<Int>(9)

                fun appendNode(idx: Int) {
                    if (idx < 0 || idx in activeSeq) return
                    if (activeSeq.isNotEmpty()) {
                        val mid = PrivacyLockStore.expandPatternMidpoint(activeSeq.last(), idx)
                        if (mid != null && mid !in activeSeq) {
                            activeSeq.add(mid)
                        }
                    }
                    activeSeq.add(idx)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnChange(activeSeq.toList())
                }

                detectDragGestures(
                    onDragStart = { offset ->
                        if (!currentEnabled) return@detectDragGestures
                        isDragging = true
                        activeSeq = ArrayList(9)
                        dragPoint = offset
                        currentOnChange(emptyList())
                        appendNode(hitNode(offset))
                    },
                    onDrag = { change, _ ->
                        if (!currentEnabled || !isDragging) return@detectDragGestures
                        change.consume()
                        val pos = Offset(
                            change.position.x.coerceIn(0f, size.width.toFloat()),
                            change.position.y.coerceIn(0f, size.height.toFloat()),
                        )
                        dragPoint = pos
                        appendNode(hitNode(pos))
                    },
                    onDragEnd = {
                        if (!isDragging) return@detectDragGestures
                        isDragging = false
                        dragPoint = null
                        val finalSeq = activeSeq.toList()
                        if (finalSeq.isNotEmpty()) {
                            currentOnComplete(finalSeq)
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                        dragPoint = null
                        activeSeq.clear()
                        currentOnChange(emptyList())
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { /* 吞掉误点防止穿透 */ }
            },
    ) {
        val step = size.width / 3f
        fun centerOf(idx: Int): Offset = Offset(
            step * (idx % 3 + 0.5f),
            step * (idx / 3 + 0.5f),
        )

        // 1. 连接线
        for (i in 0 until pattern.size - 1) {
            drawLine(
                color = lineColor,
                start = centerOf(pattern[i]),
                end = centerOf(pattern[i + 1]),
                strokeWidth = lineStrokePx,
                cap = StrokeCap.Round,
            )
        }

        // 2. 跟手橡皮筋尾线 + 指尖半透明光点
        val dp = dragPoint
        if (isDragging && dp != null && pattern.isNotEmpty()) {
            drawLine(
                color = blue.copy(alpha = 0.42f),
                start = centerOf(pattern.last()),
                end = dp,
                strokeWidth = lineStrokePx * 0.9f,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = blue.copy(alpha = 0.24f),
                radius = fingerRadiusPx,
                center = dp,
            )
        }

        // 3. 九宫格节点
        for (idx in 0..8) {
            val c = centerOf(idx)
            val selected = idx in pattern
            val (bg, border, dot, dotR) = when {
                selected && visualState == PatternVisualState.Error ->
                    NodeColors(redHalo, redBorder, red, activeDotRadiusPx)
                selected && visualState == PatternVisualState.Success ->
                    NodeColors(greenHalo, greenBorder, green, activeDotRadiusPx)
                selected ->
                    NodeColors(blueHalo, blueBorder, blue, activeDotRadiusPx)
                else ->
                    NodeColors(idleNodeBg, idleNodeBorder, idleDot, idleDotRadiusPx)
            }
            drawCircle(
                color = bg,
                radius = if (selected) nodeRadiusPx * 1.05f else nodeRadiusPx,
                center = c,
            )
            drawCircle(
                color = border,
                radius = if (selected) nodeRadiusPx * 1.05f else nodeRadiusPx,
                center = c,
                style = Stroke(width = ringBorderPx),
            )
            drawCircle(
                color = dot,
                radius = dotR,
                center = c,
            )
        }
    }
}

private data class NodeColors(
    val bg: Color,
    val border: Color,
    val dot: Color,
    val dotRadius: Float,
)
