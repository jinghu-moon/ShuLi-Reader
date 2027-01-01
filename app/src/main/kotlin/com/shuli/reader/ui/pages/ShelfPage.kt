package com.shuli.reader.ui.pages

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.ChapterRevision
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.SHELF_FILTER_CATALOG
import com.shuli.reader.data.ShelfCategoryMatcher
import com.shuli.reader.data.ShelfGroupDisplay
import com.shuli.reader.data.ShelfGroupSource
import com.shuli.reader.data.ShelfListDensity
import com.shuli.reader.data.ShelfOrderMath
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import com.shuli.reader.ui.reader.RevisionHistorySheet
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 书架主页面编排层：
 * - 数据模型与格式化见 [ShelfModels.kt]；
 * - 拖拽状态机见 [ShelfDragController.kt]；
 * - 悬浮提示胶囊与幽灵回弹层见 [ShelfDragOverlays.kt]；
 * - 头部/继续阅读卡片见 [ShelfHeaderAndHero.kt]；
 * - 网格/列表单元与 2×2 合集封面见 [ShelfCells.kt]；
 * - 底部操作菜单与分组对话框见 [ShelfDialogs.kt]。
 */
@Composable
fun ShelfPage(
    books: List<LocalBook>,
    groups: List<BookGroup> = emptyList(),
    revisions: List<ChapterRevision> = emptyList(),
    noteCounts: Map<String, Int> = emptyMap(),
    viewMode: ShelfViewMode,
    display: ShelfDisplayConfig = ShelfDisplayConfig(),
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onOpenBook: (LocalBook) -> Unit,
    onJumpToChapter: (LocalBook, Int) -> Unit = { b, _ -> onOpenBook(b) },
    onImportClick: () -> Unit,
    onTogglePin: (LocalBook) -> Unit,
    onEditBookMetadata: (LocalBook) -> Unit = {},
    onEditTocRules: (LocalBook) -> Unit = {},
    onOpenGlobalSearch: (String) -> Unit = {},
    hiddenGroupIds: Set<String> = emptySet(),
    showingHiddenGroups: Boolean = false,
    hiddenGroupAuthRequired: Boolean = false,
    onToggleShowHiddenGroups: () -> Unit = {},
    onToggleGroupHidden: (String, Boolean) -> Unit = { _, _ -> },
    onCreateGroupWithBooks: (String, Collection<String>, (BookGroup) -> Unit) -> Unit = { _, _, _ -> },
    onMoveBooksToGroup: (Collection<String>, String?) -> Unit = { _, _ -> },
    onRenameGroup: (String, String) -> Unit = { _, _ -> },
    onToggleGroupPin: (String) -> Unit = {},
    onDissolveGroup: (String) -> Unit = {},
    onApplyManualOrder: (Map<String, Int>, Map<String, Int>) -> Unit = { _, _ -> },
    onSortModeChange: (ShelfSort) -> Unit = {},
    onDisplayChange: (ShelfDisplayConfig) -> Unit = {},
    onExportBook: (LocalBook) -> Unit,
    onSyncSource: (LocalBook) -> Unit,
    onToggleSyncToSource: (LocalBook, Boolean) -> Unit,
    onDeleteBook: (LocalBook) -> Unit,
    onViewModeChange: (ShelfViewMode) -> Unit,
    wifiRunning: Boolean = false,
    wifiSummary: String? = null,
    onOpenWifiTransfer: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenSettings: () -> Unit,
    openDisplayPage: String? = null,
    onDisplayPageConsumed: () -> Unit = {},
) {
    val density = LocalDensity.current
    val haptics = rememberShelfHaptics()
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val drag = remember(haptics, scope) { ShelfDragController(haptics, scope) }

    var query by rememberSaveable { mutableStateOf("") }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("all") }
    var openGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var virtualGroupId by remember { mutableStateOf<String?>(null) }

    var actionBook by remember { mutableStateOf<LocalBook?>(null) }
    var actionGroup by remember { mutableStateOf<BookGroup?>(null) }
    var pendingDelete by remember { mutableStateOf<LocalBook?>(null) }
    var pendingDissolveGroup by remember { mutableStateOf<BookGroup?>(null) }
    var revisionBook by remember { mutableStateOf<LocalBook?>(null) }

    var moveBooksTargetIds by remember { mutableStateOf<List<String>?>(null) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var createGroupBookIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var createGroupName by remember { mutableStateOf("") }
    var renameGroupTarget by remember { mutableStateOf<BookGroup?>(null) }
    var renameGroupText by remember { mutableStateOf("") }
    var addBooksToGroupTarget by remember { mutableStateOf<BookGroup?>(null) }
    var addBooksSelected by remember { mutableStateOf<Set<String>>(emptySet()) }

    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedBookIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showShelfDisplaySheet by remember { mutableStateOf(false) }
    var displayInitialPage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(openDisplayPage) {
        if (openDisplayPage != null) {
            displayInitialPage = openDisplayPage
            showShelfDisplaySheet = true
            onDisplayPageConsumed()
        }
    }

    fun isPendingSync(book: LocalBook): Boolean =
        book.syncToSource && book.linkedSourceUri != null

    val lastEditTimes = remember(revisions) {
        revisions.groupBy { it.bookId }.mapValues { (_, list) -> list.maxOf { it.timestamp } }
    }

    val allBookTags = remember(books) {
        books.flatMap { it.tags }.toSet()
    }

    fun matchesFilterKey(book: LocalBook, key: String): Boolean = when {
        key == "all" -> true
        key == "reading" -> !book.isFinished && book.progress > 0f
        key == "unread" -> !book.isFinished && book.progress <= 0f
        key == "finished" -> book.isFinished
        key == "revised" -> book.editCount > 0
        key == "notes" -> (noteCounts[book.id] ?: 0) > 0
        key == "pinned" -> book.isPinned
        key == "pendingSync" -> isPendingSync(book)
        key.startsWith("custom:") -> {
            val id = key.removePrefix("custom:")
            val cat = display.customCategories.firstOrNull { it.id == id }
            cat != null && ShelfCategoryMatcher.matches(
                category = cat,
                book = book,
                noteCount = noteCounts[book.id] ?: 0,
                pendingSync = isPendingSync(book),
                libraryTags = allBookTags,
            )
        }
        else -> true
    }

    val activeSort = display.sortMode
    val groupMap = remember(groups) { groups.associateBy { it.id } }
    val openGroup = remember(openGroupId, groupMap) { openGroupId?.let { groupMap[it] } }

    if (openGroupId != null && openGroup == null) {
        openGroupId = null
    }

    BackHandler(enabled = multiSelectMode) {
        multiSelectMode = false
        selectedBookIds = emptySet()
    }
    BackHandler(enabled = !multiSelectMode && openGroup != null) {
        openGroupId = null
    }
    BackHandler(enabled = !multiSelectMode && openGroup == null && virtualGroupId != null) {
        virtualGroupId = null
    }

    val entryComparator = remember(activeSort, display.sortAscending, display.pinFirst, display.groupDisplay) {
        shelfEntryComparator(
            sortMode = activeSort,
            ascending = display.sortAscending,
            pinFirst = display.pinFirst,
            groupsFirst = display.groupDisplay == ShelfGroupDisplay.GroupsFirst,
        )
    }

    val bookComparator = remember(activeSort, display.sortAscending, display.pinFirst, lastEditTimes) {
        shelfBookComparator(
            sortMode = activeSort,
            ascending = display.sortAscending,
            pinFirst = display.pinFirst,
            lastEditTimes = lastEditTimes,
        )
    }

    val visibleBooks = remember(books, hiddenGroupIds, showingHiddenGroups) {
        if (showingHiddenGroups || hiddenGroupIds.isEmpty()) books
        else books.filter { it.groupId == null || it.groupId !in hiddenGroupIds }
    }
    val visibleGroups = remember(groups, hiddenGroupIds, showingHiddenGroups) {
        if (showingHiddenGroups || hiddenGroupIds.isEmpty()) groups
        else groups.filter { it.id !in hiddenGroupIds }
    }

    val filterPills = remember(
        visibleBooks,
        noteCounts,
        display.enabledFilters,
        display.hideZeroFilters,
        display.customCategories,
        hiddenGroupIds,
        showingHiddenGroups,
    ) {
        val pills = ArrayList<ShelfFilterPill>()
        pills += ShelfFilterPill("all", "全部", visibleBooks.size)
        SHELF_FILTER_CATALOG.forEach { (key, label) ->
            if (key !in display.enabledFilters) return@forEach
            val count = visibleBooks.count { matchesFilterKey(it, key) }
            if (display.hideZeroFilters && count == 0) return@forEach
            pills += ShelfFilterPill(key, label, count)
        }
        display.customCategories.forEach { cat ->
            if (!cat.visible) return@forEach
            val count = visibleBooks.count { matchesFilterKey(it, "custom:${cat.id}") }
            if (display.hideZeroFilters && count == 0) return@forEach
            pills += ShelfFilterPill("custom:${cat.id}", cat.name, count, isRule = cat.useRule)
        }
        pills
    }
    val filterPillKeys = remember(filterPills) { filterPills.map { it.key } }
    val activeFilterKey = if (filterPills.any { it.key == filter }) filter else "all"
    LaunchedEffect(filterPillKeys, filter) {
        if (filter != activeFilterKey) filter = activeFilterKey
    }

    val flattenBooks = activeFilterKey != "all" ||
        display.groupDisplay == ShelfGroupDisplay.Flat ||
        query.isNotBlank()
    val useVirtualGrouping = !flattenBooks && display.groupSource != ShelfGroupSource.Manual

    val baseRootEntries = remember(
        visibleBooks,
        visibleGroups,
        entryComparator,
        bookComparator,
        useVirtualGrouping,
        display.groupSource,
        display.groupDisplay,
        display.sortMode,
        display.sortAscending,
        display.pinFirst,
        lastEditTimes,
    ) {
        if (useVirtualGrouping && display.groupDisplay != ShelfGroupDisplay.Flat) {
            val buckets = LinkedHashMap<String, MutableList<LocalBook>>()
            visibleBooks.forEach { book ->
                val key = when (display.groupSource) {
                    ShelfGroupSource.Tag -> book.tags.firstOrNull()?.takeIf { it.isNotBlank() } ?: "未分类"
                    ShelfGroupSource.Author -> book.author.takeIf { it.isNotBlank() } ?: "未知作者"
                    ShelfGroupSource.Status -> when {
                        book.isFinished -> "已读完"
                        book.progress > 0f -> "正在阅读"
                        else -> "未开始"
                    }
                    ShelfGroupSource.Manual -> ""
                }
                buckets.getOrPut(key) { ArrayList() }.add(book)
            }
            val entries = buckets.map { (name, members) ->
                ShelfEntry.GroupEntry(
                    group = BookGroup(id = "vg:$name", name = name, createdAt = 0L),
                    members = members.sortedWith(bookComparator),
                    lastEditAt = members.maxOfOrNull { lastEditTimes[it.id] ?: 0L } ?: 0L,
                    isVirtual = true,
                )
            }
            when (display.sortMode) {
                ShelfSort.Manual -> entries.sortedByDescending { it.members.size }
                else -> entries.sortedWith(entryComparator)
            }
        } else {
            val byGroup = visibleBooks.filter { it.groupId != null }.groupBy { it.groupId }
            val groupEntries = visibleGroups.mapNotNull { g ->
                val members = byGroup[g.id]?.sortedWith(bookComparator).orEmpty()
                if (members.isEmpty()) null else ShelfEntry.GroupEntry(
                    group = g,
                    members = members,
                    lastEditAt = members.maxOfOrNull { lastEditTimes[it.id] ?: 0L } ?: 0L,
                )
            }
            val rootBookEntries = visibleBooks.filter { it.groupId == null }.map {
                ShelfEntry.BookEntry(it, lastEditTimes[it.id] ?: 0L)
            }
            (groupEntries + rootBookEntries).sortedWith(entryComparator)
        }
    }

    val rootEntries = remember(baseRootEntries, drag.liveRootKeys) {
        val live = drag.liveRootKeys ?: return@remember baseRootEntries
        val map = baseRootEntries.associateBy { it.key }
        val liveSet = live.toHashSet()
        live.mapNotNull { map[it] } + baseRootEntries.filter { it.key !in liveSet }
    }

    val baseOpenGroupMembers = remember(books, openGroup?.id, bookComparator) {
        val gid = openGroup?.id ?: return@remember emptyList()
        books.filter { it.groupId == gid }.sortedWith(bookComparator)
    }

    val openGroupMembers = remember(baseOpenGroupMembers, drag.liveFolderKeys) {
        val live = drag.liveFolderKeys ?: return@remember baseOpenGroupMembers
        val map = baseOpenGroupMembers.associateBy { "b:${it.id}" }
        val liveSet = live.toHashSet()
        live.mapNotNull { map[it] } + baseOpenGroupMembers.filter { "b:${it.id}" !in liveSet }
    }

    val virtualOpenEntry = remember(rootEntries, virtualGroupId) {
        rootEntries.filterIsInstance<ShelfEntry.GroupEntry>()
            .firstOrNull { it.isVirtual && it.group.id == virtualGroupId }
    }

    val flatVisibleBooks = remember(visibleBooks, query, activeFilterKey, bookComparator, noteCounts, display.customCategories) {
        visibleBooks
            .filter { book -> matchesFilterKey(book, activeFilterKey) }
            .filter { book ->
                query.isBlank() ||
                    book.title.contains(query, ignoreCase = true) ||
                    book.author.contains(query, ignoreCase = true) ||
                    book.tags.any { it.contains(query, ignoreCase = true) }
            }
            .sortedWith(bookComparator)
    }

    val continueBook = remember(visibleBooks) {
        visibleBooks
            .filter { it.progress > 0f && it.progress < 1f }
            .maxByOrNull { it.lastReadAt ?: 0L }
            ?: visibleBooks.maxByOrNull { it.lastReadAt ?: 0L }
    }

    val readingCount = remember(visibleBooks) {
        visibleBooks.count { it.progress > 0f && it.progress < 1f }
    }
    val dragEnabled = viewMode == ShelfViewMode.Grid &&
        !flattenBooks &&
        !useVirtualGrouping &&
        !multiSelectMode &&
        rootEntries.size > 1

    val showAddSlot = viewMode == ShelfViewMode.Grid &&
        query.isBlank() &&
        activeFilterKey == "all" &&
        !useVirtualGrouping &&
        !multiSelectMode &&
        rootEntries.isNotEmpty() &&
        rootEntries.size < 6

    // 停留在目标核心区时触发成组 / 入组
    LaunchedEffect(drag.coreCandidateKey, drag.isAnyDragging, drag.isDraggingFromFolder, drag.isDraggedOutsideFolder) {
        val cand = drag.coreCandidateKey
        if (!drag.isAnyDragging || cand == null || (drag.isDraggingFromFolder && !drag.isDraggedOutsideFolder)) {
            drag.groupTargetKey = null
            return@LaunchedEffect
        }
        val dwellMs = if (cand.startsWith("g:")) 120L else 220L
        delay(dwellMs)
        if (drag.coreCandidateKey == cand && drag.groupTargetKey != cand) {
            drag.groupTargetKey = cand
            haptics.perform(ShelfHapticType.GROUP)
        }
    }

    // 边缘排序防抖（85ms），避免横穿去往封面中央成组时邻居提前逃跑
    LaunchedEffect(drag.reorderCandidateKey, drag.isAnyDragging, drag.isDraggingFromFolder) {
        val cand = drag.reorderCandidateKey
        val srcKey = drag.draggedEntryKey
        if (!drag.isAnyDragging || cand == null || srcKey == null || drag.isDraggingFromFolder) return@LaunchedEffect
        delay(85L)
        if (drag.reorderCandidateKey == cand && drag.groupTargetKey == null && drag.coreCandidateKey == null) {
            val curKeys = drag.liveRootKeys ?: baseRootEntries.map { it.key }
            val nextKeys = ShelfOrderMath.moveInsert(curKeys, srcKey, cand)
            if (nextKeys != curKeys) {
                drag.liveRootKeys = nextKeys
                drag.didReorder = true
                haptics.perform(ShelfHapticType.MOVE)
            }
        }
    }

    // 拖拽贴近书架顶/底边缘时平滑自动滚动
    val edgeThresholdPx = with(density) { 56.dp.toPx() }
    val topInsetPx = with(density) { contentPadding.calculateTopPadding().toPx() }
    val bottomInsetPx = with(density) { contentPadding.calculateBottomPadding().toPx() }
    val latestDragY by rememberUpdatedState(drag.dragPosInRoot.y)
    LaunchedEffect(drag.isAnyDragging, drag.isDraggingFromFolder, drag.isDraggedOutsideFolder, drag.containerHeightPx, topInsetPx, bottomInsetPx) {
        val activeRootScroll = drag.isAnyDragging && (!drag.isDraggingFromFolder || drag.isDraggedOutsideFolder)
        if (!activeRootScroll || drag.containerHeightPx <= 0) return@LaunchedEffect
        val topEdge = drag.containerOriginInRoot.y + topInsetPx + edgeThresholdPx
        val bottomEdge = drag.containerOriginInRoot.y + drag.containerHeightPx - bottomInsetPx - edgeThresholdPx
        while (true) {
            val py = latestDragY
            val dir = when {
                py < topEdge -> -1f
                py > bottomEdge -> 1f
                else -> 0f
            }
            if (dir != 0f) {
                val canMove = if (dir < 0f) gridState.canScrollBackward else gridState.canScrollForward
                if (canMove) {
                    val dist = if (dir < 0f) {
                        (py - (topEdge - edgeThresholdPx)).coerceAtLeast(0f)
                    } else {
                        ((bottomEdge + edgeThresholdPx) - py).coerceAtLeast(0f)
                    }
                    val speed = ShelfOrderMath.edgeScrollSpeedMultiplier(dist, edgeThresholdPx)
                    gridState.scrollBy(dir * speed * 4.5f)
                }
            }
            delay(16L)
        }
    }

    val handleFinishDrag: () -> Unit = {
        drag.finishDrag(
            groupCount = groups.size,
            activeSort = activeSort,
            onApplyManualOrder = onApplyManualOrder,
            onSortModeChange = onSortModeChange,
            onMoveBooksToGroup = onMoveBooksToGroup,
            onCreateAndRenameGroup = { defaultName, memberIds, closeFolder ->
                onCreateGroupWithBooks(defaultName, memberIds) { created ->
                    renameGroupTarget = created
                    renameGroupText = created.name
                }
                if (closeFolder) openGroupId = null
            },
        )
    }

    fun toggleBookSelection(bookId: String) {
        selectedBookIds = if (bookId in selectedBookIds) selectedBookIds - bookId else selectedBookIds + bookId
    }

    @Composable
    fun topSection() {
        Column(modifier = Modifier.fillMaxWidth()) {
            ShelfHeader(
                bookCount = visibleBooks.size,
                readingCount = readingCount,
                compactHeader = display.compactHeader,
                searchActive = searchActive,
                query = query,
                activeSort = activeSort,
                viewMode = viewMode,
                wifiRunning = wifiRunning,
                wifiSummary = wifiSummary,
                onQueryChange = { query = it },
                onToggleSearch = {
                    searchActive = !searchActive
                    if (!searchActive) query = ""
                },
                onOpenGlobalSearch = { onOpenGlobalSearch(query) },
                onImportClick = onImportClick,
                onOpenWifiTransfer = onOpenWifiTransfer,
                onOpenStats = onOpenStats,
                onOpenShelfDisplay = { showShelfDisplaySheet = true },
                onOpenSettings = onOpenSettings,
            )
            if (display.showContinueCard && continueBook != null && !searchActive) {
                Spacer(modifier = Modifier.height(12.dp))
                ContinueReadingHero(
                    book = continueBook,
                    onOpen = { onOpenBook(continueBook) },
                    onOpenRevisions = { revisionBook = continueBook },
                    onLongPress = { actionBook = continueBook },
                    compact = display.compactHeader,
                )
            }
        }
    }

    @Composable
    fun shelfHeaderBlock() {
        val sortLabelWithDir = if (activeSort == ShelfSort.Manual) {
            activeSort.label
        } else {
            "${activeSort.label} ${if (display.sortAscending) "↑" else "↓"}"
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ShelfSectionHeader(
                count = if (flattenBooks) flatVisibleBooks.size else visibleBooks.size,
                sortLabel = sortLabelWithDir,
                viewMode = viewMode,
                onClick = { showShelfDisplaySheet = true },
            )
            if (display.showFilterTabs) {
                FilterTabsRow(
                    pills = filterPills,
                    selectedKey = activeFilterKey,
                    onSelect = { filter = it },
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                drag.containerOriginInRoot = coords.positionInRoot()
                drag.containerHeightPx = coords.size.height
            },
    ) {
        if (viewMode == ShelfViewMode.Grid) {
            val cols = display.gridColumns.coerceIn(2, 5)
            val colGap = when (cols) {
                2 -> 16.dp
                4 -> 10.dp
                5 -> 8.dp
                else -> 14.dp
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(cols),
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = !drag.isAnyDragging,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + 28.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(colGap),
                verticalArrangement = Arrangement.spacedBy(
                    when {
                        display.pureCover -> when (cols) { 2 -> 12.dp; 3 -> 10.dp; 4 -> 8.dp; else -> 6.dp }
                        cols >= 4 -> 16.dp
                        else -> 20.dp
                    },
                ),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "top") { topSection() }
                item(span = { GridItemSpan(maxLineSpan) }, key = "shelf_header") { shelfHeaderBlock() }

                if (!flattenBooks) {
                    if (rootEntries.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                            EmptyShelfCard(hasBooks = books.isNotEmpty(), onImportClick = onImportClick)
                        }
                    } else {
                        gridItemsIndexed(items = rootEntries, key = { _, e -> e.key }) { _, entry ->
                            val itemAnimMod = Modifier
                                .animateItem(
                                    fadeInSpec = null,
                                    placementSpec = spring(
                                        dampingRatio = 0.85f,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                    fadeOutSpec = null,
                                )
                            when (entry) {
                                is ShelfEntry.BookEntry -> {
                                    val b = entry.book
                                    DraggableBookGridCell(
                                        book = b,
                                        cellKey = entry.key,
                                        itemBounds = drag.itemBounds,
                                        dragEnabled = dragEnabled,
                                        isDragged = drag.draggedEntryKey == entry.key,
                                        isHoverTarget = drag.groupTargetKey == entry.key,
                                        hoverBadge = "成组",
                                        multiSelectMode = multiSelectMode,
                                        isSelected = b.id in selectedBookIds,
                                        groupNameHint = null,
                                        onOpen = {
                                            if (multiSelectMode) toggleBookSelection(b.id) else onOpenBook(b)
                                        },
                                        onLongPress = {
                                            if (multiSelectMode) toggleBookSelection(b.id) else actionBook = b
                                        },
                                        onDragStart = { rootPos, grabOffset, widthPx ->
                                            drag.startBookDrag(
                                                b, null, rootPos, grabOffset, widthPx,
                                                baseRootEntries.map { it.key },
                                                baseOpenGroupMembers.map { "b:${it.id}" },
                                            )
                                        },
                                        onDragMove = { rootPos ->
                                            drag.moveDrag(rootPos, baseOpenGroupMembers.map { "b:${it.id}" })
                                        },
                                        onDragEnd = handleFinishDrag,
                                        onDragCancel = { drag.cancelDrag() },
                                        modifier = itemAnimMod,
                                        showProgress = "progressBar" in display.gridBadges,
                                        showRevisionBadge = "revised" in display.gridBadges,
                                        showPinBadge = "pin" in display.gridBadges,
                                        showPendingSync = "pendingSync" in display.gridBadges,
                                        gridSubField = display.gridSubField,
                                        pureCover = display.pureCover,
                                        pendingSync = isPendingSync(b),
                                        gridColsHint = cols,
                                    )
                                }

                                is ShelfEntry.GroupEntry -> GroupGridCell(
                                    group = entry.group,
                                    members = entry.members,
                                    cellKey = entry.key,
                                    itemBounds = drag.itemBounds,
                                    dragEnabled = dragEnabled,
                                    isDragged = drag.draggedEntryKey == entry.key,
                                    isHoverTarget = drag.groupTargetKey == entry.key,
                                    onOpen = {
                                        if (!multiSelectMode) {
                                            if (entry.isVirtual) virtualGroupId = entry.group.id
                                            else openGroupId = entry.group.id
                                        }
                                    },
                                    onLongPress = {
                                        if (!multiSelectMode && !entry.isVirtual) actionGroup = entry.group
                                    },
                                    onDragStart = { rootPos, grabOffset, widthPx ->
                                        drag.startGroupDrag(
                                            entry, rootPos, grabOffset, widthPx,
                                            baseRootEntries.map { it.key },
                                        )
                                    },
                                    onDragMove = { rootPos ->
                                        drag.moveDrag(rootPos, baseOpenGroupMembers.map { "b:${it.id}" })
                                    },
                                    onDragEnd = handleFinishDrag,
                                    onDragCancel = { drag.cancelDrag() },
                                    modifier = itemAnimMod,
                                    isVirtual = entry.isVirtual,
                                    pureCover = display.pureCover,
                                )
                            }
                        }
                        if (showAddSlot) {
                            item(key = "add_slot") {
                                AddBookPlaceholderCell(label = "导入", onClick = onImportClick)
                            }
                        }
                    }
                } else {
                    if (flatVisibleBooks.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                            EmptyShelfCard(hasBooks = books.isNotEmpty(), onImportClick = onImportClick)
                        }
                    } else {
                        gridItemsIndexed(items = flatVisibleBooks, key = { _, b -> b.id }) { _, book ->
                            val hint = book.groupId?.let { groupMap[it]?.name }
                            DraggableBookGridCell(
                                book = book,
                                cellKey = "b:${book.id}",
                                itemBounds = drag.itemBounds,
                                dragEnabled = false,
                                isDragged = false,
                                isHoverTarget = false,
                                hoverBadge = null,
                                multiSelectMode = multiSelectMode,
                                isSelected = book.id in selectedBookIds,
                                groupNameHint = hint,
                                onOpen = {
                                    if (multiSelectMode) toggleBookSelection(book.id) else onOpenBook(book)
                                },
                                onLongPress = {
                                    if (multiSelectMode) toggleBookSelection(book.id) else actionBook = book
                                },
                                onDragStart = { _, _, _ -> },
                                onDragMove = {},
                                onDragEnd = {},
                                onDragCancel = {},
                                modifier = Modifier,
                                showProgress = "progressBar" in display.gridBadges,
                                showRevisionBadge = "revised" in display.gridBadges,
                                showPinBadge = "pin" in display.gridBadges,
                                showPendingSync = "pendingSync" in display.gridBadges,
                                gridSubField = display.gridSubField,
                                pureCover = display.pureCover,
                                pendingSync = isPendingSync(book),
                                gridColsHint = cols,
                            )
                        }
                    }
                }
            }
        } else {
            val cardBg = MiuixTheme.colorScheme.surfaceContainer
            val dividerColor = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f)
            val isCompactList = display.listDensity == ShelfListDensity.Compact
            val dividerStart = when {
                !display.showCover -> 16.dp
                isCompactList -> 56.dp
                else -> 74.dp
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + 28.dp,
                ),
            ) {
                item(key = "top") {
                    topSection()
                    Spacer(modifier = Modifier.height(14.dp))
                }
                item(key = "shelf_header") {
                    shelfHeaderBlock()
                    Spacer(modifier = Modifier.height(10.dp))
                }
                val isEmpty = if (!flattenBooks) rootEntries.isEmpty() else flatVisibleBooks.isEmpty()
                if (isEmpty) {
                    item(key = "empty") {
                        EmptyShelfCard(hasBooks = books.isNotEmpty(), onImportClick = onImportClick)
                    }
                } else if (!flattenBooks) {
                    val lastIdx = rootEntries.lastIndex
                    itemsIndexed(items = rootEntries, key = { _, e -> e.key }) { idx, entry ->
                        val itemShape = when {
                            lastIdx == 0 -> RoundedCornerShape(20.dp)
                            idx == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            idx == lastIdx -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                            else -> RoundedCornerShape(0.dp)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(itemShape)
                                .background(cardBg),
                        ) {
                            if (idx > 0) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = dividerColor,
                                    modifier = Modifier.padding(start = dividerStart, end = 15.dp),
                                )
                            }
                            when (entry) {
                                is ShelfEntry.BookEntry -> BookListRow(
                                    book = entry.book,
                                    groupNameHint = null,
                                    multiSelectMode = multiSelectMode,
                                    isSelected = entry.book.id in selectedBookIds,
                                    compact = isCompactList,
                                    metaFields = display.listMeta,
                                    badges = display.listBadges,
                                    showCover = display.showCover,
                                    pendingSync = isPendingSync(entry.book),
                                    onOpen = {
                                        if (multiSelectMode) toggleBookSelection(entry.book.id) else onOpenBook(entry.book)
                                    },
                                    onLongPress = {
                                        if (multiSelectMode) toggleBookSelection(entry.book.id) else actionBook = entry.book
                                    },
                                )

                                is ShelfEntry.GroupEntry -> GroupListRow(
                                    group = entry.group,
                                    members = entry.members,
                                    compact = isCompactList,
                                    showCover = display.showCover,
                                    isVirtual = entry.isVirtual,
                                    onOpen = {
                                        if (entry.isVirtual) virtualGroupId = entry.group.id
                                        else openGroupId = entry.group.id
                                    },
                                    onLongPress = { if (!entry.isVirtual) actionGroup = entry.group },
                                )
                            }
                        }
                    }
                } else {
                    val lastIdx = flatVisibleBooks.lastIndex
                    itemsIndexed(items = flatVisibleBooks, key = { _, b -> "b:${b.id}" }) { idx, book ->
                        val itemShape = when {
                            lastIdx == 0 -> RoundedCornerShape(20.dp)
                            idx == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            idx == lastIdx -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                            else -> RoundedCornerShape(0.dp)
                        }
                        val hint = book.groupId?.let { groupMap[it]?.name }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(itemShape)
                                .background(cardBg),
                        ) {
                            if (idx > 0) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = dividerColor,
                                    modifier = Modifier.padding(start = dividerStart, end = 15.dp),
                                )
                            }
                            BookListRow(
                                book = book,
                                groupNameHint = hint,
                                multiSelectMode = multiSelectMode,
                                isSelected = book.id in selectedBookIds,
                                compact = isCompactList,
                                metaFields = display.listMeta,
                                badges = display.listBadges,
                                showCover = display.showCover,
                                pendingSync = isPendingSync(book),
                                onOpen = {
                                    if (multiSelectMode) toggleBookSelection(book.id) else onOpenBook(book)
                                },
                                onLongPress = {
                                    if (multiSelectMode) toggleBookSelection(book.id) else actionBook = book
                                },
                            )
                        }
                    }
                }
            }
        }

        ShelfFolderOverlay(
            group = openGroup ?: virtualOpenEntry?.group,
            members = if (openGroup != null) openGroupMembers else virtualOpenEntry?.members.orEmpty(),
            isVirtual = openGroup == null && virtualOpenEntry != null,
            folderItemBounds = drag.folderItemBounds,
            isDraggingFromFolder = drag.isDraggingFromFolder,
            isDraggedOutsideFolder = drag.isDraggedOutsideFolder,
            draggedBookId = drag.draggedBook?.id,
            onFolderBoundsChanged = { drag.folderBoundsInRoot = it },
            onDismiss = {
                openGroupId = null
                virtualGroupId = null
            },
                onRenameGroup = { g ->
                    if (groupMap.containsKey(g.id)) {
                    renameGroupTarget = g
                    renameGroupText = g.name
                    }
                },
                onAddBooks = { g ->
                    if (groupMap.containsKey(g.id)) {
                        addBooksToGroupTarget = g
                        addBooksSelected = emptySet()
                    }
                },
                onMoreActions = { g ->
                    if (groupMap.containsKey(g.id)) actionGroup = g
                },
            onOpenBook = { b -> onOpenBook(b) },
            onLongPressBook = { b -> actionBook = b },
                onDragStart = { b, rootPos, grabOffset, widthPx ->
                    if (openGroup != null) {
                        drag.startBookDrag(
                            b, openGroup.id, rootPos, grabOffset, widthPx,
                            baseRootEntries.map { it.key },
                            baseOpenGroupMembers.map { "b:${it.id}" },
                        )
                    }
                },
            onDragMove = { rootPos ->
                drag.moveDrag(rootPos, baseOpenGroupMembers.map { "b:${it.id}" })
            },
            onDragEnd = handleFinishDrag,
            onDragCancel = { drag.cancelDrag() },
        )

        DragHintPill(
            text = drag.hintText(books, groupMap, activeSort),
            emphasized = drag.groupTargetKey != null || drag.isDraggedOutsideFolder,
        )

        DragGhostOverlay(drag = drag)

        if (multiSelectMode) {
            MultiSelectBottomBar(
                selectedCount = selectedBookIds.size,
                onMoveToGroup = {
                    if (selectedBookIds.isNotEmpty()) moveBooksTargetIds = selectedBookIds.toList()
                },
                onCancel = {
                    multiSelectMode = false
                    selectedBookIds = emptySet()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = contentPadding.calculateBottomPadding() + 18.dp),
            )
        }

        BookActionSheet(
            target = actionBook,
            onTogglePin = {
                actionBook = null
                onTogglePin(it)
            },
            onEditMetadata = {
                actionBook = null
                onEditBookMetadata(it)
            },
            onEditTocRules = {
                actionBook = null
                onEditTocRules(it)
            },
            onMoveToGroup = {
                actionBook = null
                moveBooksTargetIds = listOf(it.id)
            },
            onRemoveFromGroup = {
                actionBook = null
                onMoveBooksToGroup(listOf(it.id), null)
            },
            onStartMultiSelect = {
                actionBook = null
                multiSelectMode = true
                selectedBookIds = setOf(it.id)
            },
            onExport = {
                actionBook = null
                onExportBook(it)
            },
            onToggleSync = { target, next ->
                actionBook = target.copy(syncToSource = next)
                onToggleSyncToSource(target, next)
            },
            onSyncNow = {
                actionBook = null
                onSyncSource(it)
            },
            onRequestDelete = {
                actionBook = null
                pendingDelete = it
            },
            onDismissRequest = { actionBook = null },
        )

        GroupActionSheet(
            target = actionGroup,
            isHidden = actionGroup?.id in hiddenGroupIds,
            onRename = {
                actionGroup = null
                renameGroupTarget = it
                renameGroupText = it.name
            },
            onTogglePin = {
                actionGroup = null
                onToggleGroupPin(it.id)
            },
            onToggleHidden = { g ->
                actionGroup = null
                val nextHidden = g.id !in hiddenGroupIds
                if (nextHidden && openGroupId == g.id && !showingHiddenGroups) openGroupId = null
                onToggleGroupHidden(g.id, nextHidden)
            },
            onAddBooks = {
                actionGroup = null
                addBooksToGroupTarget = it
                addBooksSelected = emptySet()
            },
            onRequestDissolve = {
                actionGroup = null
                pendingDissolveGroup = it
            },
            onDismissRequest = { actionGroup = null },
        )

        MoveBooksToGroupDialog(
            targetBookIds = moveBooksTargetIds,
            books = books,
            groups = groups,
            onPickGroup = { ids, gId ->
                onMoveBooksToGroup(ids, gId)
                moveBooksTargetIds = null
                multiSelectMode = false
                selectedBookIds = emptySet()
            },
            onCreateNewGroup = { ids ->
                createGroupBookIds = ids
                createGroupName = "合集 ${groups.size + 1}"
                moveBooksTargetIds = null
                showCreateGroupDialog = true
            },
            onDismissRequest = { moveBooksTargetIds = null },
        )

        GroupNameDialog(
            show = showCreateGroupDialog,
            title = "新建分组",
            confirmText = "创建",
            value = createGroupName,
            onValueChange = { createGroupName = it },
            onConfirm = {
                val ids = createGroupBookIds
                val name = createGroupName
                showCreateGroupDialog = false
                multiSelectMode = false
                selectedBookIds = emptySet()
                onCreateGroupWithBooks(name, ids) {}
            },
            onDismissRequest = { showCreateGroupDialog = false },
        )

        GroupNameDialog(
            show = renameGroupTarget != null,
            title = "命名分组",
            confirmText = "确定",
            value = renameGroupText,
            onValueChange = { renameGroupText = it },
            onConfirm = {
                val target = renameGroupTarget
                val name = renameGroupText.trim()
                renameGroupTarget = null
                if (target != null && name.isNotEmpty()) {
                    onRenameGroup(target.id, name)
                }
            },
            onDismissRequest = { renameGroupTarget = null },
        )

        AddBooksToGroupDialog(
            target = addBooksToGroupTarget,
            books = books,
            groupMap = groupMap,
            selectedIds = addBooksSelected,
            onToggleBook = { id ->
                addBooksSelected = if (id in addBooksSelected) addBooksSelected - id else addBooksSelected + id
            },
            onConfirm = { target ->
                if (addBooksSelected.isNotEmpty()) {
                    onMoveBooksToGroup(addBooksSelected, target.id)
                }
                addBooksToGroupTarget = null
                addBooksSelected = emptySet()
            },
            onDismissRequest = { addBooksToGroupTarget = null },
        )

        ConfirmActionDialog(
            show = pendingDissolveGroup != null,
            title = "解散分组",
            summary = "「${pendingDissolveGroup?.name.orEmpty()}」中的所有书籍将退回书架顶层，不会删除任何书籍文件或阅读进度。",
            confirmText = "解散",
            onConfirm = {
                val g = pendingDissolveGroup
                pendingDissolveGroup = null
                if (g != null) {
                    if (openGroupId == g.id) openGroupId = null
                    onDissolveGroup(g.id)
                }
            },
            onDismissRequest = { pendingDissolveGroup = null },
        )

        ConfirmActionDialog(
            show = pendingDelete != null,
            title = "删除书籍",
            summary = "《${pendingDelete?.title.orEmpty()}》的正文文件和阅读进度将从本地移除，原 TXT 文件不受影响。",
            confirmText = "删除",
            onConfirm = {
                pendingDelete?.let(onDeleteBook)
                pendingDelete = null
            },
            onDismissRequest = { pendingDelete = null },
        )

        ShelfDisplaySheet(
            show = showShelfDisplaySheet,
            viewMode = viewMode,
            display = display,
            books = books,
            groups = groups,
            noteCounts = noteCounts,
            hiddenGroupIds = hiddenGroupIds,
            hiddenGroupAuthRequired = hiddenGroupAuthRequired,
            initialSubPage = displayInitialPage,
            onViewModeChange = onViewModeChange,
            onDisplayChange = onDisplayChange,
            onToggleGroupHidden = onToggleGroupHidden,
            onRequestUnlockHiddenGroups = {
                showShelfDisplaySheet = false
                displayInitialPage = null
                onToggleShowHiddenGroups()
            },
            onDismissRequest = {
                showShelfDisplaySheet = false
                displayInitialPage = null
            },
        )

        val revTarget = revisionBook
        val targetRevs = remember(revTarget?.id, revisions) {
            if (revTarget == null) emptyList() else revisions.filter { it.bookId == revTarget.id }
        }
        RevisionHistorySheet(
            show = revTarget != null,
            title = if (revTarget != null) "修订记录 · ${revTarget.title}" else "修订记录",
            revisions = targetRevs,
            hasOriginalSnapshot = false,
            onRequestRevert = null,
            onDismissRequest = { revisionBook = null },
            onJumpToChapter = { chIdx ->
                val target = revTarget
                revisionBook = null
                if (target != null) onJumpToChapter(target, chIdx)
            },
        )
    }
}
