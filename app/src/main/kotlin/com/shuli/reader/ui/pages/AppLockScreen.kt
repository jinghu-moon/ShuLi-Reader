package com.shuli.reader.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shuli.reader.R
import com.iconkit.tabler.outline.AlertCircle
import com.iconkit.tabler.outline.Backspace
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.Fingerprint
import com.iconkit.tabler.outline.GridDots
import com.iconkit.tabler.outline.Lock
import com.iconkit.tabler.outline.TablerOutlineIcons
import com.shuli.reader.data.PrivacyLockStore
import com.shuli.reader.data.UnlockAttemptResult
import com.shuli.reader.data.UnlockMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 全屏应用锁界面（复刻 `code_artifact (6).html`，精简为单一指纹入口）：
 * - 优先使用 `FingerprintManager` 直接静默监听指纹传感器（**彻底去除丑陋的系统指纹弹窗**），
 *   轻触指纹键可直接解锁；点击唯一指纹按钮弹出自绘圆角 `验证指纹` 浮层；
 * - 移除顶部重复的指纹圆标，把呼吸光弧/绿勾/红警示四态合并进唯一指纹按钮本身；
 * - 底部简洁 `图案 | 密码` 双档胶囊切换；
 * - 支持最短 4 位数字 PIN（输满已存长度自动校验，也支持 ≥4 位手动确认）与 5 次错误 30 秒持久化锁定。
 */
