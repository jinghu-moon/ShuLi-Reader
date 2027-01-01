@file:Suppress("DEPRECATION")

package com.shuli.fp

import android.content.Context
import android.hardware.fingerprint.FingerprintManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper

/**
 * 隔离在 `compileSdk 35` 子模块中的真实硬件指纹直听实现（零系统弹窗、零反射）：
 * - 在 Android 6–16（含 `dc39c31d` Android 13 侧边电容指纹）上直接监听硬件传感器，配合自绘圆角弹窗；
 * - 若运行在未来移除该服务的系统版本上，外层捕获异常并平滑回退 `BiometricPrompt`。
 */
object LegacyFingerprintAuth {

    private const val ERROR_CANCELED = 5
    private const val ERROR_LOCKOUT = 7
    private const val ERROR_LOCKOUT_PERMANENT = 9
    private const val ERROR_USER_CANCELED = 10

    fun isAvailable(context: Context): Boolean = runCatching {
        val fm = context.getSystemService(Context.FINGERPRINT_SERVICE) as? FingerprintManager
            ?: return@runCatching false
        fm.isHardwareDetected && fm.hasEnrolledFingerprints()
    }.getOrDefault(false)

    fun startListening(
        context: Context,
        onSuccess: () -> Unit,
        onFailed: (message: String) -> Unit,
        onError: (message: String, isLockout: Boolean) -> Unit,
    ): (() -> Unit)? {
        val fm = runCatching {
            context.getSystemService(Context.FINGERPRINT_SERVICE) as? FingerprintManager
        }.getOrNull() ?: return null
        if (!runCatching { fm.isHardwareDetected && fm.hasEnrolledFingerprints() }.getOrDefault(false)) {
            return null
        }

        val signal = CancellationSignal()
        val mainHandler = Handler(Looper.getMainLooper())
        val callback = object : FingerprintManager.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult?) {
                onSuccess()
            }

            override fun onAuthenticationFailed() {
                onFailed("指纹不匹配，请重试")
            }

            override fun onAuthenticationHelp(helpCode: Int, helpString: CharSequence?) {
                if (!helpString.isNullOrBlank()) {
                    onFailed(helpString.toString())
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                if (errorCode == ERROR_CANCELED || errorCode == ERROR_USER_CANCELED) return
                val isLockout = errorCode == ERROR_LOCKOUT || errorCode == ERROR_LOCKOUT_PERMANENT
                onError(errString?.toString().orEmpty().ifBlank { "指纹验证暂不可用" }, isLockout)
            }
        }

        return runCatching<() -> Unit> {
            fm.authenticate(null, signal, 0, callback, mainHandler)
            val cancel: () -> Unit = {
                try {
                    signal.cancel()
                } catch (_: Throwable) {
                }
            }
            cancel
        }.getOrNull()
    }
}
