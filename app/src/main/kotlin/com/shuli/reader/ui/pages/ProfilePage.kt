package com.shuli.reader.ui.pages

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Adjustments
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.FileText
import com.iconkit.tabler.outline.Folder
import com.iconkit.tabler.outline.InfoCircle
import com.iconkit.tabler.outline.Lock
import com.iconkit.tabler.outline.Moon
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Typography
import com.shuli.reader.data.BackupManager
import com.shuli.reader.data.BodyAlign
import com.shuli.reader.data.BookBookmark
import com.shuli.reader.data.BookRepository
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.LegacyV2Archive
import com.shuli.reader.data.PrivacyLockStore
import com.shuli.reader.data.ReaderBackground
import com.shuli.reader.data.ReaderPresetStore
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.ReadingPreferences
import com.shuli.reader.ui.reader.ReaderSettingsSheet
import com.shuli.reader.ui.reader.readerPalette
import kotlinx.coroutines.launch
import reader.layout.AndroidFontMetrics
import reader.layout.LayoutConfig
import reader.layout.Page
import reader.layout.PageLine
import reader.layout.ParagraphLayouter
import reader.layout.TextAlign as LayoutTextAlign
import reader.layout.TextLineRenderer
import reader.layout.lineBaseline
import reader.layout.readerPaint
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

private const val SPECIMEN_TEXT =
    "“这不对劲，”林深盯着日志，“第2026次调用Kotlin排版引擎时，标点竟如此齐整！”"

private val paperSwatches: List<Pair<ReaderBackground, Color>> =
    ReaderBackground.entries.map { it to Color(it.paperArgb) }

/**
 * 纯配置「设置」页（已移除冗余的「我的」概览壳层；高频动作 Wi-Fi 传书与阅读统计直达书架 `⋮` 菜单）。
 */
