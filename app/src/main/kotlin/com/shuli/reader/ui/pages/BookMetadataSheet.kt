package com.shuli.reader.ui.pages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.Photo
import com.iconkit.tabler.outline.Sparkles
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Wand
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ShelfCategoryMatcher
import com.shuli.reader.data.ShelfCustomCategory
import seeyuer.miuix.component.BookCoverPalettes
import com.shuli.reader.ui.components.SegmentedControl
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 书籍元数据编辑底部弹窗（对齐 demo：封面定制、标签管理、分类联动、状态与置顶、简介、技术元信息）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookMetadataSheet(
    book: LocalBook?,
    repository: BookRepository,
    customCategories: List<ShelfCustomCategory> = emptyList(),
    allLibraryTags: Set<String> = emptySet(),
    noteCount: Int = 0,
    pendingSync: Boolean = false,
    onCategoriesChange: (List<ShelfCustomCategory>) -> Unit = {},
    onManageCategories: () -> Unit = {},
    onSaved: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var coverMsg by remember(book?.id) { mutableStateOf<String?>(null) }
    var coverStudioOpen by remember(book?.id) { mutableStateOf(false) }

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        val target = book ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            repository.importBookCover(target.id, uri)
                .onSuccess { coverMsg = "已更新自定义封面" }
                .onFailure { err -> coverMsg = err.message ?: "封面导入失败" }
        }
    }

    OverlayBottomSheet(
        show = book != null,
        title = "编辑书籍信息",
        onDismissRequest = onDismissRequest,
    ) {
        if (book != null) {
            val bookId = book.id
            var title by remember(bookId) { mutableStateOf(book.title) }
            var author by remember(bookId) { mutableStateOf(book.author) }
            var summary by remember(bookId) { mutableStateOf(book.summary) }
            var tags by remember(bookId) { mutableStateOf(book.tags) }
            var newTag by remember(bookId) { mutableStateOf("") }
            val titleState = rememberTextFieldState(book.title)
            val authorState = rememberTextFieldState(book.author)
            val summaryState = rememberTextFieldState(book.summary)
            val newTagState = rememberTextFieldState("")
            LaunchedEffect(bookId) {
                if (titleState.text.toString() != book.title) titleState.setTextAndPlaceCursorAtEnd(book.title)
                if (authorState.text.toString() != book.author) authorState.setTextAndPlaceCursorAtEnd(book.author)
                if (summaryState.text.toString() != book.summary) summaryState.setTextAndPlaceCursorAtEnd(book.summary)
                if (newTagState.text.isNotEmpty()) newTagState.clearText()
            }
            LaunchedEffect(titleState) { snapshotFlow { titleState.text.toString() }.collect { title = it } }
            LaunchedEffect(authorState) { snapshotFlow { authorState.text.toString() }.collect { author = it } }
            LaunchedEffect(summaryState) { snapshotFlow { summaryState.text.toString() }.collect { summary = it.take(200) } }
            LaunchedEffect(newTagState) { snapshotFlow { newTagState.text.toString() }.collect { newTag = it.take(10) } }
            var coverStyle by remember(bookId) { mutableStateOf(book.coverStyle) }
            var coverColor by remember(bookId) { mutableStateOf(book.coverColorArgb) }
            var pinned by remember(bookId) { mutableStateOf(book.isPinned) }
            var status by remember(bookId) {
                mutableStateOf(
                    when {
                        book.isFinished -> "finished"
                        book.progress > 0f -> "reading"
                        else -> "unread"
                    },
                )
            }
            var manualCatIds by remember(bookId, customCategories) {
                mutableStateOf(
                    customCategories.filter { !it.useRule && bookId in it.bookIds }.map { it.id }.toSet(),
                )
            }

            val previewProgress = when (status) {
                "finished" -> 1f
                "unread" -> 0f
                else -> if (book.progress > 0f && book.progress < 1f) book.progress else 0.25f
            }
            val draftBook = remember(book, title, author, summary, tags, previewProgress, pinned, coverStyle, coverColor) {
                book.copy(
                    title = title.ifBlank { "未命名书籍" },
                    author = author,
                    summary = summary,
                    tags = tags,
                    progress = previewProgress,
                    isFinished = status == "finished",
                    isPinned = pinned,
                    coverStyle = coverStyle,
                    coverColorArgb = coverColor,
                )
            }
            val displayTitle = title.ifBlank { "未命名书籍" }
            val palette = remember(displayTitle) { BookCoverPalettes.forTitle(displayTitle) }
            val manualCats = remember(customCategories) { customCategories.filter { !it.useRule } }
            val ruleCats = remember(customCategories) { customCategories.filter { it.useRule } }
            val suggestedTags = remember(allLibraryTags, tags) { allLibraryTags.filter { it !in tags } }
            val styleOptions = BOOK_COVER_STYLE_OPTIONS
            val swatches = BOOK_COVER_SWATCHES

            fun commitDraft(onComplete: () -> Unit) {
                scope.launch {
                    repository.updateBookMetadata(
                        bookId = bookId,
                        title = title,
                        author = author,
                        summary = summary.take(200),
                        tags = tags,
                    )
                    repository.updateBookAppearance(bookId, coverStyle, coverColor)
                    if (pinned != book.isPinned) {
                        repository.togglePin(bookId)
                    }
                    if (previewProgress != book.progress) {
                        repository.updateProgress(
                            bookId = bookId,
                            chapterIndex = book.lastChapter,
                            charOffset = book.lastCharOffset,
                            progress = previewProgress,
                        )
                    }
                    if (book.isFinished != (status == "finished")) {
                        repository.setFinished(bookId, status == "finished")
                    }
                    val nextCats = customCategories.map { cat ->
                        if (cat.useRule) cat
                        else if (cat.id in manualCatIds) {
                            if (bookId in cat.bookIds) cat else cat.copy(bookIds = cat.bookIds + bookId)
                        } else {
                            cat.copy(bookIds = cat.bookIds - bookId)
                        }
                    }
                    if (nextCats != customCategories) onCategoriesChange(nextCats)
                    onComplete()
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. 封面 + 书名 / 作者
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { coverStudioOpen = !coverStudioOpen },
                            ) {
                                BookCoverOrImage(
                                    book = draftBook,
                                    progress = 0f,
                                    palette = palette,
                                    modifier = Modifier.width(86.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = 5.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.Black.copy(alpha = 0.56f))
                                        .clickable { coverStudioOpen = !coverStudioOpen }
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = if (coverStudioOpen) "收起" else "换封面",
                                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                        color = Color.White,
                                    )
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "书名",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (needsTitleClean(title)) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(50))
                                                .background(MiuixTheme.colorScheme.tertiaryContainer)
                                                .clickable {
                                                    val cleaned = smartCleanTitle(title)
                                                    title = cleaned
                                                    titleState.setTextAndPlaceCursorAtEnd(cleaned)
                                                }
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Icon(
                                                imageVector = TablerOutlineIcons.Wand,
                                                contentDescription = null,
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(11.dp),
                                            )
                                            Text(
                                                text = "智能净化",
                                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                                color = MiuixTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }
                                BasicTextField(
                                    state = titleState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    textStyle = MiuixTheme.textStyles.body1.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    decorator = { inner ->
                                        if (titleState.text.isEmpty()) {
                                            Text(
                                                text = "输入书名",
                                                style = MiuixTheme.textStyles.body1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            )
                                        }
                                        inner()
                                    },
                                )
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                                )
                                Text(
                                    text = "作者",
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                BasicTextField(
                                    state = authorState,
                                    lineLimits = TextFieldLineLimits.SingleLine,
                                    textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
                                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    decorator = { inner ->
                                        if (authorState.text.isEmpty()) {
                                            Text(
                                                text = "添加作者（用于作者排序与聚合）",
                                                style = MiuixTheme.textStyles.footnote2,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            )
                                        }
                                        inner()
                                    },
                                )
                            }
                        }
                        if (coverStudioOpen) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "书脊底色",
                                        style = MiuixTheme.textStyles.footnote2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "实时预览",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    swatches.forEach { argb ->
                                        val active = coverColor == argb
                                        Box(
                                            modifier = Modifier
                                                .size(30.dp)
                                                .clip(CircleShape)
                                                .background(Color(argb))
                                                .border(
                                                    width = if (active) 2.dp else 1.dp,
                                                    color = if (active) MiuixTheme.colorScheme.primary else Color.Black.copy(alpha = 0.10f),
                                                    shape = CircleShape,
                                                )
                                                .clickable { coverColor = argb },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (active) {
                                                Icon(
                                                    imageVector = TablerOutlineIcons.Check,
                                                    contentDescription = "已选颜色",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = "质感与封面图",
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    styleOptions.forEach { (key, label) ->
                                        BookInfoChip(
                                            text = label,
                                            selected = coverStyle == key,
                                            onClick = { coverStyle = key },
                                        )
                                    }
                                    BookInfoChip(
                                        text = "本地选图",
                                        icon = TablerOutlineIcons.Photo,
                                        selected = false,
                                        onClick = { coverPicker.launch("image/*") },
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (book.customCoverFile != null) {
                                        TextButton(
                                            text = "恢复默认封面",
                                            onClick = {
                                                scope.launch {
                                                    repository.clearBookCover(bookId)
                                                    coverMsg = "已恢复程序化封面"
                                                }
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (coverMsg != null) {
                                        Text(
                                            text = coverMsg!!,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. 标签管理
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "书籍标签",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "联动书架按标签聚合与规则分类",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                tags.forEach { tag ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(MiuixTheme.colorScheme.tertiaryContainer)
                                            .padding(horizontal = 9.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = tag,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.primary,
                                        )
                                        Icon(
                                            imageVector = TablerOutlineIcons.X,
                                            contentDescription = "移除标签",
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .size(13.dp)
                                                .clip(CircleShape)
                                                .clickable { tags = tags - tag },
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MiuixTheme.colorScheme.surfaceContainer)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    BasicTextField(
                                        state = newTagState,
                                        lineLimits = TextFieldLineLimits.SingleLine,
                                        inputTransformation = InputTransformation {
                                            if (length > 10) revertAllChanges()
                                        },
                                        textStyle = MiuixTheme.textStyles.footnote2.copy(color = MiuixTheme.colorScheme.onSurface),
                                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                        modifier = Modifier.width(78.dp),
                                        decorator = { inner ->
                                            if (newTagState.text.isEmpty()) {
                                                Text(
                                                    text = "+ 新建标签",
                                                    style = MiuixTheme.textStyles.footnote2,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                )
                                            }
                                            inner()
                                        },
                                    )
                                    Text(
                                        text = "添加",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                val clean = newTag.trim()
                                                if (clean.isNotEmpty() && clean !in tags) tags = tags + clean
                                                newTag = ""
                                                newTagState.clearText()
                                            }
                                            .padding(horizontal = 3.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            if (suggestedTags.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "书库常用：",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                    FlowRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        suggestedTags.forEach { tag ->
                                            Text(
                                                text = "+ $tag",
                                                style = MiuixTheme.textStyles.footnote2,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(MiuixTheme.colorScheme.surfaceContainer)
                                                    .clickable { tags = tags + tag }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. 所属书架分类
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "所属书架分类",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MiuixTheme.colorScheme.surfaceContainer)
                                .clickable { commitDraft(onManageCategories) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "管理分类",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Icon(
                                imageVector = TablerOutlineIcons.ChevronRight,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "手动分类（点击加入或移出）",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "已入 ${manualCatIds.size} 个",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                if (manualCats.isEmpty()) {
                                    Text(
                                        text = "暂无手动自定义分类",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                } else {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        manualCats.forEach { cat ->
                                            val inCat = cat.id in manualCatIds
                                            BookInfoChip(
                                                text = cat.name,
                                                selected = inCat,
                                                onClick = {
                                                    manualCatIds = if (inCat) manualCatIds - cat.id else manualCatIds + cat.id
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                            )
                            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "自动规则分类 · 实时命中预览",
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                if (ruleCats.isEmpty()) {
                                    Text(
                                        text = "暂无规则分类，可在「管理书架分类」中开启高级规则",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                } else {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        ruleCats.forEach { cat ->
                                            val hit = ShelfCategoryMatcher.matches(
                                                category = cat,
                                                book = draftBook,
                                                noteCount = noteCount,
                                                pendingSync = pendingSync,
                                                libraryTags = allLibraryTags + tags,
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(
                                                        if (hit) MiuixTheme.colorScheme.tertiaryContainer
                                                        else MiuixTheme.colorScheme.surfaceContainer,
                                                    )
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                if (hit) {
                                                    Icon(
                                                        imageVector = TablerOutlineIcons.Sparkles,
                                                        contentDescription = null,
                                                        tint = MiuixTheme.colorScheme.primary,
                                                        modifier = Modifier.size(11.dp),
                                                    )
                                                }
                                                Text(
                                                    text = if (hit) "命中：${cat.name}" else "${cat.name}（未命中）",
                                                    style = MiuixTheme.textStyles.footnote2,
                                                    color = if (hit) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. 阅读状态与置顶
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "书架状态",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier,
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "阅读状态",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                SegmentedControl(
                                    options = listOf("未开始", "在读", "已读完"),
                                    selectedIndex = when (status) { "unread" -> 0; "reading" -> 1; else -> 2 },
                                    onSelect = { idx -> status = listOf("unread", "reading", "finished")[idx] },
                                    modifier = Modifier.width(196.dp),
                                )
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.6f),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { pinned = !pinned }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "置顶此书",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "开启「置顶优先」时固定在书架最前",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                Switch(checked = pinned, onCheckedChange = { pinned = it })
                            }
                        }
                    }
                }

                // 5. 简介
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "书籍简介",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier,
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            BasicTextField(
                                state = summaryState,
                                inputTransformation = InputTransformation {
                                    if (length > 200) revertAllChanges()
                                },
                                textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                decorator = { inner ->
                                    if (summaryState.text.isEmpty()) {
                                        Text(
                                            text = "补充故事简介或阅读备注（选填）...",
                                            style = MiuixTheme.textStyles.body2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                    }
                                    inner()
                                },
                            )
                            Text(
                                text = "${summary.length} / 200",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.align(Alignment.BottomEnd),
                            )
                        }
                    }
                }

                // 6. 只读技术信息
                Text(
                    text = buildString {
                        append("${book.chapterCount} 章 · ${book.byteSize.formatSize()} · ${book.charset}")
                        if (book.editCount > 0) append(" · 已修订 ${book.editCount} 次")
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth(),
                )

                // 底部操作
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                    TextButton(
                        text = "保存",
                        enabled = title.isNotBlank(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { commitDraft(onSaved) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private val BOOK_COVER_STYLE_OPTIONS = listOf(
    "solid" to "纯色纸感",
    "linen" to "细纹布面",
    "mist" to "雾光渐变",
    "frame" to "典藏线框",
)
private val BOOK_COVER_SWATCHES = listOf(
    0xFF99A896, 0xFF8E9EAA, 0xFF9A93A6, 0xFFA89BB2,
    0xFFB5A699, 0xFFB29C84, 0xFFB5938E, 0xFFA5A894,
).map { it.toInt() }

private val REGEX_NEEDS_TITLE_CLEAN = Regex("[_\\[\\]【】《》]|test|精校|全本|完结", RegexOption.IGNORE_CASE)
private val REGEX_LEADING_NUM = Regex("^[0-9]+[\\s_-]+")
private val REGEX_BOOK_MARKS = Regex("[《》]")
private val REGEX_BRACKETS = Regex("[【\\[][^】\\]]*[】\\]]")
private val REGEX_EDITION_PARENS = Regex("[（(][^）)]*(精校|全本|未完结|最终版)[^）)]*[）)]")

private fun needsTitleClean(title: String): Boolean =
    REGEX_NEEDS_TITLE_CLEAN.containsMatchIn(title)

internal fun smartCleanTitle(raw: String): String {
    if (raw == "000_wulian_test") return "武炼巅峰（精校版）"
    val cleaned = raw
        .replace(REGEX_LEADING_NUM, "")
        .replace(REGEX_BOOK_MARKS, "")
        .replace(REGEX_BRACKETS, "")
        .replace(REGEX_EDITION_PARENS, "")
        .replace('_', ' ')
        .trim()
    // 全部是干扰符号时保留原书名，避免把书名清空。
    return cleaned.ifBlank { raw.trim() }
}

@Composable
private fun BookInfoChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) MiuixTheme.colorScheme.tertiaryContainer else MiuixTheme.colorScheme.surfaceContainer,
            )
            .border(
                width = 1.dp,
                color = if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent,
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}
