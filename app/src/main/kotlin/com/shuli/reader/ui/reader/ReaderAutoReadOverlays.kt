package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Minus
import com.iconkit.tabler.outline.PlayerPause
import com.iconkit.tabler.outline.PlayerPlay
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.Sun
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.X
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.TapZoneAction
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * 翻页模式自动阅读时的顶部极细倒计时进度条。
 */
@Composable
internal fun AutoReadProgressHairline(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(color.copy(alpha = 0.14f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(color.copy(alpha = 0.72f)),
        )
    }
}

/**
 * 自动阅读悬浮控制胶囊（滚动/翻页双模式共用）：
 * - 暂停 / 继续
 * - 减速 / 加速（翻页模式显示 `12 秒`，滚动模式显示 `慢 / 中 / 快`）
 * - 退出
 */
@Composable
internal fun AutoReadMiniBar(
    isPaused: Boolean,
    paceLabel: String,
    palette: ReaderPalette,
    onTogglePause: () -> Unit,
    onSlower: () -> Unit,
    onFaster: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val barBg = if (palette.isDark) Color(0xEB222428) else Color(0xF0FFFFFF)
    val chipBg = if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    val borderColor = if (palette.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val primary = MiuixTheme.colorScheme.primary

    Row(
        modifier = modifier
            .padding(bottom = 18.dp)
            .shadow(10.dp, CircleShape, spotColor = Color.Black.copy(alpha = 0.18f))
            .clip(CircleShape)
            .background(barBg)
            .border(0.75.dp, borderColor, CircleShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (isPaused) chipBg else primary.copy(alpha = 0.14f))
                .clickable(onClick = onTogglePause),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPaused) TablerOutlineIcons.PlayerPlay else TablerOutlineIcons.PlayerPause,
                contentDescription = if (isPaused) "继续" else "暂停",
                tint = if (isPaused) palette.content else primary,
                modifier = Modifier.size(17.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(chipBg)
                .clickable(onClick = onSlower),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = TablerOutlineIcons.Minus,
                contentDescription = "减速",
                tint = palette.content,
                modifier = Modifier.size(15.dp),
            )
        }

        Text(
            text = if (isPaused) "已暂停 · $paceLabel" else paceLabel,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.5.sp,
                fontFeatureSettings = "tnum",
            ),
            fontWeight = FontWeight.Medium,
            color = palette.content,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(chipBg)
                .clickable(onClick = onFaster),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = TablerOutlineIcons.Plus,
                contentDescription = "加速",
                tint = palette.content,
                modifier = Modifier.size(15.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(chipBg)
                .clickable(onClick = onStop),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = TablerOutlineIcons.X,
                contentDescription = "退出自动阅读",
                tint = palette.secondary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

/**
 * 左侧边缘滑动调节独立亮度时的浮动指示胶囊。
 */
@Composable
internal fun BrightnessHudPill(
    brightness: Float,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val pct = (brightness.coerceIn(0f, 1f) * 100f).roundToInt()
    val bg = if (isDark) Color(0xDC1C1E22) else Color(0xECFFFFFF)
    val fg = if (isDark) Color.White else Color(0xFF1F2329)
    val accent = MiuixTheme.colorScheme.primary
    val track = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.10f)

    Row(
        modifier = modifier
            .shadow(8.dp, CircleShape, spotColor = Color.Black.copy(alpha = 0.18f))
            .clip(CircleShape)
            .background(bg)
            .border(0.75.dp, fg.copy(alpha = 0.10f), CircleShape)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = TablerOutlineIcons.Sun,
            contentDescription = "亮度",
            tint = accent,
            modifier = Modifier.size(18.dp),
        )
        Box(
            modifier = Modifier
                .width(96.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(track),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(brightness.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(accent),
            )
        }
        Text(
            text = "$pct%",
            style = MiuixTheme.textStyles.footnote1.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.width(34.dp),
        )
    }
}

/**
 * 3×3 自定义点击热区编辑器：轻点任意格子循环切换 `上页 → 下页 → 菜单 → 无`。
 */
@Composable
internal fun CustomTapZoneEditor(
    customZones: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val zones = ReaderSettings.parseCustomTapZones(customZones)
    val primary = MiuixTheme.colorScheme.primary
    val neutralBg = MiuixTheme.colorScheme.surfaceContainerHigh

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (row in 0..2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (col in 0..2) {
                    val idx = row * 3 + col
                    val action = zones[idx]
                    val (bg, fg) = when (action) {
                        TapZoneAction.Prev -> primary.copy(alpha = 0.13f) to primary
                        TapZoneAction.Next -> Color(0xFF28A76E).copy(alpha = 0.14f) to Color(0xFF228C5C)
                        TapZoneAction.Menu -> neutralBg to MiuixTheme.colorScheme.onSurface
                        TapZoneAction.None -> neutralBg.copy(alpha = 0.45f) to MiuixTheme.colorScheme.onSurfaceVariantSummary
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(bg)
                            .clickable { onChange(ReaderSettings.cycleCustomTapZone(customZones, idx)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = action.label,
                            style = MiuixTheme.textStyles.footnote2,
                            fontWeight = FontWeight.Medium,
                            color = fg,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(1.dp))
        Text(
            text = "轻点任意格子切换：上页 → 下页 → 菜单 → 无",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
