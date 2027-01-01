package com.shuli.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.DotsVertical
import com.iconkit.tabler.outline.Edit
import com.iconkit.tabler.outline.Headphones
import com.iconkit.tabler.outline.ListDetails
import com.iconkit.tabler.outline.Menu2
import com.iconkit.tabler.outline.Moon
import com.iconkit.tabler.outline.PlayerPlay
import com.iconkit.tabler.outline.Settings
import com.iconkit.tabler.outline.Sparkles
import com.iconkit.tabler.outline.Sun
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.ProgressDisplayMode
import com.shuli.reader.data.ReaderSettings
import reader.layout.BookPageCounts
import reader.layout.ProgressMath
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ReaderOverlayBottomBar(
    palette: ReaderPalette,
    chromeBarColor: Color,
    barDividerColor: Color,
    barChipTint: Color,
    settings: ReaderSettings,
    chapterIndex: Int,
    chapterCount: Int,
    chapterPageIndex: Int,
    chapterPageCount: Int,
    bookPageCounts: BookPageCounts?,
    estimatedBookPages: Int,
    progressRatio: Float,
    onSeekRatio: (Float) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onOpenToc: () -> Unit,
    onToggleNight: () -> Unit,
    onFullEdit: () -> Unit,
    onQuickEdit: () -> Unit,
    onStartTts: () -> Unit,
    onOpenCleanup: () -> Unit,
    onOpenSettings: () -> Unit,
    onFontSizeStep: (Float) -> Unit,
    autoReadRunning: Boolean = false,
    onToggleAutoRead: () -> Unit = {},
    seekPreview: ReaderJumpPreview? = null,
    onSeekStart: (Float) -> Unit = {},
    onSeekPreview: (Float) -> Unit = {},
    onSeekCancel: () -> Unit = {},
    canJumpBack: Boolean = false,
    onJumpBack: () -> Unit = {},
) {
    var draggingSeek by remember { mutableStateOf(false) }
    var draftRatio by remember { mutableFloatStateOf(progressRatio) }
    var showMorePanel by remember { mutableStateOf(false) }
    LaunchedEffect(progressRatio, draggingSeek) {
        if (!draggingSeek) draftRatio = progressRatio
    }

    val activeRatio = if (draggingSeek) draftRatio else progressRatio
    val progressLabel = when (settings.progressDisplayMode) {
        ProgressDisplayMode.ChapterAndPercent ->
            "${chapterPageIndex + 1}/$chapterPageCount · ${ProgressMath.formatPercent(progressRatio)}"
        ProgressDisplayMode.ChapterOnly -> "${chapterPageIndex + 1}/$chapterPageCount"
        ProgressDisplayMode.PercentOnly -> ProgressMath.formatPercent(progressRatio)
        ProgressDisplayMode.BookPagesAndPercent -> when {
            bookPageCounts != null ->
                "${bookPageCounts.globalPage(chapterIndex, chapterPageIndex)}/${bookPageCounts.totalPages} · ${ProgressMath.formatPercent(progressRatio)}"
            estimatedBookPages > 0 ->
                "~${(progressRatio * estimatedBookPages).toInt().coerceAtLeast(1)}/$estimatedBookPages · ${ProgressMath.formatPercent(progressRatio)}"
            else -> "${chapterPageIndex + 1}/$chapterPageCount · ${ProgressMath.formatPercent(progressRatio)}"
        }
    }

    val sliderActive = if (palette.isDark) Color.White.copy(alpha = 0.72f) else palette.content.copy(alpha = 0.76f)
    val sliderInactive = if (palette.isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.12f)
    val sliderThumb = if (palette.isDark) Color(0xFF424242) else Color.White
    val sliderThumbBorder = if (palette.isDark) Color(0xFF9E9E9E) else palette.content.copy(alpha = 0.45f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = draggingSeek,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(120)),
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = 12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(chromeBarColor.copy(alpha = 0.96f))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Column {
                    val shownRatio = seekPreview?.ratio ?: draftRatio.toDouble()
                    val previewTitle = seekPreview?.target?.chapterTitle?.takeIf { it.isNotBlank() }
                    val heading = buildString {
                        append("全书进度 ")
                        append(ProgressMath.formatPercent(shownRatio.toFloat()))
                        if (previewTitle != null && seekPreview != null) {
                            append(" · 第")
                            append(seekPreview.target.chapterIndex + 1)
                            append("章 ")
                            append(previewTitle)
                        }
                    }
                    Text(
                        text = heading,
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = palette.content,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("reader-jump-preview"),
                    )
                    val previewContext = seekPreview?.target?.context
                    if (!previewContext.isNullOrBlank()) {
                        Text(
                            text = previewContext,
                            style = MiuixTheme.textStyles.footnote2,
                            color = palette.secondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("reader-jump-preview-context"),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(chromeBarColor)
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(thickness = 1.dp, color = barDividerColor)

            AnimatedVisibility(visible = showMorePanel) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(barChipTint)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "A−",
                                style = MiuixTheme.textStyles.body2,
                                color = palette.content,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable { onFontSizeStep(-1f) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                            Text(
                                text = "${settings.fontSizeSp.toInt()}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = palette.secondary,
                                modifier = Modifier.padding(horizontal = 2.dp),
                            )
                            Text(
                                text = "A+",
                                style = MiuixTheme.textStyles.body2,
                                color = palette.content,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable { onFontSizeStep(1f) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        val autoBg = if (autoReadRunning) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f) else barChipTint
                        val autoFg = if (autoReadRunning) MiuixTheme.colorScheme.primary else palette.content
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(autoBg)
                                .clickable {
                                    showMorePanel = false
                                    onToggleAutoRead()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = TablerOutlineIcons.PlayerPlay,
                                contentDescription = "自动阅读",
                                tint = autoFg,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = if (autoReadRunning) "退出自动" else "自动",
                                style = MiuixTheme.textStyles.footnote2,
                                fontWeight = if (autoReadRunning) FontWeight.SemiBold else FontWeight.Medium,
                                color = autoFg,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = progressLabel,
                            style = MiuixTheme.textStyles.footnote2,
                            color = palette.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("reader-progress-label"),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BottomMoreChip(
                            label = "纠错",
                            icon = TablerOutlineIcons.Edit,
                            palette = palette,
                            chipTint = barChipTint,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showMorePanel = false
                                onQuickEdit()
                            },
                        )
                        BottomMoreChip(
                            label = "编辑",
                            icon = TablerOutlineIcons.ListDetails,
                            palette = palette,
                            chipTint = barChipTint,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showMorePanel = false
                                onFullEdit()
                            },
                        )
                        BottomMoreChip(
                            label = "听书",
                            icon = TablerOutlineIcons.Headphones,
                            palette = palette,
                            chipTint = barChipTint,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showMorePanel = false
                                onStartTts()
                            },
                        )
                        BottomMoreChip(
                            label = "净化",
                            icon = TablerOutlineIcons.Sparkles,
                            palette = palette,
                            chipTint = barChipTint,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showMorePanel = false
                                onOpenCleanup()
                            },
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = barDividerColor.copy(alpha = 0.6f))
                }
            }

            AnimatedVisibility(visible = canJumpBack) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "返回原句",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onJumpBack)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("reader-jump-back"),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "上一章",
                    style = MiuixTheme.textStyles.body2,
                    color = if (chapterIndex > 0) palette.content else palette.secondary.copy(alpha = 0.5f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = chapterIndex > 0, onClick = onPrevChapter)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
                SlimSlider(
                    value = activeRatio,
                    range = 0f..1f,
                    steps = 0,
                    activeColor = sliderActive,
                    inactiveColor = sliderInactive,
                    thumbColor = sliderThumb,
                    thumbBorderColor = sliderThumbBorder,
                    trackHeightDp = 3f,
                    onDragStart = {
                        draggingSeek = true
                        onSeekStart(draftRatio)
                    },
                    onDragEnd = {
                        draggingSeek = false
                        onSeekRatio(draftRatio)
                    },
                    onDragCancel = {
                        draggingSeek = false
                        onSeekCancel()
                    },
                    onValueChange = {
                        draftRatio = it
                        onSeekPreview(it)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                        .testTag("reader-progress-slider"),
                )
                Text(
                    text = "下一章",
                    style = MiuixTheme.textStyles.body2,
                    color = if (chapterIndex < chapterCount - 1) palette.content else palette.secondary.copy(alpha = 0.5f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = chapterIndex < chapterCount - 1, onClick = onNextChapter)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(top = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BottomNavItem(
                    icon = TablerOutlineIcons.Menu2,
                    label = "目录",
                    tint = palette.content,
                    secondaryTint = palette.secondary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        showMorePanel = false
                        onOpenToc()
                    },
                )
                BottomNavItem(
                    icon = if (palette.isDark) TablerOutlineIcons.Sun else TablerOutlineIcons.Moon,
                    label = if (palette.isDark) "日间" else "夜间",
                    tint = palette.content,
                    secondaryTint = palette.secondary,
                    modifier = Modifier.weight(1f),
                    onClick = onToggleNight,
                )
                BottomNavItem(
                    icon = TablerOutlineIcons.Settings,
                    label = "设置",
                    tint = palette.content,
                    secondaryTint = palette.secondary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        showMorePanel = false
                        onOpenSettings()
                    },
                )
                BottomNavItem(
                    icon = TablerOutlineIcons.DotsVertical,
                    label = "更多",
                    tint = if (showMorePanel) MiuixTheme.colorScheme.primary else palette.content,
                    secondaryTint = if (showMorePanel) MiuixTheme.colorScheme.primary else palette.secondary,
                    modifier = Modifier.weight(1f),
                    onClick = { showMorePanel = !showMorePanel },
                )
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    icon: ImageVector,
    label: String,
    tint: Color,
    secondaryTint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            color = secondaryTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun BottomMoreChip(
    label: String,
    icon: ImageVector,
    palette: ReaderPalette,
    chipTint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(chipTint)
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp, horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = palette.content,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = palette.content,
            maxLines = 1,
        )
    }
}
