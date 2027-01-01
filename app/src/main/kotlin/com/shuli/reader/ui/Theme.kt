package com.shuli.reader.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.shuli.reader.data.ThemeMode
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 全局 Miuix 主题入口；深浅模式由阅读设置驱动。
 * 阅读页的自定义底色不走这里，由阅读页自己覆盖画布色。
 */
@Composable
fun ShuLiReaderTheme(
    mode: ThemeMode = ThemeMode.System,
    content: @Composable () -> Unit,
) {
    val colorSchemeMode = when (mode) {
        ThemeMode.System -> ColorSchemeMode.System
        ThemeMode.Light -> ColorSchemeMode.Light
        ThemeMode.Dark -> ColorSchemeMode.Dark
    }
    val controller = remember(colorSchemeMode) { ThemeController(colorSchemeMode) }
    MiuixTheme(controller = controller, content = content)
}
