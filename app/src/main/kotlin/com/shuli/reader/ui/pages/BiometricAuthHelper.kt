package com.shuli.reader.ui.pages

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.shuli.fp.LegacyFingerprintAuth

internal enum class BiometricUiState {
    Listening,
    Scanning,
    Success,
    Error,
}

/**
 * 生物识别辅助层：
 * - 优先通过 `:legacy-fp` 子模块的 `LegacyFingerprintAuth` 直接监听真实硬件指纹传感器
 *   （`compileSdk 35`，零系统弹窗、零反射），配合自绘圆角白底 `验证指纹` 浮层；
 * - 仅在无硬件指纹（或运行环境移除该服务）时，降级使用系统 `BiometricPrompt`。
 */
internal object BiometricAuthHelper {

    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private const val BIOMETRIC_ONLY_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun canUseCustomFingerprint(context: Context): Boolean =
        runCatching { LegacyFingerprintAuth.isAvailable(context) }.getOrDefault(false)

    fun canAuthenticateBiometricOrCredential(context: Context): Boolean {
        if (canUseCustomFingerprint(context)) return true
        val mgr = BiometricManager.from(context)
        return mgr.canAuthenticate(ALLOWED_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun hasEnrolledBiometric(context: Context): Boolean {
        if (canUseCustomFingerprint(context)) return true
        val mgr = BiometricManager.from(context)
        return mgr.canAuthenticate(BIOMETRIC_ONLY_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun statusSummary(context: Context): String = when {
        canUseCustomFingerprint(context) -> "支持自绘指纹弹窗与静默轻触解锁（无系统弹窗）"
        hasEnrolledBiometric(context) -> "已检测到生物识别，将通过系统验证解锁"
        canAuthenticateBiometricOrCredential(context) -> "未录入指纹，将使用设备锁屏密码验证"
        else -> "当前设备未设置生物识别或锁屏密码"
    }

    fun startCustomFingerprintListen(
        context: Context,
        onSuccess: () -> Unit,
        onFailed: (message: String) -> Unit,
        onError: (message: String, isLockout: Boolean) -> Unit,
    ): (() -> Unit)? = runCatching {
        LegacyFingerprintAuth.startListening(
            context = context,
            onSuccess = onSuccess,
            onFailed = onFailed,
            onError = onError,
        )
    }.getOrNull()

    private fun findFragmentActivity(context: Context): FragmentActivity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is FragmentActivity) return cur
            cur = cur.baseContext
        }
        return null
    }

    /** 兜底方案：仅当设备不支持 `LegacyFingerprintAuth` 直听时调用系统 `BiometricPrompt`。 */
    fun authenticateSystemPrompt(
        context: Context,
        title: String,
        subtitle: String,
        allowDeviceCredential: Boolean,
        negativeText: String = "改用密码",
        onStart: () -> Unit = {},
        onSuccess: () -> Unit,
        onError: (message: String, isCancel: Boolean) -> Unit,
    ): Boolean {
        val activity = findFragmentActivity(context) ?: run {
            onError("当前页面无法唤起生物识别", false)
            return false
        }
        val authenticators = if (allowDeviceCredential) {
            ALLOWED_AUTHENTICATORS
        } else {
            BIOMETRIC_ONLY_AUTHENTICATORS
        }
        val check = BiometricManager.from(activity).canAuthenticate(authenticators)
        if (check != BiometricManager.BIOMETRIC_SUCCESS) {
            if (!allowDeviceCredential && canAuthenticateBiometricOrCredential(activity)) {
                return authenticateSystemPrompt(
                    context = activity,
                    title = title,
                    subtitle = subtitle,
                    allowDeviceCredential = true,
                    negativeText = negativeText,
                    onStart = onStart,
                    onSuccess = onSuccess,
                    onError = onError,
                )
            }
            onError("设备暂不支持生物识别，请使用应用锁密码或图案", false)
            return false
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    val isCancel = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    onError(errString.toString(), isCancel)
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("验证未通过，请重试", false)
                }
            },
        )

        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
        if (!allowDeviceCredential) {
            builder.setNegativeButtonText(negativeText)
        }
        onStart()
        return runCatching {
            prompt.authenticate(builder.build())
            true
        }.getOrElse { err ->
            onError(err.message ?: "无法唤起生物识别", false)
            false
        }
    }
}
