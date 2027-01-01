package com.shuli.reader.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.BookProgressStat
import com.shuli.reader.data.DailyReadingStat
import com.shuli.reader.data.LibraryStatsOverview
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ReadingStatsDemo
import com.shuli.reader.data.ReadingStatsSnapshot
import com.shuli.reader.data.ReadingStatsStore
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

@Composable
internal fun HeatmapCard(
    days90: List<DailyReadingStat>,
    selectedDateKey: String?,
    isDark: Boolean,
    onSelectDay: (DailyReadingStat) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val hScroll = rememberScrollState()
    val weeks = remember(days90) { buildHeatmapWeeks(days90) }
    val selectedDay = remember(days90, selectedDateKey) {
        days90.firstOrNull { it.dateKey == selectedDateKey } ?: days90.lastOrNull()
    }
    // 自动滚到最新一列（右侧），打开即看到最近几周的阅读热度
    LaunchedEffect(weeks.size) {
        hScroll.scrollTo(hScroll.maxValue)
    }

    val cellSize = 14.dp
    val cellGap = 3.5.dp
    val colWidth = cellSize + cellGap
    val outlineColor = if (isDark) Color(0xFF93C1FF) else Color(0xFF1F75DB)

    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "90 天阅读热力图",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "少",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    for (lv in 0..4) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(heatColor(lv, isDark)),
                        )
                    }
                    Text(
                        text = "多",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                // 左侧星期标尺
                Column(
                    modifier = Modifier.padding(top = 18.dp, end = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(cellGap),
                ) {
                    for (row in 0 until 7) {
                        Box(
                            modifier = Modifier.height(cellSize),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = HEATMAP_WEEK_AXIS[row],
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }

                // 可横滑周矩阵（列 = 周，行 = 周一..周日）
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(hScroll),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val monthLabels = remember(weeks) {
                        var lastMonth = -1
                        weeks.map { col ->
                            val firstInCol = col.firstOrNull { it != null }
                            val showMonth = firstInCol != null &&
                                (lastMonth == -1 || firstInCol.month != lastMonth) &&
                                firstInCol.dayOfMonth <= 14
                            if (showMonth) {
                                lastMonth = firstInCol.month
                                "${firstInCol.month}月"
                            } else {
                                if (firstInCol != null && lastMonth == -1) lastMonth = firstInCol.month
                                ""
                            }
                        }
                    }
                    // 月份标签行
                    Row(horizontalArrangement = Arrangement.spacedBy(cellGap)) {
                        monthLabels.forEach { label ->
                            Box(
                                modifier = Modifier
                                    .width(cellSize)
                                    .height(14.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (label.isNotEmpty()) {
                                    Text(
                                        text = label,
                                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.width(colWidth * 2.2f),
                                    )
                                }
                            }
                        }
                    }

                    // 7 × N 热力格
                    Row(horizontalArrangement = Arrangement.spacedBy(cellGap)) {
                        weeks.forEach { col ->
                            Column(verticalArrangement = Arrangement.spacedBy(cellGap)) {
                                for (row in 0 until 7) {
                                    val cell = col[row]
                                    if (cell == null) {
                                        Spacer(Modifier.size(cellSize))
                                    } else {
                                        val isSelected = cell.dateKey == selectedDay?.dateKey
                                        Box(
                                            modifier = Modifier
                                                .size(cellSize)
                                                .clip(RoundedCornerShape(3.5.dp))
                                                .background(heatColor(cell.level, isDark))
                                                .then(
                                                    if (isSelected) {
                                                        Modifier.border(
                                                            1.6.dp,
                                                            outlineColor,
                                                            RoundedCornerShape(3.5.dp),
                                                        )
                                                    } else Modifier,
                                                )
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onSelectDay(cell)
                                                },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 点选日期详情条
            AnimatedContent(
                targetState = selectedDay,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "heatmap_selected_day",
            ) { day ->
                if (day != null) {
                    val weekday = WEEKDAY_SHORT.getOrElse(day.dayOfWeek) { "" }
                    val detailBg = if (isDark) Color(0xFF2B2B2B) else Color(0xFFF5F6F8)
                    val badgeColor = heatColor(day.level.coerceAtLeast(1), isDark)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(detailBg)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (day.level == 0) heatColor(0, isDark) else badgeColor),
                            )
                            Text(
                                text = "${day.dateKey} $weekday",
                                style = tabularStyle(MiuixTheme.textStyles.footnote1),
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = intensityLabel(day.level),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            text = if (day.seconds > 0L) {
                                "${ReadingStatsStore.formatDuration(day.seconds)} · ${ReadingStatsStore.formatChars(day.chars)}"
                            } else {
                                "当日无记录"
                            },
                            style = tabularStyle(MiuixTheme.textStyles.footnote2),
                            fontWeight = FontWeight.Medium,
                            color = if (day.seconds > 0L) {
                                MiuixTheme.colorScheme.onSurface
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun buildHeatmapWeeks(days90: List<DailyReadingStat>): List<Array<DailyReadingStat?>> {
    if (days90.isEmpty()) return emptyList()
    val result = mutableListOf<Array<DailyReadingStat?>>()
    var currentWeek = arrayOfNulls<DailyReadingStat>(7)
    days90.forEach { day ->
        val row = (day.dayOfWeek - 1).coerceIn(0, 6)
        if (row == 0 && currentWeek.any { it != null }) {
            result.add(currentWeek)
            currentWeek = arrayOfNulls(7)
        }
        currentWeek[row] = day
    }
    if (currentWeek.any { it != null }) result.add(currentWeek)
    return result
}

@Composable
internal fun Last7DaysChartCard(
    stats: ReadingStatsSnapshot,
    isDark: Boolean,
) {
    if (stats.last7Days.isEmpty()) return
    val maxSec = (stats.last7Days.maxOfOrNull { it.seconds } ?: 0L).coerceAtLeast(60L)
    val peakDay = stats.last7Days.maxByOrNull { it.seconds }
    val activeBar = if (isDark) Color(0xFF4B94EE) else Color(0xFF1F75DB)
    val todayBar = if (isDark) Color(0xFF7CB4FA) else Color(0xFF125FB8)
    val emptyBar = if (isDark) Color(0xFF2E2E2E) else Color(0xFFECEEF2)

    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "近 7 天阅读趋势",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                val peakText = if (peakDay != null && peakDay.seconds > 0L) {
                    "峰值 ${ReadingStatsStore.formatDuration(peakDay.seconds)}"
                } else {
                    "暂无记录"
                }
                Text(
                    text = peakText,
                    style = tabularStyle(MiuixTheme.textStyles.footnote2),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(106.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                stats.last7Days.forEach { d ->
                    val isToday = d.label == "今天"
                    val isPeak = d.seconds > 0L && d.dateKey == peakDay?.dateKey
                    val ratio = if (d.seconds > 0L) {
                        (d.seconds.toFloat() / maxSec).coerceIn(0.10f, 1f)
                    } else 0.06f
                    val minsText = when {
                        d.seconds <= 0L -> ""
                        d.seconds < 60L -> "${d.seconds}s"
                        else -> "${d.seconds / 60L}m"
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Text(
                            text = minsText,
                            style = tabularStyle(MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp)),
                            fontWeight = if (isPeak || isToday) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isPeak || isToday) {
                                MiuixTheme.colorScheme.onSurface
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.56f)
                                .height((64f * ratio).dp)
                                .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                .background(
                                    when {
                                        d.seconds <= 0L -> emptyBar
                                        isToday -> todayBar
                                        else -> activeBar
                                    },
                                ),
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = d.label,
                            style = tabularStyle(MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp)),
                            fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isToday) {
                                MiuixTheme.colorScheme.onSurface
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryOverviewCard(
    overview: LibraryStatsOverview,
    isDemo: Boolean,
    isDark: Boolean,
) {
    val readingColor = if (isDark) Color(0xFF60A0F5) else Color(0xFF1F75DB)
    val finishedColor = if (isDark) Color(0xFF64AE82) else Color(0xFF509B71)
    val unreadColor = if (isDark) Color(0xFF525252) else Color(0xFFD4D4D8)

    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (isDemo) "演示馆藏分布" else "本地馆藏分布",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${overview.totalBooks} 本 · ${ReadingStatsStore.formatChars(overview.totalLibraryChars)}",
                    style = tabularStyle(MiuixTheme.textStyles.footnote2),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            if (overview.totalBooks > 0) {
                // 水平分段比例条（零值不绘制）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (isDark) Color(0xFF2B2B2B) else Color(0xFFF0F0F2)),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (overview.readingCount > 0) {
                        Box(
                            modifier = Modifier
                                .weight(overview.readingCount.toFloat())
                                .fillMaxHeight()
                                .background(readingColor),
                        )
                    }
                    if (overview.finishedCount > 0) {
                        Box(
                            modifier = Modifier
                                .weight(overview.finishedCount.toFloat())
                                .fillMaxHeight()
                                .background(finishedColor),
                        )
                    }
                    if (overview.unreadCount > 0) {
                        Box(
                            modifier = Modifier
                                .weight(overview.unreadCount.toFloat())
                                .fillMaxHeight()
                                .background(unreadColor),
                        )
                    }
                }

                // 图例（必须带名称与数量）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LegendItem(color = readingColor, label = "在读", count = overview.readingCount)
                        LegendItem(color = finishedColor, label = "已读完", count = overview.finishedCount)
                        LegendItem(color = unreadColor, label = "未开始", count = overview.unreadCount)
                    }
                    if (overview.revisedBooksCount > 0) {
                        Text(
                            text = "已修订 ${overview.revisedBooksCount} 本",
                            style = tabularStyle(MiuixTheme.textStyles.footnote2),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                if (overview.topBooks.isNotEmpty()) {
                    HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f))
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        overview.topBooks.forEach { book ->
                            BookProgressRow(book = book, barColor = readingColor, isDark = isDark)
                        }
                    }
                }
            } else {
                Text(
                    text = "书架暂无书籍，导入 TXT 小说后这里会显示馆藏分布与阅读进度。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun LegendItem(
    color: Color,
    label: String,
    count: Int,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = "$label $count",
            style = tabularStyle(MiuixTheme.textStyles.footnote2),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun BookProgressRow(
    book: BookProgressStat,
    barColor: Color,
    isDark: Boolean,
) {
    val pct = (book.progress * 100f).toInt().coerceIn(0, 100)
    val trackColor = if (isDark) Color(0xFF2B2B2B) else Color(0xFFECEEF2)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = book.title,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = String.format(Locale.ROOT, "%s · %d%%", book.chapterLabel, pct),
                style = tabularStyle(MiuixTheme.textStyles.footnote2),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(trackColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(book.progress.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(barColor),
            )
        }
    }
}
