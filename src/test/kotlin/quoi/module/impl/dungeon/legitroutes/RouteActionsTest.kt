package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteActionsTest {
    @Test fun normalTeleportWaitsUntilBothSneakStatesHaveReleased() {
        assertEquals("aotv", RouteActionItems.normalize("teleport"))
        assertEquals("aotv", RouteActionItems.normalize("atov"))
        assertTrue(RouteActionItems.sneakReady("aotv", false, false))
        assertFalse(RouteActionItems.sneakReady("aotv", true, false))
        assertFalse(RouteActionItems.sneakReady("aotv", false, true))
        assertFalse(RouteActionItems.sneakReady("aotv", true, true))
        assertTrue(RouteActionItems.sneakReady("etherwarp", true, true))
        assertFalse(RouteActionItems.sneakReady("etherwarp", false, false))
    }

    @Test fun actionsEnforceRequestedItemsInsteadOfCapturedItems() {
        for (action in listOf("mine", "use")) {
            assertTrue(RouteActionItems.matches(action, "DUNGEONBREAKER", false))
            assertTrue(RouteActionItems.matches(action, "OTHER_PICKAXE", true))
            assertFalse(RouteActionItems.matches(action, "ASPECT_OF_THE_VOID", false))
        }
        assertTrue(RouteActionItems.matches("kill", "BAT_WAND", false))
        assertFalse(RouteActionItems.matches("kill", "HYPERION", false))
        for (action in listOf("etherwarp", "aotv")) {
            assertTrue(RouteActionItems.matches(action, "ASPECT_OF_THE_VOID", false))
            assertFalse(RouteActionItems.matches(action, "ASPECT_OF_THE_END", false))
        }
        assertTrue(RouteActionItems.matches("boom", "INFINITE_SUPERBOOM_TNT", false))
        assertTrue(RouteActionItems.matches("boom", "SUPERBOOM_TNT", false))
        assertFalse(RouteActionItems.matches("boom", "BAT_WAND", false))
    }

    @Test fun repeatedAddIsDuplicateButDifferentBlocksAndRoomRoutesArePreserved() {
        val ring = RouteRing("a", "room:Test", "etherwarp", 1.5, 70.0, 3.5, 0f, 0f, tx = 8.5, ty = 80.5, tz = 9.5)
        assertTrue(ring.samePlacement(ring.copy(name = "b", yaw = 360f)))
        assertFalse(ring.samePlacement(ring.copy(tx = 9.5)))
        assertFalse(ring.samePlacement(ring.copy(route = 2)))
        assertFalse(ring.samePlacement(ring.copy(context = "room:Other")))
        assertFalse(ring.samePlacement(ring.copy(action = "mine")))
        val use = ring.copy(action = "use")
        assertTrue(use.samePlacement(use.copy(yaw = 360f)))
        assertFalse(use.samePlacement(use.copy(yaw = 90f)))
    }

    @Test fun explicitPlayAllowsCurrentRingExactlyOnce() {
        val gate = RouteRingGate(false)
        assertFalse(gate.update(true, false))
        assertTrue(gate.update(true, true))
        assertFalse(gate.update(true, true))
    }

    @Test fun referenceAliasesResolveToImplementedActions() {
        assertEquals("etherwarp", RouteActionItems.normalize("EW"))
        assertEquals("kill", RouteActionItems.normalize("bat"))
        assertEquals("mine", RouteActionItems.normalize("break"))
    }
}
