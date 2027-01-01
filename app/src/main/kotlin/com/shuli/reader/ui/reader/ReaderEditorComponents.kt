package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.TablerOutlineIcons
import reader.layout.EditDiff
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 将 Miuix 色板按当前阅读纸张主题重新着色，供设置弹层、随手编辑、全章审阅与保存分流弹层共用。 */
internal fun paperColorScheme(base: Colors, palette: ReaderPalette): Colors {
    val cardSurface = if (palette.isDark) {
        lerp(palette.background, Color.White, 0.055f)
    } else {
        lerp(palette.background, Color.White, 0.58f)
    }
    return base.copy(
        surface = palette.background,
        surfaceContainer = cardSurface,
        surfaceContainerHigh = palette.control,
        onSurface = palette.content,
        onSurfaceVariantSummary = palette.secondary,
        dividerLine = palette.line,
    )
}

/** 计算单段或多段修改的紧凑行内 Diff 条目，用于编辑审阅与随手纠错实时预览。 */
internal data class ParagraphDiffEntry(
    val paragraphNumber: Int,
    val contextBefore: String,
    val oldText: String,
    val newText: String,
    val contextAfter: String,
)

internal fun computeParagraphDiffs(oldFull: String, newFull: String): List<ParagraphDiffEntry> {
    if (oldFull == newFull) return emptyList()
    val oldLines = oldFull.split('\n')
    val newLines = newFull.split('\n')
    if (oldLines.size == newLines.size) {
        val diffs = ArrayList<ParagraphDiffEntry>()
        for (i in oldLines.indices) {
            val o = oldLines[i]
            val n = newLines[i]
            if (o != n) {
                val edit = EditDiff.compute(o, n) ?: continue
                val snip = EditDiff.extractSnippet(o, n, edit, contextChars = 18, maxSnippetChars = 120)
                diffs += ParagraphDiffEntry(
                    paragraphNumber = i + 1,
                    contextBefore = snip.contextBefore,
                    oldText = snip.oldSnippet,
                    newText = snip.newSnippet,
                    contextAfter = snip.contextAfter,
                )
            }
        }
        if (diffs.isNotEmpty()) return diffs
    }
    val edit = EditDiff.compute(oldFull, newFull) ?: return emptyList()
    val snip = EditDiff.extractSnippet(oldFull, newFull, edit, contextChars = 20, maxSnippetChars = 160)
    return listOf(
        ParagraphDiffEntry(
            paragraphNumber = 1,
            contextBefore = snip.contextBefore,
            oldText = snip.oldSnippet,
            newText = snip.newSnippet,
            contextAfter = snip.contextAfter,
        ),
    )
}

