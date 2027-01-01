package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.BodyAlign
import com.shuli.reader.data.ChineseConversion
import com.shuli.reader.data.CustomFontInfo
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.PunctStyle
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.TitleAlign
import com.shuli.reader.ui.components.SegmentedControl
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

private val bodyAlignLabels = BodyAlign.entries.map { it.label }
private val indentLabels = listOf("无", "2 字", "3 字", "4 字")
private val typographySubTabs = listOf("正文", "标题")
private val titleAlignLabels = TitleAlign.entries.map { it.label }
private val chineseConversionLabels = ChineseConversion.entries.map { it.label }
private val punctStyleLabels = PunctStyle.entries.map { it.label }

/**
 * 排版设置页：顶部二级分段切换「正文 | 标题」，
 * 两者复用同一套 [ZoneTypographyCard]（字体下拉含导入 / 颜色 / 字号 / 字距 / 行距 / 段距）。
 */
@Composable
internal fun TypographyTab(
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SegmentedControl(
            options = typographySubTabs,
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
                .heightIn(max = 330.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (subTab == 0) {
                BodyTypographySection(
                    settings = settings,
                    fontManager = fontManager,
                    customFonts = customFonts,
                    openMenuId = openMenuId,
                    activeSlider = activeSlider,
                    otherAlpha = otherAlpha,
                    onToggleMenu = onToggleMenu,
                    onImportFont = onImportFont,
                    onRenameCustomFont = onRenameCustomFont,
                    onDeleteCustomFont = onDeleteCustomFont,
                    onDragState = onDragState,
                    onChange = onChange,
                )
            } else {
                TitleTypographySection(
                    settings = settings,
                    fontManager = fontManager,
                    customFonts = customFonts,
                    openMenuId = openMenuId,
                    activeSlider = activeSlider,
                    otherAlpha = otherAlpha,
                    onToggleMenu = onToggleMenu,
                    onImportFont = onImportFont,
                    onRenameCustomFont = onRenameCustomFont,
                    onDeleteCustomFont = onDeleteCustomFont,
                    onDragState = onDragState,
                    onChange = onChange,
                )
            }
        }
    }
}

