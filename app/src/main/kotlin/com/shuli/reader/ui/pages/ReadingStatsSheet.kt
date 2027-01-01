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

internal val WEEKDAY_SHORT = arrayOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
internal val HEATMAP_WEEK_AXIS = arrayOf("一", "", "三", "", "五", "", "日")

internal fun heatColor(level: Int, isDark: Boolean): Color = if (isDark) {
    when (level) {
        0 -> Color(0xFF2B2B2B)
        1 -> Color(0xFF1A3150)
        2 -> Color(0xFF1F4E8A)
        3 -> Color(0xFF2A6FC4)
        else -> Color(0xFF4B94EE)
    }
} else {
    when (level) {
        0 -> Color(0xFFEEEEEE)
        1 -> Color(0xFFDCEBFF)
        2 -> Color(0xFF9CC4F7)
        3 -> Color(0xFF4D93EC)
        else -> Color(0xFF1F75DB)
    }
}

internal fun intensityLabel(level: Int): String = when (level) {
    0 -> "未阅读"
    1 -> "轻读"
    2 -> "专注"
    3 -> "沉浸"
    else -> "长读"
}

internal fun tabularStyle(base: TextStyle): TextStyle = base.copy(fontFeatureSettings = "tnum")


/**
 * 阅读统计详情弹窗：
 * - 顶部提供「真实数据 / 演示数据」只读切换（绝不写入或覆盖真实统计）；
 * - 2×2 核心指标（今日 / 近 7 天 / 累计时长 / 累计字数）；
 * - 连续阅读与活跃天数条；
 * - 可交互 90 天阅读热力图（点选格子查看当日时长、字数与强度）；
 * - 近 7 天阅读时长柱状图；
 * - 馆藏结构比例条与 Top 3 进度书单。
 */
