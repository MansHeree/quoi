package quoi.module.impl.dungeon.recorder

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.api.input.MutableInput
import quoi.module.impl.dungeon.autop3.MovementPredictor
import kotlin.math.*

internal object TwoAnglePlan {
    fun angles(dx: Double, dz: Double, displacement: Double): List<Float> {
        val distance = hypot(dx, dz)
        if (!distance.isFinite() || !displacement.isFinite() || displacement <= 0 || distance < 0.001 ||
            distance > 2 * displacement
        ) return emptyList()
        val heading = atan2(-dz, dx)
        val spread = acos((distance / (2 * displacement)).coerceIn(-1.0, 1.0))
        return listOf(
            (-Math.toDegrees(heading + spread) - 90).toFloat(),
            (-Math.toDegrees(heading - spread) - 90).toFloat()
        )
    }
}

/**
 * Lining up at a route's start around the server moving you (a teleport, a leap, a pull-back): no step until you've been
 * left alone for [settleTicks], and a move while lining up starts it over (the steps were undone; that isn't a miss).
 */
internal class ServerMoveGuard(private val settleTicks: Int = 10, private val maxRestarts: Int = 3) {
    enum class Verdict { CARRY_ON, RESTART, GIVE_UP }

    private var ticksSinceMove = settleTicks
    private var movedWhileAligning = false
    var restarts = 0
        private set

    /** Still settling after the server moved you: hold still, no step and no start. */
    val settling get() = ticksSinceMove < settleTicks

    /** The server set your position. */
    fun moved(aligning: Boolean) {
        ticksSinceMove = 0
        if (aligning) movedWhileAligning = true
    }

    /** End of a client tick. */
    fun tick() {
        if (ticksSinceMove < settleTicks) ticksSinceMove++
    }

    /** A new line-up: a move just before it still has to settle, but nothing is owed from the last one. */
    fun startAligning() {
        movedWhileAligning = false
        restarts = 0
    }

    /** Once per tick while lining up: whether the server moved you since the last check. */
    fun check(): Verdict {
        if (!movedWhileAligning) return Verdict.CARRY_ON
        movedWhileAligning = false
        return if (++restarts > maxRestarts) Verdict.GIVE_UP else Verdict.RESTART
    }
}

/** [flip]: the two legs of the final pair taken in the other order (the path bows out to the other side). */
internal class TwoAngleAligner(private val flip: Boolean = false) {
    data class Step(val input: MutableInput, val yaw: Float? = null)
    private val angles = ArrayDeque<Float>()
    private var sneaking = false
    private var finalPairIssued = false
    private var approaching = false
    var allowSprint = true
        private set
    var finished = false
        private set
    val hasPendingSteps get() = angles.isNotEmpty()

    /** Its last key press is done: from here you only slide to a stop (where, MovementPredictor can tell). */
    val sliding get() = finalPairIssued && angles.isEmpty()

    fun next(player: LocalPlayer, target: Vec3): Step {
        val neutral = Step(MutableInput(shift = sneaking))
        if (finished || !player.onGround()) return neutral
        if (angles.isEmpty() && finalPairIssued) {
            if (player.deltaMovement.horizontalDistanceSqr() < 0.000009) finished = true
            return neutral
        }
        if (angles.isEmpty()) {
            val velocity = player.deltaMovement
            val drift = MovementPredictor.getDisplacementVector(Vec2(velocity.x.toFloat(), velocity.z.toFloat()))
            val delta = target.subtract(player.position().add(drift.x.toDouble(), 0.0, drift.y.toDouble()))
            val distance = hypot(delta.x, delta.z)
            if (distance <= 0.01) {
                finalPairIssued = true
                allowSprint = false
                return Step(MutableInput())
            }
            val walk = MovementPredictor.getDisplacementFromInput(player.speed * 10.0, false)
            if (!walk.isFinite() || walk <= 0) return neutral
            if (distance > 2 * walk) {
                sneaking = false
                allowSprint = true
                if (player.isMovingSlowly) return Step(MutableInput())
                if (!approaching) logger.info("[BossRecorder] align-approach-start remainingAfterCoast=$distance")
                approaching = true
                return Step(
                    MutableInput(forward = true, sprint = true),
                    Math.toDegrees(atan2(-delta.x, delta.z)).toFloat()
                )
            }
            val sneak = MovementPredictor.getDisplacementFromInput(player.speed * 10.0, true)
            sneaking = distance <= 2 * sneak
            // Wait only for an input-mode transition, not for momentum to decay.
            // Recalculate from the live position on the following tick before queuing angles.
            if (sneaking && (!player.lastSentInput.shift() || !player.isMovingSlowly || player.isSprinting)) {
                allowSprint = false
                return Step(MutableInput(shift = true))
            }
            if (!sneaking && player.isMovingSlowly) return Step(MutableInput())
            allowSprint = !sneaking && player.isSprinting
            angles.addAll(
                TwoAnglePlan.angles(delta.x, delta.z, if (sneaking) sneak else walk).let {
                    if (flip) it.reversed() else it
                }
            )
            finalPairIssued = true
            logger.info(
                "[BossRecorder] align-handoff fromApproach=$approaching distance=$distance velocity=$velocity speed=${player.speed} sprint=$allowSprint sneak=$sneaking yaws=$angles"
            )
            approaching = false
        }
        val yaw = angles.removeFirstOrNull() ?: return neutral
        return Step(MutableInput(forward = true, shift = sneaking, sprint = allowSprint), yaw)
    }
}
