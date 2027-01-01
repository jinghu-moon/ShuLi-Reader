package com.shuli.reader.ui.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.WifiTransferEvent
import com.shuli.reader.data.WifiTransferKind
import com.shuli.reader.data.WifiTransferStatus
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

/** 局域网 Wi-Fi 传书与字体控制台弹窗：实时统计本次收到的书/字体并带触觉反馈。 */
@Composable
internal fun WifiTransferDialog(
    show: Boolean,
    url: String?,
    events: List<WifiTransferEvent>,
    totalBooks: Int,
    totalFonts: Int,
    error: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }

    val sessionBooks = remember(events) {
        events.count { it.kind == WifiTransferKind.Book && it.status == WifiTransferStatus.Success }
    }
    val sessionFonts = remember(events) {
        events.count { it.kind == WifiTransferKind.Font && it.status == WifiTransferStatus.Success }
    }
    val completedCount = sessionBooks + sessionFonts
    var lastNotifiedCompleted by remember { mutableIntStateOf(0) }

    LaunchedEffect(completedCount, url) {
        if (url == null) {
            lastNotifiedCompleted = 0
        } else if (completedCount > lastNotifiedCompleted) {
            lastNotifiedCompleted = completedCount
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    // SayIn 语义色（提取自 sayin-colors.css）
    val bookColor = if (isDark) Color(0xFF60A0F5) else Color(0xFF1F75DB)
    val bookText = if (isDark) Color(0xFF93C1FF) else Color(0xFF125FB8)
    val bookBg = if (isDark) Color(0xFF1A3C67) else Color(0xFFE6F0FF)
    val fontColor = if (isDark) Color(0xFFC783E2) else Color(0xFFA651C5)
    val fontText = if (isDark) Color(0xFFDFACED) else Color(0xFF83389E)
    val fontBg = if (isDark) Color(0x29C783E2) else Color(0x1AA651C5)
    val okFg = if (isDark) Color(0xFF8FC9A5) else Color(0xFF37674C)
    val okBg = if (isDark) Color(0xFF102219) else Color(0xFFE0F2E7)
    val okDot = if (isDark) Color(0xFF64AE82) else Color(0xFF509B71)
    val errFg = if (isDark) Color(0xFFF5AAA3) else Color(0xFFA14138)
    val errBg = if (isDark) Color(0xFF391512) else Color(0xFFFFECEA)
    val upFg = if (isDark) Color(0xFFA3A3A3) else Color(0xFF525252)
    val upBg = if (isDark) Color(0xFF333333) else Color(0xFFEEEEEE)

    OverlayBottomSheet(
        show = show,
        title = "Wi-Fi 传书与字体",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 连接地址卡
            Card(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (url != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(okDot),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "同一局域网下打开浏览器访问",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Text(
                                text = url,
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (copied) "已复制" else "复制",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = FontWeight.Medium,
                            color = if (copied) okFg else bookText,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (copied) okBg else bookBg)
                                .clickable {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("wifi_url", url))
                                    copied = true
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                } else {
                    Text(
                        text = error ?: "开启后在电脑浏览器打开局域网地址，即可分开拖入 .txt 小说与 .ttf / .otf / .ttc 字体",
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (error != null) errFg else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            // 本次接收计数（小说 / 字体分色展示）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TransferStatPill(
                    label = "本次收到小说",
                    value = "$sessionBooks 本",
                    sub = "馆藏共 $totalBooks 本",
                    accent = bookText,
                    bg = bookBg,
                    border = bookColor.copy(alpha = 0.32f),
                    modifier = Modifier.weight(1f),
                )
                TransferStatPill(
                    label = "本次收到字体",
                    value = "$sessionFonts 款",
                    sub = "已导共 $totalFonts 款",
                    accent = fontText,
                    bg = fontBg,
                    border = fontColor.copy(alpha = 0.34f),
                    modifier = Modifier.weight(1f),
                )
            }

            // 实时接收队列
            if (events.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        events.forEachIndexed { idx, ev ->
                            val isBook = ev.kind == WifiTransferKind.Book
                            val kindFg = if (isBook) bookText else fontText
                            val kindBg = if (isBook) bookBg else fontBg
                            val statusFg = when (ev.status) {
                                WifiTransferStatus.Success -> okFg
                                WifiTransferStatus.Failed -> errFg
                                WifiTransferStatus.Uploading -> upFg
                            }
                            val statusBg = when (ev.status) {
                                WifiTransferStatus.Success -> okBg
                                WifiTransferStatus.Failed -> errBg
                                WifiTransferStatus.Uploading -> upBg
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                            ) {
                                Text(
                                    text = ev.kind.label,
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = kindFg,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(kindBg)
                                        .padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ev.name,
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = if (ev.sizeBytes > 0L) {
                                        "${ev.detail} · ${formatTransferBytes(ev.sizeBytes)}"
                                    } else ev.detail
                                    Text(
                                        text = sub,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = ev.status.label,
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = statusFg,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(statusBg)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            if (idx != events.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    color = MiuixTheme.colorScheme.dividerLine,
                                )
                            }
                        }
                    }
                }
            }

            if (url != null) {
                Text(
                    text = "关闭弹窗后仍会保持后台接收；划掉通知栏通知或点击「停止服务」才会关闭。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = if (url != null) "后台保持" else "关闭",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = if (url != null) "停止服务" else "开启服务",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { if (url != null) onStop() else onStart() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TransferStatPill(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    bg: Color,
    border: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(0.75.dp, border, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = accent,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = sub,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

private fun formatTransferBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 备份与恢复底部弹窗（将导出与恢复收拢进单个入口）。 */
@Composable
internal fun BackupRestoreSheet(
    show: Boolean,
    onExport: () -> Unit,
    onRestore: () -> Unit,
    onExportLegacy: () -> Unit = {},
    onDismissRequest: () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        title = "备份与恢复",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SheetActionRow(
                        title = "导出配置备份 (.zip)",
                        summary = "打包设置、自定义字体、排版方案、规则、书签、隐私与统计",
                        onClick = {
                            onDismissRequest()
                            onExport()
                        },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "从备份恢复 (.zip)",
                        summary = "从本地备份压缩包覆盖恢复配置与资产",
                        onClick = {
                            onDismissRequest()
                            onRestore()
                        },
                    )
                    SheetDivider()
                    SheetActionRow(
                        title = "导出旧版校对书 (.zip)",
                        summary = "清点书库并导出当前校对 TXT；修订、书签和快照只写入清单，不随 TXT 携带",
                        onClick = {
                            onDismissRequest()
                            onExportLegacy()
                        },
                    )
                }
            }
            TextButton(
                text = "取消",
                onClick = onDismissRequest,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 日/夜双方案自动切换配置弹窗。 */
@Composable
internal fun DayNightPresetSheet(
    show: Boolean,
    enabled: Boolean,
    dayPresetId: String,
    nightPresetId: String,
    presets: List<com.shuli.reader.data.ReaderPreset>,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectDayPreset: (String) -> Unit,
    onSelectNightPreset: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        title = "日夜双方案自动切换",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "跟随系统深浅色切换",
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "自动在下方指定的浅色/深色方案之间切换",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    top.yukonga.miuix.kmp.basic.Switch(
                        checked = enabled,
                        onCheckedChange = onToggleEnabled,
                    )
                }
            }

            if (presets.isNotEmpty()) {
                val dayName = presets.firstOrNull { it.id == dayPresetId }?.name ?: presets.first().name
                val nightName = presets.firstOrNull { it.id == nightPresetId }?.name ?: presets.last().name
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    Column {
                        SheetActionRow(
                            title = "浅色模式方案：$dayName",
                            summary = "点击切换为下一个预设方案",
                            onClick = {
                                val idx = presets.indexOfFirst { it.id == dayPresetId }
                                onSelectDayPreset(presets[(idx + 1).mod(presets.size)].id)
                            },
                        )
                        SheetDivider()
                        SheetActionRow(
                            title = "深色模式方案：$nightName",
                            summary = "点击切换为下一个预设方案",
                            onClick = {
                                val idx = presets.indexOfFirst { it.id == nightPresetId }
                                onSelectNightPreset(presets[(idx + 1).mod(presets.size)].id)
                            },
                        )
                    }
                }
            }

            TextButton(
                text = "完成",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = onDismissRequest,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
