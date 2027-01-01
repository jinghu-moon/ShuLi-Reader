package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.iconkit.tabler.outline.Trash
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.shuli.reader.data.PaperImageStore
import com.shuli.reader.data.PaperTexture
import com.shuli.reader.data.PageMode
import com.shuli.reader.data.PageTurnSpeed
import com.shuli.reader.data.ReaderBackground
import com.shuli.reader.data.ReaderPreset
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val pageTurnSpeedLabels = PageTurnSpeed.entries.map { it.label }
private val pageModeRows = PageMode.entries.chunked(4)
private val lineHeightPresets = listOf("紧凑" to 1.45f, "适中" to 1.70f, "宽松" to 1.90f)

@Composable
private fun PaperThemeSwatch(
    bg: ReaderBackground,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val isSystemDefault = bg == ReaderBackground.Default
    val surfaceColor = if (isSystemDefault) MiuixTheme.colorScheme.surface else Color(bg.paperArgb)
    val inkColor = if (isSystemDefault) MiuixTheme.colorScheme.onSurface else Color(bg.inkArgb)
    val ringColor = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.outline.copy(alpha = if (bg.isDark) 0.40f else 0.25f)
    }

    Column(
        modifier = Modifier
            .width(50.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(shape)
                .then(
                    if (bg == ReaderBackground.Paper) {
                        Modifier.background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFFFDFCF9), Color(0xFFEBE8DF)),
                            ),
                        )
                    } else {
                        Modifier.background(surfaceColor)
                    },
                )
                .border(
                    width = if (selected) 2.dp else 0.75.dp,
                    color = ringColor,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Aa",
                style = MiuixTheme.textStyles.body2,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = inkColor,
            )
        }
        Text(
            text = bg.label,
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
internal fun QuickTab(
    settings: ReaderSettings,
    builtinPresets: List<ReaderPreset>,
    userPresets: List<ReaderPreset>,
    onApplyPreset: (ReaderPreset) -> Unit,
    onDeletePreset: (String) -> Unit,
    onOpenSavePreset: () -> Unit,
    onOpenBgColorPicker: () -> Unit,
    activeSlider: String?,
    otherAlpha: Float,
    onDragState: (String?) -> Unit,
    onChange: (ReaderSettings) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(otherAlpha)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PaperThemeSwatch(
                bg = ReaderBackground.Default,
                selected = settings.customBackgroundArgb == null && settings.background == ReaderBackground.Default,
                onClick = { onChange(settings.copy(background = ReaderBackground.Default, customBackgroundArgb = null)) },
            )
            ReaderBackground.lightPresets.forEach { bg ->
                PaperThemeSwatch(
                    bg = bg,
                    selected = settings.customBackgroundArgb == null && settings.background == bg,
                    onClick = { onChange(settings.copy(background = bg, customBackgroundArgb = null)) },
                )
            }
            Box(
                modifier = Modifier
                    .padding(bottom = 16.dp)
                    .width(1.dp)
                    .height(26.dp)
                    .background(MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f)),
            )
            ReaderBackground.darkPresets.forEach { bg ->
                PaperThemeSwatch(
                    bg = bg,
                    selected = settings.customBackgroundArgb == null && settings.background == bg,
                    onClick = { onChange(settings.copy(background = bg, customBackgroundArgb = null)) },
                )
            }
            val customSelected = settings.customBackgroundArgb != null
            val customShape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .width(50.dp)
                    .clip(customShape)
                    .clickable(onClick = onOpenBgColorPicker),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(customShape)
                        .background(
                            settings.customBackgroundArgb?.let { Color(it) }
                                ?: MiuixTheme.colorScheme.surfaceContainerHigh,
                        )
                        .border(
                            width = if (customSelected) 2.dp else 0.75.dp,
                            color = if (customSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.25f),
                            shape = customShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Plus,
                        contentDescription = "自定义底色",
                        tint = if (customSelected) {
                            if (Color(settings.customBackgroundArgb).luminance() > 0.5f) Color(0xFF1F2329) else Color.White
                        } else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = "自选",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (customSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        if (builtinPresets.isNotEmpty() || userPresets.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .alpha(otherAlpha),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                userPresets.forEach { preset ->
                    PresetChip(preset = preset, onApply = onApplyPreset, onDelete = onDeletePreset)
                }
                builtinPresets.forEach { preset ->
                    PresetChip(preset = preset, onApply = onApplyPreset, onDelete = onDeletePreset)
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MiuixTheme.colorScheme.tertiaryContainer)
                        .clickable(onClick = onOpenSavePreset)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Plus,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = "存方案",
                        style = MiuixTheme.textStyles.footnote2,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
            }
        }

        CompactCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 9.dp)
                    .alpha(if (activeSlider == null || activeSlider == "fontSize") 1f else 0.14f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "字号",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                StepChip(
                    label = "A−",
                    enabled = settings.fontSizeSp > ReaderSettings.MIN_FONT_SIZE,
                ) {
                    onChange(
                        settings.copy(
                            fontSizeSp = (settings.fontSizeSp - 1f).coerceAtLeast(ReaderSettings.MIN_FONT_SIZE),
                        ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                SlimSlider(
                    value = settings.fontSizeSp,
                    range = ReaderSettings.MIN_FONT_SIZE..ReaderSettings.MAX_FONT_SIZE,
                    steps = 15,
                    onDragStart = { onDragState("fontSize") },
                    onDragEnd = { onDragState(null) },
                    onValueChange = { onChange(settings.copy(fontSizeSp = it.roundToInt().toFloat())) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StepChip(
                    label = "A+",
                    enabled = settings.fontSizeSp < ReaderSettings.MAX_FONT_SIZE,
                ) {
                    onChange(
                        settings.copy(
                            fontSizeSp = (settings.fontSizeSp + 1f).coerceAtMost(ReaderSettings.MAX_FONT_SIZE),
                        ),
                    )
                }
                Text(
                    text = "${settings.fontSizeSp.roundToInt()}",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.width(30.dp),
                    textAlign = TextAlign.End,
                )
            }

            RowDivider(otherAlpha)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 9.dp)
                    .alpha(if (activeSlider == null || activeSlider == "lineHeight") 1f else 0.14f),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "行距",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.width(42.dp),
                    )
                    SlimSlider(
                        value = settings.lineHeight,
                        range = ReaderSettings.LINE_HEIGHT_RANGE,
                        steps = 19,
                        onDragStart = { onDragState("lineHeight") },
                        onDragEnd = { onDragState(null) },
                        onValueChange = { onChange(settings.copy(lineHeight = it)) },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = String.format(Locale.ROOT, "%.2f", settings.lineHeight),
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.width(36.dp),
                        textAlign = TextAlign.End,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 42.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lineHeightPresets.forEach { (label, v) ->
                        val selected = abs(settings.lineHeight - v) < 0.04f
                        MiniPresetChip(
                            label = label,
                            selected = selected,
                            onClick = { onChange(settings.copy(lineHeight = v)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            RowDivider(otherAlpha)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 9.dp)
                    .alpha(if (activeSlider == null || activeSlider == "brightness") 1f else 0.14f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "亮度",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                val followSystem = settings.brightness < 0f
                SlimSlider(
                    value = if (followSystem) 0.5f else settings.brightness.coerceIn(0.1f, 1f),
                    range = 0.1f..1f,
                    steps = 18,
                    enabled = !followSystem,
                    onDragStart = { onDragState("brightness") },
                    onDragEnd = { onDragState(null) },
                    onValueChange = { onChange(settings.copy(brightness = it)) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                MiniPresetChip(
                    label = "自动",
                    selected = followSystem,
                    onClick = { onChange(settings.copy(brightness = if (followSystem) 0.6f else -1f)) },
                    modifier = Modifier.width(52.dp),
                )
            }
        }

        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val paperImageLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent(),
        ) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val oldPath = settings.paperImagePath
                PaperImageStore.importBackgroundImage(context, uri).onSuccess { newPath ->
                    if (oldPath != newPath) PaperImageStore.deleteIfOwned(context, oldPath)
                    onChange(settings.copy(paperTexture = PaperTexture.Image, paperImagePath = newPath))
                }
            }
        }

        CompactCard(modifier = Modifier.alpha(otherAlpha)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "纸纹与护眼",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    if (settings.paperTexture == PaperTexture.Image || !settings.paperImagePath.isNullOrBlank()) {
                        Text(
                            text = "换背景图",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { paperImageLauncher.launch("image/*") },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PaperTexture.entries.forEach { tex ->
                        MiniPresetChip(
                            label = tex.label,
                            selected = settings.paperTexture == tex,
                            onClick = {
                                if (tex == PaperTexture.Image && settings.paperImagePath.isNullOrBlank()) {
                                    paperImageLauncher.launch("image/*")
                                } else {
                                    onChange(settings.copy(paperTexture = tex))
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (settings.paperTexture == PaperTexture.Image) {
                    InlineSliderRow(
                        label = "压暗",
                        valueText = "${(settings.paperImageDimAlpha * 100).roundToInt()}%",
                        value = settings.paperImageDimAlpha,
                        range = ReaderSettings.PAPER_DIM_RANGE,
                        steps = 14,
                        sliderId = "paperDim",
                        activeSlider = activeSlider,
                        onDragState = onDragState,
                        onValueChange = { onChange(settings.copy(paperImageDimAlpha = it)) },
                    )
                }
                InlineSliderRow(
                    label = "色温",
                    valueText = "${(settings.warmthTintAlpha * 100).roundToInt()}%",
                    value = settings.warmthTintAlpha,
                    range = ReaderSettings.WARMTH_TINT_RANGE,
                    steps = 13,
                    sliderId = "warmthTint",
                    activeSlider = activeSlider,
                    onDragState = onDragState,
                    onValueChange = { onChange(settings.copy(warmthTintAlpha = it)) },
                )
            }
        }

        CompactCard(modifier = Modifier.alpha(otherAlpha)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "翻页方式",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    pageModeRows.forEach { rowModes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            rowModes.forEach { mode ->
                                MiniPresetChip(
                                    label = mode.label,
                                    selected = settings.pageMode == mode,
                                    onClick = { onChange(settings.copy(pageMode = mode)) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(4 - rowModes.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (settings.pageMode == PageMode.Instant) {
                    RowDivider(1f)
                    CompactSwitchRow(
                        title = "墨水屏微闪",
                        checked = settings.eInkFlash,
                        onCheckedChange = { onChange(settings.copy(eInkFlash = it)) },
                    )
                } else {
                    RowDivider(1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "翻页速度",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.width(64.dp),
                        )
                        SegmentedControl(
                            options = pageTurnSpeedLabels,
                            selectedIndex = settings.pageTurnSpeed.ordinal,
                            onSelect = { onChange(settings.copy(pageTurnSpeed = PageTurnSpeed.entries[it])) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetChip(
    preset: ReaderPreset,
    onApply: (ReaderPreset) -> Unit,
    onDelete: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable { onApply(preset) }
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = preset.name,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurface,
        )
        if (!preset.isBuiltin) {
            Icon(
                imageVector = TablerOutlineIcons.Trash,
                contentDescription = "删除方案",
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .size(13.dp)
                    .clickable { onDelete(preset.id) },
            )
        }
    }
}
