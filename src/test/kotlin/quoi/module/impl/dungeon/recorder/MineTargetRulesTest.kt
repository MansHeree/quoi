package quoi.module.impl.dungeon.recorder

import net.minecraft.core.BlockPos
import kotlin.test.*

class MineTargetRulesTest {
    // The EE2 wall as saved on 2026-11-16: marked while quoi read P1 (the practice server sends Maxor's line on entry),
    // then replayed after the server started S1 and sent Goldor's line (P3); nothing was mined and the route drifted.
    private val wall = listOf(
        RecorderMineTargets.Saved("F7", "P1", BossMineTarget(108, 121, 103)),
        RecorderMineTargets.Saved("F7", "P3", BossMineTarget(86, 127, 45)),
    )

    @Test fun blockMarkedUnderAnotherChatPhaseIsStillMined() {
        assertEquals(
            BossMineTarget(108, 121, 103),
            MineTargetRules.find(wall, BlockPos(108, 121, 103), "F7", inBoss = true)
        )
        assertEquals(
            BossMineTarget(86, 127, 45),
            MineTargetRules.find(wall, BlockPos(86, 127, 45), "F7", inBoss = true)
        )
    }

    @Test fun f7AndM7ShareMarkedBlocks() {
        assertEquals(
            BossMineTarget(108, 121, 103),
            MineTargetRules.find(wall, BlockPos(108, 121, 103), "M7", inBoss = true)
        )
        assertTrue(MineTargetRules.applies("M7", "F7", inBoss = true))
    }

    @Test fun onlyMarkedBlocksInsideTheF7Boss() {
        assertNull(MineTargetRules.find(wall, BlockPos(108, 121, 104), "F7", inBoss = true))
        assertNull(MineTargetRules.find(wall, BlockPos(108, 121, 103), "F7", inBoss = false))
        assertNull(MineTargetRules.find(wall, BlockPos(108, 121, 103), "F6", inBoss = true))
        assertNull(MineTargetRules.find(wall, BlockPos(108, 121, 103), null, inBoss = true))
    }

    @Test fun areaFollowsBlockHeight() {
        assertEquals("P1", MineTargetRules.area(230))
        assertEquals("P2", MineTargetRules.area(160))
        assertEquals("P3", MineTargetRules.area(121))
        assertEquals("P4", MineTargetRules.area(64))
        assertEquals("P5", MineTargetRules.area(10))
    }
}
