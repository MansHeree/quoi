package quoi.api.skyblock.dungeon

import net.fabricmc.loader.api.FabricLoader
import quoi.QuoiMod.logger
import quoi.api.skyblock.dungeon.enums.Puzzle
import quoi.api.skyblock.dungeon.odonscanning.ScanUtils

/**
 * Finds puzzles by their scanned rooms. A scan needs a loaded chunk, not an opened door, so most puzzles are known long
 * before anyone gets to them.
 */
internal object PuzzleRooms {
    private const val MAP_MOD = "noammaddons"
    private const val MAP_MOD_SCANNER = "com.github.noamm9.utils.dungeons.map.handlers.DungeonScanner"

    // teammates with that mod send each other the rooms they scan, so it can know rooms our own scan can't see yet
    private val otherRooms by lazy {
        if (FabricLoader.getInstance().isModLoaded(MAP_MOD)) roomsOf(MAP_MOD_SCANNER) else null
    }

    fun scanned(): Set<Puzzle> {
        val other = otherRooms?.invoke().orEmpty()
        return puzzlesIn { name ->
            other.containsKey(name) || ScanUtils.scannedRooms.any { it.identified && it.name == name }
        }
    }

    fun puzzlesIn(isRoomKnown: (String) -> Boolean): Set<Puzzle> =
        Puzzle.entries.filterTo(LinkedHashSet()) { it.rooms.any(isRoomKnown) }

    /** Reads the rooms, by name, that another mod's [scanner] object keeps; `null` if it isn't built as expected. */
    fun roomsOf(scanner: String): (() -> Map<*, *>)? = runCatching {
        val type = Class.forName(scanner)
        val instance = type.getField("INSTANCE").get(null)
        val getter = type.getMethod("getUniqueRooms").also { require(Map::class.java.isAssignableFrom(it.returnType)) }
        return@runCatching { getter.invoke(instance) as Map<*, *> }
    }.onFailure { logger.warn("Can't read the rooms of $scanner", it) }.getOrNull()
}
