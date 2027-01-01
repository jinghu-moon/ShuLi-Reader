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

@Composable
internal fun ShelfFiltersPage(
    display: ShelfDisplayConfig,
    books: List<LocalBook>,
    allTags: Set<String>,
    noteCounts: Map<String, Int>,
    pendingSync: (LocalBook) -> Boolean,
    onDisplayChange: (ShelfDisplayConfig) -> Unit,
    onCreateCategory: () -> Unit,
    onEditCategory: (ShelfCustomCategory) -> Unit,
) {
    val baseFilters = remember { SHELF_FILTER_CATALOG.filter { it.first in listOf("reading", "unread", "finished") } }
    val attrFilters = remember { SHELF_FILTER_CATALOG.filter { it.first !in listOf("reading", "unread", "finished") } }
    val builtinFilterCounts = remember(books, noteCounts) {
        var reading = 0; var unread = 0; var finished = 0
        var revised = 0; var notes = 0; var pinned = 0; var pending = 0
        for (book in books) {
            when {
                book.progress >= 1f -> finished++
                book.progress > 0f -> reading++
                else -> unread++
            }
            if (book.editCount > 0) revised++
            if ((noteCounts[book.id] ?: 0) > 0) notes++
            if (book.isPinned) pinned++
            if (pendingSync(book)) pending++
        }
        mapOf(
            "reading" to reading,
            "unread" to unread,
            "finished" to finished,
            "revised" to revised,
            "notes" to notes,
            "pinned" to pinned,
            "pendingSync" to pending,
        )
    }
    fun count(key: String): Int = builtinFilterCounts[key] ?: 0
    val customCategoryCounts = remember(display.customCategories, books, noteCounts, allTags) {
        display.customCategories.associate { cat ->
            cat.id to books.count { ShelfCategoryMatcher.matches(cat, it, noteCounts[it.id] ?: 0, pendingSync(it), allTags) }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "「全部」始终固定在首位；系统分类基于书籍元信息自动维护，仅支持开关显隐；自定义分类可自由增删。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "系统内置分类",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Lock,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(10.dp),
                    )
                    Text(
                        text = "不可删除 · 点击显隐",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            SectionCard {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    baseFilters.forEach { (key, label) ->
                        InfoChip(
                            label = label,
                            selected = key in display.enabledFilters,
                            count = count(key),
                            onClick = {
                                val next = if (key in display.enabledFilters) display.enabledFilters - key else display.enabledFilters + key
                                onDisplayChange(display.copy(enabledFilters = next))
                            },
                        )
                    }
                }
                DisplaySheetDivider()
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    attrFilters.forEach { (key, label) ->
                        InfoChip(
                            label = label,
                            selected = key in display.enabledFilters,
                            count = count(key),
                            onClick = {
                                val next = if (key in display.enabledFilters) display.enabledFilters - key else display.enabledFilters + key
                                onDisplayChange(display.copy(enabledFilters = next))
                            },
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的自定义分类",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MiuixTheme.colorScheme.tertiaryContainer)
                        .clickable(onClick = onCreateCategory)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Plus,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "新建分类",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
            }
            SectionCard {
                if (display.customCategories.isEmpty()) {
                    Text(
                        text = "还没有自定义分类，点右上角「新建分类」按需归类书籍",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    display.customCategories.forEachIndexed { idx, cat ->
                        if (idx > 0) DisplaySheetDivider()
                        val matched = customCategoryCounts[cat.id] ?: 0
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onEditCategory(cat) },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = cat.name,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    MiniBadge(text = if (cat.useRule) "规则自动" else "手动选书")
                                }
                                Text(
                                    text = if (cat.useRule) {
                                        "匹配 $matched 本 · ${ShelfCategoryMatcher.describe(cat.rule)}"
                                    } else {
                                        "手动选书 · 已收 $matched 本"
                                    },
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = TablerOutlineIcons.Edit,
                                contentDescription = "编辑分类",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable { onEditCategory(cat) }
                                    .padding(6.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = cat.visible,
                                onCheckedChange = { visible ->
                                    onDisplayChange(
                                        display.copy(
                                            customCategories = display.customCategories.map {
                                                if (it.id == cat.id) it.copy(visible = visible) else it
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("展示规则")
            SectionCard {
                ToggleRow(
                    title = "隐藏空分类",
                    summary = "书籍数量为 0 时自动从分类栏隐藏",
                    checked = display.hideZeroFilters,
                    onCheckedChange = { onDisplayChange(display.copy(hideZeroFilters = it)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfCategoryEditorPage(
    draft: ShelfCustomCategory,
    isNew: Boolean,
    books: List<LocalBook>,
    allTags: Set<String>,
    noteCounts: Map<String, Int>,
    pendingSync: (LocalBook) -> Boolean,
    onDraftChange: (ShelfCustomCategory) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    val rule = draft.rule
    val ruleValid = !draft.useRule || ShelfCategoryMatcher.hasCondition(rule)
    val matched = remember(draft.rule, books, allTags, noteCounts) {
        books.filter {
            ShelfCategoryMatcher.matches(draft.copy(useRule = true), it, noteCounts[it.id] ?: 0, pendingSync(it), allTags)
        }
    }
    val tagOptions = remember(allTags, books) {
        (allTags + books.flatMap { it.tags }).filter { it.isNotBlank() }.distinct()
    }
    val nameState = rememberTextFieldState(draft.name)
    LaunchedEffect(draft.id) {
        if (nameState.text.toString() != draft.name) {
            nameState.setTextAndPlaceCursorAtEnd(draft.name)
        }
    }
    LaunchedEffect(nameState) {
        snapshotFlow { nameState.text.toString() }.collect { next ->
            if (next != draft.name) onDraftChange(draft.copy(name = next.take(14)))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("分类名称")
            SectionCard {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    BasicTextField(
                        state = nameState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        inputTransformation = InputTransformation {
                            if (length > 14) revertAllChanges()
                        },
                        textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                        decorator = { inner ->
                            if (nameState.text.isEmpty()) {
                                Text(
                                    text = "例如：睡前必看、待精校、短篇合集",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            inner()
                        },
                    )
                }
            }
        }

        if (!draft.useRule) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "选择书籍（默认手动归类）",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "已选 ${draft.bookIds.size} 本",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                SectionCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        books.forEachIndexed { idx, book ->
                            if (idx > 0) DisplaySheetDivider()
                            val picked = book.id in draft.bookIds
                            Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = if (picked) draft.bookIds - book.id else draft.bookIds + book.id
                                    onDraftChange(draft.copy(bookIds = next))
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val palette = BookCoverPalettes.forTitle(book.title)
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(palette.coverTop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = book.title.trim().take(1).ifBlank { "书" },
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.ink,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = book.title,
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        if (book.author.isNotBlank()) append("${book.author} · ")
                                        if (book.tags.isNotEmpty()) append("${book.tags.first()} · ")
                                        append(book.byteSize.formatSize())
                                    },
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            SelectionCircle(selected = picked)
                            }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupLabel("高级功能")
            SectionCard {
                ToggleRow(
                    title = "启用自动匹配规则",
                    summary = "开启后改为按条件自动归类，新导入书籍自动生效",
                    checked = draft.useRule,
                    onCheckedChange = { onDraftChange(draft.copy(useRule = it)) },
                )
                if (draft.useRule) {
                    DisplaySheetDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "多条件逻辑",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        SegmentedControl(
                            options = listOf("全部满足", "任一满足"),
                            selectedIndex = if (rule.matchMode == "any") 1 else 0,
                            onSelect = { idx -> onDraftChange(draft.copy(rule = rule.copy(matchMode = if (idx == 1) "any" else "all"))) },
                            modifier = Modifier.width(156.dp),
                        )
                    }
                    DisplaySheetDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text("阅读状态", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            listOf("any" to "不限", "reading" to "在读", "unread" to "未开始", "finished" to "已读完").forEach { (key, label) ->
                                InfoChip(
                                    label = label,
                                    selected = rule.status == key,
                                    onClick = { onDraftChange(draft.copy(rule = rule.copy(status = key))) },
                                )
                            }
                        }
                    }
                    DisplaySheetDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text("包含标签（多选）", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        if (tagOptions.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                tagOptions.forEach { tag ->
                                    val on = tag in rule.tags
                                    InfoChip(
                                        label = tag,
                                        selected = on,
                                        onClick = {
                                            val next = if (on) rule.tags - tag else rule.tags + tag
                                            onDraftChange(draft.copy(rule = rule.copy(tags = next)))
                                        },
                                    )
                                }
                            }
                        } else {
                            Text("书库暂无标签，可在书籍信息中添加", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                    DisplaySheetDivider()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text("文件体积与精校属性", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            InfoChip(
                                label = "短篇 <5MB",
                                selected = rule.size == "small",
                                onClick = { onDraftChange(draft.copy(rule = rule.copy(size = if (rule.size == "small") "any" else "small"))) },
                            )
                            InfoChip(
                                label = "大部头 ≥10MB",
                                selected = rule.size == "large",
                                onClick = { onDraftChange(draft.copy(rule = rule.copy(size = if (rule.size == "large") "any" else "large"))) },
                            )
                            InfoChip(
                                label = "有修订",
                                selected = rule.revised,
                                onClick = { onDraftChange(draft.copy(rule = rule.copy(revised = !rule.revised))) },
                            )
                            InfoChip(
                                label = "有书签",
                                selected = rule.notes,
                                onClick = { onDraftChange(draft.copy(rule = rule.copy(notes = !rule.notes))) },
                            )
                            InfoChip(
                                label = "待写回",
                                selected = rule.pendingSync,
                                onClick = { onDraftChange(draft.copy(rule = rule.copy(pendingSync = !rule.pendingSync))) },
                            )
                        }
                        val preview = matched.take(3).joinToString("、") { it.title.quotedTitle() } +
                            if (matched.size > 3) " 等" else ""
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(9.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainer)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = if (!ruleValid) {
                                    "请至少勾选一个自动匹配条件"
                                } else if (matched.isEmpty()) {
                                    "实时匹配：0 本书（新导入符合条件的书会自动归入）"
                                } else {
                                    "实时匹配：${matched.size} 本书 — $preview"
                                },
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        Button(
            onClick = onSave,
            enabled = draft.name.isNotBlank() && ruleValid,
            colors = ButtonDefaults.buttonColorsPrimary(),
            modifier = Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(50)),
        ) {
            Text(
                text = if (isNew) "创建并加入分类栏" else "保存修改",
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (!isNew) {
            TextButton(
                text = "删除此自定义分类",
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun ShelfHiddenGroupsPage(
    groups: List<BookGroup>,
    hiddenGroupIds: Set<String>,
    books: List<LocalBook>,
    authRequired: Boolean,
    onRequestUnlock: () -> Unit,
    onToggleGroupHidden: (String, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (authRequired) {
            SectionCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Lock,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "隐藏分组已受隐私锁保护",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Button(
                        onClick = onRequestUnlock,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(text = "验证身份以管理")
                    }
                }
            }
            return@Column
        }
        Text(
            text = "关闭开关即可将已隐藏的分组重新显示在书架中（手动聚合模式下生效）。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        GroupLabel("已收纳分组")
        SectionCard {
            val hiddenGroups = groups.filter { it.id in hiddenGroupIds }
            if (hiddenGroups.isEmpty()) {
                Text(
                    text = "暂无隐藏分组，可在分组长按菜单中设为隐私隐藏",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                hiddenGroups.forEachIndexed { idx, group ->
                    if (idx > 0) DisplaySheetDivider()
                    val count = books.count { it.groupId == group.id }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = group.name,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "包含 $count 本书 · 当前隐藏",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Switch(
                            checked = group.id in hiddenGroupIds,
                            onCheckedChange = { hidden -> onToggleGroupHidden(group.id, hidden) },
                        )
                    }
                }
            }
        }
    }
}