@Composable
fun ProfilePage(
    preferences: ReadingPreferences,
    fontManager: CustomFontManager,
    presetStore: ReaderPresetStore,
    privacyStore: PrivacyLockStore,
    repository: BookRepository,
    bookmarks: List<BookBookmark>,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by preferences.settings.collectAsState()
    val userPresets by presetStore.userPresets.collectAsState()
    val allPresets = remember(userPresets) { presetStore.builtinPresets + userPresets }
    val privacyState by privacyStore.state.collectAsState()

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showSpecimenSheet by remember { mutableStateOf(false) }
    var showDayNightSheet by remember { mutableStateOf(false) }
    var showBackupSheet by remember { mutableStateOf(false) }
    var showPrivacySheet by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var noticeDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var specimenXRay by remember { mutableStateOf(settings.xrayDebug) }

    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                BackupManager.exportBackup(context, uri).fold(
                    onSuccess = { msg -> noticeDialog = "备份完成" to msg },
                    onFailure = { err -> noticeDialog = "备份失败" to (err.message ?: "写入失败") },
                )
            }
        }
    }
    val backupRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                BackupManager.restoreBackup(context, uri).fold(
                    onSuccess = { msg -> noticeDialog = "恢复完成" to msg },
                    onFailure = { err -> noticeDialog = "恢复失败" to (err.message ?: "读取失败") },
                )
            }
        }
    }
    val legacyV2ExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                LegacyV2Archive.exportToZip(
                    context = context,
                    targetUri = uri,
                    repository = repository,
                    bookmarks = bookmarks,
                ).fold(
                    onSuccess = { summary ->
                        noticeDialog = "旧版校对导出完成" to buildString {
                            append("已导出 ${summary.exportedBooks} 本当前校对 TXT")
                            if (summary.failedBooks > 0) append("，失败 ${summary.failedBooks} 本")
                            append("；${summary.needsAttentionBooks} 本含修订/书签/快照")
                            append("。这些元数据只记入清单，不会随 TXT 带走。")
                        }
                    },
                    onFailure = { err -> noticeDialog = "旧版校对导出失败" to (err.message ?: "写入失败") },
                )
            }
        }
    }

    val dayName = allPresets.firstOrNull { it.id == settings.dayPresetId }?.name ?: "日间宋体"
    val nightName = allPresets.firstOrNull { it.id == settings.nightPresetId }?.name ?: "深夜纯黑"

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 28.dp,
        ),
    ) {
        item { SmallTitle(text = "阅读与排版") }
        item {
            SettingsGroup {
                SettingsRow(
                    icon = TablerOutlineIcons.Adjustments,
                    title = "全局阅读设置",
                    summary = "${settings.fontSizeSp.toInt()}sp · 行距 ${String.format(Locale.ROOT, "%.2f", settings.lineHeight)} · 缩进 ${settings.firstLineIndentEm.toInt()}字",
                    onClick = { showSettingsSheet = true },
                )
                SettingsRowDivider()
                SettingsRow(
                    icon = TablerOutlineIcons.Typography,
                    title = "排版预览与样张",
                    summary = "实时查看字形、纸纹与 X-Ray 透视",
                    onClick = { showSpecimenSheet = true },
                )
                SettingsRowDivider()
                SettingsRow(
                    icon = TablerOutlineIcons.Moon,
                    title = "日夜双方案",
                    summary = if (settings.autoSwitchDayNight) "$dayName / $nightName" else "跟随系统自动切换（未开启）",
                    onClick = { showDayNightSheet = true },
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    icon = TablerOutlineIcons.FileText,
                    title = "导入时合并硬换行",
                    summary = "自动还原老旧 TXT 固定列宽折行",
                    checked = settings.mergeHardWraps,
                    onCheckedChange = { checked ->
                        preferences.update { it.copy(mergeHardWraps = checked) }
                    },
                )
            }
        }

        item { SmallTitle(text = "数据与安全") }
        item {
            SettingsGroup {
                SettingsRow(
                    icon = TablerOutlineIcons.Folder,
                    title = "备份与恢复",
                    summary = "导出或恢复配置、字体、规则与书签 (.zip)",
                    onClick = { showBackupSheet = true },
                )
                SettingsRowDivider()
                SettingsRow(
                    icon = TablerOutlineIcons.Lock,
                    title = "隐私书架与应用锁",
                    summary = buildString {
                        append(if (privacyState.appLockEnabled) "应用锁已开启" else "应用锁未开启")
                        if (privacyState.hiddenGroupIds.isNotEmpty()) append(" · ${privacyState.hiddenGroupIds.size} 个隐藏分组")
                        if (privacyState.hideRecentsPreview) append(" · 防截屏")
                    },
                    onClick = { showPrivacySheet = true },
                )
            }
        }

        item { SmallTitle(text = "其他") }
        item {
            SettingsGroup {
                SettingsRow(
                    icon = TablerOutlineIcons.InfoCircle,
                    title = "关于 ShuLi Reader",
                    summary = "中文微排版引擎与 .slb 章节缓存",
                    onClick = { showAboutDialog = true },
                )
            }
        }
    }

    SpecimenPreviewSheet(
        show = showSpecimenSheet,
        settings = settings,
        fontManager = fontManager,
        xray = specimenXRay,
        onToggleXRay = { specimenXRay = !specimenXRay },
        onSelectPaper = { bg -> preferences.update { it.copy(background = bg, customBackgroundArgb = null) } },
        onOpenFullSettings = {
            showSpecimenSheet = false
            showSettingsSheet = true
        },
        onDismissRequest = { showSpecimenSheet = false },
    )

    DayNightPresetSheet(
        show = showDayNightSheet,
        enabled = settings.autoSwitchDayNight,
        dayPresetId = settings.dayPresetId,
        nightPresetId = settings.nightPresetId,
        presets = allPresets,
        onToggleEnabled = { checked -> preferences.update { it.copy(autoSwitchDayNight = checked) } },
        onSelectDayPreset = { id -> preferences.update { it.copy(dayPresetId = id) } },
        onSelectNightPreset = { id -> preferences.update { it.copy(nightPresetId = id) } },
        onDismissRequest = { showDayNightSheet = false },
    )

    BackupRestoreSheet(
        show = showBackupSheet,
        onExport = { backupExportLauncher.launch("shuli_backup.zip") },
        onRestore = { backupRestoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
        onExportLegacy = { legacyV2ExportLauncher.launch("shuli_v2_proofread_export.zip") },
        onDismissRequest = { showBackupSheet = false },
    )

    ReaderSettingsSheet(
        show = showSettingsSheet,
        settings = settings,
        fontManager = fontManager,
        presetStore = presetStore,
        onDeleteCustomFont = { customId ->
            preferences.clearDeletedFont(CustomFontManager.customFontId(customId))
            fontManager.deleteFont(customId)
        },
        isBookScoped = false,
        hasBookOverride = false,
        onScopeChange = {},
        onResetBookOverride = {},
        onChange = { next -> preferences.update { next } },
        onDismissRequest = { showSettingsSheet = false },
        showScopeToggle = false,
    )

    PrivacySettingsSheet(
        show = showPrivacySheet,
        privacyStore = privacyStore,
        hiddenGroupCount = privacyState.hiddenGroupIds.size,
        onDismissRequest = { showPrivacySheet = false },
    )

    OverlayDialog(
        show = noticeDialog != null,
        title = noticeDialog?.first.orEmpty(),
        summary = noticeDialog?.second.orEmpty(),
        onDismissRequest = { noticeDialog = null },
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = { noticeDialog = null }) { Text(text = "知道了") }
        }
    }

    OverlayDialog(
        show = showAboutDialog,
        title = "关于 ShuLi Reader",
        summary = "纯本地 TXT 阅读器。核心采用流式编码探测、单源 .slb 二进制章节缓存、字体探针校准微排版（避头尾、标点挤压、悬挂、弹性压缩、中西文自动间距）、惰性分页与零分配全书计数引擎。",
        onDismissRequest = { showAboutDialog = false },
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(onClick = { showAboutDialog = false }) { Text(text = "知道了") }
        }
    }
}

