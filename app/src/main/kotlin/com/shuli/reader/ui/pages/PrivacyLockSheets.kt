package com.shuli.reader.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shuli.reader.data.PrivacyLockStore
import com.shuli.reader.data.UnlockMode
import com.shuli.reader.ui.components.SegmentedControl
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 隐私书架与应用锁设置弹窗（支持九宫格图案、最短 4 位数字 PIN、原生生物识别与默认解锁方式）。 */
@Composable
fun PrivacySettingsSheet(
    show: Boolean,
    privacyStore: PrivacyLockStore,
    hiddenGroupCount: Int,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val state by privacyStore.state.collectAsState()
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val bioSummary = remember(show) { BiometricAuthHelper.statusSummary(context) }

    var showPinDialog by remember { mutableStateOf(false) }
    var showPatternDialog by remember { mutableStateOf(false) }

    OverlayBottomSheet(
        show = show,
        title = "隐私书架与应用锁",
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
                Column {
                    PrivacySwitchRow(
                        title = "启用应用锁",
                        summary = "切回前台超过 3 秒需验证身份",
                        checked = state.appLockEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !state.hasPin && !state.hasPattern && !state.useDeviceAuth) {
                                privacyStore.setUseDeviceAuth(true)
                            }
                            privacyStore.setAppLockEnabled(enabled)
                        },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MiuixTheme.colorScheme.dividerLine)
                    PrivacySwitchRow(
                        title = "生物识别 / 系统验证",
                        summary = bioSummary,
                        checked = state.useDeviceAuth,
                        onCheckedChange = { privacyStore.setUseDeviceAuth(it) },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MiuixTheme.colorScheme.dividerLine)
                    PrivacySwitchRow(
                        title = "模糊最近任务缩略图",
                        summary = "启用 FLAG_SECURE，禁止系统截屏与多任务预览",
                        checked = state.hideRecentsPreview,
                        onCheckedChange = { privacyStore.setHideRecentsPreview(it) },
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column {
                    PrivacyActionRow(
                        title = if (state.hasPattern) "九宫格图案（已设置）" else "设置九宫格图案",
                        summary = "拖拽连接至少 4 个点，支持中途节点自动吸附",
                        primaryAction = if (state.hasPattern) "修改" else "设置",
                        clearAction = if (state.hasPattern) "清除" else null,
                        onPrimary = { showPatternDialog = true },
                        onClear = { privacyStore.clearPattern() },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MiuixTheme.colorScheme.dividerLine)
                    PrivacyActionRow(
                        title = if (state.hasPin) "数字密码（已设置 · ${state.pinLength} 位）" else "设置数字密码",
                        summary = "仅限制最短 4 位纯数字，不保存明文",
                        primaryAction = if (state.hasPin) "修改" else "设置",
                        clearAction = if (state.hasPin) "清除" else null,
                        onPrimary = { showPinDialog = true },
                        onClear = { privacyStore.clearPin() },
                    )
                }
            }

            if (state.hasPattern && state.hasPin) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "默认解锁方式",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        SegmentedControl(
                            options = listOf("图案", "密码"),
                            selectedIndex = if (state.preferredUnlockMode == UnlockMode.Pattern) 0 else 1,
                            onSelect = { idx ->
                                privacyStore.setPreferredUnlockMode(
                                    if (idx == 0) UnlockMode.Pattern else UnlockMode.Pin,
                                )
                            },
                        )
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "当前隐藏分组：$hiddenGroupCount 个",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "在「书架显示 → 隐藏分组」管理；连续输错 5 次将自动锁定 30 秒。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }

    if (showPinDialog) {
        SetPinDialog(
            onSave = { pin ->
                if (privacyStore.setPin(pin)) {
                    showPinDialog = false
                }
            },
            onDismissRequest = { showPinDialog = false },
        )
    }

    if (showPatternDialog) {
        SetPatternDialog(
            isDark = isDark,
            onSave = { nodes ->
                if (privacyStore.setPattern(nodes)) {
                    showPatternDialog = false
                }
            },
            onDismissRequest = { showPatternDialog = false },
        )
    }
}

@Composable
private fun PrivacySwitchRow(
    title: String,
    summary: String,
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
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface)
            Text(text = summary, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PrivacyActionRow(
    title: String,
    summary: String,
    primaryAction: String,
    clearAction: String?,
    onPrimary: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface)
            Text(text = summary, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(Modifier.width(6.dp))
        if (clearAction != null) {
            TextButton(
                text = clearAction,
                colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                onClick = onClear,
            )
            Spacer(Modifier.width(4.dp))
        }
        TextButton(
            text = primaryAction,
            onClick = onPrimary,
        )
    }
}

