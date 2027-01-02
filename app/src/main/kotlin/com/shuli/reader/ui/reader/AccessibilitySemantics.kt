package com.shuli.reader.ui.reader

import com.shuli.reader.data.ReaderBackground
import kotlin.math.pow

/** One candidate line/page row for accessibility. [visible] is true only for on-screen content. */
data class SemanticSourceRow(
    val key: String,
    val text: String,
    val sourceStart: Int,
    val sourceEnd: Int,
    val visible: Boolean,
    val isHeading: Boolean = false,
    val actions: List<String> = emptyList(),
)

data class AccessibleNode(
    val key: String,
    val text: String,
    val contentDescription: String,
    val sourceStart: Int,
    val sourceEnd: Int,
    val isHeading: Boolean,
    val actions: List<String>,
    val minTouchTargetDp: Float = ReaderAccessibility.MIN_TOUCH_TARGET_DP,
)

data class SafeTouchBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** Accessibility preference switches relevant to V05 (continuous speech/selection navigation is X). */
data class AccessibilityPreferences(
    val reduceMotion: Boolean = false,
    val touchFeedback: Boolean = true,
    val haptics: Boolean = true,
)

/**
 * V05 pure semantics model: only visible rows become announced nodes, in logical source order;
 * hidden/prefetch pages never enter the node list (so they cannot receive focus). Contrast is
 * checked with the WCAG relative-luminance formula (>=4.5:1 for body text) and touch targets use
 * a physical 48dp floor independent of font scaling.
 */
object ReaderAccessibility {
    const val MIN_TOUCH_TARGET_DP: Float = 48f
    const val MIN_BODY_CONTRAST: Double = 4.5
    const val DEFAULT_SCREEN_READER_RATE: Float = 1f

    fun visibleNodes(rows: List<SemanticSourceRow>): List<AccessibleNode> =
        rows.asSequence()
            .filter { it.visible && it.text.isNotBlank() }
            .sortedWith(compareBy<SemanticSourceRow> { it.sourceStart }.thenBy { it.key })
            .map { row ->
                val desc = buildString {
                    if (row.isHeading) append("标题。")
                    append(row.text)
                }
                AccessibleNode(
                    key = row.key,
                    text = row.text,
                    contentDescription = desc,
                    sourceStart = row.sourceStart,
                    sourceEnd = row.sourceEnd,
                    isHeading = row.isHeading,
                    actions = row.actions.toList(),
                )
            }
            .toList()

    fun hiddenRows(rows: List<SemanticSourceRow>): List<SemanticSourceRow> = rows.filter { !it.visible }

    fun isAnnounced(row: SemanticSourceRow, nodes: List<AccessibleNode>): Boolean =
        nodes.any { it.key == row.key && row.visible }

    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun meetsBodyContrast(foregroundArgb: Int, backgroundArgb: Int): Boolean =
        contrastRatio(foregroundArgb, backgroundArgb) >= MIN_BODY_CONTRAST

    /** Day/night body colours from the existing reader palette. */
    fun bodyColours(theme: ReaderBackground): Pair<Int, Int> = theme.inkArgb to theme.paperArgb

    fun bodyContrastFor(theme: ReaderBackground): Double = bodyColours(theme).let { (ink, paper) ->
        contrastRatio(ink, paper)
    }

    fun minimumTouchTargetPx(density: Float, fontScale: Float = 1f): Float {
        require(density > 0f && fontScale > 0f) { "density/fontScale must be positive" }
        // Touch target is a physical dp floor; changing system font scale must not shrink it.
        return MIN_TOUCH_TARGET_DP * density
    }

    fun fitsTouchTarget(widthPx: Float, heightPx: Float, density: Float, fontScale: Float = 1f): Boolean {
        val min = minimumTouchTargetPx(density, fontScale)
        return widthPx + 0.001f >= min && heightPx + 0.001f >= min
    }

    /** Bottom navigation action bounds inside system-bar/cutout/gesture safe area. */
    fun safeActionBounds(
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        insets: DisplayInsets,
        density: Float,
        actionSizeDp: Float = MIN_TOUCH_TARGET_DP,
        marginDp: Float = 8f,
    ): SafeTouchBounds {
        require(viewportWidthPx > 0 && viewportHeightPx > 0 && density > 0f) { "invalid viewport/density" }
        val size = maxOf(actionSizeDp, MIN_TOUCH_TARGET_DP) * density
        val margin = marginDp * density
        val left = maxOf(insets.left.toFloat(), viewportWidthPx - insets.right - margin - size)
        val right = minOf(viewportWidthPx - insets.right.toFloat(), left + size)
        val bottom = minOf(viewportHeightPx - insets.bottom.toFloat(), viewportHeightPx - insets.bottom - margin)
        val top = maxOf(insets.top.toFloat(), bottom - size)
        return SafeTouchBounds(left, top, right, bottom)
    }

    fun isSafeBounds(bounds: SafeTouchBounds, viewportWidthPx: Int, viewportHeightPx: Int, insets: DisplayInsets): Boolean =
        bounds.left >= insets.left && bounds.top >= insets.top &&
            bounds.right <= viewportWidthPx - insets.right &&
            bounds.bottom <= viewportHeightPx - insets.bottom &&
            bounds.width > 0f && bounds.height > 0f

    fun bodyLineHeightPx(baseSp: Float, lineHeightEm: Float, density: Float, fontScale: Float): Float =
        baseSp * lineHeightEm * density * fontScale

    /** Is the given screen font scale still within a bounded accessible reading layout? */
    fun supportsLargeFontScale(fontScale: Float, viewportWidthPx: Int, density: Float): Boolean {
        if (fontScale !in 1f..2f) return false
        val bodyPx = 18f * fontScale * density
        return bodyPx < viewportWidthPx * 0.35f
    }

    private fun relativeLuminance(argb: Int): Double {
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        fun linear(c: Double): Double =
            if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }
}
