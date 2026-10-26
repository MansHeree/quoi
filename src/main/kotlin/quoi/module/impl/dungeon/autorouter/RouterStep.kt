package quoi.module.impl.dungeon.autorouter

import net.minecraft.core.BlockPos

/**
 * One ordered goal of an auto route, stored in room-relative coordinates.
 * Etherwarps are not stored: the router pathfinds its own teleports to every goal at run time.
 */
data class RouterStep(
    val kind: Kind = Kind.WARP,
    val x: Int = 0,
    val y: Int = 0,
    val z: Int = 0,
    val order: Int = 0,
    val item: Boolean = false,
    val bat: Boolean = false,
    val boom: Boolean = false,
    val mine: Boolean = false,
    val optional: Boolean = false,
    /** SECRET steps: chest, skull, lever or item, read from the marker's box since chests only spawn up close. */
    val secret: String? = null,
    val note: String? = null,
) {
    /** WARP: etherwarp onto the block. SECRET: click the block if it is clickable, otherwise collect what lies there. */
    /** GHOST: replay segment number [order] of a recorded room-record ghost. */
    enum class Kind { WARP, SECRET, GHOST }

    val relative get() = BlockPos(x, y, z)
}

data class RouterRoute(
    val start: List<Int>? = null,
    val steps: List<RouterStep> = emptyList(),
) {
    val startPos get() = start?.takeIf { it.size == 3 }?.let { BlockPos(it[0], it[1], it[2]) }
}
