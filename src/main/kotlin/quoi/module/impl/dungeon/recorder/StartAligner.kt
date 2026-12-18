package quoi.module.impl.dungeon.recorder

import kotlin.math.*

internal class StartAligner {
    data class Input(val forward: Int, val left: Int)
    private var coastTick = false
    private var settledTicks = 0

    fun settled(ready: Boolean): Boolean {
        settledTicks = if (ready) settledTicks + 1 else 0
        return settledTicks >= 2
    }

    fun choose(
        dx: Double,
        dz: Double,
        vx: Double,
        vz: Double,
        yaw: Double,
        acceleration: Double,
        damping: Double
    ): Input {
        val distance = hypot(dx, dz)
        val speed = hypot(vx, vz)
        if (coastTick && distance < 0.5 && speed < 0.08) {
            coastTick = false
            return Input(0, 0)
        }
        val angle = Math.toRadians(yaw)
        val friction = damping.coerceIn(0.0, 0.98)
        val stoppedX = vx / (1 - friction)
        val stoppedZ = vz / (1 - friction)
        var best = Input(0, 0)
        var bestError = (dx - stoppedX).pow(2) + (dz - stoppedZ).pow(2)
        for (forward in -1..1) {
            for (left in -1..1) {
                if (forward == 0 && left == 0) continue
                val length = hypot(forward.toDouble(), left.toDouble())
                val ax = (-sin(angle) * forward + cos(angle) * left) * acceleration / length
                val az = (cos(angle) * forward + sin(angle) * left) * acceleration / length
                val stopX = (vx + ax) / (1 - friction)
                val stopZ = (vz + az) / (1 - friction)
                val error = (dx - stopX).pow(2) + (dz - stopZ).pow(2)
                if (error < bestError - 0.000001) {
                    bestError = error
                    best = Input(forward, left)
                }
            }
        }
        coastTick = distance < 0.5 && best != Input(0, 0)
        return best
    }
}
