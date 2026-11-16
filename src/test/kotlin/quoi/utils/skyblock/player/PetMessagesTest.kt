package quoi.utils.skyblock.player

import kotlin.test.*

class PetMessagesTest {
    // 2026-11-16: Autopet put Jellyfish on as each dungeon loaded, before the SkyBlock scoreboard; quoi dropped it,
    // kept Phoenix from the run before, and every mask pop in a boss route skipped the rod swap.
    private val joinAutopet = "Autopet equipped your [Lvl 100] Jellyfish! VIEW RULE"

    @Test fun autopetAsYouJoinADungeonCounts() {
        assertTrue(PetMessages.heard(joinAutopet, inSkyblock = false, onHypixel = true))
        assertEquals(listOf("100", "Jellyfish"), PetMessages.autopet.matchEntire(joinAutopet)?.destructured?.toList())
    }

    @Test fun otherPetMessagesWaitForSkyblock() {
        assertFalse(PetMessages.heard("You summoned your Phoenix!", inSkyblock = false, onHypixel = true))
        assertTrue(PetMessages.heard("You summoned your Phoenix!", inSkyblock = true, onHypixel = true))
    }

    @Test fun nothingOffHypixel() {
        assertFalse(PetMessages.heard(joinAutopet, inSkyblock = false, onHypixel = false))
    }

    @Test fun playersCantFakeAnAutopet() {
        assertFalse(PetMessages.heard("[MVP+] someone: $joinAutopet", inSkyblock = false, onHypixel = true))
        assertFalse(PetMessages.heard("Party > [MVP+] someone: $joinAutopet", inSkyblock = false, onHypixel = true))
    }
}
