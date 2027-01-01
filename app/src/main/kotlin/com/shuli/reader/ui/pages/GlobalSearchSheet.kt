package com.shuli.reader.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.BookRepository
import kotlinx.coroutines.delay
import reader.layout.GlobalSearchHit
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 跨书全文检索底部弹窗：顺序扫描全书架 `.slb` 缓存，命中直接跳转到对应书籍、章节与字符偏移。
 */
@Composable
fun GlobalSearchSheet(
    show: Boolean,
    initialQuery: String,
    repository: BookRepository,
    hiddenGroupIds: Set<String>,
    includeHidden: Boolean,
    onJumpToHit: (bookId: String, chapterIndex: Int, charOffset: Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val queryState = rememberTextFieldState(initialQuery)
    var results by remember { mutableStateOf<List<GlobalSearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var activeQuery by remember { mutableStateOf("") }

    LaunchedEffect(show, initialQuery) {
        if (show && initialQuery.isNotBlank() && queryState.text.isEmpty()) {
            queryState.edit { replace(0, length, initialQuery) }
        }
    }

    val currentText = queryState.text.toString().trim()
    LaunchedEffect(show, currentText, includeHidden) {
        if (!show) return@LaunchedEffect
        if (currentText.isEmpty()) {
            results = emptyList()
            activeQuery = ""
            searching = false
            return@LaunchedEffect
        }
        delay(280)
        searching = true
        activeQuery = currentText
        var cancelled = false
        try {
            results = repository.searchAllBooks(
                query = currentText,
                hiddenGroupIds = hiddenGroupIds,
                includeHidden = includeHidden,
                isCancelled = { cancelled },
            )
        } finally {
            cancelled = true
            searching = false
        }
    }

    OverlayBottomSheet(
        show = show,
        title = "跨书全文检索",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    state = queryState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body2.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                    decorator = { inner ->
                        if (queryState.text.isEmpty()) {
                            Text(
                                text = "输入人物名、招式或任意正文片段…",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        inner()
                    },
                )
            }

            Text(
                text = when {
                    currentText.isEmpty() -> "支持在全部本地书籍的正文中快速检索"
                    searching -> "正在检索「$activeQuery」…"
                    results.isEmpty() -> "未找到包含「$activeQuery」的片段"
                    else -> "找到 ${results.size} 条匹配（点击直达对应段落）"
                },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            if (results.isNotEmpty()) {
                val primary = MiuixTheme.colorScheme.primary
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        items(
                            items = results,
                            key = { "${it.bookId}_${it.hit.chapterIndex}_${it.hit.charOffset}" },
                            contentType = { "hit" },
                        ) { item ->
                            val hit = item.hit
                            val annotated = remember(hit.snippet, hit.highlightStart, hit.matchLength, primary) {
                                buildAnnotatedString {
                                    append(hit.snippet)
                                    val s = hit.highlightStart.coerceIn(0, hit.snippet.length)
                                    val e = (s + hit.matchLength).coerceIn(s, hit.snippet.length)
                                    if (e > s) {
                                        addStyle(SpanStyle(color = primary, fontWeight = FontWeight.SemiBold), s, e)
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onJumpToHit(item.bookId, hit.chapterIndex, hit.charOffset)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = item.bookTitle,
                                        style = MiuixTheme.textStyles.footnote1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = hit.chapterTitle,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                                Text(
                                    text = annotated,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                color = MiuixTheme.colorScheme.dividerLine,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}
