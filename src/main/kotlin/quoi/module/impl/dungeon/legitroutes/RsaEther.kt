package quoi.module.impl.dungeon.legitroutes

import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.*
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.sign

/**
 * RSA's etherwarp rules (rsm EtherUtils), so imported routes land where RSA expects: the look is followed block by
 * block, and anything not on the pass-through list counts as a full block (stairs, slabs and all). Fences, walls
 * and gates count one block higher. The landing needs the two blocks above it free.
 */
internal object RsaEther {
    const val SNEAK_EYE_HEIGHT = 1.27
    const val STAND_EYE_HEIGHT = 1.6200000047683716
    const val EPSILON = 0.001f.toDouble()

    private fun passable(b: Block) = b is ButtonBlock || b is SkullBlock || b is DoublePlantBlock || b is WallSkullBlock ||
        b is LadderBlock || b is SaplingBlock || b is FlowerBlock || b is StemBlock || b is CropBlock || b is RailBlock ||
        b is BubbleColumnBlock || b is SnowLayerBlock || b is TripWireBlock || b is TripWireHookBlock || b is FireBlock ||
        b is AirBlock || b is TorchBlock || b is FlowerPotBlock || b is TallFlowerBlock || b is BushBlock ||
        b is SeagrassBlock || b is TallSeagrassBlock || b is SugarCaneBlock || b is LiquidBlock || b is VineBlock ||
        b is MushroomBlock || b is TallGrassBlock || b is net.minecraft.world.level.block.piston.PistonHeadBlock || b is WebBlock || b is SmallDripleafBlock ||
        b is LeverBlock || b is NetherWartBlock || b is NetherPortalBlock || b is RedStoneWireBlock ||
        b is ComparatorBlock || b is RedstoneTorchBlock || b is RepeaterBlock

    // passable, but you can't stand in them
    private fun invalidSpace(b: Block) = b is LadderBlock || b is VineBlock || b is SkullBlock || b is FlowerPotBlock
    private fun tall(b: Block) = b is FenceBlock || b is FenceGateBlock || b is WallBlock

    private fun block(pos: BlockPos): Block = Minecraft.getInstance().level!!.getBlockState(pos).block

    /** The block an etherwarp along [start]→[end] lands on, and whether you'd fit there (RSA traverseVoxels). */
    fun traverse(start: Vec3, end: Vec3): Pair<BlockPos?, Boolean> {
        val level = Minecraft.getInstance().level ?: return null to false
        val dir = end.subtract(start)
        val d = doubleArrayOf(dir.x, dir.y, dir.z)
        val s = doubleArrayOf(start.x, start.y, start.z)
        val e = doubleArrayOf(end.x, end.y, end.z)
        val step = IntArray(3) { sign(d[it]).toInt() }
        val inv = DoubleArray(3) { if (d[it] != 0.0) 1.0 / d[it] else Double.MAX_VALUE }
        val tDelta = DoubleArray(3) { inv[it] * step[it] }
        val cur = IntArray(3) { floor(s[it]).toInt() }
        val endPos = IntArray(3) { floor(e[it]).toInt() }
        val tMax = DoubleArray(3) { kotlin.math.abs((floor(s[it]) + maxOf(step[it], 0) - s[it]) * inv[it]) }
        repeat(1000) {
            var pos = BlockPos(cur[0], cur[1], cur[2])
            if (!level.hasChunk(pos.x shr 4, pos.z shr 4)) return null to false
            val here = block(pos)
            if (tall(here)) pos = pos.above()
            if (!passable(here)) {
                val foot = block(pos.above())
                if (!passable(foot) || invalidSpace(foot)) return pos to false
                val head = block(pos.above(2))
                if (!passable(head) || invalidSpace(head)) return pos to false
                return pos to true
            }
            if (cur.contentEquals(endPos)) return null to false
            val i = if (tMax[0] <= tMax[1]) (if (tMax[0] <= tMax[2]) 0 else 2) else (if (tMax[1] <= tMax[2]) 1 else 2)
            tMax[i] += tDelta[i]
            cur[i] += step[i]
        }
        return null to false
    }

    /** Where RSA says an etherwarp at [target] from [eye] lands: the block a hair past the point along the look. */
    fun landingBlock(eye: Vec3, target: Vec3): BlockPos =
        BlockPos.containing(target.add(target.subtract(eye).normalize().scale(EPSILON)))

    /** RSA's yaw and pitch for a look along (dx, dy, dz). */
    fun angles(dx: Double, dy: Double, dz: Double): Pair<Float, Float> {
        val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz))
        val pitch = -Math.toDegrees(kotlin.math.atan2(dy, kotlin.math.sqrt(dx * dx + dz * dz)))
        return (if (yaw < -180) yaw + 360 else yaw).toFloat() to pitch.toFloat()
    }
}
