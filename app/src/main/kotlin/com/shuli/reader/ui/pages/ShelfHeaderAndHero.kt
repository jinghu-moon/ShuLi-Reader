package com.shuli.reader.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Adjustments
import com.iconkit.tabler.outline.ArrowRight
import com.iconkit.tabler.outline.DotsVertical
import com.iconkit.tabler.outline.Edit
import com.iconkit.tabler.outline.FileText
import com.iconkit.tabler.outline.GridDots
import com.iconkit.tabler.outline.LayoutList
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.Search
import com.iconkit.tabler.outline.Settings
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Wifi
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import seeyuer.miuix.component.BookCoverPalettes
import seeyuer.miuix.component.BookCoverTemplate
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ShelfHeader(
    bookCount: Int,
    readingCount: Int,
    compactHeader: Boolean = false,
    searchActive: Boolean,
    query: String,
    activeSort: ShelfSort,
    viewMode: ShelfViewMode,
    wifiRunning: Boolean = false,
    wifiSummary: String? = null,
    onQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onOpenGlobalSearch: () -> Unit = {},
    onImportClick: () -> Unit,
    onOpenWifiTransfer: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenShelfDisplay: () -> Unit = {},
    onOpenSettings: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val statusDotColor = if (isDark) Color(0xFF64AE82) else Color(0xFF509B71)
    var moreMenuExpanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().padding(top = if (compactHeader) 4.dp else 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                val subText = when {
                    bookCount == 0 -> "本地 TXT 阅读器"
                    compactHeader -> "$bookCount 本"
                    else -> "$bookCount 本馆藏，正在阅读 $readingCount 本"
                }
                if (compactHeader) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "书里",
                            style = MiuixTheme.textStyles.title2.copy(fontSize = 20.sp),
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = subText,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                } else {
                    Text(
                        text = "书里",
                        style = MiuixTheme.textStyles.title1,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subText,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onToggleSearch) {
                    Icon(
                        imageVector = TablerOutlineIcons.Search,
                        contentDescription = "搜索",
                        tint = if (searchActive) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                    )
                }
                Box {
                    IconButton(onClick = { moreMenuExpanded = true }) {
                        Icon(
                            imageVector = TablerOutlineIcons.DotsVertical,
                            contentDescription = "更多",
                            tint = if (moreMenuExpanded) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.onSurface
                            },
                        )
                    }
                    if (wifiRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 8.dp)
                                .size(7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(statusDotColor),
                        )
                    }
                    OverlayListPopup(
                        show = moreMenuExpanded,
                        alignment = PopupPositionProvider.Align.TopEnd,
                        minWidth = 172.dp,
                        onDismissRequest = { moreMenuExpanded = false },
                    ) {
                        val iconTint = MiuixTheme.colorScheme.onSurface
                        val totalOptions = 5
                        ListPopupColumn {
                            DropdownImpl(
                                item = DropdownItem(
                                    text = "导入书籍",
                                    icon = { mod ->
                                        Icon(
                                            imageVector = TablerOutlineIcons.Plus,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = mod.padding(end = 10.dp).size(19.dp),
                                        )
                                    },
                                ),
                                optionSize = totalOptions,
                                isSelected = false,
                                index = 0,
                                onSelectedIndexChange = {
                                    moreMenuExpanded = false
                                    onImportClick()
                                },
                            )
                            DropdownImpl(
                                item = DropdownItem(
                                    text = if (wifiRunning) "Wi-Fi 传书 · 运行中" else "Wi-Fi 传书",
                                    icon = { mod ->
                                        Icon(
                                            imageVector = TablerOutlineIcons.Wifi,
                                            contentDescription = null,
                                            tint = if (wifiRunning) statusDotColor else iconTint,
                                            modifier = mod.padding(end = 10.dp).size(19.dp),
                                        )
                                    },
                                ),
                                optionSize = totalOptions,
                                isSelected = wifiRunning,
                                index = 1,
                                onSelectedIndexChange = {
                                    moreMenuExpanded = false
                                    onOpenWifiTransfer()
                                },
                            )
                            DropdownImpl(
                                item = DropdownItem(
                                    text = "阅读统计",
                                    icon = { mod ->
                                        Icon(
                                            imageVector = TablerOutlineIcons.FileText,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = mod.padding(end = 10.dp).size(19.dp),
                                        )
                                    },
                                ),
                                optionSize = totalOptions,
                                isSelected = false,
                                index = 2,
                                onSelectedIndexChange = {
                                    moreMenuExpanded = false
                                    onOpenStats()
                                },
                            )
                            DropdownImpl(
                                item = DropdownItem(
                                    text = "书架显示",
                                    icon = { mod ->
                                        Icon(
                                            imageVector = TablerOutlineIcons.Adjustments,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = mod.padding(end = 10.dp).size(19.dp),
                                        )
                                    },
                                ),
                                optionSize = totalOptions,
                                isSelected = false,
                                index = 3,
                                onSelectedIndexChange = {
                                    moreMenuExpanded = false
                                    onOpenShelfDisplay()
                                },
                            )
                            DropdownImpl(
                                item = DropdownItem(
                                    text = "设置",
                                    icon = { mod ->
                                        Icon(
                                            imageVector = TablerOutlineIcons.Settings,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = mod.padding(end = 10.dp).size(19.dp),
                                        )
                                    },
                                ),
                                optionSize = totalOptions,
                                isSelected = false,
                                index = 4,
                                onSelectedIndexChange = {
                                    moreMenuExpanded = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = searchActive,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isDark) Color.White.copy(alpha = 0.08f) else MiuixTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = TablerOutlineIcons.Search,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                val searchState = rememberTextFieldState(query)
                LaunchedEffect(query) {
                    if (searchState.text.toString() != query) {
                        searchState.setTextAndPlaceCursorAtEnd(query)
                    }
                }
                LaunchedEffect(searchState) {
                    snapshotFlow { searchState.text.toString() }.collect { current ->
                        if (current != query) onQueryChange(current)
                    }
                }
                BasicTextField(
                    state = searchState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body2.copy(
                        color = MiuixTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f),
                    decorator = { innerTextField ->
                        if (searchState.text.isEmpty()) {
                            Text(
                                text = "搜索书名…",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        innerTextField()
                    },
                )
                if (searchState.text.isNotEmpty()) {
                    Text(
                        text = "清空",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                searchState.clearText()
                                onQueryChange("")
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "搜正文",
                    style = MiuixTheme.textStyles.footnote2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .clickable(onClick = onOpenGlobalSearch)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/**
 * 书架顶部「继续阅读」F1 雾色均衡卡（约 88dp）：
 * 保留带书名的实体书封面，精简为 3 行节奏（书名 / 章节 + 条件修订徽章 / 封面雾色细进度条），
 * 右侧配克制的浅雾底箭头续读按钮。
 */
@Composable
internal fun ContinueReadingHero(
    book: LocalBook,
    onOpen: () -> Unit,
    onOpenRevisions: () -> Unit,
    onLongPress: () -> Unit,
    compact: Boolean = false,
) {
    val palette = remember(book.title) { BookCoverPalettes.forTitle(book.title) }
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val baseCard = MiuixTheme.colorScheme.surfaceContainer
    val washStart = palette.coverTop.copy(alpha = if (isDark) 0.16f else 0.18f)
    val borderColor = palette.coverTop.copy(alpha = if (isDark) 0.24f else 0.34f)
    val accent = if (isDark) palette.coverTop else palette.progressFill
    val shape = RoundedCornerShape(20.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (isDark) 0.dp else 4.dp,
                shape = shape,
                ambientColor = palette.progressFill.copy(alpha = 0.06f),
                spotColor = Color.Black.copy(alpha = 0.06f),
            )
            .clip(shape)
            .background(baseCard)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(washStart, baseCard.copy(alpha = 0f)),
                    endX = 900f,
                ),
            )
            .border(width = 0.75.dp, color = borderColor, shape = shape)
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress)
            .padding(horizontal = if (compact) 11.dp else 13.dp, vertical = if (compact) 9.dp else 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.shadow(
                    elevation = 4.dp,
                    shape = RoundedCornerShape(6.dp),
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.12f),
                ),
            ) {
                BookCoverOrImage(
                    book = book,
                    progress = book.progress,
                    palette = palette,
                    modifier = Modifier.width(if (compact) 52.dp else 64.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = book.title,
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Text(
                        text = "${book.lastChapter + 1} / ${book.chapterCount} 章",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (book.editCount > 0) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MiuixTheme.colorScheme.tertiaryContainer)
                                .clickable(onClick = onOpenRevisions)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = TablerOutlineIcons.Edit,
                                contentDescription = "查看修订记录",
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = "${book.editCount}",
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(accent.copy(alpha = 0.16f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(book.progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(accent),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = if (isDark) 0.22f else 0.14f))
                    .clickable(onClick = onOpen),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = TablerOutlineIcons.ArrowRight,
                    contentDescription = "继续阅读",
                    tint = accent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun ShelfSectionHeader(
    count: Int,
    sortLabel: String,
    viewMode: ShelfViewMode = ShelfViewMode.List,
    onClick: () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "书架",
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "$count",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = if (viewMode == ShelfViewMode.Grid) {
                    TablerOutlineIcons.GridDots
                } else {
                    TablerOutlineIcons.LayoutList
                },
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = sortLabel,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
internal fun ViewTogglePill(
    viewMode: ShelfViewMode,
    onViewModeChange: (ShelfViewMode) -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val pillBg = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFECECEF)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(pillBg)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val gridSelected = viewMode == ShelfViewMode.Grid
        ViewToggleIcon(
            icon = TablerOutlineIcons.GridDots,
            description = "网格视图",
            selected = gridSelected,
            onClick = { onViewModeChange(ShelfViewMode.Grid) },
        )
        ViewToggleIcon(
            icon = TablerOutlineIcons.LayoutList,
            description = "列表视图",
            selected = !gridSelected,
            onClick = { onViewModeChange(ShelfViewMode.List) },
        )
    }
}

@Composable
private fun ViewToggleIcon(
    icon: ImageVector,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .size(28.dp)
            .then(
                if (selected) {
                    Modifier
                        .shadow(
                            elevation = if (isDark) 0.dp else 1.dp,
                            shape = shape,
                            ambientColor = Color.Black.copy(alpha = 0.08f),
                            spotColor = Color.Black.copy(alpha = 0.10f),
                        )
                        .clip(shape)
                        .background(if (isDark) Color(0xFF3A3A3C) else Color.White)
                } else {
                    Modifier.clip(shape)
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (selected) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun FilterTabsRow(
    pills: List<ShelfFilterPill>,
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items = pills, key = { it.key }) { option ->
            val isSelected = option.key == selectedKey
            val count = option.count
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        when {
                            isSelected -> MiuixTheme.colorScheme.onSurface
                            isDark -> Color.White.copy(alpha = 0.06f)
                            else -> MiuixTheme.colorScheme.surfaceContainer
                        },
                    )
                    .clickable { onSelect(option.key) }
                    .padding(horizontal = 13.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (option.isRule) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (isSelected) MiuixTheme.colorScheme.surface else MiuixTheme.colorScheme.primary,
                            ),
                    )
                }
                Text(
                    text = option.label,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                    color = if (isSelected) {
                        MiuixTheme.colorScheme.surface
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                )
                if (count > 0 && option.key != "all") {
                    Text(
                        text = "$count",
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (isSelected) {
                            MiuixTheme.colorScheme.surface.copy(alpha = 0.78f)
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MultiSelectBottomBar(
    selectedCount: Int,
    onMoveToGroup: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = 10.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.16f),
                spotColor = Color.Black.copy(alpha = 0.18f),
            )
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "已选 $selectedCount 本",
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            text = "取消",
            onClick = onCancel,
        )
        TextButton(
            text = "组合/移入",
            colors = ButtonDefaults.textButtonColorsPrimary(),
            enabled = selectedCount > 0,
            onClick = onMoveToGroup,
        )
    }
}

@Composable
internal fun EmptyShelfCard(
    hasBooks: Boolean,
    onImportClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = if (hasBooks) "没有符合条件的书籍" else "书架还是空的",
                style = MiuixTheme.textStyles.title4,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (hasBooks) {
                    "换个筛选条件，或清空搜索关键词再试试。"
                } else {
                    "支持本地 TXT（UTF-8 / GB18030 自动识别）与智能章节切分。"
                },
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (!hasBooks) {
                Spacer(modifier = Modifier.height(16.dp))
                TextButton(
                    text = "添加书籍",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = onImportClick,
                )
            }
        }
    }
}

@Composable
internal fun ImportFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.25f),
                spotColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.30f),
            )
            .clip(shape)
            .background(MiuixTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = TablerOutlineIcons.Plus,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "导入",
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}
