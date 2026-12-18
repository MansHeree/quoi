package quoi.module.impl.floor7

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.CarpetBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.api.input.MutableInput
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal object AutoP5Movement {
    fun steer(
        player: LocalPlayer,
        level: ClientLevel,
        target: Vec3,
        autoJump: Boolean,
        input: MutableInput,
        following: Boolean = false
    ) {
        val dx = target.x - player.x
        val dz = target.z - player.z
        val distance = hypot(dx, dz)
        if (distance < 0.05) return
        val velocity = player.deltaMovement
        val speed = hypot(velocity.x, velocity.z)
        if (!player.onGround()) {
            val landing = predictLanding(player, level)
            if (hypot(target.x - landing.x, target.z - landing.z) <= 0.18) return
        }
        val carpet = level.getBlockState(player.blockPosition()).block is CarpetBlock ||
            level.getBlockState(player.blockPosition().below()).block is CarpetBlock
        val braking = distance < 1.4 && speed > 0.15 && (velocity.x * dx + velocity.z * dz) > 0
        if (following && braking) return
        val moveX = if (braking) -velocity.x else dx
        val moveZ = if (braking) -velocity.z else dz
        val magnitude = hypot(moveX, moveZ)
        if (magnitude < 0.0001) return
        val (forward, left) = localMovement(player.yRot.toDouble(), moveX / magnitude, moveZ / magnitude)
        input.forward = forward > 0.35
        input.backward = forward < -0.35
        input.left = left > 0.35
        input.right = left < -0.35
        input.sprint = !following && player.onGround() && distance > 2.75 && !carpet && !braking && forward > 0.8
        if (autoJump && player.onGround() && !braking) {
            val bounds = player.boundingBox
            val feet = AABB(bounds.minX, bounds.minY + 0.1, bounds.minZ, bounds.maxX, bounds.minY + 0.9, bounds.maxZ)
            val lookAhead = minOf(distance, 0.6 + speed * 2.0)
            val path = feet.expandTowards(dx / distance * lookAhead, 0.0, dz / distance * lookAhead)
            input.jump = player.horizontalCollision || level.getBlockCollisions(player, path).any()
        }
    }

    fun localMovement(yawDegrees: Double, x: Double, z: Double): Pair<Double, Double> {
        val yaw = Math.toRadians(yawDegrees)
        return (-sin(yaw) * x + cos(yaw) * z) to (cos(yaw) * x + sin(yaw) * z)
    }

    private fun predictLanding(player: LocalPlayer, level: ClientLevel): Vec3 {
        var position = player.position()
        var velocity = player.deltaMovement
        repeat(100) {
            val next = position.add(velocity)
            if (velocity.y < 0) {
                val hit = level.clip(
                    ClipContext(
                        position.add(0.0, 0.15, 0.0),
                        next,
                        ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE,
                        player
                    )
                )
                if (hit.type != HitResult.Type.MISS) return hit.location
            }
            position = next
            velocity = Vec3(velocity.x * 0.91, (velocity.y - 0.08) * 0.98, velocity.z * 0.91)
        }
        return position
    }
}
