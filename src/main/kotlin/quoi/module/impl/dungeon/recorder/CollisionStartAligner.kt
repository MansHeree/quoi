package quoi.module.impl.dungeon.recorder

import net.minecraft.world.phys.Vec3
import quoi.api.input.MutableInput
import quoi.utils.skyblock.player.simulation.SimulatedPlayer
import quoi.utils.player

internal object CollisionStartAligner {
    fun choose(target: Vec3): MutableInput {
        var best = MutableInput(shift = true)
        var bestError = Double.POSITIVE_INFINITY
        // Try releasing first so a tie never adds unnecessary movement.
        val directions = listOf(0 to 0) + (-1..1).flatMap { f -> (-1..1).map { l -> f to l } }.filter { it != 0 to 0 }
        val corrections = if (player.position().distanceToSqr(target) < 1.0) directions else listOf(0 to 0)
        for ((forward, left) in directions) {
            val input = MutableInput(forward = forward > 0, backward = forward < 0,
                left = left > 0, right = left < 0, shift = true)
            val nextInputs = if (forward == 0 && left == 0) listOf(0 to 0) else corrections
            for ((nextForward, nextLeft) in nextInputs) {
                val simulation = SimulatedPlayer.fromPlayer(input)
                simulation.isSprinting = false
                simulation.tick()
                simulation.input = MutableInput(forward = nextForward > 0, backward = nextForward < 0,
                    left = nextLeft > 0, right = nextLeft < 0, shift = true)
                simulation.tick()
                simulation.input = MutableInput(shift = true)
                repeat(10) { simulation.tick() }
                // Reject predicted falls/steps away from the recorded starting level.
                if (!simulation.onGround || kotlin.math.abs(simulation.pos.y - target.y) > 0.08) continue
                val error = simulation.pos.distanceToSqr(target) + simulation.deltaMovement.horizontalDistanceSqr()
                if (error < bestError - 0.000001) {
                    bestError = error
                    best = input
                }
            }
        }
        return best
    }
}
