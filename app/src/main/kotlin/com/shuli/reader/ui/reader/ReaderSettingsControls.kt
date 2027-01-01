package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.data.AutoScrollSpeed
import com.shuli.reader.data.PageMode
import com.shuli.reader.data.ProgressDisplayMode
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.TapZoneMode
import com.shuli.reader.data.ThemeMode
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

private val themeModes = listOf("跟随系统", "浅色", "深色")
private val autoScrollSpeeds = listOf("关", "慢", "中", "快")
private val progressModes = listOf("章页+%", "仅章页", "仅%", "书页+%")
private val tapZones = TapZoneMode.entries.map { it.label }

@Composable
internal fun MoreTab(
    settings: ReaderSettings,
    otherAlpha: Float,
    activeSlider: String? = null,
    onDragState: (String?) -> Unit = {},
    onChange: (ReaderSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 376.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "显示与调试",
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 10.dp, top = 2.dp).alpha(otherAlpha),
        )
        CompactCard(modifier = Modifier.alpha(otherAlpha)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "深浅模式",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                SegmentedControl(
                    options = themeModes,
                    selectedIndex = settings.themeMode.ordinal,
                    onSelect = { onChange(settings.copy(themeMode = ThemeMode.entries[it])) },
                )
            }
            RowDivider(1f)
            CompactSwitchRow(
                title = "状态栏沉浸",
                checked = settings.immersive,
                onCheckedChange = { onChange(settings.copy(immersive = it)) },
            )
            RowDivider(1f)
            CompactSwitchRow(
                title = "阅读时屏幕常亮",
                checked = settings.keepScreenOn,
                onCheckedChange = { onChange(settings.copy(keepScreenOn = it)) },
            )
            RowDivider(1f)
            val followSystemBrightness = settings.brightness < 0f
            val sliderBrightness = if (followSystemBrightness) 0.5f else settings.brightness.coerceIn(0.02f, 1f)
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "独立亮度",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (followSystemBrightness) "跟随系统" else "恢复跟随系统",
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (followSystemBrightness) {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        } else {
                            MiuixTheme.colorScheme.primary
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !followSystemBrightness) {
                                onChange(settings.copy(brightness = -1f))
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                InlineSliderRow(
                    label = "亮度",
                    valueText = if (followSystemBrightness) "系统" else "${(sliderBrightness * 100f).roundToInt()}%",
                    value = sliderBrightness,
                    range = 0.02f..1f,
                    steps = 0,
                    sliderId = "readerBrightness",
                    activeSlider = activeSlider,
                    onDragState = onDragState,
                    onValueChange = { onChange(settings.copy(brightness = it.coerceIn(0.02f, 1f))) },
                )
            }
            RowDivider(1f)
            CompactSwitchRow(
                title = "左缘滑动调亮度",
                summary = "沿左侧边缘上下滑动实时调整亮度",
                checked = settings.edgeBrightnessGesture,
                onCheckedChange = { onChange(settings.copy(edgeBrightnessGesture = it)) },
            )
            RowDivider(1f)
            CompactSwitchRow(
                title = "排版透视（X-Ray）",
                summary = "版心虚线 / 挤压(蓝) / 悬挂(琥珀) / 间距(绿)",
                checked = settings.xrayDebug,
                onCheckedChange = { onChange(settings.copy(xrayDebug = it)) },
            )
        }

        Text(
            text = "翻页与进度",
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 10.dp, top = 2.dp).alpha(otherAlpha),
        )
        CompactCard(modifier = Modifier.alpha(otherAlpha)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "进度口径",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                SegmentedControl(
                    options = progressModes,
                    selectedIndex = settings.progressDisplayMode.ordinal,
                    onSelect = { onChange(settings.copy(progressDisplayMode = ProgressDisplayMode.entries[it])) },
                )
                Text(
                    text = "点击区域",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                SegmentedControl(
                    options = tapZones,
                    selectedIndex = settings.tapZoneMode.ordinal,
                    onSelect = { onChange(settings.copy(tapZoneMode = TapZoneMode.entries[it])) },
                )
                if (settings.tapZoneMode == TapZoneMode.Custom) {
                    Spacer(Modifier.height(2.dp))
                    CustomTapZoneEditor(
                        customZones = settings.customTapZones,
                        onChange = { next -> onChange(settings.copy(customTapZones = next)) },
                    )
                }
            }
            RowDivider(1f)
            CompactSwitchRow(
                title = "音量键翻页",
                checked = settings.volumeKeys,
                onCheckedChange = { onChange(settings.copy(volumeKeys = it)) },
            )
            if (settings.volumeKeys) {
                RowDivider(1f)
                CompactSwitchRow(
                    title = "反转音量键方向",
                    summary = "开启后音量加翻下一页，音量减翻上一页",
                    checked = settings.volumeKeysInvert,
                    onCheckedChange = { onChange(settings.copy(volumeKeysInvert = it)) },
                )
            }
            RowDivider(1f)
            CompactSwitchRow(
                title = "点击两侧翻页",
                checked = settings.tapToPage,
                onCheckedChange = { onChange(settings.copy(tapToPage = it)) },
            )
            RowDivider(1f)
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val isScroll = settings.pageMode == PageMode.ScrollVertical
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isScroll) "自动滚屏速度" else "自动翻页间隔",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "菜单「更多 → 自动」启停",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (isScroll) {
                    SegmentedControl(
                        options = autoScrollSpeeds,
                        selectedIndex = settings.autoScroll.ordinal,
                        onSelect = { onChange(settings.copy(autoScroll = AutoScrollSpeed.entries[it])) },
                    )
                } else {
                    InlineSliderRow(
                        label = "间隔",
                        valueText = "${settings.autoPageIntervalSec} 秒",
                        value = settings.autoPageIntervalSec.toFloat(),
                        range = ReaderSettings.AUTO_PAGE_INTERVAL_RANGE.first.toFloat()..ReaderSettings.AUTO_PAGE_INTERVAL_RANGE.last.toFloat(),
                        steps = ReaderSettings.AUTO_PAGE_INTERVAL_RANGE.last - ReaderSettings.AUTO_PAGE_INTERVAL_RANGE.first - 1,
                        sliderId = "autoPageInterval",
                        activeSlider = activeSlider,
                        onDragState = onDragState,
                        onValueChange = { onChange(settings.copy(autoPageIntervalSec = it.roundToInt())) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SheetTabStrip(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelect(idx) }
                        .padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) {
                            MiuixTheme.colorScheme.onSurface
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                    )
                    Spacer(Modifier.height(7.dp))
                    Box(
                        modifier = Modifier
                            .width(22.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
                            ),
                    )
                }
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f),
        )
    }
}