@Composable
private fun SpecimenPreviewSheet(
    show: Boolean,
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    xray: Boolean,
    onToggleXRay: () -> Unit,
    onSelectPaper: (ReaderBackground) -> Unit,
    onOpenFullSettings: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    OverlayBottomSheet(
        show = show,
        title = "排版预览与样张",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SpecimenPreviewCard(
                settings = settings,
                fontManager = fontManager,
                xray = xray,
                onToggleXRay = onToggleXRay,
                onSelectPaper = onSelectPaper,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(text = "关闭", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                TextButton(
                    text = "去调整排版参数",
                    onClick = onOpenFullSettings,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SpecimenPreviewCard(
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    xray: Boolean,
    onToggleXRay: () -> Unit,
    onSelectPaper: (ReaderBackground) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = readerPalette(settings.background, settings.customBackgroundArgb)
    val density = LocalDensity.current
    val renderer = remember { TextLineRenderer() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.background)
            .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "排版实时样张",
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = palette.secondary,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                paperSwatches.forEach { (bg, swatch) ->
                    val selected = settings.background == bg
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) MiuixTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.4f),
                                shape = CircleShape,
                            )
                            .clickable { onSelectPaper(bg) },
                    )
                }
                Spacer(modifier = Modifier.width(2.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (xray) MiuixTheme.colorScheme.primary.copy(alpha = 0.2f)
                            else palette.secondary.copy(alpha = 0.14f),
                        )
                        .clickable(onClick = onToggleXRay)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "透视",
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (xray) MiuixTheme.colorScheme.primary else palette.secondary,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val contentWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val fontSizePx = with(density) { settings.fontSizeSp.sp.toPx() }
            val lineHeightPx = fontSizePx * settings.lineHeight
            val typeface = remember(settings.bodyFontId, settings.bodyFontWeight) {
                fontManager.resolveTypeface(settings.bodyFontId, settings.bodyFontWeight)
            }
            val paint = remember(fontSizePx, typeface) {
                readerPaint(fontSizePx, typeface)
            }
            val textColorArgb = palette.content.toArgb()
            val metrics = remember(fontSizePx, typeface) { AndroidFontMetrics(paint) }
            val config = remember(
                contentWidthPx,
                fontSizePx,
                settings.firstLineIndentEm,
                settings.autoSpace,
                settings.letterSpacingEm,
                settings.bodyAlign,
                settings.compactPunct,
                settings.elasticSqueeze,
                settings.effectiveHangPunct,
                settings.autoSpaceNumberUnits,
                settings.minLastLineGlyphs,
                settings.strictBreakDashEllipsis,
                settings.allowShortAsciiBreak,
            ) {
                LayoutConfig(
                    fontSize = fontSizePx,
                    lineWidth = contentWidthPx,
                    firstLineIndentEm = settings.firstLineIndentEm,
                    autoSpaceEm = if (settings.autoSpace) 0.25f else 0f,
                    letterSpacingEm = settings.letterSpacingEm,
                    align = when (settings.bodyAlign) {
                        BodyAlign.Justify -> LayoutTextAlign.JUSTIFY
                        BodyAlign.Start -> LayoutTextAlign.START
                        BodyAlign.Center -> LayoutTextAlign.CENTER
                        BodyAlign.End -> LayoutTextAlign.END
                    },
                    compactPunct = settings.compactPunct,
                    elasticSqueeze = settings.elasticSqueeze,
                    hangPunct = settings.effectiveHangPunct,
                    autoSpaceNumberUnits = settings.autoSpaceNumberUnits,
                    minLastLineGlyphs = settings.minLastLineGlyphs,
                    strictBreakDashEllipsis = settings.strictBreakDashEllipsis,
                    allowShortAsciiBreak = settings.allowShortAsciiBreak,
                )
            }
            val lines = remember(config, metrics) {
                ParagraphLayouter(config, metrics).layout(SPECIMEN_TEXT)
            }
            val xrayPage = remember(xray, lines, lineHeightPx) {
                if (!xray) null
                else {
                    var y = 0f
                    val pageLines = lines.map { line ->
                        val pl = PageLine(paragraph = 0, line = line, y = y, isTitle = false)
                        y += lineHeightPx
                        pl
                    }
                    Page(index = 0, lines = pageLines)
                }
            }
            val totalHeightDp = with(density) { (lines.size * lineHeightPx).coerceAtLeast(lineHeightPx).toDp() }
            val totalHeightPx = lines.size * lineHeightPx
            val fm = remember(paint) { paint.fontMetrics }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(totalHeightDp),
            ) {
                paint.color = textColorArgb
                drawIntoCanvas { composeCanvas ->
                    val nc = composeCanvas.nativeCanvas
                    for (i in lines.indices) {
                        val baseline = lineBaseline(i * lineHeightPx, lineHeightPx, fm)
                        renderer.draw(nc, lines[i], 0f, baseline, paint)
                    }
                    if (xrayPage != null) {
                        renderer.drawPageXRay(
                            canvas = nc,
                            page = xrayPage,
                            contentWidthPx = contentWidthPx,
                            heightPx = totalHeightPx,
                            bodyLineHeightPx = lineHeightPx,
                            titleLineHeightPx = lineHeightPx,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 48.dp, end = 16.dp),
        color = MiuixTheme.colorScheme.dividerLine,
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = TablerOutlineIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    summary: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
