package quoi.module.impl.dungeon.recorder

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.utils.ChatUtils.modMessage
import quoi.utils.Shortcuts
import java.io.File

data class BossMineTarget(val x: Int, val y: Int, val z: Int) {
    fun matches(pos: BlockPos) = x == pos.x && y == pos.y && z == pos.z
}

internal object RecorderMineTargets : Shortcuts {
    data class Saved(val floor: String, val phase: String, val target: BossMineTarget)
    private val file = File(configPath, "boss_mining_targets.json")
    private val targets = ConfigSystem.load(file) { mutableListOf<Saved>() }
    private fun matches(entry: Saved) = Dungeon.inBoss && entry.floor == Dungeon.floor?.name && entry.phase == Floor7.getPhase().name

    fun lookedAt(): BlockHitResult? {
        val player = mc.player ?: return null
        return (player.pick(player.blockInteractionRange(), 1f, false) as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }
    }

    fun find(pos: BlockPos): BossMineTarget? = targets.firstOrNull { matches(it) && it.target.matches(pos) }?.target

    fun copyAndAdd() {
        val hit = lookedAt() ?: return modMessage("Look at a block within mining reach first.")
        val pos = hit.blockPos
        mc.keyboardHandler.clipboard = "${pos.x} ${pos.y} ${pos.z}"
        add(pos.x, pos.y, pos.z)
    }

    fun add(x: Int, y: Int, z: Int) {
        val floor = Dungeon.floor?.name
        val phase = Floor7.getPhase().name
        if (!Dungeon.inBoss || floor !in listOf("F7", "M7") || phase !in listOf("P1", "P2", "P3", "P4", "P5"))
            return modMessage("Add mining targets inside a known F7/M7 boss phase.")
        val entry = Saved(floor!!, phase, BossMineTarget(x,y,z))
        if (entry !in targets) targets.add(entry)
        ConfigSystem.save(file, targets)
        modMessage("Mining target: $x $y $z ($floor $phase). Uses your held tool while recording or replaying.")
    }

    fun remove(x: Int, y: Int, z: Int) {
        targets.removeAll { matches(it) && it.target == BossMineTarget(x,y,z) }
        ConfigSystem.save(file, targets)
        modMessage("Removed mining target $x $y $z.")
    }

    fun clear() {
        targets.removeAll(::matches)
        ConfigSystem.save(file, targets)
        modMessage("Cleared mining targets for this boss phase. Saved recordings retain their recorded targets.")
    }

    fun list() = modMessage("Mining targets: " + targets.filter(::matches).joinToString { "${it.target.x} ${it.target.y} ${it.target.z}" })
}
