package quoi.module.impl.dungeon.legitroutes

import kotlin.math.abs
import kotlin.math.hypot

data class RouteRing(
    val name: String, val context: String, val action: String,
    val x: Double, val y: Double, val z: Double,
    val yaw: Float, val pitch: Float, val radius: Double = 1.0,
    val tx: Double = x, val ty: Double = y, val tz: Double = z,
    val item: String? = null,
    val route: Int? = null,
    val awaitClick: Boolean? = null,
    val awaitSecrets: Int? = null,
    val crouch: Boolean? = null,
    val edgeWalk: Boolean? = null,
    val next: String? = null,
    val etherwarpDown: Boolean? = null,
    val isStart: Boolean? = null,
    val mineWalkX: Double? = null,
    val mineWalkY: Double? = null,
    val mineWalkZ: Double? = null,
    /** Aim from where you actually stand at the target, instead of the saved yaw/pitch (imported rings: you're never exactly at the centre). */
    val aimAtTarget: Boolean? = null,
    /** Imported from RSA: inside means within [radius] of the exact point in 3D, and [priority] decides which of overlapping rings runs first. */
    val sphere: Boolean? = null,
    val priority: Int? = null,
) {
    val walksWhileMining get() = action == "mine" && mineWalkX != null && mineWalkY != null && mineWalkZ != null
    val miningCrouched get() = action == "mine" && crouch == true
    val wantsSneak get() = action == "etherwarp" || (action in setOf("mine","walk") && crouch == true)
    val routeSlot get() = route ?: 1 // Old files belong to the primary room route.
    fun valid() = name.matches(Regex("[A-Za-z0-9_-]{1,64}")) && context.isNotBlank() &&
        routeSlot in 1..2 && (awaitSecrets ?: 0) in 0..100 && action in setOf("look", "use", "etherwarp", "mine", "boom", "boom-term", "kill", "aotv", "walk", "jump", "stop", "terminal") &&
        listOf(x,y,z,tx,ty,tz,radius).all { it.isFinite() } && radius in 0.35..10.0 &&
        (listOf(mineWalkX,mineWalkY,mineWalkZ).all { it == null } || listOf(mineWalkX,mineWalkY,mineWalkZ).all { it != null && it.isFinite() }) &&
        yaw.isFinite() && pitch.isFinite() && pitch in -90f..90f &&
        (next == null || (next != name && next.matches(Regex("[A-Za-z0-9_-]{1,64}"))))
    fun contains(px: Double, py: Double, pz: Double) =
        if (sphere == true) (px-x)*(px-x) + (py-y)*(py-y) + (pz-z)*(pz-z) <= radius*radius
        else abs(py-y) <= 0.75 && hypot(px-x,pz-z) <= radius
    fun samePlacement(other: RouteRing): Boolean {
        if (context != other.context || routeSlot != other.routeSlot || action != other.action || wantsSneak != other.wantsSneak ||
            abs(y-other.y) > 0.1 || hypot(x-other.x,z-other.z) > 0.1) return false
        return if (action in setOf("mine","boom","boom-term","etherwarp","walk"))
            abs(ty-other.ty) < 0.1 && hypot(tx-other.tx,tz-other.tz) < 0.1
        else abs(((yaw-other.yaw+180f)%360f+360f)%360f-180f) < 1f && abs(pitch-other.pitch) < 1f
    }
}

internal class RouteRingGate(private var inside: Boolean = true) {
    private var pending = false
    val awaitingEntry get() = pending
    fun consume() { pending = false; inside = true }
    fun update(nowInside: Boolean, controlsReleased: Boolean): Boolean {
        if (!nowInside) pending = false
        else if (!inside) pending = true
        inside = nowInside
        if (!pending || !controlsReleased) return false
        pending = false
        return true
    }
}
