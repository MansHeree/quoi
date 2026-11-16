package quoi.module.impl.dungeon.brroles

import kotlin.test.*

class DoorBlocksTest {
    /** A door's 36 blocks (3 across, 3 deep, 4 high: one (x, z) per block) centred on world ([x], [z]). */
    private fun door(x: Int, z: Int) = (-1..1).flatMap { dx -> (-1..1).flatMap { dz -> List(4) { x + dx to z + dz } } }

    @Test fun aDoorBetweenTwoTilesAlongX() {
        // (tiles (0,0) and (1,0): halfway between their centres at -185 and -153)
        assertEquals(listOf(DoorBlocks.Door(0 to 0, 1 to 0)), DoorBlocks.doors(door(-169, -185)))
    }

    @Test fun aDoorBetweenTwoTilesAlongZ() {
        assertEquals(listOf(DoorBlocks.Door(2 to 3, 2 to 4)), DoorBlocks.doors(door(-185 + 64, -185 + 96 + 16)))
    }

    @Test fun twoDoorsOnOneTick() {
        val doors = DoorBlocks.doors(door(-169, -185) + door(-185 + 64, -185 + 96 + 16))
        assertEquals(setOf(DoorBlocks.Door(0 to 0, 1 to 0), DoorBlocks.Door(2 to 3, 2 to 4)), doors.toSet())
    }

    @Test fun tooFewBlocksOrOnATileCentreIsNoDoor() {
        assertTrue(DoorBlocks.doors(door(-169, -185).take(DoorBlocks.DOOR_BLOCKS - 1)).isEmpty())
        assertTrue(DoorBlocks.doors(door(-185, -185)).isEmpty())
    }

    @Test fun theDoorBetweenTwoTiles() {
        assertEquals(-169 to -185, DoorBlocks.between(0 to 0, 1 to 0))
        assertEquals(-121 to -73, DoorBlocks.between(2 to 3, 2 to 4))
    }
}
