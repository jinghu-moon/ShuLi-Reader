package com.shuli.reader.ui.pages

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.ArrowRight
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.Folder
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.DEFAULT_SHELF_LIST_BADGES
import com.shuli.reader.data.DEFAULT_SHELF_LIST_META
import com.shuli.reader.ui.components.DecodedBitmapCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import seeyuer.miuix.component.BookCoverPalette
import seeyuer.miuix.component.BookCoverPalettes
import seeyuer.miuix.component.BookCoverTemplate
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 非 Snapshot 几何引用，避免滚动时 `onGloballyPositioned` 触发无意义的重组。 */
internal class CellGeometryRef {
    var originRoot: Offset = Offset.Zero
    var widthPx: Int = 0
}

/**
 * 网格单书卡片（统一处理短按打开、静止长按弹菜单、长按拖动排序/成组，绝不与纵向滚动冲突）。
 */
@Composable
internal fun DraggableBookGridCell(
    book: LocalBook,
    cellKey: String,
    itemBounds: MutableMap<String, Rect>,
    dragEnabled: Boolean,
    isDragged: Boolean,
    isHoverTarget: Boolean,
    hoverBadge: String?,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    groupNameHint: String?,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (rootPos: Offset, grabOffsetFromCoverCenter: Offset, widthPx: Int) -> Unit,
    onDragMove: (rootPos: Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
    registerBounds: Boolean = true,
    showProgress: Boolean = true,
    showRevisionBadge: Boolean = true,
    showPinBadge: Boolean = true,
    showPendingSync: Boolean = false,
    gridSubField: String = "progress",
    pureCover: Boolean = false,
    pendingSync: Boolean = false,
    gridColsHint: Int = 3,
) {
    val density = LocalDensity.current
    val dragThresholdPx = with(density) { 8.dp.toPx() }
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val finishedGreen = if (isDark) FinishedGreenDark else FinishedGreenLight
    val palette = remember(book.title) { BookCoverPalettes.forTitle(book.title) }
    val statusText = when (gridSubField) {
        "progress" -> when {
            book.progress >= 1f -> "已读完"
            book.progress > 0f -> "在读 ${Math.round(book.progress * 100)}%"
            else -> "${book.chapterCount} 章"
        }
        "author" -> book.author
        "chapters" -> "${book.chapterCount} 章"
        "tag" -> book.tags.take(2).joinToString(" · ")
        else -> ""
    }

    val geom = remember { CellGeometryRef() }

    val hoverScale by animateFloatAsState(
        targetValue = if (isHoverTarget) 1.07f else 1f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.70f, stiffness = 420f),
        label = "bookHoverScale",
    )
    val sourceAlpha by animateFloatAsState(
        targetValue = if (isDragged) 0.18f else 1f,
        animationSpec = tween(110),
        label = "bookDragAlpha",
    )

    DisposableEffect(cellKey, registerBounds) {
        onDispose { if (registerBounds) itemBounds.remove(cellKey) }
    }

    val gestureMod = if (dragEnabled) {
        Modifier.shelfLongPressDrag(
            key = book.id,
            enabled = true,
            dragThresholdPx = dragThresholdPx,
            originProvider = { geom.originRoot },
            widthPxProvider = { geom.widthPx },
            onTap = onOpen,
            onLongPress = onLongPress,
            onDragStart = onDragStart,
            onDragMove = onDragMove,
            onDragEnd = onDragEnd,
            onDragCancel = onDragCancel,
        )
    } else {
        Modifier.combinedClickable(onClick = onOpen, onLongClick = onLongPress)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                geom.originRoot = coords.positionInRoot()
                geom.widthPx = coords.size.width
                if (registerBounds) itemBounds[cellKey] = coords.boundsInRoot()
            }
            .scale(hoverScale)
            .alpha(sourceAlpha)
            .then(gestureMod),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(
                        elevation = 4.dp,
                        shape = RoundedCornerShape(6.dp),
                        ambientColor = Color.Black.copy(alpha = 0.14f),
                        spotColor = Color.Black.copy(alpha = 0.10f),
                    )
                    .then(
                        if (isHoverTarget) {
                            Modifier.border(2.dp, MiuixTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                        } else {
                            Modifier
                        },
                    ),
            ) {
                BookCoverOrImage(
                    book = book,
                    progress = if (showProgress) book.progress else 0f,
                    palette = palette,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (isHoverTarget && hoverBadge != null) {
                DropBadge(
                    label = hoverBadge,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else if (multiSelectMode) {
                SelectionCircle(
                    selected = isSelected,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            } else {
                if (book.isPinned && showPinBadge) {
                    PinnedOverlayBadge(modifier = Modifier.align(Alignment.TopStart))
                }
                if (showRevisionBadge && book.editCount > 0) {
                    GridRevisionBadge(
                        text = "修 ${book.editCount}",
                        modifier = Modifier.align(Alignment.TopEnd).padding(5.dp),
                    )
                }
                if (showPendingSync && pendingSync) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 26.dp, end = 7.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.primary),
                    )
                }
            }
        }
        if (!pureCover) {
            Spacer(modifier = Modifier.height(8.dp))
            val titleSize = when (gridColsHint) {
                2 -> 14.sp
                3 -> 13.sp
                4 -> 11.5.sp
                else -> 10.5.sp
            }
            Text(
                text = book.title,
                style = MiuixTheme.textStyles.body2.copy(fontSize = titleSize),
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subText = buildString {
                if (statusText.isNotBlank()) append(statusText)
                if (groupNameHint != null) {
                    if (isNotEmpty()) append(" · ")
                    append(groupNameHint)
                }
            }
            if (subText.isNotBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showProgress && gridSubField == "progress" && book.progress >= 1f) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(if (isDark) FinishedDotDark else FinishedDotLight),
                        )
                    }
                    Text(
                        text = subText,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = if (gridColsHint >= 4) 10.sp else 11.sp,
                        ),
                        color = if (showProgress && gridSubField == "progress" && book.progress >= 1f) {
                            finishedGreen
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun GridRevisionBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(MiuixTheme.colorScheme.tertiaryContainer.copy(alpha = 0.92f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 9.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

/**
 * 书架分组网格卡片（与默认 [BookCoverTemplate] 尺寸完全一致：aspectRatio 3:4，内嵌 2×2 叠放缩略封面）。
 */
@Composable
internal fun GroupGridCell(
    group: BookGroup,
    members: List<LocalBook>,
    cellKey: String,
    itemBounds: MutableMap<String, Rect>,
    dragEnabled: Boolean,
    isDragged: Boolean,
    isHoverTarget: Boolean,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: (rootPos: Offset, grabOffsetFromCoverCenter: Offset, widthPx: Int) -> Unit,
    onDragMove: (rootPos: Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
    isVirtual: Boolean = false,
    pureCover: Boolean = false,
    gridColsHint: Int = 3,
) {
    val density = LocalDensity.current
    val dragThresholdPx = with(density) { 8.dp.toPx() }
    val geom = remember { CellGeometryRef() }

    val hoverScale by animateFloatAsState(
        targetValue = if (isHoverTarget) 1.07f else 1f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.70f, stiffness = 420f),
        label = "groupHoverScale",
    )
    val sourceAlpha by animateFloatAsState(
        targetValue = if (isDragged) 0.18f else 1f,
        animationSpec = tween(110),
        label = "groupDragAlpha",
    )
    val hasReading = members.any { it.progress > 0f && it.progress < 1f }

    DisposableEffect(cellKey) {
        onDispose { itemBounds.remove(cellKey) }
    }

    val gestureMod = if (dragEnabled) {
        Modifier.shelfLongPressDrag(
            key = group.id,
            enabled = true,
            dragThresholdPx = dragThresholdPx,
            originProvider = { geom.originRoot },
            widthPxProvider = { geom.widthPx },
            onTap = onOpen,
            onLongPress = onLongPress,
            onDragStart = onDragStart,
            onDragMove = onDragMove,
            onDragEnd = onDragEnd,
            onDragCancel = onDragCancel,
        )
    } else {
        Modifier.combinedClickable(onClick = onOpen, onLongClick = onLongPress)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                geom.originRoot = coords.positionInRoot()
                geom.widthPx = coords.size.width
                itemBounds[cellKey] = coords.boundsInRoot()
            }
            .scale(hoverScale)
            .alpha(sourceAlpha)
            .then(gestureMod),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            FolderCoverTemplate(
                members = members,
                isHoverTarget = isHoverTarget,
                modifier = Modifier.fillMaxWidth(),
                showWatermark = false,
            )
            if (isHoverTarget) {
                DropBadge(
                    label = "加入",
                    modifier = Modifier.align(Alignment.Center),
                )
            } else if (group.isPinned) {
                PinnedOverlayBadge(modifier = Modifier.align(Alignment.TopStart))
            }
            if (isVirtual) {
                GridRevisionBadge(
                    text = "智能",
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp),
                )
            }
        }
        if (!pureCover) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = group.name,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = when (gridColsHint) { 2 -> 14.sp; 3 -> 13.sp; 4 -> 11.5.sp; else -> 10.5.sp },
                ),
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = "${members.size} 本",
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = if (gridColsHint >= 4) 10.sp else 11.sp,
                    ),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
                if (hasReading) {
                    Text(
                        text = "· 在读",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}


@Composable
internal fun PinnedOverlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(5.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.56f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "置顶",
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 9.sp),
            color = Color.White,
        )
    }
}
