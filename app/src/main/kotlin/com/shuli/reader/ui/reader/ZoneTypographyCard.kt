package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.CustomFontInfo
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.ReaderFontFamily
import com.shuli.reader.data.ReaderSettings
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SectionLabel(text: String, alpha: Float) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 10.dp, top = 2.dp).alpha(alpha),
    )
}

/** 四个文本区域（正文 / 标题 / 页眉 / 页脚）共用的字体下拉（含自定义导入）、颜色、透明度、字号、字距、行距、段距卡片。 */
@Composable
internal fun ZoneTypographyCard(
    fontMenuId: String,
    fontId: String,
    fontWeight: Int,
    fontWeightSliderId: String,
    onFontWeightChange: (Int) -> Unit,
    fontManager: CustomFontManager,
    customFonts: List<CustomFontInfo>,
    openMenuId: String?,
    onToggleMenu: (InlineDropdownMenuState) -> Unit,
    onFontChange: (String) -> Unit,
    onImportFont: ((String) -> Unit) -> Unit,
    onRenameCustomFont: (id: String, currentName: String) -> Unit,
    onDeleteCustomFont: (String) -> Unit,
    colorArgb: Int?,
    onColorChange: (Int?) -> Unit,
    fontSizeSp: Float,
    fontSizeRange: ClosedFloatingPointRange<Float>,
    fontSizeSteps: Int,
    fontSizeSliderId: String,
    onFontSizeChange: (Float) -> Unit,
    letterSpacingEm: Float,
    letterSpacingRange: ClosedFloatingPointRange<Float>,
    letterSpacingSteps: Int,
    letterSpacingSliderId: String,
    onLetterSpacingChange: (Float) -> Unit,
    lineHeight: Float,
    lineHeightRange: ClosedFloatingPointRange<Float>,
    lineHeightSteps: Int,
    lineHeightSliderId: String,
    onLineHeightChange: (Float) -> Unit,
    activeSlider: String?,
    otherAlpha: Float,
    onDragState: (String?) -> Unit,
    alpha: Float? = null,
    alphaSliderId: String? = null,
    onAlphaChange: ((Float) -> Unit)? = null,
    letterSpacingHint: String? = null,
    paragraphSpacingEm: Float? = null,
    paragraphSpacingRange: ClosedFloatingPointRange<Float> = ReaderSettings.PARAGRAPH_SPACING_RANGE,
    paragraphSpacingSteps: Int = 15,
    paragraphSpacingSliderId: String? = null,
    onParagraphSpacingChange: ((Float) -> Unit)? = null,
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val selectedFontLabel = remember(fontId, customFonts) { fontManager.displayLabel(fontId) }
    val buildFontOptions: () -> List<InlineDropdownOption> = {
        val builtins = ReaderFontFamily.entries.map {
            InlineDropdownOption(
                id = it.id,
                label = it.label,
                previewTypeface = it.toTypeface(ReaderSettings.DEFAULT_BODY_FONT_WEIGHT),
            )
        }
        val customs = fontManager.familyGroups(customFonts).map { group ->
            val rep = group.variants.firstOrNull { it.detectedWeight == 400 } ?: group.variants.first()
            val label = if (group.variantCount > 1) "${group.displayName} (${group.variantCount}字重)" else group.displayName
            InlineDropdownOption(
                id = rep.fontId,
                label = label,
                previewTypeface = fontManager.resolveTypeface(rep.fontId, ReaderSettings.DEFAULT_BODY_FONT_WEIGHT),
                onRename = { onRenameCustomFont(rep.id, group.displayName) },
                onDelete = {
                    val removedIds = fontManager.deleteFamily(group.familyKey)
                    removedIds.forEach { fid ->
                        onDeleteCustomFont(CustomFontManager.extractCustomId(fid) ?: return@forEach)
                    }
                },
            )
        }
        builtins + customs
    }

    CompactCard {
        InlineDropdownTriggerRow(
            label = "字体",
            selectedLabel = selectedFontLabel,
            isExpanded = openMenuId == fontMenuId,
            onBuildMenu = { anchor ->
                InlineDropdownMenuState(
                    id = fontMenuId,
                    options = buildFontOptions(),
                    selectedId = fontId,
                    anchorBoundsInRoot = anchor,
                    menuWidthDp = 236,
                    footerActionLabel = "导入字体 (.ttf / .otf)",
                    onFooterAction = { onImportFont(onFontChange) },
                    onSelect = onFontChange,
                )
            },
            onToggleMenu = onToggleMenu,
            modifier = Modifier.alpha(otherAlpha),
        )
        RowDivider(otherAlpha)
        InlineSliderRow(
            label = "字重",
            valueText = "$fontWeight",
            value = fontWeight.toFloat(),
            range = ReaderSettings.MIN_FONT_WEIGHT.toFloat()..ReaderSettings.MAX_FONT_WEIGHT.toFloat(),
            steps = 8,
            sliderId = fontWeightSliderId,
            activeSlider = activeSlider,
            onDragState = onDragState,
            onValueChange = { onFontWeightChange(ReaderSettings.normalizeFontWeight(it.roundToInt())) },
        )
        RowDivider(otherAlpha)
        TextColorPickerRow(
            selectedArgb = colorArgb,
            onSelect = onColorChange,
            modifier = Modifier.alpha(otherAlpha),
        )
        if (alpha != null && alphaSliderId != null && onAlphaChange != null) {
            RowDivider(otherAlpha)
            InlineSliderRow(
                label = "透明",
                valueText = "${(alpha * 100).roundToInt()}%",
                value = alpha,
                range = ReaderSettings.HF_ALPHA_RANGE,
                steps = 16,
                sliderId = alphaSliderId,
                activeSlider = activeSlider,
                onDragState = onDragState,
                onValueChange = onAlphaChange,
            )
        }
        RowDivider(otherAlpha)
        InlineSliderRow(
            label = "字号",
            valueText = "${fontSizeSp.roundToInt()}sp",
            value = fontSizeSp,
            range = fontSizeRange,
            steps = fontSizeSteps,
            sliderId = fontSizeSliderId,
            activeSlider = activeSlider,
            onDragState = onDragState,
            onValueChange = onFontSizeChange,
        )
        RowDivider(otherAlpha)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (activeSlider == null || activeSlider == letterSpacingSliderId) 1f else 0.14f),
        ) {
            InlineSliderRow(
                label = "字距",
                valueText = String.format(Locale.ROOT, "%+.2f", letterSpacingEm),
                value = letterSpacingEm,
                range = letterSpacingRange,
                steps = letterSpacingSteps,
                sliderId = letterSpacingSliderId,
                activeSlider = activeSlider,
                onDragState = onDragState,
                onValueChange = onLetterSpacingChange,
            )
            if (abs(letterSpacingEm) > 0.001f) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 58.dp, end = 16.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = letterSpacingHint ?: "按字号比例调整字符间距",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "归零",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onLetterSpacingChange(0f) },
                    )
                }
            }
        }
        RowDivider(otherAlpha)
        InlineSliderRow(
            label = "行距",
            valueText = String.format(Locale.ROOT, "%.2f×", lineHeight),
            value = lineHeight,
            range = lineHeightRange,
            steps = lineHeightSteps,
            sliderId = lineHeightSliderId,
            activeSlider = activeSlider,
            onDragState = onDragState,
            onValueChange = onLineHeightChange,
        )
        if (paragraphSpacingEm != null && paragraphSpacingSliderId != null && onParagraphSpacingChange != null) {
            RowDivider(otherAlpha)
            InlineSliderRow(
                label = "段距",
                valueText = String.format(Locale.ROOT, "%.1fem", paragraphSpacingEm),
                value = paragraphSpacingEm,
                range = paragraphSpacingRange,
                steps = paragraphSpacingSteps,
                sliderId = paragraphSpacingSliderId,
                activeSlider = activeSlider,
                onDragState = onDragState,
                onValueChange = onParagraphSpacingChange,
            )
        }
        if (extraContent != null) {
            extraContent()
        }
    }
}

