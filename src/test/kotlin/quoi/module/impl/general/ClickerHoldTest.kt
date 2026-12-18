package quoi.module.impl.general

import kotlin.test.*

class ClickerHoldTest {
    // 2026-11-16: holding a mouse button on an item that isn't whitelisted and swapping onto one that is clicked super
    // slowly (vanilla still held the key: the 10-tick miss delay never reset, a drawn bow eats right clicks). After that
    // was fixed, the other way round: holding on a whitelisted item and swapping off it did nothing with the new item,
    // because the clicker had swallowed the press and vanilla never knew the button was down.

    @Test fun ontoAClickerItemVanillasHoldIsLifted() {
        assertTrue(ClickerHold.liftVanilla(vanillaDown = true, clickerMining = false))
        assertFalse(ClickerHold.liftVanilla(vanillaDown = false, clickerMining = false))
    }

    @Test fun theClickersOwnMiningHoldStays() {
        assertFalse(ClickerHold.liftVanilla(vanillaDown = true, clickerMining = true))
    }

    @Test fun offAClickerItemWhileHeldVanillaGetsTheHold() {
        assertTrue(
            ClickerHold.toVanilla(clicksWithItem = false, buttonDown = true, inputBlocked = false, screenOpen = false)
        )
    }

    @Test fun pausedForSneakingOnTheSameItemVanillaDoesNot() {
        assertFalse(
            ClickerHold.toVanilla(clicksWithItem = true, buttonDown = true, inputBlocked = false, screenOpen = false)
        )
    }

    @Test fun releasedOrHeldUpByAMenuOrInputBlockVanillaDoesNot() {
        assertFalse(
            ClickerHold.toVanilla(clicksWithItem = false, buttonDown = false, inputBlocked = false, screenOpen = false)
        )
        assertFalse(
            ClickerHold.toVanilla(clicksWithItem = false, buttonDown = true, inputBlocked = true, screenOpen = false)
        )
        assertFalse(
            ClickerHold.toVanilla(clicksWithItem = false, buttonDown = true, inputBlocked = false, screenOpen = true)
        )
    }
}
