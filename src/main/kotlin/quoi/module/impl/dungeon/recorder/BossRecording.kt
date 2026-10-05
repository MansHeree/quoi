package quoi.module.impl.dungeon.recorder

import kotlin.math.abs

data class BossFrame(
    val x: Double, val y: Double, val z: Double,
    val yaw: Float, val pitch: Float,
    val forward: Boolean, val backward: Boolean, val left: Boolean, val right: Boolean,
    val jump: Boolean, val sneak: Boolean, val sprint: Boolean,
    val slot: Int, val item: String?, val attack: Boolean, val use: Boolean,
)

data class BossRecording(val version: Int = 1, val floor: String, val phase: String, val frames: List<BossFrame>)

internal object BossReplayChecks {
    fun distance(frame: BossFrame, x: Double, y: Double, z: Double): Double =
        kotlin.math.sqrt((frame.x-x)*(frame.x-x) + (frame.y-y)*(frame.y-y) + (frame.z-z)*(frame.z-z))
    fun yawError(a: Float, b: Float): Float = abs(((a-b+180f)%360f+360f)%360f-180f)
    fun validName(name: String) = name.matches(Regex("[A-Za-z0-9_-]{1,64}"))
    fun validate(route: BossRecording): Boolean = route.version == 1 && route.floor in listOf("F7", "M7") &&
        route.phase in listOf("P1", "P2", "P3", "P4", "P5") && route.frames.isNotEmpty() && route.frames.size <= 12000 &&
        route.frames.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.yaw.isFinite() && it.pitch.isFinite() && it.pitch in -90f..90f && it.slot in 0..8 }
}
