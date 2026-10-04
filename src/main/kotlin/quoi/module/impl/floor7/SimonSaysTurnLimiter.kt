package quoi.module.impl.floor7

import kotlin.math.hypot
import kotlin.math.min

/** Bounds camera speed without adding a wait before clicking or retargeting. */
internal class SimonSaysTurnLimiter(private val degreesPerSecond: Double) {
    private var previousMillis: Long? = null
    private var elapsedMillis = 0L

    data class Step(val yaw: Double, val pitch: Double, val caughtUp: Boolean)

    fun sample(yaw: Double, pitch: Double, desiredYaw: Double, desiredPitch: Double, nowMillis: Long): Step {
        val previous = previousMillis
        previousMillis = nowMillis
        val dt = if (previous == null) 0L else (nowMillis - previous).coerceIn(0L, 50L)
        elapsedMillis += dt
        val ramp = (elapsedMillis / 80.0).coerceIn(0.0, 1.0)
        val maxStep = degreesPerSecond * dt / 1000.0 * ramp
        val yawDelta = ((desiredYaw - yaw + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        val pitchDelta = desiredPitch.coerceIn(-90.0, 90.0) - pitch
        val distance = hypot(yawDelta, pitchDelta)
        val fraction = if (distance == 0.0) 1.0 else min(1.0, maxStep / distance)
        return Step(yaw + yawDelta * fraction, pitch + pitchDelta * fraction, distance <= maxStep)
    }
}
