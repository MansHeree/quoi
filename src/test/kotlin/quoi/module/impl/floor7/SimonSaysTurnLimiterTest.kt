package quoi.module.impl.floor7

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimonSaysTurnLimiterTest {
    @Test fun `turn starts without a jump and speed stays bounded across slow frames`() {
        val limiter = SimonSaysTurnLimiter(180.0)
        var step = limiter.sample(0.0, 0.0, 90.0, 30.0, 1000)
        assertEquals(0.0, step.yaw)
        var previousTime = 1000L
        for (time in listOf(1008L, 1024L, 1040L, 1100L, 2000L)) {
            val next = limiter.sample(step.yaw, step.pitch, 90.0, 30.0, time)
            val bound = 180.0 * (time - previousTime).coerceAtMost(50L) / 1000.0
            assertTrue(hypot(next.yaw - step.yaw, next.pitch - step.pitch) <= bound + 1e-8)
            step = next
            previousTime = time
        }
    }

    @Test fun `yaw crosses wrap using the short turn and settles without overshoot`() {
        val limiter = SimonSaysTurnLimiter(180.0)
        var step = limiter.sample(179.0, 0.0, -179.0, 0.0, 0)
        for (time in 16L..160L step 16L) step = limiter.sample(step.yaw, step.pitch, -179.0, 0.0, time)
        assertEquals(181.0, step.yaw, 1e-8)
        assertTrue(step.caughtUp)
    }

    @Test fun `new target begins at actual camera position without snapping`() {
        val limiter = SimonSaysTurnLimiter(180.0)
        val first = limiter.sample(23.0, 7.0, -60.0, -20.0, 100)
        assertEquals(23.0, first.yaw)
        assertEquals(7.0, first.pitch)
        val next = limiter.sample(first.yaw, first.pitch, -60.0, -20.0, 116)
        assertTrue(next.yaw < first.yaw)
        assertTrue(next.pitch < first.pitch)
    }
}