@Composable
fun AppLockScreen(
    privacyStore: PrivacyLockStore,
    title: String = "欢迎回来",
    subtitle: String? = null,
    onUnlocked: () -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val state by privacyStore.state.collectAsState()
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    val canUseCustomFp = remember(state.useDeviceAuth) {
        state.useDeviceAuth && BiometricAuthHelper.canUseCustomFingerprint(context)
    }
    val canUseBiometric = remember(state.useDeviceAuth) {
        state.useDeviceAuth && BiometricAuthHelper.canAuthenticateBiometricOrCredential(context)
    }
    val hasBothModes = state.hasPattern && state.hasPin

    var activeMode by remember(state.hasPattern, state.hasPin, state.preferredUnlockMode) {
        mutableStateOf(state.defaultActiveMode)
    }
    var bioState by remember { mutableStateOf(BiometricUiState.Listening) }
    var isUnlockedAnim by remember { mutableStateOf(false) }

    // 自绘指纹浮层默认不自动弹出：保持无感静默监听，仅在用户主动点「使用指纹」时展示浮层
    var showCustomFpSheet by remember { mutableStateOf(false) }
    var fpSheetSub by remember { mutableStateOf("触摸指纹传感器，解锁书里") }
    var fpSheetShake by remember { mutableIntStateOf(0) }

    // 锁定倒计时（持久化到 PrivacyLockStore，杀进程无法绕过）
    var lockoutLeft by remember { mutableIntStateOf(privacyStore.remainingLockoutSeconds()) }
    var showPolicyHint by remember { mutableStateOf(state.failedAttempts > 0 || lockoutLeft > 0) }
    var statusError by remember { mutableStateOf<String?>(null) }

    // PIN 状态
    var pinInput by remember { mutableStateOf("") }
    var pinVisual by remember { mutableStateOf(PatternVisualState.Idle) }
    var pinShake by remember { mutableIntStateOf(0) }
    var pinBusy by remember { mutableStateOf(false) }

    // 图案状态
    var patternNodes by remember { mutableStateOf<List<Int>>(emptyList()) }
    var patternVisual by remember { mutableStateOf(PatternVisualState.Idle) }
    var patternShake by remember { mutableIntStateOf(0) }

    var showForgotSheet by remember { mutableStateOf(false) }

    val isLockedOut = lockoutLeft > 0

    // 锁定倒计时刷新循环
    LaunchedEffect(state.lockoutUntilMs) {
        while (true) {
            val left = privacyStore.remainingLockoutSeconds()
            lockoutLeft = left
            if (left <= 0) break
            statusError = "已锁定，请 $left 秒后重试"
            delay(500)
        }
        if (statusError?.startsWith("已锁定") == true) {
            statusError = null
        }
    }

    fun finishUnlock() {
        if (isUnlockedAnim) return
        isUnlockedAnim = true
        statusError = null
        showCustomFpSheet = false
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            // 仅保留 50ms 让绿勾/徽章弹跳可见，立即触发外层景深散开动画（不再死等 360ms）
            delay(50)
            onUnlocked()
        }
    }

    fun handleAttemptResult(result: UnlockAttemptResult, sourceLabel: String) {
        when (result) {
            UnlockAttemptResult.Success -> {
                if (sourceLabel == "图案") patternVisual = PatternVisualState.Success
                else pinVisual = PatternVisualState.Success
                finishUnlock()
            }
            is UnlockAttemptResult.Invalid -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showPolicyHint = true
                statusError = "${sourceLabel}错误，还可尝试 ${result.remainingAttempts} 次"
                if (sourceLabel == "图案") {
                    patternVisual = PatternVisualState.Error
                    patternShake++
                } else {
                    pinVisual = PatternVisualState.Error
                    pinShake++
                }
            }
            is UnlockAttemptResult.LockedOut -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                showPolicyHint = true
                lockoutLeft = result.remainingSeconds
                statusError = "已锁定，请 ${result.remainingSeconds} 秒后重试"
                if (sourceLabel == "图案") {
                    patternVisual = PatternVisualState.Error
                    patternShake++
                } else {
                    pinVisual = PatternVisualState.Error
                    pinShake++
                }
            }
        }
    }

    // 静默硬件指纹监听（零系统弹窗！无论弹窗是否展开，轻触侧边/后置传感器都能直接解锁）
    DisposableEffect(canUseCustomFp, isLockedOut, isUnlockedAnim) {
        var cancelListen: (() -> Unit)? = null
        if (canUseCustomFp && !isLockedOut && !isUnlockedAnim) {
            cancelListen = BiometricAuthHelper.startCustomFingerprintListen(
                context = context,
                onSuccess = {
                    privacyStore.resetLockout()
                    bioState = BiometricUiState.Success
                    fpSheetSub = "欢迎回到书里"
                    finishUnlock()
                },
                onFailed = { msg ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    bioState = BiometricUiState.Error
                    fpSheetSub = msg
                    fpSheetShake++
                    scope.launch {
                        delay(1100)
                        if (!isUnlockedAnim && bioState == BiometricUiState.Error) {
                            bioState = BiometricUiState.Listening
                            fpSheetSub = "触摸指纹传感器，解锁书里"
                        }
                    }
                },
                onError = { msg, _ ->
                    bioState = BiometricUiState.Error
                    fpSheetSub = msg
                    if (!state.hasPin && !state.hasPattern) {
                        statusError = msg
                    }
                },
            )
        }
        onDispose {
            cancelListen?.invoke()
        }
    }

    fun triggerFingerprintEntry() {
        if (!canUseBiometric || isLockedOut || isUnlockedAnim) return
        if (canUseCustomFp) {
            // 使用我们自己的漂亮圆角底栏弹窗（无系统弹窗）
            bioState = BiometricUiState.Listening
            fpSheetSub = "触摸指纹传感器，解锁书里"
            showCustomFpSheet = true
        } else {
            // 仅无硬件指纹传感器时兜底使用系统弹窗
            val negLabel = if (activeMode == UnlockMode.Pattern && state.hasPattern) "改用图案" else "改用密码"
            BiometricAuthHelper.authenticateSystemPrompt(
                context = context,
                title = title,
                subtitle = subtitle ?: "验证身份以解锁书里",
                allowDeviceCredential = !state.hasPin && !state.hasPattern,
                negativeText = negLabel,
                onStart = { bioState = BiometricUiState.Scanning },
                onSuccess = {
                    privacyStore.resetLockout()
                    bioState = BiometricUiState.Success
                    finishUnlock()
                },
                onError = { msg, isCancel ->
                    if (isCancel) bioState = BiometricUiState.Listening
                    else {
                        bioState = BiometricUiState.Error
                        if (!state.hasPin && !state.hasPattern) statusError = msg
                    }
                },
            )
        }
    }

    fun submitPin(code: String) {
        if (pinBusy || isLockedOut || code.length < PrivacyLockStore.MIN_PIN_LENGTH) return
        pinBusy = true
        val res = privacyStore.attemptPin(code)
        handleAttemptResult(res, "密码")
        if (res !is UnlockAttemptResult.Success) {
            scope.launch {
                delay(620)
                pinInput = ""
                pinVisual = PatternVisualState.Idle
                pinBusy = false
            }
        }
    }

    // 渐变背景色（复刻 code_artifact (6).html 柔和蓝白 / 深色冷调）
    val bgBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                0f to Color(0xFF141C28),
                0.30f to Color(0xFF121417),
                1f to Color(0xFF101114),
            )
        } else {
            Brush.verticalGradient(
                0f to Color(0xFFE6EFFB),
                0.30f to Color(0xFFF4F6FA),
                1f to Color(0xFFF7F8FA),
            )
        }
    }

    val blue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)
    val red = if (isDark) Color(0xFFF06E62) else Color(0xFFDC5A4E)
    val green = if (isDark) Color(0xFF64AE82) else Color(0xFF28A76E)
    val subtitleText = when {
        isUnlockedAnim -> "验证通过，正在进入书里…"
        statusError != null -> statusError!!
        subtitle != null -> subtitle
        !state.hasPin && !state.hasPattern -> "轻触指纹传感器即可解锁"
        activeMode == UnlockMode.Pattern -> if (canUseBiometric) "轻触指纹或绘制图案" else "绘制图案以解锁"
        else -> if (canUseBiometric) "轻触指纹或输入密码" else "输入数字密码（至少 4 位）"
    }
    val subtitleColor = when {
        isUnlockedAnim -> green
        statusError != null -> red
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!isUnlockedAnim) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(bgBrush)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. 顶部纯净留白（不再重复放置第二个指纹圆标），适当下移图标与标题
            Spacer(Modifier.height(64.dp))

            // 2. 应用正式矢量 Logo（纯净无角标）
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .shadow(14.dp, RoundedCornerShape(19.dp), spotColor = blue.copy(alpha = 0.32f))
                    .clip(RoundedCornerShape(19.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher_background),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Image(
                    painter = painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = "书里",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.48f
                            scaleY = 1.48f
                        },
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = title,
                style = MiuixTheme.textStyles.title2.copy(fontSize = 22.sp),
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
            )

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.height(22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (statusError != null && !isUnlockedAnim) {
                    Icon(
                        imageVector = TablerOutlineIcons.AlertCircle,
                        contentDescription = null,
                        tint = red,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Text(
                    text = subtitleText,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 13.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    fontWeight = if (statusError != null || isUnlockedAnim) FontWeight.SemiBold else FontWeight.Normal,
                    color = subtitleColor,
                )
            }

            // 3. 中央解锁舞台（图案 / PIN / 仅生物识别）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    !state.hasPin && !state.hasPattern -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            FingerprintShortcutButton(
                                bioState = bioState,
                                isDark = isDark,
                                label = "轻触指纹传感器解锁",
                                onClick = ::triggerFingerprintEntry,
                            )
                            if (onCancel != null) {
                                TextButton(text = "取消", onClick = onCancel)
                            }
                        }
                    }

                    else -> {
                        AnimatedContent(
                            targetState = activeMode,
                            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                            label = "unlock_mode_stage",
                        ) { mode ->
                            if (mode == UnlockMode.Pattern && state.hasPattern) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    AppLockPatternPad(
                                        pattern = patternNodes,
                                        visualState = patternVisual,
                                        isDark = isDark,
                                        enabled = !isLockedOut && !isUnlockedAnim,
                                        shakeTrigger = patternShake,
                                        onPatternChange = { next ->
                                            if (!isLockedOut && !isUnlockedAnim) {
                                                patternNodes = next
                                                patternVisual = PatternVisualState.Active
                                                if (next.isNotEmpty() && statusError != null && !isLockedOut) {
                                                    statusError = null
                                                }
                                            }
                                        },
                                        onPatternComplete = { seq ->
                                            if (seq.size < PrivacyLockStore.MIN_PATTERN_NODES) {
                                                patternVisual = PatternVisualState.Error
                                                patternShake++
                                                statusError = "请至少连接 4 个点"
                                                scope.launch {
                                                    delay(750)
                                                    patternNodes = emptyList()
                                                    patternVisual = PatternVisualState.Idle
                                                    if (statusError == "请至少连接 4 个点") statusError = null
                                                }
                                            } else {
                                                val res = privacyStore.attemptPattern(seq)
                                                handleAttemptResult(res, "图案")
                                                if (res !is UnlockAttemptResult.Success) {
                                                    scope.launch {
                                                        delay(1000)
                                                        patternNodes = emptyList()
                                                        patternVisual = PatternVisualState.Idle
                                                    }
                                                }
                                            }
                                        },
                                    )

                                    Spacer(Modifier.height(18.dp))

                                    if (canUseBiometric) {
                                        FingerprintShortcutButton(
                                            bioState = bioState,
                                            isDark = isDark,
                                            label = when (bioState) {
                                                BiometricUiState.Success -> "验证通过"
                                                BiometricUiState.Error -> "未识别，请重试"
                                                else -> "使用指纹"
                                            },
                                            onClick = ::triggerFingerprintEntry,
                                        )
                                    }

                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = if (showPolicyHint) "连续错误 5 次将锁定 30 秒" else " ",
                                        style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                                    )
                                }
                            } else {
                                PinUnlockPanel(
                                    pinInput = pinInput,
                                    storedPinLength = state.pinLength,
                                    visualState = pinVisual,
                                    bioState = bioState,
                                    shakeTrigger = pinShake,
                                    isDark = isDark,
                                    enabled = !isLockedOut && !pinBusy && !isUnlockedAnim,
                                    showBiometricKey = canUseBiometric && !canUseCustomFp,
                                    showPolicyHint = showPolicyHint,
                                    onDigit = { digit ->
                                        if (pinBusy || isLockedOut || pinInput.length >= PrivacyLockStore.MAX_PIN_LENGTH) return@PinUnlockPanel
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val next = pinInput + digit
                                        pinInput = next
                                        if (statusError != null && !isLockedOut) statusError = null
                                        if (state.pinLength >= PrivacyLockStore.MIN_PIN_LENGTH && next.length == state.pinLength) {
                                            submitPin(next)
                                        }
                                    },
                                    onBackspace = {
                                        if (!pinBusy && pinInput.isNotEmpty()) {
                                            pinInput = pinInput.dropLast(1)
                                        }
                                    },
                                    onConfirm = { submitPin(pinInput) },
                                    onBiometric = ::triggerFingerprintEntry,
                                    onForgot = { showForgotSheet = true },
                                )
                            }
                        }
                    }
                }
            }

            // 4. 底部简洁「图案 | 密码」双档胶囊切换（仅两者都启用时显示）
            if (hasBothModes) {
                ModePillSwitcher(
                    activeMode = activeMode,
                    isDark = isDark,
                    onSelect = { mode ->
                        if (mode != activeMode) {
                            activeMode = mode
                            pinInput = ""
                            pinVisual = PatternVisualState.Idle
                            patternNodes = emptyList()
                            patternVisual = PatternVisualState.Idle
                            if (!isLockedOut) statusError = null
                        }
                    },
                )
            } else if (onCancel != null && (state.hasPin || state.hasPattern)) {
                TextButton(text = "取消", onClick = onCancel)
            }

            Spacer(Modifier.height(10.dp))
        }

        // 5. 自绘圆角 `验证指纹` 底栏浮层（彻底替代丑陋的系统指纹对话框）
        CustomFingerprintSheet(
            show = showCustomFpSheet,
            bioState = bioState,
            subText = fpSheetSub,
            shakeTrigger = fpSheetShake,
            isDark = isDark,
            altLabel = when {
                !state.hasPin && !state.hasPattern -> "系统密码"
                activeMode == UnlockMode.Pattern && state.hasPattern -> "改用图案"
                else -> "改用密码"
            },
            onCancel = { showCustomFpSheet = false },
            onAlt = {
                showCustomFpSheet = false
                if (!state.hasPin && !state.hasPattern) {
                    BiometricAuthHelper.authenticateSystemPrompt(
                        context = context,
                        title = title,
                        subtitle = subtitle ?: "验证身份以解锁书里",
                        allowDeviceCredential = true,
                        onSuccess = {
                            privacyStore.resetLockout()
                            finishUnlock()
                        },
                        onError = { msg, isCancel ->
                            if (!isCancel) statusError = msg
                        },
                    )
                }
            },
        )
    }

    // 忘记密码帮助浮层
    OverlayBottomSheet(
        show = showForgotSheet,
        title = "忘记应用锁密码？",
        onDismissRequest = { showForgotSheet = false },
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
                insideMargin = PaddingValues(14.dp),
            ) {
                Text(
                    text = buildString {
                        append("为了保护本地隐私，书里不保存明文密码与图案。")
                        if (canUseBiometric) append("\n• 你可以直接通过指纹解锁，随后在「设置 → 隐私书架与应用锁」中重设。")
                        if (state.hasPattern) append("\n• 若仍记得九宫格图案，可切换到底部「图案」模式解锁。")
                        if (!canUseBiometric && !state.hasPattern) append("\n• 若完全遗忘且未开启生物识别，仅可通过系统设置清除应用数据重置。")
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 20.sp,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "关闭",
                    onClick = { showForgotSheet = false },
                    modifier = Modifier.weight(1f),
                )
                if (canUseBiometric) {
                    TextButton(
                        text = "使用指纹解锁",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            showForgotSheet = false
                            triggerFingerprintEntry()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 复刻 `code_artifact (6).html` 的自绘圆角白底「验证指纹」底部浮层（零系统弹窗）。 */
@Composable
private fun CustomFingerprintSheet(
    show: Boolean,
    bioState: BiometricUiState,
    subText: String,
    shakeTrigger: Int,
    isDark: Boolean,
    altLabel: String,
    onCancel: () -> Unit,
    onAlt: () -> Unit,
) {
    val density = LocalDensity.current
    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger > 0) {
            for (f in listOf(-10f, 10f, -7f, 7f, -4f, 0f)) {
                shakeOffset.animateTo(f, tween(45))
            }
        }
    }

    val blue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)
    val green = if (isDark) Color(0xFF64AE82) else Color(0xFF28A76E)
    val red = if (isDark) Color(0xFFF06E62) else Color(0xFFDC5A4E)

    val inf = rememberInfiniteTransition(label = "fp_sheet_pulse")
    val pulseScale by inf.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "fp_pulse_scale",
    )
    val pulseAlpha by inf.animateFloat(
        initialValue = 0.62f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "fp_pulse_alpha",
    )

    val outerBg by animateColorAsState(
        targetValue = when (bioState) {
            BiometricUiState.Success -> if (isDark) Color(0xFF1B3F2B) else Color(0xFFE6F6EE)
            BiometricUiState.Error -> if (isDark) Color(0xFF4D231F) else Color(0xFFFCEAE8)
            else -> if (isDark) Color(0xFF1A2A40) else Color(0xFFF3F7FD)
        },
        label = "fp_outer_bg",
    )
    val innerBg by animateColorAsState(
        targetValue = when (bioState) {
            BiometricUiState.Success -> green
            BiometricUiState.Error -> if (isDark) Color(0xFF6E312B) else Color(0xFFF9D8D4)
            else -> if (isDark) Color(0xFF203A5C) else Color(0xFFE8F1FD)
        },
        label = "fp_inner_bg",
    )
    val iconTint by animateColorAsState(
        targetValue = when (bioState) {
            BiometricUiState.Success -> Color.White
            BiometricUiState.Error -> red
            else -> blue
        },
        label = "fp_icon_tint",
    )
    val sheetBg = if (isDark) Color(0xFF1C1F24) else Color.White
    val handleColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFFDCDFE5)
    val neutralBtnBg = if (isDark) Color(0xFF2B2F36) else Color(0xFFF1F2F4)
    val tonalBtnBg = if (isDark) Color(0xFF1A3150) else Color(0xFFE8F1FD)

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = show,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF181E2A).copy(alpha = if (isDark) 0.58f else 0.36f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onCancel,
                    ),
            )
        }

        AnimatedVisibility(
            visible = show,
            enter = slideInVertically(tween(280, easing = FastOutSlowInEasing)) { it },
            exit = slideOutVertically(tween(220)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(22.dp, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(sheetBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(handleColor),
                )
                Spacer(Modifier.height(22.dp))

                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .graphicsLayer { translationX = shakeOffset.value * density.density },
                    contentAlignment = Alignment.Center,
                ) {
                    if (bioState == BiometricUiState.Listening || bioState == BiometricUiState.Scanning) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .graphicsLayer {
                                    scaleX = pulseScale
                                    scaleY = pulseScale
                                    alpha = pulseAlpha
                                }
                                .border(2.dp, blue, CircleShape),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(outerBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(innerBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (bioState == BiometricUiState.Success) {
                                    TablerOutlineIcons.Check
                                } else {
                                    TablerOutlineIcons.Fingerprint
                                },
                                contentDescription = "验证指纹",
                                tint = iconTint,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))
                Text(
                    text = when (bioState) {
                        BiometricUiState.Success -> "指纹验证成功"
                        else -> "验证指纹"
                    },
                    style = MiuixTheme.textStyles.title3.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subText,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.5.sp),
                    fontWeight = if (bioState == BiometricUiState.Error || bioState == BiometricUiState.Success) FontWeight.SemiBold else FontWeight.Normal,
                    color = when (bioState) {
                        BiometricUiState.Success -> green
                        BiometricUiState.Error -> red
                        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(CircleShape)
                            .background(neutralBtnBg)
                            .clickable(onClick = onCancel),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "取消",
                            style = MiuixTheme.textStyles.body2.copy(fontSize = 14.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(CircleShape)
                            .background(tonalBtnBg)
                            .clickable(onClick = onAlt),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = altLabel,
                            style = MiuixTheme.textStyles.body2.copy(fontSize = 14.5.sp),
                            fontWeight = FontWeight.SemiBold,
                            color = blue,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun FingerprintShortcutButton(
    bioState: BiometricUiState,
    isDark: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    val blue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)
    val green = if (isDark) Color(0xFF64AE82) else Color(0xFF28A76E)
    val red = if (isDark) Color(0xFFF06E62) else Color(0xFFDC5A4E)

    val inf = rememberInfiniteTransition(label = "fp_btn_ring")
    val spinAngle by inf.animateFloat(
        initialValue = -90f,
        targetValue = 270f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (bioState == BiometricUiState.Scanning) 900 else 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "fp_btn_spin",
    )

    val bg by animateColorAsState(
        targetValue = when (bioState) {
            BiometricUiState.Success -> green
            BiometricUiState.Error -> if (isDark) Color(0xFF4D231F) else Color(0xFFFCEAE8)
            else -> if (isDark) Color(0xFF1A3150).copy(alpha = 0.72f) else Color(0xFFE8F1FD)
        },
        label = "fp_btn_bg",
    )
    val fg by animateColorAsState(
        targetValue = when (bioState) {
            BiometricUiState.Success -> Color.White
            BiometricUiState.Error -> red
            else -> blue
        },
        label = "fp_btn_fg",
    )
    val labelColor = when (bioState) {
        BiometricUiState.Success -> green
        BiometricUiState.Error -> red
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier.size(62.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (bioState == BiometricUiState.Listening || bioState == BiometricUiState.Scanning) {
                val sweep = if (bioState == BiometricUiState.Scanning) 160f else 82f
                val alpha = if (bioState == BiometricUiState.Scanning) 0.92f else 0.40f
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = blue.copy(alpha = alpha),
                        startAngle = spinAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (bioState == BiometricUiState.Success) {
                        TablerOutlineIcons.Check
                    } else {
                        TablerOutlineIcons.Fingerprint
                    },
                    contentDescription = label,
                    tint = fg,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
            fontWeight = if (bioState == BiometricUiState.Error || bioState == BiometricUiState.Success) FontWeight.SemiBold else FontWeight.Medium,
            color = labelColor,
        )
    }
}

@Composable
private fun PinUnlockPanel(
    pinInput: String,
    storedPinLength: Int,
    visualState: PatternVisualState,
    bioState: BiometricUiState,
    shakeTrigger: Int,
    isDark: Boolean,
    enabled: Boolean,
    showBiometricKey: Boolean,
    showPolicyHint: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onConfirm: () -> Unit,
    onBiometric: () -> Unit,
    onForgot: () -> Unit,
) {
    val density = LocalDensity.current
    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger > 0) {
            for (f in listOf(-10f, 10f, -8f, 8f, -4f, 0f)) {
                shakeOffset.animateTo(f, tween(45))
            }
        }
    }

    val blue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)
    val red = if (isDark) Color(0xFFF06E62) else Color(0xFFDC5A4E)
    val green = if (isDark) Color(0xFF64AE82) else Color(0xFF28A76E)
    val dotCount = maxOf(storedPinLength.coerceIn(PrivacyLockStore.MIN_PIN_LENGTH, 10), pinInput.length)
        .coerceAtMost(12)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 22.dp),
    ) {
        Row(
            modifier = Modifier
                .height(26.dp)
                .graphicsLayer { translationX = shakeOffset.value * density.density },
            horizontalArrangement = Arrangement.spacedBy(if (dotCount > 8) 9.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0 until dotCount) {
                val filled = i < pinInput.length
                val color = when {
                    filled && visualState == PatternVisualState.Error -> red
                    filled && visualState == PatternVisualState.Success -> green
                    filled -> blue
                    else -> Color.Transparent
                }
                val stroke = when {
                    filled -> color
                    isDark -> Color(0xFF565E6B)
                    else -> Color(0xFFBCC2CC)
                }
                Box(
                    modifier = Modifier
                        .size(if (dotCount > 8) 10.dp else 13.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(1.8.dp, stroke, CircleShape),
                )
            }
        }

        Spacer(Modifier.height(32.dp))

        val keyRows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
        )
        val keyBg = if (isDark) Color(0xFF1F2329) else Color.White.copy(alpha = 0.96f)
        val fpBg = if (isDark) Color(0xFF1A3150).copy(alpha = 0.72f) else Color(0xFFE8F1FD)

        Column(
            modifier = Modifier
                .widthIn(max = 308.dp)
                .fillMaxWidth()
                .graphicsLayer { alpha = if (enabled) 1f else 0.45f },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            keyRows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    row.forEach { digit ->
                        PinPadKey(
                            bg = keyBg,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { onDigit(digit) },
                        ) {
                            Text(
                                text = digit,
                                fontSize = 25.sp,
                                fontWeight = FontWeight.Normal,
                                color = MiuixTheme.colorScheme.onSurface,
                                style = MiuixTheme.textStyles.title2.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (showBiometricKey) {
                    val fpKeyBg by animateColorAsState(
                        targetValue = when (bioState) {
                            BiometricUiState.Success -> green
                            BiometricUiState.Error -> if (isDark) Color(0xFF4D231F) else Color(0xFFFCEAE8)
                            else -> fpBg
                        },
                        label = "pin_fp_bg",
                    )
                    val fpKeyTint by animateColorAsState(
                        targetValue = when (bioState) {
                            BiometricUiState.Success -> Color.White
                            BiometricUiState.Error -> red
                            else -> blue
                        },
                        label = "pin_fp_tint",
                    )
                    val fpInf = rememberInfiniteTransition(label = "pin_fp_pulse")
                    val fpPulseAlpha by fpInf.animateFloat(
                        initialValue = 0.14f,
                        targetValue = 0.42f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1600, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "pin_fp_border_alpha",
                    )
                    PinPadKey(
                        bg = fpKeyBg,
                        enabled = enabled,
                        elevated = false,
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = if (bioState == BiometricUiState.Listening || bioState == BiometricUiState.Scanning) 1.5.dp else 0.dp,
                                color = if (bioState == BiometricUiState.Listening || bioState == BiometricUiState.Scanning) {
                                    blue.copy(alpha = fpPulseAlpha)
                                } else {
                                    Color.Transparent
                                },
                                shape = RoundedCornerShape(20.dp),
                            ),
                        onClick = onBiometric,
                    ) {
                        Icon(
                            imageVector = if (bioState == BiometricUiState.Success) {
                                TablerOutlineIcons.Check
                            } else {
                                TablerOutlineIcons.Fingerprint
                            },
                            contentDescription = "使用指纹",
                            tint = fpKeyTint,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                } else if (pinInput.length >= PrivacyLockStore.MIN_PIN_LENGTH) {
                    PinPadKey(
                        bg = Color.Transparent,
                        enabled = enabled,
                        elevated = false,
                        modifier = Modifier.weight(1f),
                        onClick = onConfirm,
                    ) {
                        Text(
                            text = "确认",
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            color = blue,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.weight(1f).height(58.dp))
                }

                PinPadKey(
                    bg = keyBg,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    onClick = { onDigit("0") },
                ) {
                    Text(
                        text = "0",
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Normal,
                        color = MiuixTheme.colorScheme.onSurface,
                        style = MiuixTheme.textStyles.title2.copy(fontFeatureSettings = "tnum"),
                    )
                }

                PinPadKey(
                    bg = Color.Transparent,
                    enabled = enabled && pinInput.isNotEmpty(),
                    elevated = false,
                    modifier = Modifier.weight(1f),
                    onClick = onBackspace,
                ) {
                    Icon(
                        imageVector = TablerOutlineIcons.Backspace,
                        contentDescription = "删除",
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (showBiometricKey && pinInput.length >= PrivacyLockStore.MIN_PIN_LENGTH) {
                Text(
                    text = "确认解锁",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    color = blue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(enabled = enabled, onClick = onConfirm)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Text(
                text = "忘记密码?",
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = blue,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onForgot)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        if (showPolicyHint) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "连续错误 5 次将锁定 30 秒",
                style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun PinPadKey(
    bg: Color,
    enabled: Boolean,
    elevated: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .height(58.dp)
            .then(
                if (elevated) Modifier.shadow(2.dp, shape, spotColor = Color.Black.copy(alpha = 0.08f))
                else Modifier,
            )
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun ModePillSwitcher(
    activeMode: UnlockMode,
    isDark: Boolean,
    onSelect: (UnlockMode) -> Unit,
) {
    val trackBg = if (isDark) Color(0xFF1E2126) else Color(0xFFECEEF2)
    val thumbBg = if (isDark) Color(0xFF2F343D) else Color.White
    val activeBlue = if (isDark) Color(0xFF4B94EE) else Color(0xFF2478E3)

    BoxWithConstraints(
        modifier = Modifier
            .width(236.dp)
            .height(46.dp)
            .clip(CircleShape)
            .background(trackBg)
            .padding(4.dp),
    ) {
        val tabW = maxWidth / 2f
        val offsetX by animateDpAsState(
            targetValue = if (activeMode == UnlockMode.Pattern) 0.dp else tabW,
            animationSpec = tween(240),
            label = "mode_pill_offset",
        )
        Box(
            modifier = Modifier
                .offset(x = offsetX)
                .width(tabW)
                .height(38.dp)
                .shadow(if (isDark) 0.dp else 2.dp, CircleShape, spotColor = Color.Black.copy(alpha = 0.1f))
                .clip(CircleShape)
                .background(thumbBg),
        )
        Row(modifier = Modifier.fillMaxSize()) {
            listOf(
                UnlockMode.Pattern to TablerOutlineIcons.GridDots,
                UnlockMode.Pin to TablerOutlineIcons.Lock,
            ).forEach { (mode, icon) ->
                val selected = activeMode == mode
                val tint = if (selected) activeBlue else MiuixTheme.colorScheme.onSurfaceVariantSummary
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(CircleShape)
                        .clickable { onSelect(mode) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = mode.label,
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.5.sp),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = tint,
                    )
                }
            }
        }
    }
}
