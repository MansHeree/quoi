package quoi.module.impl.dungeon.legitroutes

import kotlin.math.*

internal object RouteWalkGeometry {
    fun canPlace(dx: Double, dy: Double, dz: Double, linked: Boolean): Boolean =
        dx.isFinite() && dy.isFinite() && dz.isFinite() &&
            (linked || (sqrt(dx * dx + dy * dy + dz * dz) <= 32.0 && abs(dy) <= 1.0))

    fun landed(y: Double, targetY: Double, onGround: Boolean): Boolean = onGround && abs(y - targetY) <= 0.35

    fun edge(x: Double, z: Double, yaw: Float): Pair<Double, Double> {
        val angle = Math.toRadians(yaw.toDouble())
        val dx = -sin(angle)
        val dz = cos(angle)
        fun distance(pos: Double, direction: Double): Double = when {
            direction > 1e-8 -> ((floor(pos) + 0.98 - pos) / direction).coerceAtLeast(0.0)
            direction < -1e-8 -> ((floor(pos) + 0.02 - pos) / direction).coerceAtLeast(0.0)
            else -> Double.POSITIVE_INFINITY
        }
        val travel = min(distance(x, dx), distance(z, dz))
        return x + dx * travel to z + dz * travel
    }
    fun reached(sx: Double, sz: Double, tx: Double, tz: Double, x: Double, z: Double, tolerance: Double): Boolean {
        if (hypot(tx - x, tz - z) <= tolerance) return true
        val dx = tx - sx
        val dz = tz - sz
        val length = hypot(dx, dz)
        if (length < 1e-6) return false
        val beyond = (x - tx) * dx + (z - tz) * dz >= 0.0
        val lateral = abs((x - sx) * dz - (z - sz) * dx) / length
        return beyond && lateral <= tolerance
    }
}
