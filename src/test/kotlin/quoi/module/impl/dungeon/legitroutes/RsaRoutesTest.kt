package quoi.module.impl.dungeon.legitroutes

import net.minecraft.core.BlockPos
import kotlin.test.*

class RsaRoutesTest {
    private val json = """
        {"Test": [
          {"type": "etherwarp", "localPos": {"x": 0.5, "y": 69.0, "z": -8.5}, "radius": 0.5, "start": true,
           "localTarget": {"x": 0.5, "y": 59.0, "z": 2.0}},
          {"type": "break", "localPos": {"x": 2.5, "y": 70.0, "z": 2.5}, "radius": 0.5, "start": false,
           "blocks": [{"x": 2.0, "y": 69.0, "z": 2.0}, {"x": 2.0, "y": 68.0, "z": 2.0}, {"x": 12.0, "y": 70.0, "z": 2.0}]},
          {"type": "use", "localPos": {"x": 0.5, "y": 70.0, "z": 0.5}, "radius": 0.5, "start": false, "awaits": {"awaitSecrets": 1},
           "rotationVec": {"x": 0.0, "y": -1.0, "z": 0.0}, "itemID": "HYPERION", "sneak": false},
          {"type": "mystery", "localPos": {"x": 0.0, "y": 0.0, "z": 0.0}, "radius": 0.5, "start": false}
        ]}
    """.trimIndent()

    @Test fun parsesIntoQuoiRoomCoordinates() {
        val nodes = RsaRoutes.parse(json).getValue("Test")
        assertEquals(listOf("etherwarp", "break", "use"), nodes.map { it.type })
        assertEquals(15.5, nodes[0].pos.x)
        assertEquals(6.5, nodes[0].pos.z)
        // RSA's target point is kept exactly
        assertEquals(59.0, nodes[0].target!!.y)
        assertEquals(BlockPos(17, 69, 17), nodes[1].blocks.first())
        assertEquals(1, nodes[2].awaitSecrets)
    }

    @Test fun convertsToLegitRingsAndDropsOutOfReachBlocks() {
        val c = RsaRoutes.toRings("Test", RsaRoutes.parse(json).getValue("Test"), 2)
        assertEquals(1, c.dropped)
        val mines = c.rings.filter { it.action == "mine" }
        assertEquals(2, mines.size)
        assertEquals(mines[1].name, mines[0].next)
        assertTrue(mines.all { it.pitch == 90f })
        val ew = c.rings.first { it.action == "etherwarp" }
        assertEquals(true, ew.isStart)
        assertTrue(ew.pitch > 0f) // looking down at a block 10 below
        val use = c.rings.first { it.action == "use" }
        assertEquals("HYPERION", use.item)
        assertEquals(true, use.aimAtTarget)
        assertEquals(use.y - 1.0, use.ty, 1e-9) // one block along the looking-down direction
        assertEquals(90f, use.pitch, 0.01f)
        assertTrue(c.rings.all { it.valid() && it.routeSlot == 2 && it.context == "room:Test" })
    }
}
