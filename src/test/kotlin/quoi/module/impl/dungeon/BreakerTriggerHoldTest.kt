package quoi.module.impl.dungeon

import kotlin.test.Test
import kotlin.test.assertEquals

class BreakerTriggerHoldTest {
    private val hold = BreakerTriggerHold.Decision(hold = true, press = false)
    private val press = BreakerTriggerHold.Decision(hold = true, press = true)
    private val off = BreakerTriggerHold.Decision(hold = false, press = false)

    @Test
    fun noDelayHoldsOnceAcrossBlockAfterBlock() {
        val gate = BreakerTriggerHold()
        assertEquals(press, gate.update(1L, 0))
        repeat(30) { assertEquals(hold, gate.update(1L, 0)) }
        for (target in 2L..20L) assertEquals(hold, gate.update(target, 0))
    }

    @Test
    fun lookingOffLetsGoAndBackOnPressesAgain() {
        val gate = BreakerTriggerHold()
        gate.update(1L, 0)
        assertEquals(off, gate.update(null, 0))
        assertEquals(press, gate.update(1L, 0))
    }

    @Test
    fun delayIsPerBlock() {
        val gate = BreakerTriggerHold()
        repeat(3) { assertEquals(off, gate.update(1L, 3)) }
        assertEquals(press, gate.update(1L, 3))
        repeat(50) { assertEquals(hold, gate.update(1L, 3)) }
        repeat(3) { assertEquals(off, gate.update(2L, 3)) }
        assertEquals(press, gate.update(2L, 3))
    }

    @Test
    fun aBlockThatWontBreakKeepsTheHold() {
        val gate = BreakerTriggerHold()
        gate.update(1L, 0)
        repeat(200) { assertEquals(hold, gate.update(1L, 0)) }
    }
}