@Composable
internal fun TextColorPickerRow(
    selectedArgb: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCustomPicker by remember { mutableStateOf(false) }
    val isCustom = selectedArgb != null && ReaderSettings.TEXT_COLOR_PRESETS.none { it.second == selectedArgb }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "颜色",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReaderSettings.TEXT_COLOR_PRESETS.forEach { (label, argb) ->
                val selected = selectedArgb == argb
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelect(argb) }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(25.dp)
                            .clip(CircleShape)
                            .background(if (argb != null) Color(argb) else MiuixTheme.colorScheme.surfaceContainerHigh)
                            .border(
                                width = if (selected) 2.dp else 0.75.dp,
                                color = if (selected) {
                                    MiuixTheme.colorScheme.primary
                                } else {
                                    MiuixTheme.colorScheme.outline.copy(alpha = 0.3f)
                                },
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            argb == null -> Text(
                                text = "自",
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                            )
                            selected -> Icon(
                                imageVector = TablerOutlineIcons.Check,
                                contentDescription = null,
                                tint = if (Color(argb).luminance() > 0.55f) Color(0xFF1F2329) else Color.White,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showCustomPicker = true }
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(25.dp)
                        .clip(CircleShape)
                        .background(if (isCustom) Color(selectedArgb) else MiuixTheme.colorScheme.surfaceContainerHigh)
                        .border(
                            width = if (isCustom) 2.dp else 0.75.dp,
                            color = if (isCustom) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.3f),
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Plus,
                        contentDescription = "自定义颜色",
                        tint = if (isCustom) {
                            if (Color(selectedArgb).luminance() > 0.55f) Color(0xFF1F2329) else Color.White
                        } else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = "RGB",
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                    color = if (isCustom) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
        }
    }

    ColorPickerDialog(
        show = showCustomPicker,
        title = "自定义文字颜色",
        initialArgb = selectedArgb ?: 0xFF1F2329.toInt(),
        onConfirm = { argb ->
            onSelect(argb)
            showCustomPicker = false
        },
        onDismissRequest = { showCustomPicker = false },
    )
}
