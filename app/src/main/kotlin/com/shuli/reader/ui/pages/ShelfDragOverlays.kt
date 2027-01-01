package com.shuli.reader.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import seeyuer.miuix.component.BookCoverPalettes
import seeyuer.miuix.component.BookCoverTemplate
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/** 固定顶部的轻量拖拽状态胶囊（位于状态栏下方，不遮挡筛选标签或封面）。 */
@Composable
internal fun BoxScope.DragHintPill(
    text: String?,
    emphasized: Boolean,
) {
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(100)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 8.dp, start = 20.dp, end = 20.dp),
    ) {
        Box(
            modifier = Modifier
                .shadow(
                    elevation = 6.dp,
                    shape = RoundedCornerShape(50),
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.16f),
                )
                .clip(RoundedCornerShape(50))
                .background(
                    if (emphasized) MiuixTheme.colorScheme.primary
                    else Color(0xD91E1E22),
                )
                .padding(horizontal = 16.dp, vertical = 7.dp),
        ) {
            Text(
                text = text.orEmpty(),
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 拖拽中 & 落位回弹中的悬浮幽灵封面：
 * 独立 Composable，仅在 `offset` 与 `graphicsLayer` Lambda 内读取高频变化的坐标与倾角，
 * 彻底避免拖动每像素触发整个书架网格重组。
 */
@Composable
internal fun DragGhostOverlay(drag: ShelfDragController) {
    val density = LocalDensity.current
    val ghostBook = drag.draggedBook ?: drag.settlingBook
    val ghostGroup = drag.draggedGroup ?: drag.settlingGroup
    val isActive = drag.draggedEntryKey != null
    val isGhostSettling = !isActive && (drag.settlingBook != null || drag.settlingGroup != null)

    val animatedTilt by animateFloatAsState(
        targetValue = if (isActive) drag.dragTiltTarget else 0f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 360f),
        label = "ghostTilt",
    )
    val animatedGhostScale by animateFloatAsState(
        targetValue = if (isActive) 1.08f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 420f),
        label = "ghostScale",
    )

    if (ghostBook == null && ghostGroup == null) return

    val sizePx = if (isGhostSettling) drag.settlingSizePx else drag.dragGhostSizePx
    val ghostWidthDp = with(density) { sizePx.toDp().coerceIn(72.dp, 128.dp) }

    Box(
        modifier = Modifier
            .offset {
                if (isGhostSettling) {
                    IntOffset(
                        drag.settleOffset.value.x.roundToInt(),
                        drag.settleOffset.value.y.roundToInt(),
                    )
                } else {
                    val halfW = sizePx * 0.5f
                    val halfH = sizePx * (4f / 3f) * 0.5f
                    val pos = drag.dragPosInRoot
                    val grab = drag.dragGrabOffset
                    val origin = drag.containerOriginInRoot
                    IntOffset(
                        (pos.x - grab.x - origin.x - halfW).roundToInt(),
                        (pos.y - grab.y - origin.y - halfH).roundToInt(),
                    )
                }
            }
            .width(ghostWidthDp)
            .graphicsLayer {
                scaleX = animatedGhostScale
                scaleY = animatedGhostScale
                rotationZ = animatedTilt
                alpha = if (isGhostSettling) 1f else 0.96f
            }
            .shadow(
                elevation = if (isGhostSettling) 10.dp else 22.dp,
                shape = RoundedCornerShape(8.dp),
                ambientColor = Color.Black.copy(alpha = 0.26f),
                spotColor = Color.Black.copy(alpha = 0.24f),
            ),
    ) {
        if (ghostBook != null) {
            BookCoverTemplate(
                title = ghostBook.title,
                progress = ghostBook.progress,
                palette = BookCoverPalettes.forTitle(ghostBook.title),
                modifier = Modifier.fillMaxWidth(),
                minBlossRadius = 0.dp,
            )
        } else if (ghostGroup != null) {
            FolderCoverTemplate(
                members = ghostGroup.members,
                isHoverTarget = false,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
