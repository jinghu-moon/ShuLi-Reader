package com.shuli.reader.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ShelfGroupDisplay
import com.shuli.reader.data.ShelfListDensity
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BookActionSheet(
    target: LocalBook?,
    onTogglePin: (LocalBook) -> Unit,
    onEditMetadata: (LocalBook) -> Unit,
    onEditTocRules: (LocalBook) -> Unit,
    onMoveToGroup: (LocalBook) -> Unit,
    onRemoveFromGroup: (LocalBook) -> Unit,
    onStartMultiSelect: (LocalBook) -> Unit,
    onExport: (LocalBook) -> Unit,
    onToggleSync: (LocalBook, Boolean) -> Unit,
    onSyncNow: (LocalBook) -> Unit,
    onRequestDelete: (LocalBook) -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayBottomSheet(
        show = target != null,
        title = target?.title?.quotedTitle().orEmpty(),
        onDismissRequest = onDismissRequest,
    ) {
        if (target != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 22.dp),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SheetActionRow(
                        title = if (target.isPinned) "取消置顶" else "置顶书籍",
                        onClick = { onTogglePin(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "编辑书籍信息",
                        onClick = { onEditMetadata(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "目录规则 / 重分章",
                        onClick = { onEditTocRules(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "移入分组",
                        onClick = { onMoveToGroup(target) },
                    )
                    if (target.groupId != null) {
                        SheetDivider()
                        SheetActionRow(
                            title = "移出分组",
                            onClick = { onRemoveFromGroup(target) },
                        )
                    }
                    SheetDivider()
                    SheetActionRow(
                        title = "多选整理",
                        onClick = { onStartMultiSelect(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "导出精校 TXT",
                        onClick = { onExport(target) },
                    )
                    if (target.linkedSourceUri != null) {
                        SheetDivider()
                        SheetActionRow(
                            title = if (target.syncToSource) "关闭编辑后自动写回" else "开启编辑后自动写回",
                            onClick = { onToggleSync(target, !target.syncToSource) },
                        )
                        SheetDivider()
                        SheetActionRow(
                            title = "立即同步写回原文件",
                            onClick = { onSyncNow(target) },
                        )
                    }
                    SheetDivider()
                    SheetActionRow(
                        title = "删除书籍",
                        destructive = true,
                        onClick = { onRequestDelete(target) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun GroupActionSheet(
    target: BookGroup?,
    isHidden: Boolean = false,
    onRename: (BookGroup) -> Unit,
    onTogglePin: (BookGroup) -> Unit,
    onToggleHidden: (BookGroup) -> Unit = {},
    onAddBooks: (BookGroup) -> Unit,
    onRequestDissolve: (BookGroup) -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayBottomSheet(
        show = target != null,
        title = target?.name.orEmpty(),
        onDismissRequest = onDismissRequest,
    ) {
        if (target != null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 22.dp),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SheetActionRow(
                        title = "重命名分组",
                        onClick = { onRename(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = if (target.isPinned) "取消置顶" else "置顶分组",
                        onClick = { onTogglePin(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = if (isHidden) "取消隐藏分组" else "设为隐私隐藏分组",
                        onClick = { onToggleHidden(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "添加书籍",
                        onClick = { onAddBooks(target) },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "解散分组",
                        destructive = true,
                        onClick = { onRequestDissolve(target) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoveBooksToGroupDialog(
    targetBookIds: List<String>?,
    books: List<LocalBook>,
    groups: List<BookGroup>,
    onPickGroup: (List<String>, String) -> Unit,
    onCreateNewGroup: (List<String>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayDialog(
        show = targetBookIds != null,
        title = "移入分组",
        onDismissRequest = onDismissRequest,
    ) {
        val ids = targetBookIds.orEmpty()
        val singleBookGroupId = if (ids.size == 1) books.firstOrNull { it.id == ids.first() }?.groupId else null
        Column(modifier = Modifier.fillMaxWidth()) {
            if (groups.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    groups.forEach { g ->
                        val isCurrent = g.id == singleBookGroupId
                        val count = books.count { it.groupId == g.id }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isCurrent) MiuixTheme.colorScheme.tertiaryContainer else Color.Transparent)
                                .clickable { onPickGroup(ids, g.id) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = g.name,
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "$count 本",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (isCurrent) {
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    imageVector = TablerOutlineIcons.Check,
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "新建分组",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onCreateNewGroup(ids) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun GroupNameDialog(
    show: Boolean,
    title: String,
    confirmText: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayDialog(
        show = show,
        title = title,
        onDismissRequest = onDismissRequest,
    ) {
        val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        Column(modifier = Modifier.fillMaxWidth()) {
            DialogTextInput(
                value = value,
                placeholder = "输入分组名称",
                isDark = isDark,
                onValueChange = onValueChange,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = confirmText,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun AddBooksToGroupDialog(
    target: BookGroup?,
    books: List<LocalBook>,
    groupMap: Map<String, BookGroup>,
    selectedIds: Set<String>,
    onToggleBook: (String) -> Unit,
    onConfirm: (BookGroup) -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayDialog(
        show = target != null,
        title = "添加书籍到分组",
        onDismissRequest = onDismissRequest,
    ) {
        val candidates = remember(target?.id, books) {
            if (target == null) emptyList() else books.filter { it.groupId != target.id }
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            if (candidates.isEmpty()) {
                Text(
                    text = "所有书籍都已在当前分组中。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    candidates.forEach { b ->
                        val picked = b.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (picked) MiuixTheme.colorScheme.tertiaryContainer else Color.Transparent)
                                .clickable { onToggleBook(b.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = b.title,
                                style = MiuixTheme.textStyles.body2,
                                color = if (picked) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            b.groupId?.let { groupMap[it]?.name }?.let { gName ->
                                Text(
                                    text = gName,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(horizontal = 6.dp),
                                )
                            }
                            SelectionCircle(selected = picked)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = if (selectedIds.isEmpty()) "确定" else "添加 (${selectedIds.size})",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { if (target != null) onConfirm(target) else onDismissRequest() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun ConfirmActionDialog(
    show: Boolean,
    title: String,
    summary: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayDialog(
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismissRequest,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TextButton(
                text = "取消",
                onClick = onDismissRequest,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = confirmText,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = onConfirm,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DialogTextInput(
    value: String,
    placeholder: String,
    isDark: Boolean,
    onValueChange: (String) -> Unit,
) {
    val state = rememberTextFieldState(value)
    LaunchedEffect(value) {
        if (state.text.toString() != value) {
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { current ->
            if (current != value) onValueChange(current)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth(),
            decorator = { inner ->
                if (state.text.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                inner()
            },
        )
    }
}

@Composable
internal fun SheetDivider() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f),
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
internal fun SheetActionRow(
    title: String,
    summary: String? = null,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = if (destructive) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
        )
        if (!summary.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = summary,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
