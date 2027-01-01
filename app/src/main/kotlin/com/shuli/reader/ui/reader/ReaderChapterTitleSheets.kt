package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

@Composable
internal fun BatchCompleteTitlesSheet(
    show: Boolean,
    chapterFile: ChapterFile,
    indices: List<Int>,
    palette: ReaderPalette,
    onApply: (Map<Int, String>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val suggestions by produceState(initialValue = emptyList<Pair<Int, String>>(), show, chapterFile, indices) {
        if (!show || indices.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            indices.take(80).mapNotNull { idx ->
                val cur = runCatching { chapterFile.title(idx) }.getOrDefault("第 ${idx + 1} 章")
                val chars = runCatching { chapterFile.readChapter(idx) }.getOrNull() ?: return@mapNotNull null
                val sub = ChapterTitleHelper.suggestSubtitleFromBody(String(chars), chapterFile.hasHeading(idx))
                    ?: return@mapNotNull null
                idx to ChapterTitleHelper.buildCompletedTitle(cur, sub)
            }
        }
    }
    var checked by remember(suggestions) { mutableStateOf(suggestions.map { it.first }.toSet()) }
    val baseScheme = MiuixTheme.colorScheme
    val effectiveScheme = remember(baseScheme, palette) { paperColorScheme(baseScheme, palette) }

    OverlayBottomSheet(
        show = show,
        title = "补全章节名",
        backgroundColor = palette.background,
        onDismissRequest = onDismissRequest,
    ) {
        MiuixTheme(colors = effectiveScheme) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "名称取自各章开头第一行正文，可逐条取消勾选",
                    style = MiuixTheme.textStyles.footnote2,
                    color = palette.secondary,
                )
                if (suggestions.isEmpty()) {
                    Text(
                        text = "未提取到可用的正文标题建议",
                        style = MiuixTheme.textStyles.body2,
                        color = palette.secondary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        suggestions.forEach { (idx, suggested) ->
                            val isOn = idx in checked
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        checked = if (isOn) checked - idx else checked + idx
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(checked = isOn, onCheckedChange = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = suggested,
                                        style = MiuixTheme.textStyles.body2,
                                        color = palette.content,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                    TextButton(
                        text = "一键补全 ${checked.size} 章",
                        enabled = checked.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            onApply(suggestions.filter { it.first in checked }.toMap())
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
internal fun EditSingleChapterSheet(
    chapterIndex: Int?,
    chapterFile: ChapterFile,
    palette: ReaderPalette,
    onJump: (Int) -> Unit,
    onSaveTitle: (Int, String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val curTitle = remember(chapterIndex, chapterFile) {
        if (chapterIndex == null) "" else runCatching { chapterFile.title(chapterIndex) }.getOrDefault("第 ${chapterIndex + 1} 章")
    }
    val titleState = rememberTextFieldState(curTitle)
    LaunchedEffect(chapterIndex, curTitle) {
        if (titleState.text.toString() != curTitle) titleState.setTextAndPlaceCursorAtEnd(curTitle)
    }
    val suggested by produceState<String?>(initialValue = null, chapterIndex, chapterFile) {
        val idx = chapterIndex ?: return@produceState
        value = withContext(Dispatchers.IO) {
            val chars = runCatching { chapterFile.readChapter(idx) }.getOrNull() ?: return@withContext null
            ChapterTitleHelper.suggestSubtitleFromBody(String(chars), chapterFile.hasHeading(idx))
        }
    }
    val baseScheme = MiuixTheme.colorScheme
    val effectiveScheme = remember(baseScheme, palette) { paperColorScheme(baseScheme, palette) }

    OverlayBottomSheet(
        show = chapterIndex != null,
        title = if (chapterIndex != null) "编辑第 ${chapterIndex + 1} 章" else "编辑章节",
        backgroundColor = palette.background,
        onDismissRequest = onDismissRequest,
    ) {
        if (chapterIndex != null) {
            MiuixTheme(colors = effectiveScheme) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .border(0.75.dp, palette.line, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                    ) {
                        BasicTextField(
                            state = titleState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = MiuixTheme.textStyles.body1.copy(color = palette.content),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (!suggested.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "建议：$suggested",
                                style = MiuixTheme.textStyles.footnote2,
                                color = palette.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            EditorPillAction(
                                label = "取自正文开头",
                                enabled = true,
                                fg = MiuixTheme.colorScheme.primary,
                                bg = MiuixTheme.colorScheme.primary.copy(alpha = 0.14f),
                                verticalPad = 5,
                                onClick = {
                                    val filled = ChapterTitleHelper.buildCompletedTitle(titleState.text.toString(), suggested!!)
                                    titleState.setTextAndPlaceCursorAtEnd(filled)
                                },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(
                            text = "定位阅读",
                            onClick = { onJump(chapterIndex) },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = "保存标题",
                            enabled = titleState.text.isNotBlank(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { onSaveTitle(chapterIndex, titleState.text.toString()) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
