package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Trash
import com.shuli.reader.data.BookBookmark
import com.shuli.reader.data.ChapterRevision
import com.shuli.reader.ui.components.SegmentedControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import reader.layout.BookSearchEngine
import reader.layout.ChapterFile
import reader.layout.ChapterTitleHelper
import reader.layout.SearchHit
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt


/** 将章节字符数格式化为紧凑中文标签（< 10000 显示精确字数，≥ 10000 显示「X.X万字」）。 */
internal fun formatChapterChars(chars: Int): String {
    val safe = chars.coerceAtLeast(0)
    return if (safe < 10_000) {
        "${safe}字"
    } else {
        val raw = String.format(Locale.ROOT, "%.1f", safe / 10_000.0)
        val trimmed = if (raw.endsWith(".0")) raw.dropLast(2) else raw
        "${trimmed}万字"
    }
}

@Composable
internal fun ChapterList(
    chapterFile: ChapterFile,
    chapterCount: Int,
    currentChapter: Int,
    bookRevisions: List<ChapterRevision>,
    bookmarks: List<BookBookmark>,
    palette: ReaderPalette,
    initialTab: Int = 0,
    initialSearchQuery: String = "",
    onSelect: (Int) -> Unit,
    onSelectOffset: (chapterIndex: Int, charOffset: Int) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onOpenTocRules: () -> Unit = {},
    onRenameChapters: (Map<Int, String>) -> Unit = {},
) {
    var drawerTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) } // 0=章节, 1=书签, 2=搜索
    var filterMode by remember { mutableIntStateOf(0) } // 0=全部, 1=已修订, 2=缺名称
    var showBookHistory by remember { mutableStateOf(false) }
    var showCompleteSheet by remember { mutableStateOf(false) }
    var editingChapterIdx by remember { mutableStateOf<Int?>(null) }
    val searchState = rememberTextFieldState(initialSearchQuery)
    LaunchedEffect(initialSearchQuery) {
        if (initialSearchQuery.isNotEmpty() && searchState.text.toString() != initialSearchQuery) {
            searchState.setTextAndPlaceCursorAtEnd(initialSearchQuery)
        }
    }
    var searchHits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchScope by remember { mutableIntStateOf(0) } // 0=全书, 1=当前章
    var searchScanned by remember { mutableIntStateOf(0) }
    var searchTotal by remember { mutableIntStateOf(0) }
    val progressScope = rememberCoroutineScope()

    val revCountByChapter = remember(bookRevisions) {
        bookRevisions.groupingBy { it.chapterIndex }.eachCount()
    }
    // 一次锁内快照全部标题再做缺名检测，避免 6000+ 章逐个 title() 加锁。
    val missingTitleIndices by produceState(initialValue = emptyList<Int>(), chapterFile, chapterCount) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val snapshot = chapterFile.titlesSnapshot(chapterCount)
                buildList {
                    snapshot.forEachIndexed { idx, title ->
                        if (ChapterTitleHelper.isMissingSubtitle(title)) add(idx)
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
    val displayIndices = remember(chapterCount, filterMode, revCountByChapter, missingTitleIndices) {
        when (filterMode) {
            1 -> revCountByChapter.keys.filter { it in 0 until chapterCount }.sorted()
            2 -> missingTitleIndices
            else -> null
        }
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentChapter - 2).coerceAtLeast(0)
            .coerceAtMost((chapterCount - 1).coerceAtLeast(0)),
    )

    LaunchedEffect(drawerTab, chapterFile, searchScope, currentChapter) {
        if (drawerTab != 2) return@LaunchedEffect
        snapshotFlow { searchState.text.toString() }.collectLatest { q ->
            val trimmed = q.trim()
            searchScanned = 0
            searchTotal = 0
            if (trimmed.isEmpty()) {
                searchHits = emptyList()
                searching = false
                return@collectLatest
            }
            searching = true
            delay(280)
            val searchJob = coroutineContext.job
            val scopeRange = if (searchScope == 1) currentChapter..currentChapter else null
            val hits = withContext(Dispatchers.IO) {
                BookSearchEngine.search(
                    chapterFile,
                    trimmed,
                    maxHits = 150,
                    chapterRange = scopeRange,
                    onProgress = { scanned, total ->
                        progressScope.launch {
                            if (searchJob.isActive) {
                                searchScanned = scanned
                                searchTotal = total
                            }
                        }
                    },
                    isCancelled = { !searchJob.isActive },
                )
            }
            if (searchJob.isActive) {
                searchHits = hits
                searching = false
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SegmentedControl(
            options = listOf(
                "章节",
                if (bookmarks.isEmpty()) "书签" else "书签 ${bookmarks.size}",
                "搜索",
            ),
            selectedIndex = drawerTab,
            onSelect = { drawerTab = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )

        when (drawerTab) {
            1 -> {
                if (bookmarks.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "暂无书签，点阅读页顶栏书签图标添加",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.secondary,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectOffset(bm.chapterIndex, bm.charOffset) }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = bm.chapterTitle.ifBlank { "第 ${bm.chapterIndex + 1} 章" },
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.content,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (bm.snippet.isNotEmpty()) {
                                        Text(
                                            text = bm.snippet,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = palette.secondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = TablerOutlineIcons.Trash,
                                    contentDescription = "删除书签",
                                    tint = palette.secondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onDeleteBookmark(bm.id) }
                                        .padding(6.dp),
                                )
                            }
                        }
                    }
                }
            }

            2 -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        state = searchState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MiuixTheme.textStyles.body2.copy(color = palette.content),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                        decorator = { inner ->
                            if (searchState.text.isEmpty()) {
                                Text(
                                    text = if (searchScope == 1) "输入关键词搜索当前章…" else "输入关键词搜索全书…",
                                    style = MiuixTheme.textStyles.body2,
                                    color = palette.secondary,
                                )
                            }
                            inner()
                        },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SegmentedControl(
                        options = listOf("全书", "当前章"),
                        selectedIndex = searchScope,
                        onSelect = { searchScope = it },
                        modifier = Modifier.width(176.dp),
                    )
                    Text(
                        text = if (searchScope == 1) "第 ${currentChapter + 1} 章" else "共 $chapterCount 章",
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.secondary,
                    )
                }
                when {
                    searching -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 72.dp),
                        verticalArrangement = Arrangement.Top,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (searchScope == 1) "正在检索当前章…" else "正在检索全书…",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.secondary,
                        )
                        if (searchScope == 0) {
                            Spacer(Modifier.height(14.dp))
                            val fraction = if (searchTotal > 0) {
                                (searchScanned.toFloat() / searchTotal.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            Box(
                                modifier = Modifier
                                    .width(220.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(palette.line),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fraction)
                                        .height(3.dp)
                                        .background(MiuixTheme.colorScheme.primary),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (searchTotal > 0) "已扫描 $searchScanned / $searchTotal 章" else "正在准备…",
                                style = MiuixTheme.textStyles.footnote2,
                                color = palette.secondary,
                            )
                        }
                    }
                    searchState.text.toString().trim().isNotEmpty() && searchHits.isEmpty() ->
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("未找到匹配内容", style = MiuixTheme.textStyles.footnote1, color = palette.secondary)
                        }
                    else -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(searchHits, key = { "${it.chapterIndex}_${it.charOffset}" }) { hit ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectOffset(hit.chapterIndex, hit.charOffset) }
                                    .padding(horizontal = 20.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = hit.chapterTitle,
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = hit.snippet,
                                    style = MiuixTheme.textStyles.body2,
                                    color = palette.content,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                val listCount = displayIndices?.size ?: chapterCount
                LaunchedEffect(drawerTab, filterMode, displayIndices, currentChapter, listCount) {
                    if (drawerTab != 0 || listCount <= 0) return@LaunchedEffect
                    val targetPos = when {
                        displayIndices == null -> currentChapter.coerceIn(0, listCount - 1)
                        else -> displayIndices.indexOf(currentChapter).takeIf { it >= 0 } ?: 0
                    }
                    listState.scrollToItem((targetPos - 2).coerceAtLeast(0).coerceAtMost(listCount - 1))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val segOptions = remember(revCountByChapter.size, missingTitleIndices.size) {
                        buildList {
                            add("全部")
                            add(if (revCountByChapter.isEmpty()) "已修订" else "已改 ${revCountByChapter.size}")
                            if (missingTitleIndices.isNotEmpty()) add("缺名 ${missingTitleIndices.size}")
                        }
                    }
                    SegmentedControl(
                        options = segOptions,
                        selectedIndex = filterMode.coerceIn(0, segOptions.lastIndex),
                        onSelect = { filterMode = it },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "规则",
                        style = MiuixTheme.textStyles.footnote1,
                        color = palette.content,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.control)
                            .clickable(onClick = onOpenTocRules)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    if (bookRevisions.isNotEmpty()) {
                        Text(
                            text = "Diff",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f))
                                .clickable { showBookHistory = true }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }

                // 空目录引导卡（章节 <= 1）
                if (chapterCount <= 1 && filterMode == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.control)
                            .border(0.75.dp, palette.line, RoundedCornerShape(16.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "暂未识别出多章目录",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.content,
                        )
                        Text(
                            text = "这本书目前只有 $chapterCount 节，你可以选择识别规则重新自动分章，或按字数兜底切分。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.secondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EditorPillAction(
                                label = "自动识别 / 选规则",
                                enabled = true,
                                fg = Color.White,
                                bg = MiuixTheme.colorScheme.primary,
                                verticalPad = 9,
                                onClick = onOpenTocRules,
                            )
                            EditorPillAction(
                                label = "修改本节标题",
                                enabled = true,
                                fg = palette.content,
                                bg = palette.background,
                                verticalPad = 9,
                                onClick = { editingChapterIdx = 0 },
                            )
                        }
                    }
                }

                // 缺名称提示条
                if (missingTitleIndices.isNotEmpty() && filterMode != 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = if (palette.isDark) 0.16f else 0.08f))
                            .border(0.75.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                            .clickable { showCompleteSheet = true }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${missingTitleIndices.size} 章缺少标题名称",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.content,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "补全名称",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }

                if (displayIndices != null && displayIndices.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (filterMode == 1) "本书暂无修订章节" else "没有缺少名称的章节",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.secondary,
                        )
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                end = if (listCount > 30) 18.dp else 0.dp,
                                bottom = 24.dp,
                            ),
                        ) {
                        items(count = listCount, key = { pos -> displayIndices?.get(pos) ?: pos }) { pos ->
                            val index = displayIndices?.get(pos) ?: pos
                            val selected = index == currentChapter
                            val revHits = revCountByChapter[index] ?: 0
                            val title = remember(chapterFile, index) {
                                runCatching { chapterFile.title(index) }.getOrDefault("第 ${index + 1} 章")
                            }
                            val charLabel = remember(chapterFile, index) {
                                formatChapterChars(runCatching { chapterFile.chapterChars(index) }.getOrDefault(0))
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { onSelect(index) },
                                        onLongClick = { editingChapterIdx = index },
                                    )
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = palette.secondary,
                                    modifier = Modifier.widthIn(min = 38.dp),
                                )
                                Text(
                                    text = title,
                                    style = MiuixTheme.textStyles.body1,
                                    color = if (selected) MiuixTheme.colorScheme.primary else palette.content,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (revHits > 0) {
                                    Text(
                                        text = "已改 $revHits",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(MiuixTheme.colorScheme.tertiaryContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Text(
                                    text = charLabel,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = palette.secondary,
                                    maxLines = 1,
                                )
                            }
                        }
                        }
                        ChapterFastScrollbar(
                            state = listState,
                            totalItems = listCount,
                            palette = palette,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .padding(vertical = 4.dp)
                                .width(28.dp),
                        )
                    }
                }
            }
        }
    }

    RevisionHistorySheet(
        show = showBookHistory,
        title = "全书修订 Diff 记录（${bookRevisions.size} 条）",
        revisions = bookRevisions,
        hasOriginalSnapshot = false,
        onRequestRevert = null,
        onDismissRequest = { showBookHistory = false },
        onJumpToChapter = { ch ->
            showBookHistory = false
            onSelect(ch)
        },
    )

    BatchCompleteTitlesSheet(
        show = showCompleteSheet,
        chapterFile = chapterFile,
        indices = missingTitleIndices,
        palette = palette,
        onApply = { map ->
            showCompleteSheet = false
            if (map.isNotEmpty()) onRenameChapters(map)
        },
        onDismissRequest = { showCompleteSheet = false },
    )

    EditSingleChapterSheet(
        chapterIndex = editingChapterIdx,
        chapterFile = chapterFile,
        palette = palette,
        onJump = { idx ->
            editingChapterIdx = null
            onSelect(idx)
        },
        onSaveTitle = { idx, newTitle ->
            editingChapterIdx = null
            onRenameChapters(mapOf(idx to newTitle))
        },
        onDismissRequest = { editingChapterIdx = null },
    )
}