@Composable
private fun SetPinDialog(
    onSave: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val firstState = rememberTextFieldState()
    val confirmState = rememberTextFieldState()
    val first = firstState.text.toString()
    val confirm = confirmState.text.toString()
    val firstValid = PrivacyLockStore.isValidPinFormat(first)
    val mismatch = confirm.isNotEmpty() && first != confirm
    val canSave = firstValid && first == confirm

    OverlayDialog(
        show = true,
        title = "设置数字密码",
        summary = "最短 ${PrivacyLockStore.MIN_PIN_LENGTH} 位纯数字，不限固定 6 位",
        onDismissRequest = onDismissRequest,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PinInputBox(
                label = "输入新密码",
                state = firstState,
            )
            PinInputBox(
                label = "再次确认密码",
                state = confirmState,
            )
            when {
                first.isNotEmpty() && !firstValid -> {
                    Text(
                        text = if (!first.all { it in '0'..'9' }) "仅支持输入纯数字"
                        else if (first.length < PrivacyLockStore.MIN_PIN_LENGTH) "密码至少需要 ${PrivacyLockStore.MIN_PIN_LENGTH} 位"
                        else "密码长度请不超过 ${PrivacyLockStore.MAX_PIN_LENGTH} 位",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                mismatch -> {
                    Text(
                        text = "两次输入的密码不一致",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                TextButton(
                    text = "保存",
                    enabled = canSave,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onSave(first) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PinInputBox(
    label: String,
    state: androidx.compose.foundation.text.input.TextFieldState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(0.75.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                textStyle = MiuixTheme.textStyles.title3.copy(
                    color = MiuixTheme.colorScheme.onSurface,
                    fontFeatureSettings = "tnum",
                ),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SetPatternDialog(
    isDark: Boolean,
    onSave: (List<Int>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var firstPattern by remember { mutableStateOf<List<Int>?>(null) }
    var currentNodes by remember { mutableStateOf<List<Int>>(emptyList()) }
    var visualState by remember { mutableStateOf(PatternVisualState.Idle) }
    var shakeTrigger by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf("请绘制解锁图案（至少连接 4 个点）") }
    var isError by remember { mutableStateOf(false) }

    OverlayDialog(
        show = true,
        title = if (firstPattern == null) "设置解锁图案" else "再次确认图案",
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = hint,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = if (isError) FontWeight.Medium else FontWeight.Normal,
                color = if (isError) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            AppLockPatternPad(
                pattern = currentNodes,
                visualState = visualState,
                isDark = isDark,
                shakeTrigger = shakeTrigger,
                padSize = 236.dp,
                onPatternChange = { next ->
                    currentNodes = next
                    visualState = PatternVisualState.Active
                    if (next.isNotEmpty() && isError) isError = false
                },
                onPatternComplete = { seq ->
                    if (firstPattern == null) {
                        if (!PrivacyLockStore.isValidPattern(seq)) {
                            visualState = PatternVisualState.Error
                            shakeTrigger++
                            isError = true
                            hint = "请至少连接 4 个点"
                            scope.launch {
                                delay(650)
                                currentNodes = emptyList()
                                visualState = PatternVisualState.Idle
                            }
                        } else {
                            firstPattern = seq
                            visualState = PatternVisualState.Success
                            hint = "请再次绘制相同图案以确认"
                            isError = false
                            scope.launch {
                                delay(280)
                                currentNodes = emptyList()
                                visualState = PatternVisualState.Idle
                            }
                        }
                    } else {
                        if (seq == firstPattern) {
                            visualState = PatternVisualState.Success
                            scope.launch {
                                delay(260)
                                onSave(seq)
                            }
                        } else {
                            visualState = PatternVisualState.Error
                            shakeTrigger++
                            isError = true
                            hint = "两次图案不一致，请重新绘制"
                            scope.launch {
                                delay(700)
                                currentNodes = emptyList()
                                visualState = PatternVisualState.Idle
                            }
                        }
                    }
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(text = "取消", onClick = onDismissRequest, modifier = Modifier.weight(1f))
                if (firstPattern != null) {
                    TextButton(
                        text = "重设第一步",
                        onClick = {
                            firstPattern = null
                            currentNodes = emptyList()
                            visualState = PatternVisualState.Idle
                            isError = false
                            hint = "请绘制解锁图案（至少连接 4 个点）"
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