/** 统一的行内 Diff 审阅卡片（SayIn 语义红删绿增配色），供「随手纠错」与「编辑模式」共用。 */
@Composable
internal fun InlineDiffReviewCard(
    diffs: List<ParagraphDiffEntry>,
    palette: ReaderPalette,
    modifier: Modifier = Modifier,
    title: String = "修改审阅",
) {
    val delFg = if (palette.isDark) Color(0xFFF5AAA3) else Color(0xFFA14138)
    val delBg = if (palette.isDark) Color(0xFF391512) else Color(0xFFFFECEA)
    val addFg = if (palette.isDark) Color(0xFF8FC9A5) else Color(0xFF37674C)
    val addBg = if (palette.isDark) Color(0xFF102219) else Color(0xFFE0F2E7)
    val cardBg = if (palette.isDark) {
        lerp(palette.background, Color.White, 0.055f)
    } else {
        lerp(palette.background, Color.White, 0.58f)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .border(0.75.dp, palette.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.SemiBold,
                color = palette.content,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "共 ${diffs.size} 处",
                style = MiuixTheme.textStyles.footnote2,
                color = palette.secondary,
            )
        }
        diffs.take(12).forEach { entry ->
            val annotated = buildAnnotatedString {
                if (entry.contextBefore.isNotEmpty()) {
                    withStyle(SpanStyle(color = palette.secondary)) { append(entry.contextBefore) }
                }
                if (entry.oldText.isNotEmpty()) {
                    withStyle(
                        SpanStyle(
                            color = delFg,
                            background = delBg,
                            textDecoration = TextDecoration.LineThrough,
                        ),
                    ) { append(entry.oldText) }
                }
                if (entry.newText.isNotEmpty()) {
                    if (entry.oldText.isNotEmpty()) append(" ")
                    withStyle(
                        SpanStyle(
                            color = addFg,
                            background = addBg,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) { append(entry.newText) }
                }
                if (entry.contextAfter.isNotEmpty()) {
                    withStyle(SpanStyle(color = palette.secondary)) { append(entry.contextAfter) }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (diffs.size > 1) {
                    Text(
                        text = "第 ${entry.paragraphNumber} 段",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
                        color = palette.secondary,
                    )
                }
                Text(
                    text = annotated,
                    style = MiuixTheme.textStyles.body2.copy(lineHeight = 22.sp),
                    color = palette.content,
                )
            }
        }
        if (diffs.size > 12) {
            Text(
                text = "其余 ${diffs.size - 12} 处将在保存后写入修订历史",
                style = MiuixTheme.textStyles.footnote2,
                color = palette.secondary,
            )
        }
    }
}

/**
 * 统一的「保存修改」分流弹层（对齐原型）：
 * 供「随手/选词编辑」与「全章编辑模式」共用，明确二选一：
 * 1. 只保存在书里（仅更新应用内 `.slb`）
 * 2. 同时写回原文件（若已关联外部 TXT）
 */
@Composable
internal fun SaveChangesSheet(
    show: Boolean,
    palette: ReaderPalette,
    changeCount: Int,
    delta: Int,
    hasLinkedSource: Boolean,
    defaultSyncToSource: Boolean,
    onSaveAppOnly: () -> Unit,
    onSaveAndSync: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val baseScheme = MiuixTheme.colorScheme
    val effectiveScheme = remember(baseScheme, palette) { paperColorScheme(baseScheme, palette) }
    val summaryLabel = buildString {
        append("共 $changeCount 处修改")
        if (delta > 0) append(" · +$delta 字")
        else if (delta < 0) append(" · $delta 字")
    }

    OverlayBottomSheet(
        show = show,
        title = "保存修改",
        backgroundColor = palette.background,
        onDismissRequest = onDismissRequest,
    ) {
        MiuixTheme(colors = effectiveScheme) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = summaryLabel,
                    style = MiuixTheme.textStyles.footnote1,
                    color = palette.secondary,
                )
                SaveChoiceRow(
                    title = "只保存在书里",
                    summary = "仅在本应用内生效，原 TXT 文件不会改动",
                    recommended = !defaultSyncToSource || !hasLinkedSource,
                    enabled = true,
                    palette = palette,
                    onClick = onSaveAppOnly,
                )
                SaveChoiceRow(
                    title = "同时写回原文件",
                    summary = if (hasLinkedSource) {
                        "先完成应用内保存，再安全同步至已关联的原 TXT"
                    } else {
                        "本书未关联外部可写 TXT 文件"
                    },
                    recommended = defaultSyncToSource && hasLinkedSource,
                    enabled = hasLinkedSource,
                    palette = palette,
                    onClick = onSaveAndSync,
                )
                Spacer(Modifier.height(2.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onDismissRequest)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "继续编辑",
                        style = MiuixTheme.textStyles.body2,
                        color = palette.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SaveChoiceRow(
    title: String,
    summary: String,
    recommended: Boolean,
    enabled: Boolean,
    palette: ReaderPalette,
    onClick: () -> Unit,
) {
    val accent = MiuixTheme.colorScheme.primary
    val bg = when {
        !enabled -> palette.control.copy(alpha = 0.45f)
        recommended -> accent.copy(alpha = if (palette.isDark) 0.16f else 0.08f)
        else -> if (palette.isDark) lerp(palette.background, Color.White, 0.055f) else lerp(palette.background, Color.White, 0.58f)
    }
    val borderColor = if (recommended && enabled) accent.copy(alpha = 0.42f) else palette.line

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (recommended && enabled) 1.25.dp else 0.75.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) palette.content else palette.secondary.copy(alpha = 0.6f),
                )
                if (recommended && enabled) {
                    Text(
                        text = "推荐",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = summary,
                style = MiuixTheme.textStyles.footnote2,
                color = palette.secondary.copy(alpha = if (enabled) 1f else 0.65f),
            )
        }
        if (recommended && enabled) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = TablerOutlineIcons.Check,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