@Composable
private fun BodyTypographySection(
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
    openMenuId: String?,
    activeSlider: String?,
    otherAlpha: Float,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onImportFont: ((String) -> Unit) -> Unit,
    onRenameCustomFont: (id: String, currentName: String) -> Unit,
    onDeleteCustomFont: (String) -> Unit,
    onDragState: (String?) -> Unit,
    onChange: (ReaderSettings) -> Unit,
) {
    ZoneTypographyCard(
        fontMenuId = "bodyFont",
        fontId = settings.bodyFontId,
        fontWeight = settings.bodyFontWeight,
        fontWeightSliderId = "bodyFontWeight",
        onFontWeightChange = { onChange(settings.copy(bodyFontWeight = it)) },
        fontManager = fontManager,
        customFonts = customFonts,
        openMenuId = openMenuId,
        onToggleMenu = onToggleMenu,
        onFontChange = { onChange(settings.copy(bodyFontId = it)) },
        onImportFont = onImportFont,
        onRenameCustomFont = onRenameCustomFont,
        onDeleteCustomFont = onDeleteCustomFont,
        colorArgb = settings.customTextColorArgb,
        onColorChange = { onChange(settings.copy(customTextColorArgb = it)) },
        fontSizeSp = settings.fontSizeSp,
        fontSizeRange = ReaderSettings.MIN_FONT_SIZE..ReaderSettings.MAX_FONT_SIZE,
        fontSizeSteps = 15,
        fontSizeSliderId = "bodyFontSize",
        onFontSizeChange = { onChange(settings.copy(fontSizeSp = it.roundToInt().toFloat())) },
        letterSpacingEm = settings.letterSpacingEm,
        letterSpacingRange = ReaderSettings.LETTER_SPACING_RANGE,
        letterSpacingSteps = 12,
        letterSpacingSliderId = "bodyLetterSpacing",
        onLetterSpacingChange = { onChange(settings.copy(letterSpacingEm = it)) },
        letterSpacingHint = "两端对齐时作为最小基础间距",
        lineHeight = settings.lineHeight,
        lineHeightRange = ReaderSettings.LINE_HEIGHT_RANGE,
        lineHeightSteps = 19,
        lineHeightSliderId = "bodyLineHeight",
        onLineHeightChange = { onChange(settings.copy(lineHeight = it)) },
        paragraphSpacingEm = settings.paragraphSpacing,
        paragraphSpacingRange = ReaderSettings.PARAGRAPH_SPACING_RANGE,
        paragraphSpacingSteps = 15,
        paragraphSpacingSliderId = "bodyParagraphSpacing",
        onParagraphSpacingChange = { onChange(settings.copy(paragraphSpacing = it)) },
        activeSlider = activeSlider,
        otherAlpha = otherAlpha,
        onDragState = onDragState,
        extraContent = {
            if (settings.bodyIndentApplies && settings.paragraphSpacing <= 0.01f && settings.firstLineIndentEm <= 0.01f) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x1FF59E0B))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .alpha(otherAlpha),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "段距与缩进均为 0，段落易粘连",
                        style = MiuixTheme.textStyles.footnote2,
                        color = Color(0xFFB45309),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "恢复缩进",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onChange(settings.copy(firstLineIndentEm = 2f)) },
                    )
                }
            }
            RowDivider(otherAlpha)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .alpha(otherAlpha),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "对齐",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.width(42.dp),
                    )
                    SegmentedControl(
                        options = bodyAlignLabels,
                        selectedIndex = settings.bodyAlign.ordinal,
                        onSelect = { onChange(settings.copy(bodyAlign = BodyAlign.entries[it])) },
                        modifier = Modifier.weight(1f),
                    )
                }
                val indentIndex = ReaderSettings.INDENT_OPTIONS.indexOfFirst {
                    abs(it - settings.firstLineIndentEm) < 0.1f
                }.coerceAtLeast(0)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "缩进",
                        style = MiuixTheme.textStyles.body2,
                        color = if (settings.bodyIndentApplies) {
                            MiuixTheme.colorScheme.onSurface
                        } else {
                            MiuixTheme.colorScheme.disabledOnSurface
                        },
                        modifier = Modifier.width(42.dp),
                    )
                    SegmentedControl(
                        options = indentLabels,
                        selectedIndex = indentIndex,
                        enabled = settings.bodyIndentApplies,
                        onSelect = { onChange(settings.copy(firstLineIndentEm = ReaderSettings.INDENT_OPTIONS[it])) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    )

    SectionLabel("正文边距", otherAlpha)
    CompactCard {
        InlineSliderRow(
            label = "上边",
            valueText = "${settings.bodyPaddingTopDp}dp",
            value = settings.bodyPaddingTopDp.toFloat(),
            range = ReaderSettings.SECTION_PADDING_RANGE.first.toFloat()..
                ReaderSettings.SECTION_PADDING_RANGE.last.toFloat(),
            steps = 48,
            sliderId = "bodyTop",
            activeSlider = activeSlider,
            onDragState = onDragState,
            onValueChange = { onChange(settings.copy(bodyPaddingTopDp = it.roundToInt())) },
        )
        RowDivider(otherAlpha)
        InlineSliderRow(
            label = "下边",
            valueText = "${settings.bodyPaddingBottomDp}dp",
            value = settings.bodyPaddingBottomDp.toFloat(),
            range = ReaderSettings.SECTION_PADDING_RANGE.first.toFloat()..
                ReaderSettings.SECTION_PADDING_RANGE.last.toFloat(),
            steps = 48,
            sliderId = "bodyBottom",
            activeSlider = activeSlider,
            onDragState = onDragState,
            onValueChange = { onChange(settings.copy(bodyPaddingBottomDp = it.roundToInt())) },
        )
        RowDivider(otherAlpha)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (activeSlider == null || activeSlider == "padding") 1f else 0.14f),
        ) {
            InlineSliderRow(
                label = "左右",
                valueText = "${settings.horizontalPaddingDp}dp",
                value = settings.horizontalPaddingDp.toFloat(),
                range = ReaderSettings.MIN_HORIZONTAL_PADDING.toFloat()..
                    ReaderSettings.MAX_HORIZONTAL_PADDING.toFloat(),
                steps = 30,
                sliderId = "padding",
                activeSlider = activeSlider,
                onDragState = onDragState,
                onValueChange = { onChange(settings.copy(horizontalPaddingDp = it.roundToInt())) },
            )
            if (settings.bodyHangAllowed && settings.hangPunct && !settings.effectiveHangPunct) {
                Text(
                    text = "边距低于 0.6em，已自动暂停行末悬挂防裁切",
                    style = MiuixTheme.textStyles.footnote2,
                    color = Color(0xFFB45309),
                    modifier = Modifier.padding(start = 52.dp, end = 14.dp, bottom = 6.dp),
                )
            }
        }
    }

    SectionLabel("中文微排版", otherAlpha)
    CompactCard(modifier = Modifier.alpha(otherAlpha)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "简繁",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                SegmentedControl(
                    options = chineseConversionLabels,
                    selectedIndex = settings.chineseConversion.ordinal,
                    onSelect = { onChange(settings.copy(chineseConversion = ChineseConversion.entries[it])) },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "标点",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                SegmentedControl(
                    options = punctStyleLabels,
                    selectedIndex = settings.punctStyle.ordinal,
                    onSelect = { onChange(settings.copy(punctStyle = PunctStyle.entries[it])) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        RowDivider(1f)
        CompactSwitchRow(
            title = "连续标点挤压",
            summary = "经字体探针确认留白 ≥ 0.35em 才挤压",
            checked = settings.compactPunct,
            onCheckedChange = { onChange(settings.copy(compactPunct = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "标点弹性挤进",
            summary = "回退前微压孤立标点（≤ 0.22em）",
            checked = settings.elasticSqueeze,
            onCheckedChange = { onChange(settings.copy(elasticSqueeze = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "行末标点悬挂",
            summary = "仅两端对齐与右对齐时将句读挂出版心外侧",
            checked = settings.hangPunct,
            enabled = settings.bodyHangAllowed,
            onCheckedChange = { onChange(settings.copy(hangPunct = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "中西文自动间距",
            summary = "汉字与西文/数字交界插入 ¼em",
            checked = settings.autoSpace,
            onCheckedChange = { onChange(settings.copy(autoSpace = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "数字与量词间距",
            summary = "「2026 年 12 月」与「2026年12月」切换",
            checked = settings.autoSpaceNumberUnits,
            enabled = settings.autoSpace,
            onCheckedChange = { onChange(settings.copy(autoSpaceNumberUnits = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "末行防孤字",
            summary = "段末不足 2 字时回退上一行重断",
            checked = settings.minLastLineGlyphs >= 2,
            onCheckedChange = { onChange(settings.copy(minLastLineGlyphs = if (it) 2 else 0)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "分页防孤寡行",
            summary = "避免段末单行孤立落在下一页页首",
            checked = settings.widowOrphanControl,
            onCheckedChange = { onChange(settings.copy(widowOrphanControl = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "破折号/省略号禁行首",
            summary = "关闭时允许落行首（仍不拆成对符号）",
            checked = settings.strictBreakDashEllipsis,
            onCheckedChange = { onChange(settings.copy(strictBreakDashEllipsis = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "西文短串软断行",
            summary = "允许在日期/连字符等 - , / 后换行",
            checked = settings.allowShortAsciiBreak,
            onCheckedChange = { onChange(settings.copy(allowShortAsciiBreak = it)) },
        )
        RowDivider(1f)
        CompactSwitchRow(
            title = "导入时合并硬换行",
            summary = "仅对新导入的定宽 TXT 生效",
            checked = settings.mergeHardWraps,
            onCheckedChange = { onChange(settings.copy(mergeHardWraps = it)) },
        )
    }
}

@Composable
private fun TitleTypographySection(
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
    openMenuId: String?,
    activeSlider: String?,
    otherAlpha: Float,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onImportFont: ((String) -> Unit) -> Unit,
    onRenameCustomFont: (id: String, currentName: String) -> Unit,
    onDeleteCustomFont: (String) -> Unit,
    onDragState: (String?) -> Unit,
    onChange: (ReaderSettings) -> Unit,
) {
    ZoneTypographyCard(
        fontMenuId = "titleFont",
        fontId = settings.titleFontId,
        fontWeight = settings.titleFontWeight,
        fontWeightSliderId = "titleFontWeight",
        onFontWeightChange = { onChange(settings.copy(titleFontWeight = it)) },
        fontManager = fontManager,
        customFonts = customFonts,
        openMenuId = openMenuId,
        onToggleMenu = onToggleMenu,
        onFontChange = { onChange(settings.copy(titleFontId = it)) },
        onImportFont = onImportFont,
        onRenameCustomFont = onRenameCustomFont,
        onDeleteCustomFont = onDeleteCustomFont,
        colorArgb = settings.titleTextColorArgb,
        onColorChange = { onChange(settings.copy(titleTextColorArgb = it)) },
        fontSizeSp = settings.titleFontSizeSp,
        fontSizeRange = ReaderSettings.TITLE_FONT_SIZE_RANGE,
        fontSizeSteps = 26,
        fontSizeSliderId = "titleFontSize",
        onFontSizeChange = { onChange(settings.copy(titleFontSizeSp = it.roundToInt().toFloat())) },
        letterSpacingEm = settings.titleLetterSpacingEm,
        letterSpacingRange = ReaderSettings.WIDE_LETTER_SPACING_RANGE,
        letterSpacingSteps = 22,
        letterSpacingSliderId = "titleLetterSpacing",
        onLetterSpacingChange = { onChange(settings.copy(titleLetterSpacingEm = it)) },
        lineHeight = settings.titleLineHeight,
        lineHeightRange = ReaderSettings.TITLE_LINE_HEIGHT_RANGE,
        lineHeightSteps = 24,
        lineHeightSliderId = "titleLineHeight",
        onLineHeightChange = { onChange(settings.copy(titleLineHeight = it)) },
        paragraphSpacingEm = settings.titleSpacingAfterEm,
        paragraphSpacingRange = ReaderSettings.TITLE_SPACING_AFTER_RANGE,
        paragraphSpacingSteps = 25,
        paragraphSpacingSliderId = "titleSpacingAfter",
        onParagraphSpacingChange = { onChange(settings.copy(titleSpacingAfterEm = it)) },
        activeSlider = activeSlider,
        otherAlpha = otherAlpha,
        onDragState = onDragState,
        extraContent = {
            RowDivider(otherAlpha)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .alpha(otherAlpha),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "对齐",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.width(42.dp),
                )
                SegmentedControl(
                    options = titleAlignLabels,
                    selectedIndex = settings.titleAlign.ordinal,
                    onSelect = { onChange(settings.copy(titleAlign = TitleAlign.entries[it])) },
                    modifier = Modifier.weight(1f),
                )
            }
        },
    )
}
