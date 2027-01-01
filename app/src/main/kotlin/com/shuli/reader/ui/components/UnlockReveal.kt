package com.shuli.reader.ui.components

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode

/**
 * 书里应用锁「1 + 2 轻度叠加」解锁规范（时序错位调优版）：
 * - 锁屏先在 `140 ms` 内迅速柔淡出并上揭，确保底层变化清晰可见而不是被锁屏盖掉；
 * - 书架整体平面在 `420 ms` 内由 `28.dp` 高斯虚化渐清至 `0.dp`，同时从 `0.94f → 1.0f` 无回弹沉降；
 * - 阅读页保持正文 `scale = 1.0f` 静止不跳动，仅叠加轻柔的 `14.dp → 0.dp` 失焦转清晰；
 * - 动画结束立即置空 `renderEffect = null`，零常驻 GPU 开销。
 */
object UnlockRevealSpec {
    const val REVEAL_DURATION_MS = 420
    const val LOCK_FADE_MS = 140
    const val LOCK_EXIT_MS = 220
    const val LOCK_EXIT_SCALE = 1.04f
    const val LOCK_EXIT_SLIDE_DP = 18f

    const val SHELF_START_SCALE = 0.94f
    const val SHELF_START_BLUR_DP = 28f
    const val READER_START_BLUR_DP = 14f

    // 前段保留可见停留，后段丝滑收尾，避免在前 120ms 被锁屏盖住时就跑完动画
    val SETTLE_EASING = CubicBezierEasing(0.32f, 0.0f, 0.20f, 1.0f)

    /** 给定归一化进度 `p ∈ [0, 1]`，返回书架整体缩放值。 */
    fun shelfScale(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return SHELF_START_SCALE + (1f - SHELF_START_SCALE) * p
    }

    /** 给定归一化进度 `p ∈ [0, 1]`，返回书架当前模糊半径（dp）；收尾时归零。 */
    fun shelfBlurDp(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p >= 0.995f) return 0f
        return SHELF_START_BLUR_DP * (1f - p)
    }

    /** 阅读页仅做轻柔对焦渐清（dp），不缩放正文。 */
    fun readerBlurDp(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p >= 0.995f) return 0f
        return READER_START_BLUR_DP * (1f - p)
    }

    /** 在 Android 12+ 上构造高斯模糊 `RenderEffect`；半径过小时返回 `null` 避免离屏合成。 */
    fun createBlurEffect(blurPx: Float): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || blurPx <= 0.5f) return null
        return BlurEffect(
            radiusX = blurPx,
            radiusY = blurPx,
            edgeTreatment = TileMode.Clamp,
        )
    }
}
