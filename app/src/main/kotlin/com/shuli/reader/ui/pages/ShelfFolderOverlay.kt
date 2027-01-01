package com.shuli.reader.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.DotsVertical
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 书架分组浮层（HyperOS / 桌面文件夹体验）：
 * - 悬浮在主书架上方，主书架保持挂载在底层；
 * - 组内支持长按拖动实时重排（带 Reorderable 弹簧位移动画）；
 * - 拖出浮层边框时，浮层与遮罩平滑淡出露出底层书架，松手可移出、重排或投入其他书/组。
 */
@Composable
internal fun BoxScope.ShelfFolderOverlay(
    group: BookGroup?,
    members: List<LocalBook>,
    folderItemBounds: MutableMap<String, Rect>,
    isDraggingFromFolder: Boolean,
    isDraggedOutsideFolder: Boolean,
    draggedBookId: String?,
    onFolderBoundsChanged: (Rect) -> Unit,
    onDismiss: () -> Unit,
    onRenameGroup: (BookGroup) -> Unit,
    onAddBooks: (BookGroup) -> Unit,
    onMoreActions: (BookGroup) -> Unit,
    onOpenBook: (LocalBook) -> Unit,
    onLongPressBook: (LocalBook) -> Unit,
    onDragStart: (book: LocalBook, rootPos: Offset, grabOffset: Offset, widthPx: Int) -> Unit,
    onDragMove: (rootPos: Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    isVirtual: Boolean = false,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val cardBg = if (isDark) Color(0xFF1F1F22) else Color(0xFFF6F6F8)

    val overlayAlpha by animateFloatAsState(
        targetValue = if (isDraggedOutsideFolder) 0f else 1f,
        animationSpec = tween(durationMillis = if (isDraggedOutsideFolder) 150 else 180),
        label = "folderDragFade",
    )
    val overlayScale by animateFloatAsState(
        targetValue = if (isDraggedOutsideFolder) 0.93f else 1f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "folderDragScale",
    )

    AnimatedVisibility(
        visible = group != null && !isDraggedOutsideFolder,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(140)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (isDark) 0.56f else 0.34f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !isDraggingFromFolder,
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = group != null,
        enter = fadeIn(tween(160)) + scaleIn(
            initialScale = 0.88f,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
        ),
        exit = fadeOut(tween(120)) + scaleOut(
            targetScale = 0.92f,
            animationSpec = tween(120),
        ),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val activeGroup = group ?: return@AnimatedVisibility
        val cardShape = RoundedCornerShape(26.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .heightIn(min = 240.dp, max = 500.dp)
                .graphicsLayer {
                    alpha = overlayAlpha
                    scaleX = overlayScale
                    scaleY = overlayScale
                }
                .onGloballyPositioned { coords ->
                    onFolderBoundsChanged(coords.boundsInRoot())
                }
                .shadow(
                    elevation = if (isDark) 0.dp else 24.dp,
                    shape = cardShape,
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.22f),
                )
                .clip(cardShape)
                .background(cardBg)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(top = 14.dp, bottom = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !isDraggingFromFolder && !isVirtual) { onRenameGroup(activeGroup) }
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        text = activeGroup.name,
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = if (isVirtual) "智能分组 · ${members.size} 本书" else "${members.size} 本书 · 长按排序或拖出移出",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!isVirtual) {
                    IconButton(onClick = { onAddBooks(activeGroup) }) {
                        Icon(
                            imageVector = TablerOutlineIcons.Plus,
                            contentDescription = "添加书籍",
                            tint = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = { onMoreActions(activeGroup) }) {
                        Icon(
                            imageVector = TablerOutlineIcons.DotsVertical,
                            contentDescription = "分组操作",
                            tint = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                userScrollEnabled = !isDraggingFromFolder,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(items = members, key = { it.id }) { book ->
                    DraggableBookGridCell(
                        book = book,
                        cellKey = "b:${book.id}",
                        itemBounds = folderItemBounds,
                        registerBounds = true,
                        dragEnabled = !isVirtual,
                        isDragged = draggedBookId == book.id,
                        isHoverTarget = false,
                        hoverBadge = null,
                        multiSelectMode = false,
                        isSelected = false,
                        groupNameHint = null,
                        onOpen = { onOpenBook(book) },
                        onLongPress = { onLongPressBook(book) },
                        onDragStart = { rootPos, grabOffset, widthPx ->
                            onDragStart(book, rootPos, grabOffset, widthPx)
                        },
                        onDragMove = onDragMove,
                        onDragEnd = onDragEnd,
                        onDragCancel = onDragCancel,
                        modifier = Modifier.animateItem(
                            fadeInSpec = null,
                            placementSpec = spring(
                                dampingRatio = 0.85f,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            fadeOutSpec = null,
                        ),
                    )
                }
                if (!isVirtual && members.size < 12) {
                    item(key = "folder_add_slot") {
                        AddBookPlaceholderCell(
                            label = "添加",
                            onClick = { onAddBooks(activeGroup) },
                        )
                    }
                }
            }
        }
    }
}