/**
 * 千章目录右侧快速拖动条：点击/拖动轨道按比例直达对应章节，
 * 不依赖额外第三方库，拖动时只更新 LazyListState，不触发整表重组。
 */
@Composable
private fun ChapterFastScrollbar(
    state: LazyListState,
    totalItems: Int,
    palette: ReaderPalette,
    modifier: Modifier = Modifier,
) {
    if (totalItems <= 30) return
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var trackHeightPx by remember { mutableIntStateOf(0) }
    val visibleCount = state.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
    val rawThumb = if (trackHeightPx > 0) {
        trackHeightPx * (visibleCount.toFloat() / totalItems.toFloat())
    } else 0f
    val minThumb = with(density) { 36.dp.toPx() }
    val thumbHeightPx = rawThumb.coerceAtLeast(minThumb)
        .coerceAtMost(trackHeightPx.toFloat().coerceAtLeast(1f))
    val scrollFraction = (state.firstVisibleItemIndex.toFloat() / (totalItems - 1).coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)
    val thumbTopPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f) * scrollFraction

    Box(
        modifier = modifier
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(totalItems, trackHeightPx) {
                val height = size.height.coerceAtLeast(1)
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var lastTarget = -1
                    fun jumpToPointer(y: Float) {
                        val target = ((y / height).coerceIn(0f, 1f) * totalItems)
                            .toInt().coerceIn(0, totalItems - 1)
                        if (target != lastTarget) {
                            lastTarget = target
                            scope.launch { state.scrollToItem(target) }
                        }
                    }
                    jumpToPointer(down.position.y)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        jumpToPointer(change.position.y)
                        change.consume()
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(palette.line),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, thumbTopPx.roundToInt()) }
                .width(5.dp)
                .height(with(density) { thumbHeightPx.toDp() })
                .clip(RoundedCornerShape(3.dp))
                .background(palette.secondary.copy(alpha = 0.58f)),
        )
    }
}
