package com.shuli.reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.CustomFontManager
import com.shuli.reader.data.ReaderPresetStore
import com.shuli.reader.data.ReaderSettings
import com.shuli.reader.data.SlotContent
import com.shuli.reader.ui.pages.FontImportDrawer
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val sheetTabs = listOf("常用", "排版", "眉脚", "更多")
internal val scopeLabels = listOf("全局", "本书")

/**
 * 紧凑分栏阅读设置面板：
 * - 默认「常用」页一屏免滚动，保留 55%+ 实时正文视野（见 [QuickTab]）；
 * - 「排版」（正文 / 标题）与「眉脚」（页眉 / 页脚）拆分至 [TypographyTab] 与 [HeaderFooterTab]；
 * - 弹窗组件（保存方案 / 重命名字体）拆分至 `ReaderSettingsDialogs.kt`。
 */
@Composable
fun ReaderSettingsSheet(
    show: Boolean,
    settings: ReaderSettings,
    fontManager: CustomFontManager,
    onDeleteCustomFont: (String) -> Unit,
    isBookScoped: Boolean,
    hasBookOverride: Boolean,
    onScopeChange: (Boolean) -> Unit,
    onResetBookOverride: () -> Unit,
    onChange: (ReaderSettings) -> Unit,
    onDismissRequest: () -> Unit,
    presetStore: ReaderPresetStore? = null,
    showScopeToggle: Boolean = true,
    palette: ReaderPalette? = null,
    slotSamples: Map<SlotContent, String> = emptyMap(),
) {
    val customFonts by fontManager.fonts.collectAsState()
    val userPresets = presetStore?.userPresets?.collectAsState()?.value.orEmpty()
    var selectedTab by remember { mutableIntStateOf(0) }
    var activeSlider by remember { mutableStateOf<String?>(null) }
    var openMenu by remember { mutableStateOf<InlineDropdownMenuState?>(null) }
    var sheetOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var sheetSize by remember { mutableStateOf(IntSize.Zero) }
    var pendingFontApply by remember { mutableStateOf<((String) -> Unit)?>(null) }
    var showFontImportDrawer by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var showBgColorPicker by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val startImportFont: ((String) -> Unit) -> Unit = { applyFn ->
        pendingFontApply = applyFn
        showFontImportDrawer = true
    }

    val otherAlpha by animateFloatAsState(
        targetValue = if (activeSlider != null) 0.14f else 1f,
        animationSpec = tween(140),
        label = "sheetDim",
    )
    // 下拉菜单展开时仅在 graphicsLayer 柔化弹窗内背景控件，零整树重组且不压暗上方实时阅读正文
    val sheetContentAlphaState = animateFloatAsState(
        targetValue = if (openMenu != null) 0.42f else 1f,
        animationSpec = tween(140),
        label = "menuBackdropFade",
    )

    val baseScheme = MiuixTheme.colorScheme
    val sheetBg = palette?.background ?: baseScheme.surface
    val effectiveScheme = remember(baseScheme, palette) {
        if (palette == null) baseScheme else {
            val cardSurface = if (palette.isDark) {
                lerp(palette.background, Color.White, 0.055f)
            } else {
                lerp(palette.background, Color.White, 0.58f)
            }
            baseScheme.copy(
                surface = palette.background,
                surfaceContainer = cardSurface,
                surfaceContainerHigh = palette.control,
                onSurface = palette.content,
                onSurfaceVariantSummary = palette.secondary,
                dividerLine = palette.line,
            )
        }
    }

    OverlayBottomSheet(
        show = show,
        title = null,
        backgroundColor = sheetBg,
        dimColor = if (activeSlider != null) Color.Transparent else Color.Black.copy(alpha = 0.28f),
        onDismissRequest = {
            activeSlider = null
            openMenu = null
            onDismissRequest()
        },
    ) {
        MiuixTheme(colors = effectiveScheme) {
        BackHandler(enabled = openMenu != null) {
            openMenu = null
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    sheetOriginInRoot = coords.positionInRoot()
                    sheetSize = coords.size
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp)
                    .graphicsLayer { alpha = sheetContentAlphaState.value },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 6.dp)
                        .alpha(otherAlpha),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showScopeToggle) {
                        CompactScopePill(
                            selectedIndex = if (isBookScoped) 1 else 0,
                            hasOverride = hasBookOverride,
                            onSelect = { onScopeChange(it == 1) },
                        )
                    } else {
                        Text(
                            text = "全局阅读设置",
                            style = MiuixTheme.textStyles.title4,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (showScopeToggle && isBookScoped && hasBookOverride) {
                        Text(
                            text = "重置本书",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onResetBookOverride)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    } else {
                        Text(
                            text = "恢复默认",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    openMenu = null
                                    onChange(ReaderSettings())
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }

                SheetTabStrip(
                    tabs = sheetTabs,
                    selectedIndex = selectedTab,
                    onSelect = {
                        selectedTab = it
                        openMenu = null
                    },
                    modifier = Modifier.alpha(otherAlpha),
                )

                Spacer(modifier = Modifier.height(12.dp))

                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                    label = "settingsTab",
                ) { tab ->
                    when (tab) {
                        0 -> QuickTab(
                            settings = settings,
                            builtinPresets = presetStore?.builtinPresets.orEmpty(),
                            userPresets = userPresets,
                            onApplyPreset = { onChange(it.settings) },
                            onDeletePreset = { presetStore?.deletePreset(it) },
                            onOpenSavePreset = { showSavePresetDialog = true },
                            onOpenBgColorPicker = { showBgColorPicker = true },
                            activeSlider = activeSlider,
                            otherAlpha = otherAlpha,
                            onDragState = { activeSlider = it },
                            onChange = onChange,
                        )

                        1 -> TypographyTab(
                            settings = settings,
                            fontManager = fontManager,
                            customFonts = customFonts,
                            openMenuId = openMenu?.id,
                            activeSlider = activeSlider,
                            otherAlpha = otherAlpha,
                            onToggleMenu = { state ->
                                openMenu = if (openMenu?.id == state.id) null else state
                            },
                            onDismissMenu = { openMenu = null },
                            onImportFont = startImportFont,
                            onRenameCustomFont = { id, name -> renameTarget = id to name },
                            onDeleteCustomFont = onDeleteCustomFont,
                            onDragState = {
                                if (it != null) openMenu = null
                                activeSlider = it
                            },
                            onChange = onChange,
                        )

                        2 -> HeaderFooterTab(
                            settings = settings,
                            fontManager = fontManager,
                            customFonts = customFonts,
                            slotSamples = slotSamples,
                            openMenuId = openMenu?.id,
                            activeSlider = activeSlider,
                            otherAlpha = otherAlpha,
                            onToggleMenu = { state ->
                                openMenu = if (openMenu?.id == state.id) null else state
                            },
                            onDismissMenu = { openMenu = null },
                            onImportFont = startImportFont,
                            onRenameCustomFont = { id, name -> renameTarget = id to name },
                            onDeleteCustomFont = onDeleteCustomFont,
                            onDragState = {
                                if (it != null) openMenu = null
                                activeSlider = it
                            },
                            onChange = onChange,
                        )

                        else -> MoreTab(
                            settings = settings,
                            otherAlpha = otherAlpha,
                            activeSlider = activeSlider,
                            onDragState = {
                                if (it != null) openMenu = null
                                activeSlider = it
                            },
                            onChange = onChange,
                        )
                    }
                }
            }

            InlineDropdownOverlay(
                menu = openMenu,
                sheetOriginInRoot = sheetOriginInRoot,
                sheetSize = sheetSize,
                onDismiss = { openMenu = null },
            )
        }
        }
    }

    val existingFontNames = remember(customFonts) {
        customFonts.map { it.displayName }.toSet()
    }
    FontImportDrawer(
        show = showFontImportDrawer,
        fontManager = fontManager,
        existingNames = existingFontNames,
        onImported = { imported ->
            val first = imported.firstOrNull()
            if (first != null) {
                pendingFontApply?.invoke(first.fontId)
            }
        },
        onDismissRequest = {
            showFontImportDrawer = false
            pendingFontApply = null
        },
    )

    RenameCustomFontDialog(
        target = renameTarget,
        onConfirm = { id, newName ->
            fontManager.renameFont(id, newName)
            renameTarget = null
        },
        onDismissRequest = { renameTarget = null },
    )

    ColorPickerDialog(
        show = showBgColorPicker,
        title = "自定义纸张底色",
        initialArgb = settings.customBackgroundArgb ?: 0xFFF4ECD8.toInt(),
        onConfirm = { argb ->
            onChange(settings.copy(customBackgroundArgb = argb))
            showBgColorPicker = false
        },
        onDismissRequest = { showBgColorPicker = false },
    )

    SavePresetDialog(
        show = showSavePresetDialog,
        onSave = { name ->
            presetStore?.savePreset(name, settings)
            showSavePresetDialog = false
        },
        onDismissRequest = { showSavePresetDialog = false },
    )
}
