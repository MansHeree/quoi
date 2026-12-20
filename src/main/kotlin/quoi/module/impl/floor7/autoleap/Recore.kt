package quoi.module.impl.floor7.autoleap

import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.world.phys.AABB
import quoi.QuoiMod.mc
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.api.skyblock.dungeon.enums.DungeonPlayer
import quoi.api.skyblock.dungeon.enums.Stage

/**
 * Recore: leap to a teammate in the core, or else one waiting at its door. Auto Leap's waits for section 4 to finish; Fast Leap's goes
 * whenever you click in P3, early enters included.
 */
object Recore {
    // (in front of the core's door on section 4's side, where people wait for it to open (54.5, 115, 50.5), and its entrance)
    private val coreDoor = AABB(50.0, 110.0, 48.0, 59.0, 121.0, 59.0)

    data class Target(val player: DungeonPlayer, val inCore: Boolean)

    /** Whether you're in the core or at its door already. */
    fun youAreThere(): Boolean =
        Floor7.getStageAt() == Stage.S5 || mc.player?.let { coreDoor.contains(it.position()) } == true

    /** The living teammate to leap to; null while nobody is in the core or at its door. */
    fun target(): Target? = choose(
        Dungeon.dungeonTeammatesNoSelf.filter { !it.isDead },
        inCore = { (it.entity as? AbstractClientPlayer)?.let { e -> Floor7.getStageAt(e) } == Stage.S5 },
        atDoor = { it.entity?.let { e -> coreDoor.contains(e.position()) } == true },
    )?.let { (player, inCore) -> Target(player, inCore) }

    /** Someone in the core comes first, then someone at its door; each in team order. */
    internal fun <T> choose(alive: List<T>, inCore: (T) -> Boolean, atDoor: (T) -> Boolean): Pair<T, Boolean>? =
        alive.firstOrNull(inCore)?.let { it to true } ?: alive.firstOrNull(atDoor)?.let { it to false }
}
