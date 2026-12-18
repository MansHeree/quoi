package quoi.module.impl.dungeon.recorder

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import quoi.api.skyblock.dungeon.Dungeon
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.utils.ChatUtils.modMessage
import quoi.utils.Shortcuts
import java.io.File

data class BossMineTarget(val x: Int, val y: Int, val z: Int) {
    fun matches(pos: BlockPos) = x == pos.x && y == pos.y && z == pos.z
}

/**
 * Where a marked block counts. F7 and M7 share one boss map, and a block's height already says which phase's area it
 * is in, so a marked block applies on both floors whatever phase quoi has read from chat: a practice server sends
 * Maxor's line on entry and Goldor's only when a section starts, so the chat phase there often isn't the block's.
 */
internal object MineTargetRules {
    private val bossSeven = setOf("F7", "M7")

    fun applies(savedFloor: String, floor: String?, inBoss: Boolean) =
        inBoss && floor in bossSeven && savedFloor in bossSeven

    fun find(saved: List<RecorderMineTargets.Saved>, pos: BlockPos, floor: String?, inBoss: Boolean): BossMineTarget? =
        saved.firstOrNull { applies(it.floor, floor, inBoss) && it.target.matches(pos) }?.target

    /** The boss area at height [y], as a phase label ("P3" is the Goldor floor). */
    fun area(y: Int) = "P${BossReplayChecks.phaseAtY(y)}"
}

internal object RecorderMineTargets : Shortcuts {
    /** [phase] labels the block's area; older entries hold the chat phase they were marked in, so nothing matches on it. */
    data class Saved(val floor: String, val phase: String, val target: BossMineTarget)
    private val file = File(configPath, "boss_mining_targets.json")
    private val targets = ConfigSystem.load(file) { mutableListOf<Saved>() }
    private fun onThisBoss(entry: Saved) = MineTargetRules.applies(entry.floor, Dungeon.floor?.name, Dungeon.inBoss)

    /** Marked blocks in the boss area you're standing in, for listing and clearing. */
    private fun inYourArea(entry: Saved) = onThisBoss(entry) &&
        mc.player?.let { MineTargetRules.area(entry.target.y) == MineTargetRules.area(it.blockPosition().y) } == true

    fun lookedAt(): BlockHitResult? {
        val player = mc.player ?: return null
        return (player.pick(player.blockInteractionRange(), 1f, false) as? BlockHitResult)?.takeIf {
            it.type ==
                HitResult.Type.BLOCK
        }
    }

    fun find(pos: BlockPos): BossMineTarget? = MineTargetRules.find(targets, pos, Dungeon.floor?.name, Dungeon.inBoss)

    /** Every block marked to mine that applies on the boss you're in (for the highlight). */
    fun markedOnThisBoss(): List<BossMineTarget> = targets.filter { onThisBoss(it) }.map { it.target }

    fun copyAndAdd() {
        val hit = lookedAt() ?: return modMessage("Look at a block within mining reach first.")
        val pos = hit.blockPos
        mc.keyboardHandler.clipboard = "${pos.x} ${pos.y} ${pos.z}"
        add(pos.x, pos.y, pos.z)
    }

    /** The keybind: the looked-at block is unmarked if it's marked, else marked (and its coordinates copied). */
    fun toggleLookedAt() {
        val hit = lookedAt() ?: return modMessage("Look at a block within mining reach first.")
        val pos = hit.blockPos
        if (find(pos) != null) return remove(pos.x, pos.y, pos.z)
        mc.keyboardHandler.clipboard = "${pos.x} ${pos.y} ${pos.z}"
        add(pos.x, pos.y, pos.z)
    }

    fun add(x: Int, y: Int, z: Int) {
        val floor = Dungeon.floor?.name?.takeIf { it == "F7" || it == "M7" }
        if (!Dungeon.inBoss || floor == null) return modMessage("Add mining targets inside the F7/M7 boss.")
        val target = BossMineTarget(x, y, z)
        val area = MineTargetRules.area(y)
        if (targets.none { onThisBoss(it) && it.target == target }) targets.add(Saved(floor, area, target))
        ConfigSystem.save(file, targets)
        modMessage("Mining target: $x $y $z ($floor $area). Uses your held tool while recording or replaying.")
    }

    fun remove(x: Int, y: Int, z: Int) {
        targets.removeAll { onThisBoss(it) && it.target == BossMineTarget(x, y, z) }
        ConfigSystem.save(file, targets)
        modMessage("Removed mining target $x $y $z.")
    }

    fun clear() {
        targets.removeAll(::inYourArea)
        ConfigSystem.save(file, targets)
        modMessage("Cleared mining targets for this boss phase. Saved recordings retain their recorded targets.")
    }

    fun list() = modMessage(
        "Mining targets: " +
            targets.filter(::inYourArea).joinToString { "${it.target.x} ${it.target.y} ${it.target.z}" }
    )
}
