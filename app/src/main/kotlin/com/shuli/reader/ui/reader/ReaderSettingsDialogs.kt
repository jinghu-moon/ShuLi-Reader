package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SavePresetDialog(
    show: Boolean,
    onSave: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val state = rememberTextFieldState("")
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    LaunchedEffect(show) {
        if (show) state.edit { replace(0, length, "") }
    }
    OverlayDialog(
        show = show,
        title = "存为排版方案",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    state = state,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                    decorator = { inner ->
                        if (state.text.isEmpty()) {
                            Text(
                                text = "如：夜间护眼、通勤大字",
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        inner()
                    },
                )
            }
            val canSave = state.text.toString().trim().isNotEmpty()
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                TextButton(
                    text = "保存",
                    enabled = canSave,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onSave(state.text.toString().trim()) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun RenameCustomFontDialog(
    target: Pair<String, String>?,
    onConfirm: (id: String, newName: String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val currentName = target?.second.orEmpty()
    val state = rememberTextFieldState(currentName)
    LaunchedEffect(target) {
        if (target != null) {
            state.edit {
                replace(0, length, target.second)
            }
        }
    }
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    OverlayDialog(
        show = target != null,
        title = "重命名自定义字体",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    state = state,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.body1.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                    decorator = { inner ->
                        if (state.text.isEmpty()) {
                            Text(
                                text = "输入字体名称（最多 32 字）",
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        inner()
                    },
                )
            }
            val canSave = state.text.toString().trim().isNotEmpty()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onDismissRequest,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "保存",
                    enabled = canSave,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val id = target?.first ?: return@TextButton
                        val trimmed = state.text.toString().trim()
                        if (trimmed.isNotEmpty()) onConfirm(id, trimmed)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
