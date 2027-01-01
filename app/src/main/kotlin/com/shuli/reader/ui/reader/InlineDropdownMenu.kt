package com.shuli.reader.ui.reader

import android.os.Build
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.ChevronDown
import com.iconkit.tabler.outline.Edit
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Trash
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

internal data class InlineDropdownOption(
    val id: String,
    val label: String,
    val previewTypeface: Typeface? = null,
    val onRename: (() -> Unit)? = null,
    val onDelete: (() -> Unit)? = null,
)

internal data class InlineDropdownMenuState(
    val id: String,
    val options: List<InlineDropdownOption>,
    val selectedId: String,
    val anchorBoundsInRoot: Rect,
    val menuWidthDp: Int = 188,
    val footerActionLabel: String? = null,
    val onFooterAction: (() -> Unit)? = null,
    val onSelect: (String) -> Unit,
)

/**
 * 弹窗内自绘下拉菜单触发行（眉脚槽位与四区字体选择器共用）：
 * 仅在底部弹窗内部锚定展开，不遮挡上方实时正文预览。
 */
@Composable
internal fun InlineDropdownTriggerRow(
    label: String,
    selectedLabel: String,
    isExpanded: Boolean,
    onBuildMenu: (anchorBounds: Rect) -> InlineDropdownMenuState,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    modifier: Modifier = Modifier,
) {
    var triggerBounds by remember { mutableStateOf(Rect.Zero) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = tween(160),
        label = "dropdownChevron",
    )
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onToggleMenu(onBuildMenu(triggerBounds)) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .onGloballyPositioned { triggerBounds = it.boundsInRoot() }
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isExpanded) MiuixTheme.colorScheme.tertiaryContainer
                    else if (isDark) Color.White.copy(alpha = 0.08f)
                    else Color(0xFFF2F2F4),
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Text(
                text = selectedLabel,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = if (isExpanded) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = TablerOutlineIcons.ChevronDown,
                contentDescription = "选择$label",
                tint = if (isExpanded) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                modifier = Modifier
                    .size(14.dp)
                    .rotate(chevronRotation),
            )
        }
    }
}

/**
 * 自绘锚定下拉浮层：
 * - 自动按触发器上下可用空间选择向上/向下展开，完全约束在 [sheetSize] 内；
 * - 支持选项实时字体预览、可删除项（用于已导入自定义字体）与固定底部动作（如「导入字体」）。
 */
