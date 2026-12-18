package quoi.module.impl.dungeon.legitroutes

import kotlin.math.*

internal object RouteMineWalk {
    const val STOP_TOLERANCE = 0.08
    const val ARRIVAL_TOLERANCE = 0.2
    fun continues(previous: RouteRing, next: RouteRing?): Boolean =
        previous.walksWhileMining && next?.walksWhileMining == true &&
            abs(previous.mineWalkY!! - next.mineWalkY!!) <= ARRIVAL_TOLERANCE &&
            hypot(previous.mineWalkX!! - next.mineWalkX!!, previous.mineWalkZ!! - next.mineWalkZ!!) <= ARRIVAL_TOLERANCE

    fun finishWalk(node: RouteRing): RouteRing {
        require(node.walksWhileMining)
        // A transient playback action: keep the saved decimals and next link, without editing config.
        return node.copy(
            action = "walk",
            tx = node.mineWalkX!!,
            ty = node.mineWalkY!!,
            tz = node.mineWalkZ!!,
            awaitClick = false,
            awaitSecrets = 0,
            edgeWalk = false
        )
    }

    // Use the saved yaw, so crossing the end plane stops forward input even at high speed.
    fun remaining(yaw: Float, tx: Double, tz: Double, x: Double, z: Double): Double {
        val angle = Math.toRadians(yaw.toDouble())
        return (tx - x) * -sin(angle) + (tz - z) * cos(angle)
    }
    fun validDestination(yaw: Float, sx: Double, sy: Double, sz: Double, tx: Double, ty: Double, tz: Double): Boolean {
        if (!listOf(sx, sy, sz, tx, ty, tz).all { it.isFinite() } || !yaw.isFinite()) return false
        // The endpoint is a stop plane, not a steering destination. Vertical/lateral offsets
        // do not change the recorded camera or movement direction.
        return hypot(tx - sx, tz - sz) <= 32.0
    }
    fun canStart(node: RouteRing, x: Double, y: Double, z: Double): Boolean =
        !node.walksWhileMining || validDestination(
            node.yaw,
            x,
            y,
            z,
            node.mineWalkX!!,
            node.mineWalkY!!,
            node.mineWalkZ!!
        )
    fun reached(yaw: Float, tx: Double, tz: Double, x: Double, z: Double) =
        remaining(yaw, tx, tz, x, z) <= STOP_TOLERANCE
}
