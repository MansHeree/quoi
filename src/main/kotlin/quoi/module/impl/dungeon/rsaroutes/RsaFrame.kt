package quoi.module.impl.dungeon.rsaroutes

import net.minecraft.world.phys.Vec3
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom
import quoi.api.skyblock.dungeon.odonscanning.tiles.Rotations

/**
 * RSA's room coordinates (rsm RoomUtils), rebuilt from quoi's room scan. RSA measures from the centre of the room's
 * main tile, and names the rotation after the corner its blue terracotta sits in: top-left (no turn), top-right
 * (90°), bottom-right (180°), bottom-left (270°). quoi keeps the same corner as `clayPos`, offset from the tile
 * centre by the rotation's x/z.
 */
class RsaFrame(val cx: Int, val cz: Int, val turn: Int) {
    companion object {
        fun of(room: OdonRoom): RsaFrame? {
            val turn = when (room.rotation) {
                Rotations.SOUTH -> 0 // top left
                Rotations.WEST -> 1  // top right
                Rotations.NORTH -> 2 // bottom right
                Rotations.EAST -> 3  // bottom left
                Rotations.NONE -> return null
            }
            return RsaFrame(room.clayPos.x - room.rotation.x, room.clayPos.z - room.rotation.z, turn)
        }
    }

    private fun turn(x: Double, y: Double, z: Double, by: Int): Vec3 = when (by) {
        1 -> Vec3(-z, y, x)
        2 -> Vec3(-x, y, -z)
        3 -> Vec3(z, y, -x)
        else -> Vec3(x, y, z)
    }

    // RoomUtils.rotateReal: about the block centre
    private fun rotateReal(p: Vec3): Vec3 =
        if (turn == 0) p else turn(p.x - 0.5, p.y, p.z - 0.5, turn).add(0.5, 0.0, 0.5)
    // RoomUtils.rotateRealFixed: about the origin (blocks and directions)
    fun rotateRealFixed(p: Vec3): Vec3 = turn(p.x, p.y, p.z, turn)
    private fun rotateRelative(p: Vec3): Vec3 =
        if (turn == 0) p else turn(p.x - 0.5, p.y, p.z - 0.5, (4 - turn) % 4).add(0.5, 0.0, 0.5)
    fun rotateRelativeFixed(p: Vec3): Vec3 = turn(p.x, p.y, p.z, (4 - turn) % 4)

    /** RoomUtils.getRealPosition: ring positions and warp/boom targets. */
    fun real(local: Vec3): Vec3 = rotateReal(local).add(cx.toDouble(), 0.0, cz.toDouble())
    /** RoomUtils.getRealPositionFixed: break blocks. */
    fun realFixed(local: Vec3): Vec3 = rotateRealFixed(local).add(cx.toDouble(), 0.0, cz.toDouble())
    fun relative(world: Vec3): Vec3 = rotateRelative(world.subtract(cx.toDouble(), 0.0, cz.toDouble()))
    fun relativeFixed(world: Vec3): Vec3 = rotateRelativeFixed(world.subtract(cx.toDouble(), 0.0, cz.toDouble()))
}