@Composable
internal fun BoxScope.InlineDropdownOverlay(
    menu: InlineDropdownMenuState?,
    sheetOriginInRoot: Offset,
    sheetSize: IntSize,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    var lastMenu by remember { mutableStateOf<InlineDropdownMenuState?>(null) }
    SideEffect {
        if (menu != null) {
            lastMenu = menu
        }
    }
    val visibleMenu = menu ?: lastMenu

    if (menu != null) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    if (visibleMenu != null && sheetSize.width > 0 && sheetSize.height > 0) {
        val menuWidth = visibleMenu.menuWidthDp.dp
        val menuWidthPx = with(density) { menuWidth.roundToPx() }
        val maxMenuHeight = 276.dp
        val estItemHeightPx = with(density) { 44.dp.roundToPx() }
        val footerHeightPx = if (visibleMenu.footerActionLabel != null) with(density) { 46.dp.roundToPx() } else 0
        val desiredHeightPx = with(density) { maxMenuHeight.roundToPx() }
            .coerceAtMost(estItemHeightPx * visibleMenu.options.size + footerHeightPx)
        val gapPx = with(density) { 6.dp.roundToPx() }
        val edgePadPx = with(density) { 4.dp.roundToPx() }
        val bottomPadPx = with(density) { 24.dp.roundToPx() }

        val anchorRight = (visibleMenu.anchorBoundsInRoot.right - sheetOriginInRoot.x).roundToInt()
        val anchorTop = (visibleMenu.anchorBoundsInRoot.top - sheetOriginInRoot.y).roundToInt()
        val anchorBottom = (visibleMenu.anchorBoundsInRoot.bottom - sheetOriginInRoot.y).roundToInt()

        val maxLeft = (sheetSize.width - menuWidthPx - edgePadPx).coerceAtLeast(edgePadPx)
        val menuLeft = (anchorRight - menuWidthPx).coerceIn(edgePadPx, maxLeft)

        val spaceBelow = ((sheetSize.height - bottomPadPx) - (anchorBottom + gapPx)).coerceAtLeast(0)
        val spaceAbove = ((anchorTop - gapPx) - edgePadPx).coerceAtLeast(0)
        val openBelow = spaceBelow >= desiredHeightPx || spaceBelow >= spaceAbove
        val effectiveSpacePx = if (openBelow) spaceBelow else spaceAbove
        val effectiveHeightPx = desiredHeightPx.coerceAtMost(effectiveSpacePx.coerceAtLeast(estItemHeightPx * 3))
        val effectiveListMaxHeight = with(density) { (effectiveHeightPx - footerHeightPx).coerceAtLeast(estItemHeightPx * 2).toDp() }
        val maxTop = (sheetSize.height - bottomPadPx - effectiveHeightPx).coerceAtLeast(edgePadPx)
        val menuTop = if (openBelow) {
            (anchorBottom + gapPx).coerceIn(edgePadPx, maxTop)
        } else {
            (anchorTop - gapPx - effectiveHeightPx).coerceIn(edgePadPx, maxTop)
        }

        AnimatedVisibility(
            visible = menu != null,
            enter = fadeIn(tween(130)) + scaleIn(
                initialScale = 0.92f,
                animationSpec = tween(160),
                transformOrigin = TransformOrigin(0.92f, if (openBelow) 0f else 1f),
            ),
            exit = fadeOut(tween(90)) + scaleOut(
                targetScale = 0.94f,
                animationSpec = tween(110),
                transformOrigin = TransformOrigin(0.92f, if (openBelow) 0f else 1f),
            ),
            modifier = Modifier.offset { IntOffset(menuLeft, menuTop) },
        ) {
            val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
            val menuShape = RoundedCornerShape(16.dp)
            // 干净克制的 HyperOS / Miuix 悬浮菜单：浅色纯白高海拔卡片，深色提亮中性灰
            val menuBackground = if (isDark) Color(0xFF2E3034) else Color.White
            val menuBorderColor = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
            val selectedRowColor = MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.20f else 0.09f)
            val menuDividerColor = if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.07f)

            Column(
                modifier = Modifier
                    .width(menuWidth)
                    .then(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            Modifier.drawWithCache {
                                // 柔和细腻的双层高斯阴影（接触影 + 大半径扩散影），无色阶环带
                                val r = 16.dp.toPx()
                                val ambientPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = android.graphics.Color.TRANSPARENT
                                    setShadowLayer(
                                        24.dp.toPx(),
                                        0f,
                                        10.dp.toPx(),
                                        Color.Black.copy(alpha = if (isDark) 0.50f else 0.18f).toArgb(),
                                    )
                                }
                                val contactPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = android.graphics.Color.TRANSPARENT
                                    setShadowLayer(
                                        5.dp.toPx(),
                                        0f,
                                        2.dp.toPx(),
                                        Color.Black.copy(alpha = if (isDark) 0.28f else 0.08f).toArgb(),
                                    )
                                }
                                onDrawBehind {
                                    drawIntoCanvas { canvas ->
                                        val nc = canvas.nativeCanvas
                                        nc.drawRoundRect(0f, 0f, size.width, size.height, r, r, ambientPaint)
                                        nc.drawRoundRect(0f, 0f, size.width, size.height, r, r, contactPaint)
                                    }
                                }
                            }
                        } else {
                            Modifier.shadow(
                                elevation = 20.dp,
                                shape = menuShape,
                                clip = false,
                                ambientColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.16f),
                                spotColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.20f),
                            )
                        },
                    )
                    .clip(menuShape)
                    .background(menuBackground)
                    .border(width = 0.5.dp, color = menuBorderColor, shape = menuShape),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = effectiveListMaxHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    visibleMenu.options.forEach { opt ->
                        val selected = opt.id == visibleMenu.selectedId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) selectedRowColor else Color.Transparent)
                                .clickable {
                                    visibleMenu.onSelect(opt.id)
                                    onDismiss()
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val textStyle = if (opt.previewTypeface != null) {
                                MiuixTheme.textStyles.body2.copy(fontFamily = FontFamily(opt.previewTypeface))
                            } else {
                                MiuixTheme.textStyles.body2
                            }
                            Text(
                                text = opt.label,
                                style = textStyle,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Icon(
                                    imageVector = TablerOutlineIcons.Check,
                                    contentDescription = "已选中",
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (opt.onRename != null) {
                                Icon(
                                    imageVector = TablerOutlineIcons.Edit,
                                    contentDescription = "重命名${opt.label}",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.78f),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable {
                                            onDismiss()
                                            opt.onRename.invoke()
                                        }
                                        .padding(2.dp),
                                )
                            }
                            if (opt.onDelete != null) {
                                Icon(
                                    imageVector = TablerOutlineIcons.Trash,
                                    contentDescription = "删除${opt.label}",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.78f),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable {
                                            opt.onDelete.invoke()
                                            onDismiss()
                                        }
                                        .padding(2.dp),
                                )
                            }
                        }
                    }
                }

                val footerLabel = visibleMenu.footerActionLabel
                val footerAction = visibleMenu.onFooterAction
                if (footerLabel != null && footerAction != null) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = menuDividerColor,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                footerAction()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = TablerOutlineIcons.Plus,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = footerLabel,
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
