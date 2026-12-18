package quoi.module.impl.dungeon.recorder

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom

/**
 * Room recordings are saved relative to their room, so one recording plays in every copy of the room, at any
 * position and rotation. Positions, yaw and mining blocks are converted when saving and again when playing.
 */
internal object RoomFrames {
    const val ROOM = "ROOM"

    fun toRoom(route: BossRecording, room: OdonRoom) = convert(route, {
        room.getRelativeCoords(it)
    }, { room.getRelativeYaw(it) }, { room.getRelativeCoords(it) })

    fun toWorld(route: BossRecording, room: OdonRoom) = convert(route, {
        room.getRealCoords(it)
    }, { room.getRealYaw(it) }, { room.getRealCoords(it) })

    private fun convert(
        route: BossRecording,
        pos: (Vec3) -> Vec3,
        yaw: (Float) -> Float,
        block: (BlockPos) -> BlockPos
    ) = route.copy(
        frames = route.frames.map { f ->
            val p = pos(Vec3(f.x, f.y, f.z))
            f.copy(
                x = p.x,
                y = p.y,
                z = p.z,
                yaw = yaw(f.yaw),
                mineTarget = f.mineTarget?.let { t ->
                    block(BlockPos(t.x, t.y, t.z)).let { BossMineTarget(it.x, it.y, it.z) }
                }
            )
        },
        camera = route.camera?.map { it.copy(yaw = yaw(it.yaw)) },
    )

    fun toRoom(ring: BossStartRing, room: OdonRoom): BossStartRing {
        val p = room.getRelativeCoords(Vec3(ring.x, ring.y, ring.z))
        return ring.copy(x = p.x, y = p.y, z = p.z, yaw = room.getRelativeYaw(ring.yaw))
    }

    fun toWorld(ring: BossStartRing, room: OdonRoom): BossStartRing {
        val p = room.getRealCoords(Vec3(ring.x, ring.y, ring.z))
        return ring.copy(x = p.x, y = p.y, z = p.z, yaw = room.getRealYaw(ring.yaw))
    }
}