@Composable
internal fun ReadingStatsSheet(
    show: Boolean,
    stats: ReadingStatsSnapshot,
    books: List<LocalBook>,
    onDismissRequest: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    // 真实活跃天数少于 3 天时默认展示只读演示数据，方便立即体验热力图与趋势
    var sourceIndex by remember(show) {
        mutableIntStateOf(if (stats.activeDays90 < 3) 1 else 0)
    }
    val demoStats = remember(show, sourceIndex) {
        if (show && sourceIndex == 1) ReadingStatsDemo.buildSnapshot() else null
    }
    val demoLibrary = remember(sourceIndex) {
        if (sourceIndex == 1) ReadingStatsDemo.buildLibraryOverview() else null
    }
    val realLibrary = remember(show, books) {
        if (show) ReadingStatsStore.buildLibraryOverview(books) else LibraryStatsOverview()
    }

    val activeStats = if (sourceIndex == 1 && demoStats != null) demoStats else stats
    val activeLibrary = if (sourceIndex == 1 && demoLibrary != null) demoLibrary else realLibrary

    var selectedDateKey by remember(sourceIndex, activeStats.days90) {
        val defaultDay = activeStats.days90.lastOrNull { it.seconds > 0L }
            ?: activeStats.days90.lastOrNull()
        mutableStateOf(defaultDay?.dateKey)
    }

    OverlayBottomSheet(
        show = show,
        title = "阅读统计",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SegmentedControl(
                options = listOf("真实数据", "演示数据"),
                selectedIndex = sourceIndex,
                onSelect = { sourceIndex = it },
                modifier = Modifier.fillMaxWidth(),
            )

            if (activeStats.isDemo) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isDark) Color(0xFF1A3C67).copy(alpha = 0.55f) else Color(0xFFE6F0FF))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "当前为内置演示数据 · 仅用于预览热力图与分布，不会修改真实统计",
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (isDark) Color(0xFF93C1FF) else Color(0xFF125FB8),
                    )
                }
            }

            HeroKpiGrid(stats = activeStats, isDark = isDark)

            StreakSummaryCard(stats = activeStats, isDark = isDark)

            HeatmapCard(
                days90 = activeStats.days90,
                selectedDateKey = selectedDateKey,
                isDark = isDark,
                onSelectDay = { selectedDateKey = it.dateKey },
            )

            Last7DaysChartCard(stats = activeStats, isDark = isDark)

            LibraryOverviewCard(
                overview = activeLibrary,
                isDemo = activeStats.isDemo,
                isDark = isDark,
            )

            TextButton(
                text = "关闭",
                onClick = onDismissRequest,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HeroKpiGrid(
    stats: ReadingStatsSnapshot,
    isDark: Boolean,
) {
    val weekDailyAvg = stats.last7DaysSeconds / 7L
    val todaySub = when {
        stats.todayChars > 0L -> "约 ${ReadingStatsStore.formatChars(stats.todayChars)}"
        stats.todaySeconds > 0L -> "今日已开读"
        else -> "今日尚未开读"
    }
    val speedSub = if (stats.avgCharsPerMinute > 0) {
        "约 ${stats.avgCharsPerMinute} 字/分"
    } else {
        "暂无均速"
    }
    val activeSub = if (stats.activeDays90 > 0) {
        "近 90 天活跃 ${stats.activeDays90} 天"
    } else {
        "等待首次记录"
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KpiTile(
                label = "今日阅读",
                value = ReadingStatsStore.formatDuration(stats.todaySeconds),
                sub = todaySub,
                accent = if (isDark) Color(0xFF60A0F5) else Color(0xFF1F75DB),
                highlight = true,
                isDark = isDark,
                modifier = Modifier.weight(1f),
            )
            KpiTile(
                label = "近 7 天",
                value = ReadingStatsStore.formatDuration(stats.last7DaysSeconds),
                sub = "日均 ${ReadingStatsStore.formatDuration(weekDailyAvg)}",
                accent = null,
                highlight = false,
                isDark = isDark,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KpiTile(
                label = "累计时长",
                value = ReadingStatsStore.formatDuration(stats.totalSeconds),
                sub = activeSub,
                accent = null,
                highlight = false,
                isDark = isDark,
                modifier = Modifier.weight(1f),
            )
            KpiTile(
                label = "累计字数",
                value = ReadingStatsStore.formatChars(stats.totalChars),
                sub = speedSub,
                accent = null,
                highlight = false,
                isDark = isDark,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun KpiTile(
    label: String,
    value: String,
    sub: String,
    accent: Color?,
    highlight: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg = when {
        highlight && isDark -> Color(0xFF1A3150).copy(alpha = 0.65f)
        highlight -> Color(0xFFEFF5FF)
        else -> MiuixTheme.colorScheme.surfaceContainer
    }
    val borderColor = when {
        highlight && isDark -> Color(0xFF2A6FC4).copy(alpha = 0.45f)
        highlight -> Color(0xFF1F75DB).copy(alpha = 0.16f)
        else -> MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.65f)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(0.75.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = accent ?: MiuixTheme.colorScheme.onSurfaceVariantSummary,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            style = tabularStyle(MiuixTheme.textStyles.title3.copy(fontSize = 20.sp)),
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = sub,
            style = tabularStyle(MiuixTheme.textStyles.footnote2),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StreakSummaryCard(
    stats: ReadingStatsSnapshot,
    isDark: Boolean,
) {
    val ratioPct = (stats.activeDays90 * 100 / 90).coerceIn(0, 100)
    val streakAccent = if (isDark) Color(0xFF60A0F5) else Color(0xFF1F75DB)
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StreakColumn(
                value = "${stats.currentStreakDays} 天",
                label = "当前连续",
                valueColor = if (stats.currentStreakDays > 0) streakAccent else MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(30.dp)
                    .background(MiuixTheme.colorScheme.dividerLine),
            )
            StreakColumn(
                value = "${stats.longestStreakDays} 天",
                label = "最长连续",
                valueColor = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(30.dp)
                    .background(MiuixTheme.colorScheme.dividerLine),
            )
            StreakColumn(
                value = "${stats.activeDays90} 天",
                label = "活跃占比 $ratioPct%",
                valueColor = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StreakColumn(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = tabularStyle(MiuixTheme.textStyles.body1),
            fontWeight = FontWeight.Bold,
            color = valueColor,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
    }
}