@Composable
internal fun CompactScopePill(
    selectedIndex: Int,
    hasOverride: Boolean,
    onSelect: (Int) -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val trackColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFEBEBED)
    val thumbColor = if (isDark) Color(0xFF3A3A3C) else Color.White

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(trackColor)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        scopeLabels.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Row(
                modifier = Modifier
                    .then(
                        if (selected) {
                            Modifier
                                .shadow(
                                    elevation = if (isDark) 0.dp else 1.dp,
                                    shape = RoundedCornerShape(50),
                                    ambientColor = Color.Black.copy(alpha = 0.10f),
                                    spotColor = Color.Black.copy(alpha = 0.12f),
                                )
                                .clip(RoundedCornerShape(50))
                                .background(thumbColor)
                        } else {
                            Modifier.clip(RoundedCornerShape(50))
                        },
                    )
                    .clickable(enabled = !selected) { onSelect(idx) }
                    .padding(horizontal = 13.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (idx == 1 && hasOverride) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(MiuixTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CompactCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer),
        content = content,
    )
}

@Composable
internal fun RowDivider(alpha: Float) {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = MiuixTheme.colorScheme.dividerLine,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .alpha(alpha * 0.65f),
    )
}

@Composable
internal fun StepChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = if (enabled) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface,
        )
    }
}

