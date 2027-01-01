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


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfDisplaySheet(
    show: Boolean,
    viewMode: ShelfViewMode,
    display: ShelfDisplayConfig,
    books: List<LocalBook>,
    groups: List<BookGroup>,
    noteCounts: Map<String, Int> = emptyMap(),
    hiddenGroupIds: Set<String> = emptySet(),
    hiddenGroupAuthRequired: Boolean = false,
    initialSubPage: String? = null,
    onViewModeChange: (ShelfViewMode) -> Unit,
    onDisplayChange: (ShelfDisplayConfig) -> Unit,
    onToggleGroupHidden: (String, Boolean) -> Unit = { _, _ -> },
    onRequestUnlockHiddenGroups: () -> Unit = {},
    onDismissRequest: () -> Unit,
) {
    var subPage by remember { mutableStateOf<String?>(null) }
    var editingCat by remember { mutableStateOf<ShelfCustomCategory?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var peeking by remember { mutableStateOf(false) }

    val allTags = remember(books) { books.flatMap { it.tags }.toSet() }
    val pendingSync: (LocalBook) -> Boolean = { it.syncToSource && it.linkedSourceUri != null }

    fun closeSubPage() {
        if (subPage == "categoryEditor") {
            editingCat = null
            editingIsNew = false
            subPage = "filters"
        } else {
            subPage = null
        }
    }

    BackHandler(enabled = show && peeking) {
        peeking = false
    }
    BackHandler(enabled = show && !peeking && subPage != null) {
        closeSubPage()
    }

    LaunchedEffect(show, initialSubPage) {
        if (!show) {
            subPage = null
            editingCat = null
            editingIsNew = false
            peeking = false
        } else if (initialSubPage != null && initialSubPage != "info") {
            subPage = initialSubPage
            editingCat = null
            editingIsNew = false
        }
    }

    // 预览模式：临时让抽屉退场，只保留一个「返回书架显示」悬浮胶囊，背后书架可自由查看。
    if (show && peeking) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .clip(RoundedCornerShape(50))
                    .background(MiuixTheme.colorScheme.primary)
                    .clickable { peeking = false }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = TablerOutlineIcons.Eye,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "返回书架显示",
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    OverlayBottomSheet(
        show = show && !peeking,
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = 380.dp, max = 660.dp),
        ) {
            // Header：返回（子页）、标题、预览、重置（主页面）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (subPage != null) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .clickable { closeSubPage() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = TablerOutlineIcons.ChevronLeft,
                            contentDescription = "返回上一层",
                            tint = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                val title = when (subPage) {
                    "filters" -> "管理书架分类"
                    "categoryEditor" -> if (editingIsNew) "新建自定义分类" else "编辑自定义分类"
                    "hiddenGroups" -> "隐藏分组管理"
                    else -> "书架显示"
                }
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                HeaderGhostAction(
                    icon = TablerOutlineIcons.Eye,
                    label = "预览",
                    active = peeking,
                    onClick = { peeking = true },
                )
                if (subPage == null) {
                    Spacer(Modifier.width(2.dp))
                    HeaderGhostAction(
                        icon = TablerOutlineIcons.Refresh,
                        label = "重置",
                        onClick = {
                            onViewModeChange(ShelfViewMode.List)
                            onDisplayChange(ShelfViewPresets.defaultConfig(keepCustomCategories = display.customCategories))
                        },
                    )
                }
            }

            Crossfade(
                targetState = subPage,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                label = "shelfDisplayPage",
            ) { page ->
                when (page) {
                    null -> ShelfDisplayMainPage(
                        viewMode = viewMode,
                        display = display,
                        activeFilterCount = SHELF_FILTER_CATALOG.count { it.first in display.enabledFilters },
                        visibleCustomCount = display.customCategories.count { it.visible },
                        hiddenGroupCount = groups.count { it.id in hiddenGroupIds },
                        hiddenGroupAuthRequired = hiddenGroupAuthRequired,
                        onViewModeChange = onViewModeChange,
                        onDisplayChange = onDisplayChange,
                        onOpenSubPage = { target ->
                            if (target == "hiddenGroups" && hiddenGroupAuthRequired) {
                                onRequestUnlockHiddenGroups()
                            } else {
                                subPage = target
                            }
                        },
                    )
                    "filters" -> ShelfFiltersPage(
                        display = display,
                        books = books,
                        allTags = allTags,
                        noteCounts = noteCounts,
                        pendingSync = pendingSync,
                        onDisplayChange = onDisplayChange,
                        onCreateCategory = {
                            editingCat = ShelfCustomCategory(
                                id = "cat-${System.currentTimeMillis()}",
                                name = "",
                            )
                            editingIsNew = true
                            subPage = "categoryEditor"
                        },
                        onEditCategory = { cat ->
                            editingCat = cat.copy()
                            editingIsNew = false
                            subPage = "categoryEditor"
                        },
                    )
                    "categoryEditor" -> {
                        val draft = editingCat
                        if (draft != null) {
                            ShelfCategoryEditorPage(
                                draft = draft,
                                isNew = editingIsNew,
                                books = books,
                                allTags = allTags,
                                noteCounts = noteCounts,
                                pendingSync = pendingSync,
                                onDraftChange = { editingCat = it },
                                onSave = {
                                    val trimmed = draft.name.trim()
                                    if (trimmed.isNotEmpty()) {
                                        val saved = draft.copy(name = trimmed)
                                        val next = if (editingIsNew) {
                                            display.customCategories + saved
                                        } else {
                                            display.customCategories.map { if (it.id == saved.id) saved else it }
                                        }
                                        onDisplayChange(display.copy(customCategories = next))
                                        editingCat = null
                                        editingIsNew = false
                                        subPage = "filters"
                                    }
                                },
                                onDelete = {
                                    onDisplayChange(
                                        display.copy(customCategories = display.customCategories.filterNot { it.id == draft.id }),
                                    )
                                    editingCat = null
                                    editingIsNew = false
                                    subPage = "filters"
                                },
                            )
                        }
                    }
                    "hiddenGroups" -> ShelfHiddenGroupsPage(
                        groups = groups,
                        hiddenGroupIds = hiddenGroupIds,
                        books = books,
                        authRequired = hiddenGroupAuthRequired,
                        onRequestUnlock = onRequestUnlockHiddenGroups,
                        onToggleGroupHidden = onToggleGroupHidden,
                    )
                }
            }
        }
    }
}

