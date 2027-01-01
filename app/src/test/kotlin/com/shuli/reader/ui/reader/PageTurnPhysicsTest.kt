package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageTurnPhysicsTest {

    @Test
    fun `settleDirection commits on distance threshold`() {
        assertEquals(-1, settleDirection(-0.25f, 0f, 1000f))
        assertEquals(1, settleDirection(0.25f, 0f, 1000f))
        assertEquals(0, settleDirection(-0.15f, 0f, 1000f))
        assertEquals(0, settleDirection(0.15f, 0f, 1000f))
    }

    @Test
    fun `settleDirection commits on fast fling even with small drag`() {
        assertEquals(-1, settleDirection(-0.04f, -1500f, 1000f))
        assertEquals(1, settleDirection(0.04f, 1500f, 1000f))
        // 反向甩动不误翻
        assertEquals(0, settleDirection(-0.04f, 1500f, 1000f))
        assertEquals(0, settleDirection(0.04f, -1500f, 1000f))
    }

    @Test
    fun `rubberBandFraction is monotonic odd and bounded`() {
        assertEquals(0f, rubberBandFraction(0f), 0.0001f)
        assertTrue(rubberBandFraction(-0.5f) < 0f)
        assertTrue(rubberBandFraction(0.5f) > 0f)
        assertEquals(-rubberBandFraction(0.4f), rubberBandFraction(-0.4f), 0.0001f)
        assertTrue(abs(rubberBandFraction(10f)) <= 0.1401f)
        assertTrue(rubberBandFraction(0.8f) > rubberBandFraction(0.2f))
    }

    @Test
    fun `settleDurationMs scales with remaining distance and fling`() {
        val slow = settleDurationMs(1f, isFling = false)
        val fast = settleDurationMs(1f, isFling = true)
        val tiny = settleDurationMs(0.05f, isFling = false)
        assertTrue(fast < slow)
        assertTrue(tiny < slow)
        assertEquals(400, slow)
        assertEquals(320, fast)
        assertTrue(tiny >= 180)
    }

    @Test
    fun `settleDurationMs respects speed presets and chain tap acceleration`() {
        val fast = settleDurationMs(1f, isFling = false, speed = com.shuli.reader.data.PageTurnSpeed.Fast)
        val med = settleDurationMs(1f, isFling = false, speed = com.shuli.reader.data.PageTurnSpeed.Medium)
        val slow = settleDurationMs(1f, isFling = false, speed = com.shuli.reader.data.PageTurnSpeed.Slow)
        assertTrue(fast < med && med < slow)
        val chain = settleDurationMs(1f, isFling = false, speed = com.shuli.reader.data.PageTurnSpeed.Slow, isChainTap = true)
        assertTrue(chain in 130..210)
    }

    @Test
    fun `cross axis drag lock rejects vertical jitter on horizontal swipe`() {
        assertTrue(isPrimaryAxisDrag(primaryDeltaAbs = 30f, crossDeltaAbs = 10f))
        assertTrue(!isPrimaryAxisDrag(primaryDeltaAbs = 15f, crossDeltaAbs = 20f))
        assertTrue(!isPrimaryAxisDrag(primaryDeltaAbs = 20f, crossDeltaAbs = 20f))
    }
}
