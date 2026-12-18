package quoi.module.impl.dungeon.brroles

import net.minecraft.world.phys.AABB
import kotlin.test.*

class BrBoxesTest {
    @Test fun theSitesBoxesThatMakeSense() {
        val body = """
            {
              "rooms": {
                "Dome": [[13, 69, 3, 19, 71, 9, 2], [24, 69, 13, 28, 71, 17, 1], [1, 2, 3], [0, 0, 0, 65, 1, 1, 3]],
                "": [[0, 0, 0, 1, 1, 1, 1]],
                "Archway": "nope"
              },
              "lastId": 16,
              "updatedAt": 1792165838094
            }
        """.trimIndent()
        val (rooms, updatedAt) = assertNotNull(BrBoxes.parse(body))
        assertEquals(1792165838094, updatedAt)
        assertEquals(setOf("Dome"), rooms.keys)
        // (in number order; the short one and the 65 wide one left out)
        assertEquals(
            listOf(listOf(24, 69, 13, 28, 71, 17, 1), listOf(13, 69, 3, 19, 71, 9, 2)),
            rooms["Dome"]?.map {
                it.toList()
            }
        )
    }

    @Test fun aBadCopyIsNone() {
        assertNull(BrBoxes.parse("not json"))
        assertNull(BrBoxes.parse("""{ "updatedAt": 5 }"""))
    }

    private fun box(minX: Int, minZ: Int, maxX: Int, maxZ: Int, room: String = "Dome", number: Int = 1) =
        BrBox(minX, 69, minZ, maxX, 72, maxZ, room, number)

    private fun mob(x: Double, z: Double) = AABB(x - 0.3, 69.0, z - 0.3, x + 0.3, 70.95, z + 0.3)

    @Test fun aMobBelongsToTheBoxItOverlapsMost() {
        val a = box(0, 0, 5, 5, number = 1)
        val b = box(5, 0, 10, 5, number = 2)
        assertSame(a, BrBoxes.claim(mob(4.9, 2.0), "Dome", listOf(a, b)))
        assertSame(b, BrBoxes.claim(mob(5.2, 2.0), "Dome", listOf(a, b)))
    }

    @Test fun inNoBoxTheNearestInItsRoomWithinFiveBlocks() {
        val near = box(0, 0, 2, 2, number = 1)
        val far = box(20, 20, 22, 22, number = 2)
        val otherRoom = box(4, 4, 5, 5, room = "Archway")
        assertSame(near, BrBoxes.claim(mob(6.0, 1.0), "Dome", listOf(far, otherRoom, near)))
        assertNull(BrBoxes.claim(mob(9.0, 1.0), "Dome", listOf(near, far)))
        assertNull(BrBoxes.claim(mob(6.0, 1.0), null, listOf(near)))
    }

    @Test fun gapAndOverlap() {
        val a = AABB(0.0, 0.0, 0.0, 2.0, 2.0, 2.0)
        assertEquals(0.0, BrBoxes.gap(a, AABB(2.0, 0.0, 0.0, 3.0, 1.0, 1.0)))
        assertEquals(9.0 + 16.0, BrBoxes.gap(a, AABB(5.0, 0.0, 6.0, 6.0, 1.0, 7.0)))
        assertEquals(1.0, BrBoxes.overlap(a, AABB(1.0, 1.0, 1.0, 3.0, 3.0, 3.0)))
        assertEquals(0.0, BrBoxes.overlap(a, AABB(2.0, 0.0, 0.0, 3.0, 1.0, 1.0)))
    }
}
