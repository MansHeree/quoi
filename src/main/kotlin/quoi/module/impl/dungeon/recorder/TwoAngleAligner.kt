package quoi.module.impl.dungeon.recorder

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import quoi.api.input.MutableInput
import quoi.module.impl.dungeon.autop3.MovementPredictor
import quoi.QuoiMod.logger
import kotlin.math.*

internal object TwoAnglePlan {
    fun angles(dx: Double, dz: Double, displacement: Double): List<Float> {
        val distance = hypot(dx, dz)
        if (!distance.isFinite() || !displacement.isFinite() || displacement <= 0 || distance < 0.001 || distance > 2 * displacement) return emptyList()
        val heading = atan2(-dz, dx)
        val spread = acos((distance / (2 * displacement)).coerceIn(-1.0, 1.0))
        return listOf((-Math.toDegrees(heading + spread) - 90).toFloat(),
            (-Math.toDegrees(heading - spread) - 90).toFloat())
    }
}

internal class TwoAngleAligner {
    data class Step(val input: MutableInput, val yaw: Float? = null)
    private val angles = ArrayDeque<Float>()
    private var sneaking = true
    private var coasting = true
    private var finalPairIssued = false
    private var approaching = false
    var finished = false
        private set
    val hasPendingSteps get() = angles.isNotEmpty()

    fun next(player: LocalPlayer, target: Vec3): Step {
        val neutral = Step(MutableInput(shift = sneaking))
        if (finished) return neutral
        if (!player.onGround()) return neutral
        if (player.isSprinting) return Step(MutableInput(shift = true))
        if (coasting) {
            if (player.deltaMovement.horizontalDistanceSqr() >= 0.000009) return neutral
            coasting = false
            if (finalPairIssued) {
                finished = true
                return neutral
            }
        }
        if (angles.isEmpty()) {
            val velocity = player.deltaMovement
            val drift = MovementPredictor.getDisplacementVector(Vec2(velocity.x.toFloat(), velocity.z.toFloat()))
            val delta = target.subtract(player.position().add(drift.x.toDouble(), 0.0, drift.y.toDouble()))
            val distance = hypot(delta.x, delta.z)
            val walkingDisplacement = MovementPredictor.getDisplacementFromInput(player.speed * 10.0, false)
            if (approaching && distance <= 2 * walkingDisplacement) {
                approaching = false
                coasting = true
                sneaking = false
                logger.info("[BossRecorder] align-approach-release remainingAfterCoast=$distance")
                return Step(MutableInput())
            }
            if (distance <= 0.01) return Step(MutableInput(shift = true))
            sneaking = true
            var displacement = MovementPredictor.getDisplacementFromInput(player.speed * 10.0, true)
            if (distance > 2 * displacement) {
                sneaking = false
                displacement = walkingDisplacement
            }
            if (!displacement.isFinite() || displacement <= 0) return neutral
            if (distance > 2 * displacement) {
                if (player.isMovingSlowly) return Step(MutableInput())
                if (!approaching) logger.info("[BossRecorder] align-approach-start remainingAfterCoast=$distance")
                approaching = true
                // Keep walking while the predicted resting point is outside final-pair range.
                return Step(MutableInput(forward = true), Math.toDegrees(atan2(-delta.x, delta.z)).toFloat())
            } else {
                angles.addAll(TwoAnglePlan.angles(delta.x, delta.z, displacement))
                finalPairIssued = true
            }
            logger.info("[BossRecorder] align-two-angle distance=$distance speed=${player.speed} sneak=$sneaking yaws=$angles")
        }
        if (sneaking && (!player.lastSentInput.shift() || !player.isMovingSlowly)) return Step(MutableInput(shift = true))
        if (!sneaking && player.isMovingSlowly) return Step(MutableInput())
        if (player.isSprinting) return Step(MutableInput(shift = sneaking))
        val yaw = angles.removeFirstOrNull() ?: return neutral
        if (angles.isEmpty()) coasting = true
        return Step(MutableInput(forward = true, shift = sneaking), yaw)
    }
}
