package quoi.module.impl.dungeon.recorder

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.Block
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
    data class Saved(val floor: String, val phase: String, val pos: BlockPos, val type: String? = null)
    private data class Applied(val original: BlockState, val block: Block)
    private val file = File(configPath, "boss_alignment_blocks.json")
    private val saved = ConfigSystem.load(file) { mutableListOf<Saved>() }
    private val applied = mutableMapOf<BlockPos, Applied>()
    private var owner: ClientLevel? = null
    private fun block(type: String?) = when (type) {
        "pane" -> Blocks.GLASS_PANE
        "fence" -> Blocks.OAK_FENCE
        "air" -> Blocks.AIR
        else -> Blocks.CYAN_STAINED_GLASS
    }
    private fun overlapsPlayer(pos: BlockPos, type: String?) = mc.player?.boundingBox?.intersects(
        AABB(pos).expandTowards(0.0, if (type == "fence") 0.5 else 0.0, 0.0)) == true
    private fun context() = Dungeon.floor?.name to Floor7.getPhase().name
    private fun matches(entry: Saved): Boolean {
        val (floor, phase) = context()
        return Dungeon.inBoss && entry.floor == floor && entry.phase == phase
    }

    fun placeLooking(type: String = "glass") {
        val hit = mc.hitResult as? BlockHitResult
        if (hit == null || hit.type != HitResult.Type.BLOCK) return modMessage("Look at a block face first.")
        place(hit.blockPos.relative(hit.direction), type)
    }

    fun place(pos: BlockPos, type: String = "glass") {
        if (type !in listOf("glass", "pane", "fence")) return modMessage("Block type must be glass, pane, or fence.")
        val world = mc.level ?: return
        val player = mc.player ?: return
        val (floor, phase) = context()
        if (!Dungeon.inBoss || floor !in listOf("F7", "M7") || phase !in listOf("P1", "P2", "P3", "P4", "P5"))
            return modMessage("Place alignment blocks inside a known F7/M7 boss phase.")
        if (player.position().distanceToSqr(pos.center) > 256 || !world.hasChunkAt(pos))
            return modMessage("Place the block within 16 blocks of you.")
        if (!world.getBlockState(pos).isAir) return modMessage("Alignment blocks can only replace air.")
        if (overlapsPlayer(pos, type)) return modMessage("Move out of that block before placing it.")
        if (saved.size >= 256) return modMessage("Alignment block limit reached (256). Remove some first.")
        val entry = Saved(floor!!, phase, pos.immutable(), type)
        saved.removeAll { matches(it) && it.pos == pos }
        saved.add(entry)
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Alignment $type saved at ${pos.x}, ${pos.y}, ${pos.z} ($floor $phase).")
    }

    fun removeLooking() {
        val hit = mc.hitResult as? BlockHitResult ?: return modMessage("Look at an alignment block first.")
        remove(hit.blockPos)
    }

    fun hideLooking() {
        val hit = mc.hitResult as? BlockHitResult
        if (hit == null || hit.type != HitResult.Type.BLOCK) return modMessage("Look at a map block first.")
        hide(hit.blockPos)
    }

    fun hide(pos: BlockPos) {
        val world = mc.level ?: return
        val player = mc.player ?: return
        val (floor, phase) = context()
        if (!Dungeon.inBoss || floor !in listOf("F7", "M7") || phase !in listOf("P1", "P2", "P3", "P4", "P5"))
            return modMessage("Edit blocks inside a known F7/M7 boss phase.")
        if (!world.hasChunkAt(pos) || player.position().distanceToSqr(pos.center) > 256)
            return modMessage("Choose a block within 16 blocks of you.")
        if (pos in applied) return modMessage("Remove this alignment edit with /br unblockpos ${pos.x} ${pos.y} ${pos.z} first.")
        val state = world.getBlockState(pos)
        if (state.isAir) return modMessage("That block is already air.")
        if (state.hasBlockEntity()) return modMessage("Blocks with stored data, such as chests, cannot be hidden.")
        if (saved.size >= 256) return modMessage("Alignment edit limit reached (256). Remove some first.")
        saved.removeAll { matches(it) && it.pos == pos }
        saved.add(Saved(floor!!, phase, pos.immutable(), "air"))
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Map block hidden locally. Restore with /br unblockpos ${pos.x} ${pos.y} ${pos.z}.")
    }

    fun remove(pos: BlockPos) {
        if (!saved.removeAll { matches(it) && it.pos == pos }) return modMessage("No alignment block here in this boss phase.")
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Alignment edit removed; original block restored where still owned by this edit.")
    }

    fun clear() {
        val count = saved.count(::matches)
        saved.removeAll(::matches)
        ConfigSystem.save(file, saved)
        tick()
        modMessage("Removed $count alignment blocks from this boss phase.")
    }

    fun list() = modMessage("Alignment blocks in this phase: " + saved.filter(::matches).joinToString { "${it.type ?: "glass"}: ${it.pos.x},${it.pos.y},${it.pos.z}" })

    fun tick(allowEdits: Boolean = true) {
        val world = mc.level
        if (owner !== world) {
            reset()
            owner = world
        }
        world ?: return
        val wanted = saved.filter { allowEdits && matches(it) }.associateBy { it.pos }
        val iterator = applied.iterator()
        while (iterator.hasNext()) {
            val (pos, placed) = iterator.next()
            if (pos !in wanted || !world.hasChunkAt(pos) || world.getBlockState(pos).block != placed.block || block(wanted[pos]?.type) != placed.block) {
                if (world.hasChunkAt(pos) && world.getBlockState(pos).block == placed.block) world.setBlock(pos, placed.original, 19)
                iterator.remove()
            }
        }
        for ((pos, entry) in wanted) {
            if (pos in applied || !world.hasChunkAt(pos)) continue
            val state = world.getBlockState(pos)
            if (entry.type == "air") {
                if (state.isAir || state.hasBlockEntity()) continue
            } else if (!state.isAir || overlapsPlayer(pos, entry.type)) continue
            val material = block(entry.type)
            val connected = Block.updateFromNeighbourShapes(material.defaultBlockState(), world, pos)
            if (world.setBlock(pos, connected, 19)) applied[pos] = Applied(state, material)
        }
        for ((pos, placed) in applied) {
            val state = world.getBlockState(pos)
            if (state.block != placed.block) continue
            val connected = Block.updateFromNeighbourShapes(state, world, pos)
            if (connected != state) world.setBlock(pos, connected, 19)
        }
    }

    fun reset() {
        owner?.let { world ->
            applied.forEach { (pos, placed) ->
                if (world.hasChunkAt(pos) && world.getBlockState(pos).block == placed.block) world.setBlock(pos, placed.original, 19)
            }
        }
        applied.clear()
        owner = null
    }
}
