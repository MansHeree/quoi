package quoi.module.impl.dungeon.brroles

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Dungeon doors in one tick's burst of block changes (pure maths, so it tests without the game).
 *
 * A wither or blood door is 36 blocks. When it starts to fall they all turn to barrier on one tick, and nothing else in a
 * run changes that many at once. Where the blocks are says which two map tiles the door joins: tiles are 32 blocks apart
 * with the first centred at -185, and a door sits halfway between two.
 *
 * Ported from adm (github.com/undonecoffee/adm, splits/DoorBlocks.kt).
 */
internal object DoorBlocks {
    /** Fewer blocks than this changing together is not a door. */
    const val DOOR_BLOCKS = 30

    /** A door: the two map tiles (x, z, each 0..5) either side of it. */
    data class Door(val a: Pair<Int, Int>, val b: Pair<Int, Int>)

    /**
     * The doors among one tick's changed blocks, given as (x, z). Two can fall on the same tick (at the start, fairy's and
     * the one out of Entrance), so the blocks are split into doors first; doors are at least 16 blocks apart.
     */
    fun doors(blocks: List<Pair<Int, Int>>): List<Door> {
        val groups = mutableListOf<MutableList<Pair<Int, Int>>>()
        for (p in blocks) {
            val group = groups.firstOrNull { abs(it[0].first - p.first) <= 4 && abs(it[0].second - p.second) <= 4 }
            if (group != null) group += p else groups += mutableListOf(p)
        }
        return groups.mapNotNull { group ->
            if (group.size < DOOR_BLOCKS) return@mapNotNull null
            val tx = (group.sumOf { it.first }.toDouble() / group.size + 185) / 32
            val tz = (group.sumOf { it.second }.toDouble() / group.size + 185) / 32
            // (on a tile's centre, not between two tiles)
            if (abs(tx - Math.round(tx)) < 0.1 && abs(tz - Math.round(tz)) < 0.1) return@mapNotNull null
            Door(
                floor(tx + 0.01).toInt() to floor(tz + 0.01).toInt(),
                ceil(tx - 0.01).toInt() to ceil(tz - 0.01).toInt()
            )
        }
    }

    /** The world (x, z) of the door between map tiles [a] and [b]: halfway between their centres. */
    fun between(a: Pair<Int, Int>, b: Pair<Int, Int>): Pair<Int, Int> =
        (-185 + 16 * (a.first + b.first)) to (-185 + 16 * (a.second + b.second))
}
