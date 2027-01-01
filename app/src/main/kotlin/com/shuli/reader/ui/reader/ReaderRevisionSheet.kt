package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.ChapterRevision
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DiffDelBgLight = Color(0xFFFEE2E2)
private val DiffDelFgLight = Color(0xFFB91C1C)
private val DiffAddBgLight = Color(0xFFDCFCE7)
private val DiffAddFgLight = Color(0xFF15803D)
private val DiffDelBgDark = Color(0xFF451A1A)
private val DiffDelFgDark = Color(0xFFFCA5A5)
private val DiffAddBgDark = Color(0xFF143521)
private val DiffAddFgDark = Color(0xFF86EFAC)

/** 修订历史底部弹窗（红删绿增内联 Diff 卡片 + 一键还原原文）。 */
@Composable
fun RevisionHistorySheet(
    show: Boolean,
    title: String,
    revisions: List<ChapterRevision>,
    hasOriginalSnapshot: Boolean,
    onRequestRevert: (() -> Unit)?,
    onDismissRequest: () -> Unit,
    onJumpToChapter: ((Int) -> Unit)? = null,
) {
    OverlayBottomSheet(
        show = show,
        title = title,
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
        ) {
            if (hasOriginalSnapshot && onRequestRevert != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已保留首次编辑前的原文快照",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "一键还原原文",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.tertiaryContainer)
                            .clickable(onClick = onRequestRevert)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            if (revisions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .padding(vertical = 28.dp, horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "暂无修订记录。修改保存后会自动生成精确 Diff 历史。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        count = revisions.size,
                        key = { revisions[it].id },
                        contentType = { "revision" },
                    ) { pos ->
                        val rev = revisions[pos]
                        RevisionDiffCard(
                            rev = rev,
                            onClick = onJumpToChapter?.let { cb -> { cb(rev.chapterIndex) } },
                        )
                    }
                }
            }
        }
    }
}

private val localRevisionTimeFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
}

@Composable
private fun RevisionDiffCard(
    rev: ChapterRevision,
    onClick: (() -> Unit)?,
) {
    val isDark = MiuixTheme.colorScheme.surface.let { (it.red + it.green + it.blue) / 3f < 0.5f }
    val delBg = if (isDark) DiffDelBgDark else DiffDelBgLight
    val delFg = if (isDark) DiffDelFgDark else DiffDelFgLight
    val addBg = if (isDark) DiffAddBgDark else DiffAddBgLight
    val addFg = if (isDark) DiffAddFgDark else DiffAddFgLight

    val sourceLabel = when (rev.source) {
        "quick" -> "段内纠错"
        "replace_all" -> "全书替换"
        "revert" -> "还原原文"
        else -> "整章编辑"
    }
    val timeStr = remember(rev.timestamp) {
        localRevisionTimeFmt.get()!!.format(Date(rev.timestamp))
    }
    val deltaLabel = when {
        rev.delta > 0 -> "+${rev.delta} 字"
        rev.delta < 0 -> "${rev.delta} 字"
        else -> "等长"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MiuixTheme.colorScheme.tertiaryContainer)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = sourceLabel,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
            Text(
                text = timeStr,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = deltaLabel,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        if (onClick != null) {
            Text(
                text = rev.chapterTitle,
                style = MiuixTheme.textStyles.footnote2,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val diffText = remember(rev, isDark) {
            buildAnnotatedString {
                if (rev.contextBefore.isNotEmpty()) {
                    withStyle(SpanStyle(color = Color.Gray)) { append(rev.contextBefore) }
                }
                if (rev.oldSnippet.isNotEmpty()) {
                    withStyle(
                        SpanStyle(
                            background = delBg,
                            color = delFg,
                            textDecoration = TextDecoration.LineThrough,
                        ),
                    ) {
                        append(rev.oldSnippet)
                    }
                }
                if (rev.newSnippet.isNotEmpty()) {
                    withStyle(
                        SpanStyle(
                            background = addBg,
                            color = addFg,
                            fontWeight = FontWeight.Medium,
                        ),
                    ) {
                        append(rev.newSnippet)
                    }
                }
                if (rev.contextAfter.isNotEmpty()) {
                    withStyle(SpanStyle(color = Color.Gray)) { append(rev.contextAfter) }
                }
            }
        }
        Text(
            text = diffText,
            style = MiuixTheme.textStyles.body2.copy(lineHeight = 20.sp),
        )
    }
}
