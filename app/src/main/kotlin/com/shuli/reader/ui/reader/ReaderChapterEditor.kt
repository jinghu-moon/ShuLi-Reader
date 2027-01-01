package com.shuli.reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.ArrowLeft
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.ChapterRevision
import reader.layout.ChapterFile
import reader.layout.TextNormalizer
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 纸感编辑模式：
 * - 顶栏与底栏采用独立抬升底色 + 1dp 清晰分割线 + 舒展高度（60dp / 58dp），与正文明显区分；
 * - 章节标题与正文独立分区（标题大字加粗、细线分隔、正文阅读舒适行高）；
 * - 使用 Compose `TextFieldState` 原生编辑与 `undoState` 撤销/重做，消除旧版 `BasicTextField` 弃用警告；
 * - 内置「目录」快速跳章（含搜索与已修订筛选）、查找替换、规范排版、Diff 修订历史与一键还原。
 */
@Composable
fun FullChapterEditorScreen(
    chapterIndex: Int,
    chapterTitle: String,
    hasHeading: Boolean,
    initialText: String,
    initialCursorOffset: Int,
    palette: ReaderPalette,
    fontSizeSp: Float,
    chapterFile: ChapterFile?,
    chapterCount: Int,
    bookRevisions: List<ChapterRevision>,
    hasOriginalSnapshot: Boolean,
    hasLinkedSource: Boolean = false,
    syncToSource: Boolean = false,
    onSave: (newText: String, cursorOffset: Int, syncNow: Boolean) -> Unit,
    onRevertOriginal: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    val (origHeading, origBody, bodyStartInFull) = remember(chapterIndex, initialText, hasHeading) {
        if (hasHeading) {
            val nl = initialText.indexOf('\n')
            if (nl >= 0) {
                Triple(initialText.substring(0, nl), initialText.substring(nl + 1), nl + 1)
            } else {
                Triple(initialText, "", initialText.length)
            }
        } else {
            Triple("", initialText, 0)
        }
    }

    val initialBodyCursor = (initialCursorOffset - bodyStartInFull).coerceIn(0, origBody.length)
    val headingState = remember(chapterIndex, initialText) {
        TextFieldState(origHeading, TextRange(origHeading.length))
    }
    val bodyState = remember(chapterIndex, initialText) {
        TextFieldState(origBody, TextRange(initialBodyCursor))
    }

    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var activeHitIdx by remember { mutableIntStateOf(0) }

    var showHistorySheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showReviewMode by remember { mutableStateOf(false) }
    var showSaveSheet by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showRevertConfirm by remember { mutableStateOf(false) }
    var pendingJumpChapter by remember { mutableStateOf<Int?>(null) }

    val chRevisions = remember(bookRevisions, chapterIndex) {
        bookRevisions.filter { it.chapterIndex == chapterIndex }
    }

    val headingText = headingState.text.toString()
    val bodyText = bodyState.text.toString()
    val currentCombined = if (hasHeading) "${headingText.replace('\n', ' ')}\n$bodyText" else bodyText
    val isDirty = currentCombined != initialText
    val delta = currentCombined.length - initialText.length
    // 仅在审阅模式或保存弹窗打开时异步计算全章 Diff，避免输入每个字符时阻塞主线程掉帧
    val needDiff = isDirty && (showReviewMode || showSaveSheet)
    val pendingDiffs by produceState(
        initialValue = emptyList<ParagraphDiffEntry>(),
        key1 = initialText,
        key2 = currentCombined,
        key3 = needDiff,
    ) {
        if (!needDiff) {
            value = emptyList()
            return@produceState
        }
        delay(180)
        value = withContext(Dispatchers.Default) {
            computeParagraphDiffs(initialText, currentCombined)
        }
    }
    val chromeBarColor = if (palette.isDark) {
        lerp(palette.background, Color.White, 0.045f)
    } else {
        lerp(palette.background, Color.White, 0.45f)
    }
    val barDividerColor = palette.line
    val cardTint = palette.control
    val accent = MiuixTheme.colorScheme.primary

    val matchIndices by produceState(initialValue = emptyList<Int>(), bodyText, searchQuery) {
        if (searchQuery.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        delay(120)
        value = withContext(Dispatchers.Default) {
            buildList {
                var idx = 0
                while (true) {
                    val found = bodyText.indexOf(searchQuery, idx)
                    if (found < 0) break
                    add(found)
                    idx = found + searchQuery.length
                }
            }
        }
    }

    val requestExit: () -> Unit = {
        if (isDirty) showDiscardDialog = true else onCancel()
    }

    val requestChapterJump: (Int) -> Unit = { target ->
        showTocSheet = false
        if (target != chapterIndex) {
            if (isDirty) pendingJumpChapter = target else onSelectChapter(target)
        }
    }

    BackHandler {
        when {
            showSaveSheet -> showSaveSheet = false
            showTocSheet -> showTocSheet = false
            showHistorySheet -> showHistorySheet = false
            showReviewMode -> showReviewMode = false
            showSearchBar -> showSearchBar = false
            else -> requestExit()
        }
    }

    Scaffold(containerColor = palette.background) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 顶部工具栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBarColor)
                    .height(60.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = requestExit) {
                    Icon(
                        imageVector = TablerOutlineIcons.ArrowLeft,
                        contentDescription = "返回",
                        tint = palette.content,
                    )
                }
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = if (hasHeading) headingText.ifBlank { chapterTitle } else chapterTitle,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val statusText = when {
                        !isDirty -> "第 ${chapterIndex + 1}/$chapterCount 章 · ${bodyText.length} 字"
                        delta > 0 -> "已修改 +$delta 字 · ${bodyText.length} 字"
                        delta < 0 -> "已修改 $delta 字 · ${bodyText.length} 字"
                        else -> "已改动 · ${bodyText.length} 字"
                    }
                    Text(
                        text = statusText,
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (isDirty) accent else palette.secondary,
                        maxLines = 1,
                    )
                }
                EditorPillAction(
                    label = "撤销",
                    enabled = bodyState.undoState.canUndo,
                    fg = palette.content,
                    bg = cardTint,
                    onClick = { bodyState.undoState.undo() },
                )
                Spacer(Modifier.width(6.dp))
                EditorPillAction(
                    label = "重做",
                    enabled = bodyState.undoState.canRedo,
                    fg = palette.content,
                    bg = cardTint,
                    onClick = { bodyState.undoState.redo() },
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (isDirty) accent else cardTint)
                        .clickable(enabled = isDirty) {
                            showSaveSheet = true
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = TablerOutlineIcons.Check,
                            contentDescription = "保存",
                            tint = if (isDirty) Color.White else palette.secondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "保存",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isDirty) Color.White else palette.secondary,
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = barDividerColor)

            // 纸面编辑 / 行内 Diff 审阅区
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                AnimatedVisibility(
                    visible = showReviewMode,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (pendingDiffs.isEmpty()) {
                            Text(
                                text = "当前章节暂无未保存修改",
                                style = MiuixTheme.textStyles.footnote1,
                                color = palette.secondary,
                            )
                        } else {
                            InlineDiffReviewCard(
                                diffs = pendingDiffs,
                                palette = palette,
                                title = "本章待保存修改",
                            )
                        }
                    }
                }
                if (hasHeading) {
                    Text(
                        text = "章节标题",
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.secondary.copy(alpha = 0.78f),
                        letterSpacing = 0.6.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    BasicTextField(
                        state = headingState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MiuixTheme.textStyles.title3.copy(
                            fontSize = (fontSizeSp.coerceIn(15f, 22f) * 1.22f).sp,
                            lineHeight = (fontSizeSp.coerceIn(15f, 22f) * 1.55f).sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        ),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorator = { inner ->
                            if (headingState.text.isEmpty()) {
                                Text(
                                    text = "输入章节标题",
                                    style = MiuixTheme.textStyles.title3,
                                    color = palette.secondary.copy(alpha = 0.45f),
                                )
                            }
                            inner()
                        },
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = palette.secondary.copy(alpha = 0.25f),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "正文",
                            style = MiuixTheme.textStyles.footnote2,
                            color = palette.secondary.copy(alpha = 0.72f),
                            letterSpacing = 1.sp,
                        )
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = palette.secondary.copy(alpha = 0.25f),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                } else {
                    Text(
                        text = "本节为超长章虚拟分节（无独立标题）· 正文",
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.secondary.copy(alpha = 0.72f),
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }

                BasicTextField(
                    state = bodyState,
                    textStyle = MiuixTheme.textStyles.paragraph.copy(
                        fontSize = fontSizeSp.coerceIn(15f, 22f).sp,
                        lineHeight = (fontSizeSp.coerceIn(15f, 22f) * 1.78f).sp,
                        color = palette.content,
                        letterSpacing = 0.2.sp,
                    ),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                    decorator = { inner ->
                        if (bodyState.text.isEmpty()) {
                            Text(
                                text = "开始输入正文…",
                                style = MiuixTheme.textStyles.paragraph,
                                color = palette.secondary.copy(alpha = 0.45f),
                            )
                        }
                        inner()
                    },
                )
            }

            // 可展开行内查找/替换条
            AnimatedVisibility(
                visible = showSearchBar,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(chromeBarColor)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HorizontalDivider(thickness = 1.dp, color = barDividerColor)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EditorInlineInput(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                activeHitIdx = 0
                            },
                            placeholder = "查找本章正文",
                            palette = palette,
                            cardTint = cardTint,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (matchIndices.isEmpty()) "0" else "${(activeHitIdx % matchIndices.size) + 1}/${matchIndices.size}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = palette.secondary,
                        )
                        EditorPillAction(
                            label = "下个",
                            enabled = matchIndices.isNotEmpty(),
                            fg = palette.content,
                            bg = cardTint,
                            onClick = {
                                if (matchIndices.isNotEmpty()) {
                                    activeHitIdx = (activeHitIdx + 1) % matchIndices.size
                                    val pos = matchIndices[activeHitIdx]
                                    bodyState.edit {
                                        selection = TextRange(pos, pos + searchQuery.length)
                                    }
                                }
                            },
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EditorInlineInput(
                            value = replaceQuery,
                            onValueChange = { replaceQuery = it },
                            placeholder = "替换为",
                            palette = palette,
                            cardTint = cardTint,
                            modifier = Modifier.weight(1f),
                        )
                        EditorPillAction(
                            label = "替换",
                            enabled = matchIndices.isNotEmpty(),
                            fg = palette.content,
                            bg = cardTint,
                            onClick = {
                                if (matchIndices.isNotEmpty()) {
                                    val idx = activeHitIdx % matchIndices.size
                                    val pos = matchIndices[idx]
                                    bodyState.edit {
                                        replace(pos, pos + searchQuery.length, replaceQuery)
                                        selection = TextRange(pos + replaceQuery.length)
                                    }
                                }
                            },
                        )
                        EditorPillAction(
                            label = "全换",
                            enabled = matchIndices.isNotEmpty(),
                            fg = accent,
                            bg = accent.copy(alpha = 0.14f),
                            onClick = {
                                if (searchQuery.isNotEmpty()) {
                                    val nextText = bodyText.replace(searchQuery, replaceQuery)
                                    val safePos = minOf(bodyState.selection.start, nextText.length)
                                    bodyState.edit {
                                        replace(0, length, nextText)
                                        selection = TextRange(safePos)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            // 底部工具栏
            HorizontalDivider(thickness = 1.dp, color = barDividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBarColor)
                    .height(58.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EditorPillAction(
                    label = "目录",
                    enabled = chapterFile != null && chapterCount > 0,
                    fg = palette.content,
                    bg = cardTint,
                    verticalPad = 8,
                    onClick = { showTocSheet = true },
                )
                EditorPillAction(
                    label = "查找",
                    enabled = true,
                    fg = if (showSearchBar) accent else palette.content,
                    bg = if (showSearchBar) accent.copy(alpha = 0.14f) else cardTint,
                    verticalPad = 8,
                    onClick = { showSearchBar = !showSearchBar },
                )
                EditorPillAction(
                    label = "规范排版",
                    enabled = true,
                    fg = palette.content,
                    bg = cardTint,
                    verticalPad = 8,
                    onClick = {
                        val cleanedLines = bodyText
                            .split('\n')
                            .map { line -> line.trim(' ', '\t', '\u3000', '\u00A0') }
                            .filter { it.isNotEmpty() }
                            .joinToString("\n")
                        val cleaned = TextNormalizer.fullWidthPunctuation(cleanedLines)
                        if (cleaned != bodyText) {
                            val safePos = minOf(bodyState.selection.start, cleaned.length)
                            bodyState.edit {
                                replace(0, length, cleaned)
                                selection = TextRange(safePos)
                            }
                        }
                    },
                )
                EditorPillAction(
                    label = if (pendingDiffs.isEmpty()) "审阅" else "审阅 ${pendingDiffs.size}",
                    enabled = true,
                    fg = if (showReviewMode || pendingDiffs.isNotEmpty()) accent else palette.content,
                    bg = if (showReviewMode || pendingDiffs.isNotEmpty()) accent.copy(alpha = 0.14f) else cardTint,
                    verticalPad = 8,
                    onClick = { showReviewMode = !showReviewMode },
                )
                EditorPillAction(
                    label = if (chRevisions.isEmpty()) "历史" else "历史 ${chRevisions.size}",
                    enabled = true,
                    fg = if (chRevisions.isNotEmpty()) accent else palette.content,
                    bg = if (chRevisions.isNotEmpty()) accent.copy(alpha = 0.14f) else cardTint,
                    verticalPad = 8,
                    onClick = { showHistorySheet = true },
                )
                Spacer(Modifier.weight(1f))
                if (hasOriginalSnapshot) {
                    Text(
                        text = "还原",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = palette.secondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showRevertConfirm = true }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
            }
        }

        if (chapterFile != null) {
            EditorTocSheet(
                show = showTocSheet,
                chapterFile = chapterFile,
                chapterCount = chapterCount,
                currentChapter = chapterIndex,
                bookRevisions = bookRevisions,
                palette = palette,
                onSelectChapter = requestChapterJump,
                onDismissRequest = { showTocSheet = false },
            )
        }

        SaveChangesSheet(
            show = showSaveSheet,
            palette = palette,
            changeCount = pendingDiffs.size.coerceAtLeast(1),
            delta = delta,
            hasLinkedSource = hasLinkedSource,
            defaultSyncToSource = syncToSource,
            onSaveAppOnly = {
                showSaveSheet = false
                val cursorInCombined = if (hasHeading) {
                    headingText.replace('\n', ' ').length + 1 + bodyState.selection.start
                } else {
                    bodyState.selection.start
                }
                onSave(currentCombined, cursorInCombined, false)
            },
            onSaveAndSync = {
                showSaveSheet = false
                val cursorInCombined = if (hasHeading) {
                    headingText.replace('\n', ' ').length + 1 + bodyState.selection.start
                } else {
                    bodyState.selection.start
                }
                onSave(currentCombined, cursorInCombined, true)
            },
            onDismissRequest = { showSaveSheet = false },
        )

        RevisionHistorySheet(
            show = showHistorySheet,
            title = "修订记录 · $chapterTitle",
            revisions = chRevisions,
            hasOriginalSnapshot = hasOriginalSnapshot,
            onRequestRevert = {
                showHistorySheet = false
                showRevertConfirm = true
            },
            onDismissRequest = { showHistorySheet = false },
        )

        OverlayDialog(
            show = showDiscardDialog,
            title = "放弃未保存修改？",
            summary = "本章有未保存的编辑内容，返回后这些改动不会写入本地章节。",
            onDismissRequest = { showDiscardDialog = false },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                TextButton(
                    text = "继续编辑",
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "放弃修改",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        showDiscardDialog = false
                        onCancel()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        OverlayDialog(
            show = pendingJumpChapter != null,
            title = "切换章节？",
            summary = "当前章节有未保存的修改，切换后将放弃这些改动。",
            onDismissRequest = { pendingJumpChapter = null },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                TextButton(
                    text = "留在当前章",
                    onClick = { pendingJumpChapter = null },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "放弃并切换",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val target = pendingJumpChapter
                        pendingJumpChapter = null
                        if (target != null) onSelectChapter(target)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        OverlayDialog(
            show = showRevertConfirm,
            title = "还原为原文？",
            summary = "将用首次编辑前保存的原始规范化文本覆盖当前章节，并自动记录一条还原日志。",
            onDismissRequest = { showRevertConfirm = false },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { showRevertConfirm = false },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "确认还原",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        showRevertConfirm = false
                        onRevertOriginal()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
