package com.shuli.reader.ui.pages

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.ArrowsSort
import com.iconkit.tabler.outline.Adjustments
import com.iconkit.tabler.outline.Book
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.ChevronDown
import com.iconkit.tabler.outline.ChevronLeft
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.Clock
import com.iconkit.tabler.outline.Download
import com.iconkit.tabler.outline.Edit
import com.iconkit.tabler.outline.Eye
import com.iconkit.tabler.outline.FileText
import com.iconkit.tabler.outline.GripVertical
import com.iconkit.tabler.outline.InfoCircle
import com.iconkit.tabler.outline.LayersIntersect
import com.iconkit.tabler.outline.Lock
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.Progress
import com.iconkit.tabler.outline.Refresh
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.User
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.SHELF_FILTER_CATALOG
import com.shuli.reader.data.SHELF_GRID_BADGE_FIELDS
import com.shuli.reader.data.SHELF_GRID_SUB_FIELDS
import com.shuli.reader.data.SHELF_LIST_BADGE_FIELDS
import com.shuli.reader.data.SHELF_LIST_META_FIELDS
import com.shuli.reader.data.ShelfCategoryMatcher
import com.shuli.reader.data.ShelfCustomCategory
import com.shuli.reader.data.ShelfGroupDisplay
import com.shuli.reader.data.ShelfGroupSource
import com.shuli.reader.data.ShelfListDensity
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import seeyuer.miuix.component.BookCoverPalettes
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val sortOptionMeta: Map<ShelfSort, ImageVector> = mapOf(
    ShelfSort.RecentRead to TablerOutlineIcons.Clock,
    ShelfSort.RecentImport to TablerOutlineIcons.Download,
    ShelfSort.RecentEdit to TablerOutlineIcons.Edit,
    ShelfSort.Title to TablerOutlineIcons.ArrowsSort,
    ShelfSort.Author to TablerOutlineIcons.User,
    ShelfSort.Progress to TablerOutlineIcons.Progress,
    ShelfSort.Size to TablerOutlineIcons.FileText,
    ShelfSort.Manual to TablerOutlineIcons.GripVertical,
)

