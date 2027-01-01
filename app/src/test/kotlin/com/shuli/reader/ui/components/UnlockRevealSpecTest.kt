package com.shuli.reader.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockRevealSpecTest {
    @Test
    fun shelfScaleInterpolatesSmoothlyWithoutOvershoot() {
        assertEquals(UnlockRevealSpec.SHELF_START_SCALE, UnlockRevealSpec.shelfScale(0f), 0.0001f)
        assertEquals(0.97f, UnlockRevealSpec.shelfScale(0.5f), 0.0001f)
        assertEquals(1f, UnlockRevealSpec.shelfScale(1f), 0.0001f)
        assertEquals(1f, UnlockRevealSpec.shelfScale(1.2f), 0.0001f)
        assertEquals(UnlockRevealSpec.SHELF_START_SCALE, UnlockRevealSpec.shelfScale(-0.3f), 0.0001f)
    }

    @Test
    fun blurClearsCompletelyAtEndOfTransition() {
        assertEquals(UnlockRevealSpec.SHELF_START_BLUR_DP, UnlockRevealSpec.shelfBlurDp(0f), 0.0001f)
        assertEquals(UnlockRevealSpec.SHELF_START_BLUR_DP * 0.5f, UnlockRevealSpec.shelfBlurDp(0.5f), 0.0001f)
        assertEquals(0f, UnlockRevealSpec.shelfBlurDp(0.995f), 0.0001f)
        assertEquals(UnlockRevealSpec.READER_START_BLUR_DP, UnlockRevealSpec.readerBlurDp(0f), 0.0001f)
        assertEquals(0f, UnlockRevealSpec.readerBlurDp(1f), 0.0001f)
    }

    @Test
    fun settleEasingRemainsVisibleAfterLockFadesOut() {
        val e0 = UnlockRevealSpec.SETTLE_EASING.transform(0f)
        val eAtLockFade = UnlockRevealSpec.SETTLE_EASING.transform(
            UnlockRevealSpec.LOCK_FADE_MS.toFloat() / UnlockRevealSpec.REVEAL_DURATION_MS.toFloat(),
        )
        val eEnd = UnlockRevealSpec.SETTLE_EASING.transform(1f)
        assertEquals(0f, e0, 0.001f)
        assertTrue(
            "Expected substantial remaining animation after lock fade, got $eAtLockFade",
            eAtLockFade in 0.2f..0.7f,
        )
        assertEquals(1f, eEnd, 0.001f)
    }
}
