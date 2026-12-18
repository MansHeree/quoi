package quoi.module.impl.dungeon.recorder

import net.minecraft.world.phys.Vec3
import quoi.api.input.MutableInput
import quoi.utils.player
import quoi.utils.skyblock.player.simulation.SimulatedPlayer

internal class AlignmentSequence {
    private var second: MutableInput? = null
    private var settling = false

    fun start(next: MutableInput) {
        second = next
        settling = true
    }
    fun next(speedSquared: Double): MutableInput? {
        second?.let {
            second = null
            return it
        }
        if (!settling) return null
        if (speedSquared >= 0.000009) return MutableInput(shift = true)
        settling = false
        return null
    }
}

internal class CollisionStartAligner {
    private var sequence = AlignmentSequence()
    private var expectedNext: Vec3? = null

    fun choose(target: Vec3): MutableInput {
        val expected = expectedNext
        expectedNext = null
        if (expected != null && expected.distanceToSqr(player.position()) > 0.0025) {
            quoi.QuoiMod.logger.info(
                "[BossRecorder] align-model-mismatch predicted=$expected actual=${player.position()} speed=${player.speed} sneak=${player.isMovingSlowly}"
            )
            sequence = AlignmentSequence()
        }
        sequence.next(player.deltaMovement.horizontalDistanceSqr())?.let { return it }
        var best = MutableInput(shift = true)
        var bestNext = MutableInput(shift = true)
        var bestPosition: Vec3? = null
        var bestError = Double.POSITIVE_INFINITY
        // Try releasing first so a tie never adds unnecessary movement.
        val directions = listOf(0 to 0) + (-1..1).flatMap { f -> (-1..1).map { l -> f to l } }.filter { it != 0 to 0 }
        val corrections = if (player.position().distanceToSqr(target) < 1.0) directions else listOf(0 to 0)
        for ((forward, left) in directions) {
            val input = MutableInput(
                forward = forward > 0,
                backward = forward < 0,
                left = left > 0,
                right = left < 0,
                shift = true
            )
            val nextInputs = if (forward == 0 && left == 0) listOf(0 to 0) else corrections
            for ((nextForward, nextLeft) in nextInputs) {
                val simulation = SimulatedPlayer.fromPlayer(input)
                simulation.useVanillaInput = true
                simulation.isSprinting = false
                simulation.tick()
                val firstPosition = simulation.pos
                simulation.input = MutableInput(
                    forward = nextForward > 0,
                    backward = nextForward < 0,
                    left = nextLeft > 0,
                    right = nextLeft < 0,
                    shift = true
                )
                val secondInput = simulation.input
                simulation.tick()
                simulation.input = MutableInput(shift = true)
                repeat(10) { simulation.tick() }
                // Reject predicted falls/steps away from the recorded starting level.
                if (!simulation.onGround || kotlin.math.abs(simulation.pos.y - target.y) > 0.08) continue
                val error = simulation.pos.distanceToSqr(target) + simulation.deltaMovement.horizontalDistanceSqr()
                if (error < bestError - 0.000001) {
                    bestError = error
                    best = input
                    bestNext = secondInput
                    bestPosition = firstPosition
                }
            }
        }
        if (best.moving) {
            sequence.start(bestNext)
            expectedNext = bestPosition
        }
        return best
    }
}