internal fun directionLabel(sort: ShelfSort, ascending: Boolean): String = when (sort) {
    ShelfSort.RecentRead, ShelfSort.RecentImport, ShelfSort.RecentEdit ->
        if (ascending) "旧到新" else "新到旧"
    ShelfSort.Title, ShelfSort.Author ->
        if (ascending) "A → Z" else "Z → A"
    ShelfSort.Progress -> if (ascending) "低到高" else "高到低"
    ShelfSort.Size -> if (ascending) "小到大" else "大到小"
    ShelfSort.Manual -> "长按拖动"
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfDisplayMainPage(
    viewMode: ShelfViewMode,
    display: ShelfDisplayConfig,
    activeFilterCount: Int,
    visibleCustomCount: Int,
    hiddenGroupCount: Int,
    hiddenGroupAuthRequired: Boolean = false,
    onViewModeChange: (ShelfViewMode) -> Unit,
    onDisplayChange: (ShelfDisplayConfig) -> Unit,
    onOpenSubPage: (String) -> Unit,
) {
    val activePreset = ShelfViewPresets.activeId(display, viewMode)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 视图预设
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                ShelfViewPresets.all.forEach { (id, label) ->
                    val icon = when (id) {
                        ShelfViewPresets.Reading -> TablerOutlineIcons.Book
                        ShelfViewPresets.Proofread -> TablerOutlineIcons.Edit
                        else -> TablerOutlineIcons.LayersIntersect
                    }
                    PresetPill(
                        label = label,
                        icon = icon,
                        active = activePreset == id,
                        onClick = {
                            val (cfg, mode) = ShelfViewPresets.apply(id, display)
                            onViewModeChange(mode)
                            onDisplayChange(cfg)
                        },
                    )
                }
                if (activePreset == null) {
                    Text(
                        text = "· 自定义",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        // 视图与布局
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("视图与布局")
            SectionCard {
                SegmentedControl(
                    options = listOf("网格", "列表"),
                    selectedIndex = if (viewMode == ShelfViewMode.Grid) 0 else 1,
                    onSelect = { idx -> onViewModeChange(if (idx == 0) ShelfViewMode.Grid else ShelfViewMode.List) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                )
                AnimatedContent(
                    targetState = viewMode,
                    transitionSpec = {
                        (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                            slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 10 })
                            .togetherWith(
                                fadeOut(tween(130)) + slideOutVertically(tween(130)) { -it / 12 },
                            ) using SizeTransform(clip = true) { _, _ ->
                            spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
                        }
                    },
                    label = "layoutSubControls",
                ) { mode ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (mode == ShelfViewMode.Grid) {
                            DisplaySheetDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "每行数量",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                SegmentedControl(
                                    options = listOf("2", "3", "4", "5"),
                                    selectedIndex = (display.gridColumns - 2).coerceIn(0, 3),
                                    onSelect = { idx -> onDisplayChange(display.copy(gridColumns = idx + 2)) },
                                    modifier = Modifier.width(168.dp),
                                )
                            }
                            DisplaySheetDivider()
                            ToggleRow(
                                title = "纯封面模式",
                                summary = "隐藏封面下方书名与状态",
                                checked = display.pureCover,
                                onCheckedChange = { onDisplayChange(display.copy(pureCover = it)) },
                            )
                        } else {
                            DisplaySheetDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "列表密度",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                SegmentedControl(
                                    options = ShelfListDensity.entries.map { it.label },
                                    selectedIndex = ShelfListDensity.entries.indexOf(display.listDensity).coerceAtLeast(0),
                                    onSelect = { idx -> onDisplayChange(display.copy(listDensity = ShelfListDensity.entries[idx])) },
                                    modifier = Modifier.width(132.dp),
                                )
                            }
                            DisplaySheetDivider()
                            ToggleRow(
                                title = "显示封面",
                                summary = "关闭后切换为纯文字紧凑目录",
                                checked = display.showCover,
                                onCheckedChange = { onDisplayChange(display.copy(showCover = it)) },
                            )
                        }
                    }
                }
            }
        }

        // 书籍信息（紧跟视图与布局，随网格/列表带高度与淡入滑入动画实时切换）
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel(if (viewMode == ShelfViewMode.List) "书籍信息 · 列表" else "书籍信息 · 网格")
            SectionCard {
                AnimatedContent(
                    targetState = viewMode,
                    transitionSpec = {
                        (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                            slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 8 })
                            .togetherWith(
                                fadeOut(tween(150)) + slideOutVertically(tween(150)) { -it / 10 },
                            ) using SizeTransform(clip = true) { _, _ ->
                            spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)
                        }
                    },
                    label = "shelfBookInfoCard",
                ) { mode ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (mode == ShelfViewMode.List) {
                            InlineChipGroup(
                                label = "副信息行",
                                chips = SHELF_LIST_META_FIELDS,
                                selected = display.listMeta,
                                onToggle = { key ->
                                    val next = if (key in display.listMeta) display.listMeta - key else display.listMeta + key
                                    onDisplayChange(display.copy(listMeta = next))
                                },
                            )
                            DisplaySheetDivider()
                            InlineChipGroup(
                                label = "状态与角标",
                                chips = SHELF_LIST_BADGE_FIELDS,
                                selected = display.listBadges,
                                onToggle = { key ->
                                    val next = if (key in display.listBadges) display.listBadges - key else display.listBadges + key
                                    onDisplayChange(display.copy(listBadges = next))
                                },
                            )
                        } else {
                            InlineChipGroup(
                                label = "封面叠加角标",
                                chips = SHELF_GRID_BADGE_FIELDS,
                                selected = display.gridBadges,
                                onToggle = { key ->
                                    val next = if (key in display.gridBadges) display.gridBadges - key else display.gridBadges + key
                                    onDisplayChange(display.copy(gridBadges = next))
                                },
                            )
                            AnimatedVisibility(
                                visible = !display.pureCover,
                                enter = expandVertically(
                                    animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
                                ) + fadeIn(tween(200)),
                                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    DisplaySheetDivider()
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Text(
                                            text = "下方辅助行（2–3 列生效）",
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            SHELF_GRID_SUB_FIELDS.forEach { (key, label) ->
                                                InfoChip(
                                                    label = label,
                                                    selected = display.gridSubField == key,
                                                    onClick = { onDisplayChange(display.copy(gridSubField = key)) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 排序方式
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "排序方式",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                if (display.sortMode != ShelfSort.Manual) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onDisplayChange(display.copy(sortAscending = !display.sortAscending))
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = TablerOutlineIcons.ChevronDown,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp).rotate(if (display.sortAscending) 180f else 0f),
                        )
                        Text(
                            text = directionLabel(display.sortMode, display.sortAscending),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
            }
            SectionCard {
                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShelfSort.entries.chunked(2).forEach { rowOptions ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowOptions.forEach { option ->
                                val active = display.sortMode == option
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (active) MiuixTheme.colorScheme.tertiaryContainer
                                            else MiuixTheme.colorScheme.surfaceContainer,
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = if (active) {
                                                MiuixTheme.colorScheme.primary.copy(alpha = 0.28f)
                                            } else {
                                                Color.Transparent
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .clickable {
                                            val nextAsc = if (active && option != ShelfSort.Manual) {
                                                !display.sortAscending
                                            } else {
                                                option.defaultAscending
                                            }
                                            onDisplayChange(display.copy(sortMode = option, sortAscending = nextAsc))
                                        }
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = sortOptionMeta[option] ?: TablerOutlineIcons.ArrowsSort,
                                        contentDescription = null,
                                        tint = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = option.label,
                                        style = MiuixTheme.textStyles.footnote1,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (active) {
                                        if (option == ShelfSort.Manual) {
                                            Icon(
                                                imageVector = TablerOutlineIcons.Check,
                                                contentDescription = "已选中",
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        } else {
                                            Icon(
                                                imageVector = TablerOutlineIcons.ChevronDown,
                                                contentDescription = if (display.sortAscending) "升序" else "降序",
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp).rotate(if (display.sortAscending) 180f else 0f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (display.sortMode == ShelfSort.Manual) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = TablerOutlineIcons.InfoCircle,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "长按拖动调整书籍与分组顺序",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

        // 分组与规则
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("分组与规则")
            SectionCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "分组展示",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    SegmentedControl(
                        options = ShelfGroupDisplay.entries.map { it.label },
                        selectedIndex = ShelfGroupDisplay.entries.indexOf(display.groupDisplay).coerceAtLeast(0),
                        onSelect = { idx -> onDisplayChange(display.copy(groupDisplay = ShelfGroupDisplay.entries[idx])) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (display.groupDisplay != ShelfGroupDisplay.Flat) {
                    DisplaySheetDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "聚合方式",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        SegmentedControl(
                            options = ShelfGroupSource.entries.map { it.label },
                            selectedIndex = ShelfGroupSource.entries.indexOf(display.groupSource).coerceAtLeast(0),
                            onSelect = { idx -> onDisplayChange(display.copy(groupSource = ShelfGroupSource.entries[idx])) },
                            modifier = Modifier.width(196.dp),
                        )
                    }
                    DisplaySheetDivider()
                    NavRow(
                        title = "隐藏分组",
                        summary = when {
                            hiddenGroupCount == 0 -> "全部显示"
                            hiddenGroupAuthRequired -> "验证后查看 · $hiddenGroupCount 个已隐藏"
                            else -> "$hiddenGroupCount 个已隐藏"
                        },
                        onClick = { onOpenSubPage("hiddenGroups") },
                    )
                }
                DisplaySheetDivider()
                ToggleRow(
                    title = "置顶优先",
                    checked = display.pinFirst,
                    onCheckedChange = { onDisplayChange(display.copy(pinFirst = it)) },
                )
            }
        }

        // 界面元素
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("界面元素")
            SectionCard {
                ToggleRow(
                    title = "紧凑头部",
                    summary = "收起大标题，留出更多书架空间",
                    checked = display.compactHeader,
                    onCheckedChange = { onDisplayChange(display.copy(compactHeader = it)) },
                )
                DisplaySheetDivider()
                ToggleRow(
                    title = "继续阅读卡片",
                    checked = display.showContinueCard,
                    onCheckedChange = { onDisplayChange(display.copy(showContinueCard = it)) },
                )
                DisplaySheetDivider()
                ToggleRow(
                    title = "书架分类栏",
                    summary = "顶部快速切换内置状态与自定义分类",
                    checked = display.showFilterTabs,
                    onCheckedChange = { onDisplayChange(display.copy(showFilterTabs = it)) },
                )
                if (display.showFilterTabs) {
                    DisplaySheetDivider()
                    NavRow(
                        title = "管理书架分类（内置 $activeFilterCount · 自定义 $visibleCustomCount）",
                        onClick = { onOpenSubPage("filters") },
                        leading = {
                            Icon(
                                imageVector = TablerOutlineIcons.Adjustments,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                    )
                }
            }
        }
    }
}

