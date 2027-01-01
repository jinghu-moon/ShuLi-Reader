package com.shuli.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.ChapterRevision
import com.shuli.reader.ui.components.SegmentedControl
import reader.layout.ChapterFile
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 轻量级段落 / 选词纠错弹窗：
 * 与全章 [FullChapterEditorScreen] 共享当前纸张主题色板、行内 Diff 审阅卡片及「保存修改」分流弹层。
 */
@Composable
fun QuickParagraphEditSheet(
    show: Boolean,
    initialParagraph: String,
    initialCursorOffset: Int,
    palette: ReaderPalette,
    hasLinkedSource: Boolean = false,
    syncToSource: Boolean = false,
    initialReplaceAllMode: Boolean = false,
    initialFindText: String = "",
    onSaveParagraph: (newParagraph: String, syncNow: Boolean) -> Unit,
    onReplaceAll: (target: String, replacement: String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val fieldState = remember(show, initialParagraph, initialCursorOffset) {
        val pos = initialCursorOffset.coerceIn(0, initialParagraph.length)
        TextFieldState(initialParagraph, TextRange(pos))
    }
    var replaceAllMode by remember(show, initialReplaceAllMode) { mutableStateOf(initialReplaceAllMode) }
    var findText by remember(show, initialFindText) { mutableStateOf(initialFindText) }
    var replaceText by remember(show) { mutableStateOf("") }
    var showSaveSheet by remember(show) { mutableStateOf(false) }

    val baseScheme = MiuixTheme.colorScheme
    val effectiveScheme = remember(baseScheme, palette) { paperColorScheme(baseScheme, palette) }
    val currentText = fieldState.text.toString()
    val isDirty = currentText != initialParagraph
    val diffs = remember(initialParagraph, currentText) {
        if (isDirty) computeParagraphDiffs(initialParagraph, currentText) else emptyList()
    }

    OverlayBottomSheet(
        show = show && !showSaveSheet,
        title = "随手纠错",
        backgroundColor = palette.background,
        onDismissRequest = onDismissRequest,
    ) {
        MiuixTheme(colors = effectiveScheme) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp)
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SegmentedControl(
                    options = listOf("段内编辑", "全书替换"),
                    selectedIndex = if (replaceAllMode) 1 else 0,
                    onSelect = { replaceAllMode = it == 1 },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (replaceAllMode) {
                    Text(
                        text = "批量修正全书同形错别字，并自动写入修订历史",
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.secondary,
                    )
                    StyledInputBox(
                        value = findText,
                        onValueChange = { findText = it },
                        placeholder = "查找错词（如：己经）",
                        singleLine = true,
                    )
                    StyledInputBox(
                        value = replaceText,
                        onValueChange = { replaceText = it },
                        placeholder = "替换为（如：已经）",
                        singleLine = true,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        EditorPillAction(
                            label = "取消",
                            enabled = true,
                            fg = palette.content,
                            bg = palette.control,
                            verticalPad = 10,
                            onClick = onDismissRequest,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            text = "替换全书",
                            enabled = findText.isNotEmpty(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { onReplaceAll(findText, replaceText) },
                            modifier = Modifier.width(128.dp),
                        )
                    }
                } else {
                    val delta = currentText.length - initialParagraph.length
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = when {
                                !isDirty -> "点击文本直接修改错字"
                                delta > 0 -> "已修改 +$delta 字"
                                delta < 0 -> "已修改 $delta 字"
                                else -> "已修改 ${diffs.size} 处"
                            },
                            style = MiuixTheme.textStyles.footnote2,
                            color = if (isDirty) MiuixTheme.colorScheme.primary else palette.secondary,
                            modifier = Modifier.weight(1f),
                        )
                        if (isDirty) {
                            EditorPillAction(
                                label = "重置",
                                enabled = true,
                                fg = palette.secondary,
                                bg = palette.control,
                                verticalPad = 5,
                                onClick = { fieldState.setTextAndPlaceCursorAtEnd(initialParagraph) },
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp, max = 180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .border(0.75.dp, palette.line, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                    ) {
                        BasicTextField(
                            state = fieldState,
                            textStyle = MiuixTheme.textStyles.body1.copy(
                                color = palette.content,
                                lineHeight = 26.sp,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        )
                    }
                    AnimatedVisibility(
                        visible = diffs.isNotEmpty(),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        InlineDiffReviewCard(
                            diffs = diffs,
                            palette = palette,
                            title = "实时修改预览",
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        EditorPillAction(
                            label = "取消",
                            enabled = true,
                            fg = palette.content,
                            bg = palette.control,
                            verticalPad = 10,
                            onClick = onDismissRequest,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            text = "保存",
                            enabled = isDirty,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { showSaveSheet = true },
                            modifier = Modifier.width(128.dp),
                        )
                    }
                }
            }
        }
    }

    SaveChangesSheet(
        show = show && showSaveSheet,
        palette = palette,
        changeCount = diffs.size.coerceAtLeast(1),
        delta = currentText.length - initialParagraph.length,
        hasLinkedSource = hasLinkedSource,
        defaultSyncToSource = syncToSource,
        onSaveAppOnly = {
            showSaveSheet = false
            onSaveParagraph(currentText, false)
        },
        onSaveAndSync = {
            showSaveSheet = false
            onSaveParagraph(currentText, true)
        },
        onDismissRequest = { showSaveSheet = false },
    )
}

/** 编辑器内快速跳章目录弹窗（支持章号/关键词过滤 + 已修订筛选）。 */
@Composable
internal fun EditorTocSheet(
    show: Boolean,
    chapterFile: ChapterFile,
    chapterCount: Int,
    currentChapter: Int,
    bookRevisions: List<ChapterRevision>,
    palette: ReaderPalette? = null,
    onSelectChapter: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var filterRevised by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val revCountByChapter = remember(bookRevisions) {
        bookRevisions.groupingBy { it.chapterIndex }.eachCount()
    }
    val allTitles by produceState(initialValue = emptyList<String>(), chapterFile, chapterCount) {
        value = withContext(Dispatchers.IO) {
            List(chapterCount) { idx ->
                runCatching { chapterFile.title(idx) }.getOrDefault("")
            }
        }
    }
    val indices = remember(allTitles, chapterCount, filterRevised, query, revCountByChapter) {
        val base = if (filterRevised) {
            revCountByChapter.keys.filter { it in 0 until chapterCount }.sorted()
        } else {
            (0 until chapterCount).toList()
        }
        val q = query.trim()
        if (q.isEmpty()) base
        else base.filter { idx ->
            (idx + 1).toString().contains(q) ||
                allTitles.getOrNull(idx).orEmpty().contains(q, ignoreCase = true)
        }
    }

    val baseScheme = MiuixTheme.colorScheme
    val effectiveScheme = remember(baseScheme, palette) {
        if (palette == null) baseScheme else paperColorScheme(baseScheme, palette)
    }
    OverlayBottomSheet(
        show = show,
        title = "章节目录（$chapterCount 章）",
        backgroundColor = palette?.background ?: baseScheme.surface,
        onDismissRequest = onDismissRequest,
    ) {
        MiuixTheme(colors = effectiveScheme) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SegmentedControl(
                options = listOf(
                    "全部章节",
                    if (revCountByChapter.isEmpty()) "已修订" else "已修订 ${revCountByChapter.size}",
                ),
                selectedIndex = if (filterRevised) 1 else 0,
                onSelect = { filterRevised = it == 1 },
            )
            StyledInputBox(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索章节名或章号",
                singleLine = true,
            )
            if (indices.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (filterRevised) "本书暂无修订章节" else "未找到匹配章节",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(count = indices.size, key = { indices[it] }) { pos ->
                        val chIdx = indices[pos]
                        val selected = chIdx == currentChapter
                        val revHits = revCountByChapter[chIdx] ?: 0
                        val title = remember(chapterFile, chIdx, chapterCount) {
                            runCatching { chapterFile.title(chIdx) }.getOrDefault("第 ${chIdx + 1} 章")
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) MiuixTheme.colorScheme.tertiaryContainer
                                    else Color.Transparent,
                                )
                                .clickable { onSelectChapter(chIdx) }
                                .padding(horizontal = 10.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${chIdx + 1}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.width(42.dp),
                            )
                            Text(
                                text = title,
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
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
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
internal fun EditorPillAction(
    label: String,
    enabled: Boolean,
    fg: Color,
    bg: Color,
    verticalPad: Int = 7,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = verticalPad.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = if (enabled) fg else fg.copy(alpha = 0.35f),
            maxLines = 1,
        )
    }
}

@Composable
internal fun EditorInlineInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    palette: ReaderPalette,
    cardTint: Color,
    modifier: Modifier = Modifier,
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
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(cardTint)
            .border(0.5.dp, palette.secondary.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MiuixTheme.textStyles.footnote1.copy(color = palette.content),
            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth(),
            decorator = { inner ->
                if (state.text.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MiuixTheme.textStyles.footnote1,
                        color = palette.secondary.copy(alpha = 0.7f),
                    )
                }
                inner()
            },
        )
    }
}

@Composable
private fun StyledInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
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
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            state = state,
            lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(),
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
