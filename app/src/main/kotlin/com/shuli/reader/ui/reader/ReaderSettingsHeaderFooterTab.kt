package com.shuli.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp
import com.iconkit.tabler.outline.ChevronDown
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.CustomFontInfo
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.HeaderFooterMode
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.SlotContent
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

private val hfModes = HeaderFooterMode.entries.map { it.label }
private val hfSubTabs = listOf("页眉", "页脚")

private fun buildSlotOptions(samples: Map<SlotContent, String>): List<InlineDropdownOption> =
    SlotContent.entries.map { slot ->
        val sample = samples[slot]?.takeIf { it.isNotBlank() }
        val text = if (sample != null && slot != SlotContent.Empty) {
            "${slot.label} · ${if (sample.length > 10) sample.take(10) + "…" else sample}"
        } else {
            slot.label
        }
        InlineDropdownOption(id = slot.name, label = text)
    }

/**
 * 眉脚设置页：顶部共享「显示」控制条 + 二级分段切换「页眉 | 页脚」，
 * 槽位与四区字体均复用自绘 [InlineDropdownTriggerRow] 与 [ZoneTypographyCard]。
 */
@Composable
internal fun HeaderFooterTab(
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
    slotSamples: Map<SlotContent, String> = emptyMap(),
    openMenuId: String?,
    activeSlider: String?,
    otherAlpha: Float,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onDismissMenu: () -> Unit,
    onImportFont: ((String) -> Unit) -> Unit,
    onRenameCustomFont: (id: String, currentName: String) -> Unit,
    onDeleteCustomFont: (String) -> Unit,
    onDragState: (String?) -> Unit,
    onChange: (ReaderSettings) -> Unit,
) {
    var subTab by remember { mutableIntStateOf(0) }
    val slotOptions = remember(slotSamples) { buildSlotOptions(slotSamples) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CompactCard(modifier = Modifier.alpha(otherAlpha)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "显示",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                SegmentedControl(
                    options = hfModes,
                    selectedIndex = settings.headerFooterMode.ordinal,
                    onSelect = { onChange(settings.copy(headerFooterMode = HeaderFooterMode.entries[it])) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        SegmentedControl(
            options = hfSubTabs,
            selectedIndex = subTab,
            onSelect = {
                onDragState(null)
                onDismissMenu()
                subTab = it
            },
            modifier = Modifier.fillMaxWidth().alpha(otherAlpha),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (subTab == 0) {
                HeaderFooterZoneSection(
                    prefix = "header",
                    left = settings.headerLeft,
                    center = settings.headerCenter,
                    right = settings.headerRight,
                    onLeft = { onChange(settings.copy(headerLeft = it)) },
                    onCenter = { onChange(settings.copy(headerCenter = it)) },
                    onRight = { onChange(settings.copy(headerRight = it)) },
                    fontId = settings.headerFontId,
                    fontWeight = settings.headerFontWeight,
                    onFontWeight = { onChange(settings.copy(headerFontWeight = it)) },
                    fontManager = fontManager,
                    customFonts = customFonts,
                    onFont = { onChange(settings.copy(headerFontId = it)) },
                    onImportFont = onImportFont,
                    onRenameCustomFont = onRenameCustomFont,
                    onDeleteCustomFont = onDeleteCustomFont,
                    colorArgb = settings.headerTextColorArgb,
                    onColor = { onChange(settings.copy(headerTextColorArgb = it)) },
                    alpha = settings.headerAlpha,
                    onAlpha = { onChange(settings.copy(headerAlpha = it)) },
                    fontSizeSp = settings.headerFontSizeSp,
                    onFontSize = { onChange(settings.copy(headerFontSizeSp = it.roundToInt().toFloat())) },
                    letterSpacingEm = settings.headerLetterSpacingEm,
                    onLetterSpacing = { onChange(settings.copy(headerLetterSpacingEm = it)) },
                    lineHeight = settings.headerLineHeight,
                    onLineHeight = { onChange(settings.copy(headerLineHeight = it)) },
                    paddingTopDp = settings.headerPaddingTopDp,
                    onPaddingTop = { onChange(settings.copy(headerPaddingTopDp = it.roundToInt())) },
                    paddingBottomDp = settings.headerPaddingBottomDp,
                    onPaddingBottom = { onChange(settings.copy(headerPaddingBottomDp = it.roundToInt())) },
                    showDivider = settings.showHeaderDivider,
                    onShowDivider = { onChange(settings.copy(showHeaderDivider = it)) },
                    slotOptions = slotOptions,
                    slotSamples = slotSamples,
                    openMenuId = openMenuId,
                    activeSlider = activeSlider,
                    otherAlpha = otherAlpha,
                    onToggleMenu = onToggleMenu,
                    onDragState = onDragState,
                )
            } else {
                HeaderFooterZoneSection(
                    prefix = "footer",
                    left = settings.footerLeft,
                    center = settings.footerCenter,
                    right = settings.footerRight,
                    onLeft = { onChange(settings.copy(footerLeft = it)) },
                    onCenter = { onChange(settings.copy(footerCenter = it)) },
                    onRight = { onChange(settings.copy(footerRight = it)) },
                    fontId = settings.footerFontId,
                    fontWeight = settings.footerFontWeight,
                    onFontWeight = { onChange(settings.copy(footerFontWeight = it)) },
                    fontManager = fontManager,
                    customFonts = customFonts,
                    onFont = { onChange(settings.copy(footerFontId = it)) },
                    onImportFont = onImportFont,
                    onRenameCustomFont = onRenameCustomFont,
                    onDeleteCustomFont = onDeleteCustomFont,
                    colorArgb = settings.footerTextColorArgb,
                    onColor = { onChange(settings.copy(footerTextColorArgb = it)) },
                    alpha = settings.footerAlpha,
                    onAlpha = { onChange(settings.copy(footerAlpha = it)) },
                    fontSizeSp = settings.footerFontSizeSp,
                    onFontSize = { onChange(settings.copy(footerFontSizeSp = it.roundToInt().toFloat())) },
                    letterSpacingEm = settings.footerLetterSpacingEm,
                    onLetterSpacing = { onChange(settings.copy(footerLetterSpacingEm = it)) },
                    lineHeight = settings.footerLineHeight,
                    onLineHeight = { onChange(settings.copy(footerLineHeight = it)) },
                    paddingTopDp = settings.footerPaddingTopDp,
                    onPaddingTop = { onChange(settings.copy(footerPaddingTopDp = it.roundToInt())) },
                    paddingBottomDp = settings.footerPaddingBottomDp,
                    onPaddingBottom = { onChange(settings.copy(footerPaddingBottomDp = it.roundToInt())) },
                    showDivider = settings.showFooterDivider,
                    onShowDivider = { onChange(settings.copy(showFooterDivider = it)) },
                    slotOptions = slotOptions,
                    slotSamples = slotSamples,
                    openMenuId = openMenuId,
                    activeSlider = activeSlider,
                    otherAlpha = otherAlpha,
                    onToggleMenu = onToggleMenu,
                    onDragState = onDragState,
                )
            }
        }
    }
}

@Composable
private fun HeaderFooterZoneSection(
    prefix: String,
    left: SlotContent,
    center: SlotContent,
    right: SlotContent,
    onLeft: (SlotContent) -> Unit,
    onCenter: (SlotContent) -> Unit,
    onRight: (SlotContent) -> Unit,
    fontId: String,
    fontWeight: Int,
    onFontWeight: (Int) -> Unit,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
    onFont: (String) -> Unit,
    onImportFont: ((String) -> Unit) -> Unit,
    onRenameCustomFont: (id: String, currentName: String) -> Unit,
    onDeleteCustomFont: (String) -> Unit,
    colorArgb: Int?,
    onColor: (Int?) -> Unit,
    alpha: Float,
    onAlpha: (Float) -> Unit,
    fontSizeSp: Float,
    onFontSize: (Float) -> Unit,
    letterSpacingEm: Float,
    onLetterSpacing: (Float) -> Unit,
    lineHeight: Float,
    onLineHeight: (Float) -> Unit,
    paddingTopDp: Int,
    onPaddingTop: (Float) -> Unit,
    paddingBottomDp: Int,
    onPaddingBottom: (Float) -> Unit,
    showDivider: Boolean,
    onShowDivider: (Boolean) -> Unit,
    slotOptions: List<InlineDropdownOption>,
    slotSamples: Map<SlotContent, String>,
    openMenuId: String?,
    activeSlider: String?,
    otherAlpha: Float,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onDragState: (String?) -> Unit,
) {
    val labelPrefix = if (prefix == "header") "页眉" else "页脚"
    var marginsExpanded by remember(prefix) { mutableStateOf(false) }
    CompactCard(modifier = Modifier.alpha(otherAlpha)) {
        SlotTriggerRow(
            menuId = "${prefix}Left",
            label = "左侧",
            selected = left,
            slotOptions = slotOptions,
            sampleText = slotSamples[left],
            isExpanded = openMenuId == "${prefix}Left",
            onToggleMenu = onToggleMenu,
            onSelect = onLeft,
        )
        RowDivider(1f)
        SlotTriggerRow(
            menuId = "${prefix}Center",
            label = "中间",
            selected = center,
            slotOptions = slotOptions,
            sampleText = slotSamples[center],
            isExpanded = openMenuId == "${prefix}Center",
            onToggleMenu = onToggleMenu,
            onSelect = onCenter,
        )
        RowDivider(1f)
        SlotTriggerRow(
            menuId = "${prefix}Right",
            label = "右侧",
            selected = right,
            slotOptions = slotOptions,
            sampleText = slotSamples[right],
            isExpanded = openMenuId == "${prefix}Right",
            onToggleMenu = onToggleMenu,
            onSelect = onRight,
        )
    }

    SectionLabel("${labelPrefix}样式", otherAlpha)
    ZoneTypographyCard(
        fontMenuId = "${prefix}Font",
        fontId = fontId,
        fontWeight = fontWeight,
        fontWeightSliderId = "${prefix}FontWeight",
        onFontWeightChange = onFontWeight,
        fontManager = fontManager,
        customFonts = customFonts,
        openMenuId = openMenuId,
        onToggleMenu = onToggleMenu,
        onFontChange = onFont,
        onImportFont = onImportFont,
        onRenameCustomFont = onRenameCustomFont,
        onDeleteCustomFont = onDeleteCustomFont,
        colorArgb = colorArgb,
        onColorChange = onColor,
        alpha = alpha,
        alphaSliderId = "${prefix}Alpha",
        onAlphaChange = onAlpha,
        fontSizeSp = fontSizeSp,
        fontSizeRange = ReaderSettings.HF_SIZE_RANGE,
        fontSizeSteps = 9,
        fontSizeSliderId = "${prefix}FontSize",
        onFontSizeChange = onFontSize,
        letterSpacingEm = letterSpacingEm,
        letterSpacingRange = ReaderSettings.WIDE_LETTER_SPACING_RANGE,
        letterSpacingSteps = 22,
        letterSpacingSliderId = "${prefix}LetterSpacing",
        onLetterSpacingChange = onLetterSpacing,
        lineHeight = lineHeight,
        lineHeightRange = ReaderSettings.HF_LINE_HEIGHT_RANGE,
        lineHeightSteps = 15,
        lineHeightSliderId = "${prefix}LineHeight",
        onLineHeightChange = onLineHeight,
        activeSlider = activeSlider,
        otherAlpha = otherAlpha,
        onDragState = onDragState,
    )

    SectionLabel("边距与线", otherAlpha)
    CompactCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(otherAlpha)
                .clickable { marginsExpanded = !marginsExpanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "边距",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "上 ${paddingTopDp}dp · 下 ${paddingBottomDp}dp",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Icon(
                imageVector = TablerOutlineIcons.ChevronDown,
                contentDescription = if (marginsExpanded) "收起边距" else "展开边距",
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(16.dp).rotate(if (marginsExpanded) 180f else 0f),
            )
        }
        AnimatedVisibility(
            visible = marginsExpanded,
            enter = expandVertically() + fadeIn(tween(180)),
            exit = shrinkVertically() + fadeOut(tween(140)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                RowDivider(otherAlpha)
                InlineSliderRow(
                    label = "上边",
                    valueText = "${paddingTopDp}dp",
                    value = paddingTopDp.toFloat(),
                    range = ReaderSettings.SECTION_PADDING_RANGE.first.toFloat()..
                        ReaderSettings.SECTION_PADDING_RANGE.last.toFloat(),
                    steps = 48,
                    sliderId = "${prefix}PadTop",
                    activeSlider = activeSlider,
                    onDragState = onDragState,
                    onValueChange = onPaddingTop,
                )
                RowDivider(otherAlpha)
                InlineSliderRow(
                    label = "下边",
                    valueText = "${paddingBottomDp}dp",
                    value = paddingBottomDp.toFloat(),
                    range = ReaderSettings.SECTION_PADDING_RANGE.first.toFloat()..
                        ReaderSettings.SECTION_PADDING_RANGE.last.toFloat(),
                    steps = 48,
                    sliderId = "${prefix}PadBottom",
                    activeSlider = activeSlider,
                    onDragState = onDragState,
                    onValueChange = onPaddingBottom,
                )
            }
        }
        RowDivider(otherAlpha)
        Box(modifier = Modifier.alpha(otherAlpha)) {
            CompactSwitchRow(
                title = "分隔线",
                checked = showDivider,
                onCheckedChange = onShowDivider,
            )
        }
    }
}

@Composable
private fun SlotTriggerRow(
    menuId: String,
    label: String,
    selected: SlotContent,
    slotOptions: List<InlineDropdownOption>,
    sampleText: String?,
    isExpanded: Boolean,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onSelect: (SlotContent) -> Unit,
) {
    val displayValue = if (!sampleText.isNullOrBlank() && selected != SlotContent.Empty) {
        val shortSample = if (sampleText.length > 8) sampleText.take(8) + "…" else sampleText
        "${selected.label} · $shortSample"
    } else {
        selected.label
    }
    InlineDropdownTriggerRow(
        label = label,
        selectedLabel = displayValue,
        isExpanded = isExpanded,
        onBuildMenu = { anchor ->
            InlineDropdownMenuState(
                id = menuId,
                options = slotOptions,
                selectedId = selected.name,
                anchorBoundsInRoot = anchor,
                menuWidthDp = 224,
                onSelect = { pickedName -> onSelect(SlotContent.valueOf(pickedName)) },
            )
        },
        onToggleMenu = onToggleMenu,
    )
}
