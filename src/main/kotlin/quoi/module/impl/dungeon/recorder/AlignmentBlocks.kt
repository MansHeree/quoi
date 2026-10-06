package quoi.module.impl.dungeon.recorder

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.Floor7
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.utils.ChatUtils.modMessage
import quoi.utils.Shortcuts
import java.io.File

internal object AlignmentBlocks : Shortcuts {
    data class Saved(val floor: String, val phase: String, val pos: BlockPos)
    private val file = File(configPath, "boss_alignment_blocks.json")
    private val saved = ConfigSystem.load(file) { mutableListOf<Saved>() }
    private val applied = mutableMapOf<BlockPos, BlockState>()
    private var owner: ClientLevel? = null
    private val glass = Blocks.CYAN_STAINED_GLASS.defaultBlockState()
    private fun context() = Dungeon.floor?.name to Floor7.getPhase().name
    private fun matches(entry: Saved): Boolean {
        val (floor, phase) = context()
        return Dungeon.inBoss && entry.floor == floor && entry.phase == phase
    }

    fun placeLooking() {
        val hit = mc.hitResult as? BlockHitResult
        if (hit == null || hit.type != HitResult.Type.BLOCK) return modMessage("Look at a block face first.")
        place(hit.blockPos.relative(hit.direction))
    }

    fun place(pos: BlockPos) {
        val world = mc.level ?: return
        val player = mc.player ?: return
        val (floor, phase) = context()
        if (!Dungeon.inBoss || floor !in listOf("F7", "M7") || phase !in listOf("P1", "P2", "P3", "P4", "P5"))
            return modMessage("Place alignment blocks inside a known F7/M7 boss phase.")
        if (player.position().distanceToSqr(pos.center) > 256 || !world.hasChunkAt(pos))
            return modMessage("Place the block within 16 blocks of you.")
        if (!world.getBlockState(pos).isAir) return modMessage("Alignment blocks can only replace air.")
        if (player.boundingBox.intersects(AABB(pos))) return modMessage("Move out of that block before placing it.")
        if (saved.size >= 256) return modMessage("Alignment block limit reached (256). Remove some first.")
        val entry = Saved(floor!!, phase, pos.immutable())
        if (entry !in saved) saved.add(entry)
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Solid alignment block saved at ${pos.x}, ${pos.y}, ${pos.z} ($floor $phase).")
    }

    fun removeLooking() {
        val hit = mc.hitResult as? BlockHitResult ?: return modMessage("Look at an alignment block first.")
        remove(hit.blockPos)
    }

    fun remove(pos: BlockPos) {
        if (!saved.removeAll { matches(it) && it.pos == pos }) return modMessage("No alignment block here in this boss phase.")
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Alignment block removed.")
    }

    fun clear() {
        val count = saved.count(::matches)
        saved.removeAll(::matches)
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Removed $count alignment blocks from this boss phase.")
    }

    fun list() = modMessage("Alignment blocks in this phase: " + saved.filter(::matches).joinToString { "${it.pos.x},${it.pos.y},${it.pos.z}" })

    fun tick() {
        val world = mc.level
        if (owner !== world) {
            reset()
            owner = world
        }
        world ?: return
        val wanted = saved.filter(::matches).map { it.pos }.toSet()
        val iterator = applied.iterator()
        while (iterator.hasNext()) {
            val (pos, original) = iterator.next()
            if (pos !in wanted || !world.hasChunkAt(pos) || world.getBlockState(pos) != glass) {
                if (world.hasChunkAt(pos) && world.getBlockState(pos) == glass) world.setBlock(pos, original, 19)
                iterator.remove()
            }
        }
        for (pos in wanted) {
            if (pos in applied || !world.hasChunkAt(pos)) continue
            val state = world.getBlockState(pos)
            if (!state.isAir || mc.player?.boundingBox?.intersects(AABB(pos)) == true) continue
            if (world.setBlock(pos, glass, 19)) applied[pos] = state
        }
    }

    fun reset() {
        owner?.let { world ->
            applied.forEach { (pos, original) ->
                if (world.hasChunkAt(pos) && world.getBlockState(pos) == glass) world.setBlock(pos, original, 19)
            }
        }
        applied.clear()
        owner = null
    }
}
