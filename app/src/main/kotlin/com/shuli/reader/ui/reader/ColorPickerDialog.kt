package com.shuli.reader.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 轻量自定义 RGB / Hex 取色弹窗（供纸张底色与正文/标题/页眉/页脚四区文字色共用）。
 */
@Composable
internal fun ColorPickerDialog(
    show: Boolean,
    title: String,
    initialArgb: Int,
    onConfirm: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var r by remember(show, initialArgb) { mutableIntStateOf((initialArgb ushr 16) and 0xFF) }
    var g by remember(show, initialArgb) { mutableIntStateOf((initialArgb ushr 8) and 0xFF) }
    var b by remember(show, initialArgb) { mutableIntStateOf(initialArgb and 0xFF) }
    val hexState = rememberTextFieldState(String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b))
    val currentArgb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    val previewColor = Color(currentArgb)
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    LaunchedEffect(show, initialArgb) {
        val nextHex = String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
        if (!hexState.text.toString().equals(nextHex, ignoreCase = true)) {
            hexState.edit { replace(0, length, nextHex) }
        }
    }

    LaunchedEffect(r, g, b) {
        val nextHex = String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
        if (!hexState.text.toString().equals(nextHex, ignoreCase = true)) {
            hexState.edit { replace(0, length, nextHex) }
        }
    }

    OverlayDialog(
        show = show,
        title = title,
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(previewColor)
                        .border(0.75.dp, Color.Black.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFF2F2F4))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        state = hexState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = MiuixTheme.textStyles.body2.copy(
                            color = MiuixTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                        decorator = { inner ->
                            if (hexState.text.isEmpty()) {
                                Text(
                                    text = "#RRGGBB",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                            inner()
                        },
                    )
                }
                TextButton(
                    text = "应用",
                    onClick = {
                        val raw = hexState.text.toString().trim().removePrefix("#")
                        if (raw.length == 6) {
                            val parsed = raw.toIntOrNull(16)
                            if (parsed != null) {
                                r = (parsed ushr 16) and 0xFF
                                g = (parsed ushr 8) and 0xFF
                                b = parsed and 0xFF
                            }
                        }
                    },
                )
            }

            RgbSliderRow("R", r, Color(0xFFEF4444)) { r = it }
            RgbSliderRow("G", g, Color(0xFF10B981)) { g = it }
            RgbSliderRow("B", b, Color(0xFF3B82F6)) { b = it }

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
                    text = "确定",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onConfirm(currentArgb) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RgbSliderRow(
    label: String,
    value: Int,
    trackColor: Color,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.SemiBold,
            color = trackColor,
            modifier = Modifier.width(18.dp),
        )
        SlimSlider(
            value = value.toFloat(),
            range = 0f..255f,
            steps = 255,
            activeColor = trackColor,
            onValueChange = { onChange(it.roundToInt().coerceIn(0, 255)) },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$value",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(30.dp),
        )
    }
}
