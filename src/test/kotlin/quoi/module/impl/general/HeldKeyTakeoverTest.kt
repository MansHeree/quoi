package quoi.module.impl.general

import kotlin.test.*

class HeldKeyTakeoverTest {
    // 2026-11-16: holding left/right click on an item that isn't whitelisted, then swapping to one that is, clicked super
    // slowly: the press had gone to vanilla, which kept holding the key (the 10-tick miss delay never reset, a drawn bow
    // eats right clicks).

    @Test fun aPressVanillaGotIsLiftedWhenTheClickerStarts() {
        val hold = HeldKeyTakeover()
        assertTrue(hold.onStart(vanillaDown = true))
        assertTrue(hold.taken)
    }

    @Test fun aPressTheClickerCancelledIsLeftAlone() {
        val hold = HeldKeyTakeover()
        assertFalse(hold.onStart(vanillaDown = false))
        assertFalse(hold.onStop(buttonDown = true), "never hands vanilla a hold it didn't have")
    }

    @Test fun swappingBackWhileHeldGivesVanillaItsHoldBackOnce() {
        val hold = HeldKeyTakeover()
        hold.onStart(vanillaDown = true)
        assertTrue(hold.onStop(buttonDown = true))
        assertFalse(hold.onStop(buttonDown = true))
    }

    @Test fun releasedOrResetGivesNothingBack() {
        val hold = HeldKeyTakeover()
        hold.onStart(vanillaDown = true)
        assertFalse(hold.onStop(buttonDown = false))

        hold.onStart(vanillaDown = true)
        hold.clear()
        assertFalse(hold.onStop(buttonDown = true))
    }
}