@Composable
internal fun MiniPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) MiuixTheme.colorScheme.tertiaryContainer
                else if (isDark) Color.White.copy(alpha = 0.08f)
                else Color(0xFFF2F2F4),
            )
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) {
                MiuixTheme.colorScheme.primary
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
            maxLines = 1,
        )
    }
}

@Composable
internal fun InlineSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    sliderId: String,
    activeSlider: String?,
    onDragState: (String?) -> Unit,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 7.dp)
            .alpha(if (activeSlider == null || activeSlider == sliderId) 1f else 0.14f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.width(42.dp),
        )
        SlimSlider(
            value = value,
            range = range,
            steps = steps,
            onDragStart = { onDragState(sliderId) },
            onDragEnd = { onDragState(null) },
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = valueText,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(46.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

@Composable
internal fun CompactSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body2,
                color = if (enabled) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface,
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/**
 * 纤细阅读滑块（4dp 轨道 + 18dp 圆形滑块 + 32dp 触控热区）：
 * 支持点按定位、拖拽实时刷新与松手恢复透明度预览。
 */
@Composable
internal fun SlimSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: (() -> Unit)? = null,
    activeColor: Color? = null,
    inactiveColor: Color? = null,
    thumbColor: Color = Color.White,
    thumbBorderColor: Color? = null,
    trackHeightDp: Float = 4f,
) {
    val density = LocalDensity.current
    var widthPx by remember { mutableIntStateOf(0) }
    val thumbSize = 18.dp
    val thumbPx = with(density) { thumbSize.toPx() }
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-5f)
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)

    fun mapXToValue(x: Float): Float {
        val usable = (widthPx - thumbPx).coerceAtLeast(1f)
        val rawFrac = ((x - thumbPx * 0.5f) / usable).coerceIn(0f, 1f)
        val snapped = if (steps > 0) (rawFrac * steps).roundToInt().toFloat() / steps else rawFrac
        return (range.start + snapped * span).coerceIn(range.start, range.endInclusive)
    }

    val activeTrack = activeColor ?: if (enabled) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val inactiveTrack = inactiveColor ?: MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.12f else 0.08f)
    val effectiveThumbBorder = thumbBorderColor ?: activeTrack
    val trackHeight = trackHeightDp.dp

    Box(
        modifier = modifier
            .height(32.dp)
            .onSizeChanged { widthPx = it.width }
            .pointerInput(enabled, range, steps, widthPx) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    onValueChange(mapXToValue(offset.x))
                }
            }
            .pointerInput(enabled, range, steps, widthPx) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        onDragStart()
                        onValueChange(mapXToValue(offset.x))
                    },
                    onDragEnd = onDragEnd,
                    onDragCancel = { if (onDragCancel != null) onDragCancel() else onDragEnd() },
                ) { change, _ ->
                    change.consume()
                    onValueChange(mapXToValue(change.position.x))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val usablePx = (widthPx - thumbPx).coerceAtLeast(0f)
        val thumbOffsetX = (usablePx * fraction).roundToInt()

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = thumbSize * 0.5f)
                .height(trackHeight)
                .clip(RoundedCornerShape(trackHeight * 0.5f))
                .background(inactiveTrack),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(trackHeight)
                    .clip(RoundedCornerShape(trackHeight * 0.5f))
                    .background(activeTrack),
            )
        }

        if (widthPx > 0) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffsetX, 0) }
                    .size(thumbSize)
                    .shadow(elevation = if (enabled) 2.dp else 0.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(thumbColor)
                    .border(
                        width = if (enabled) 2.dp else 1.dp,
                        color = effectiveThumbBorder,
                        shape = CircleShape,
                    ),
            )
        }
    }
}
