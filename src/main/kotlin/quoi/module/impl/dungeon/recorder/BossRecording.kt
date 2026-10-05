package quoi.module.impl.dungeon.recorder

import kotlin.math.abs

data class BossFrame(
    val x: Double, val y: Double, val z: Double,
    val yaw: Float, val pitch: Float,
    val forward: Boolean, val backward: Boolean, val left: Boolean, val right: Boolean,
    val jump: Boolean, val sneak: Boolean, val sprint: Boolean,
    val slot: Int, val item: String?, val attack: Boolean, val use: Boolean,
)

data class BossCameraSample(val tick: Double, val yaw: Float, val pitch: Float)

data class BossRecording(val version: Int = 1, val floor: String, val phase: String, val frames: List<BossFrame>, val camera: List<BossCameraSample>? = null)

internal object BossCameraTrack {
    fun sample(samples: List<BossCameraSample>, tick: Double): BossCameraSample? {
        if (samples.isEmpty()) return null
        if (tick <= samples.first().tick) return samples.first()
        if (tick >= samples.last().tick) return samples.last()
        var low = 0
        var high = samples.lastIndex
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (samples[mid].tick <= tick) low = mid else high = mid
        }
        val a = samples[low]
        val b = samples[high]
        val fraction = ((tick-a.tick)/(b.tick-a.tick)).toFloat()
        val delta = ((b.yaw-a.yaw+180f)%360f+360f)%360f-180f
        return BossCameraSample(tick, a.yaw+delta*fraction, a.pitch+(b.pitch-a.pitch)*fraction)
    }
}

internal object BossReplayChecks {
    fun distance(frame: BossFrame, x: Double, y: Double, z: Double): Double =
        kotlin.math.sqrt((frame.x-x)*(frame.x-x) + (frame.y-y)*(frame.y-y) + (frame.z-z)*(frame.z-z))
    fun yawError(a: Float, b: Float): Float = abs(((a-b+180f)%360f+360f)%360f-180f)
    fun validName(name: String) = name.matches(Regex("[A-Za-z0-9_-]{1,64}"))
    fun validate(route: BossRecording): Boolean = route.version in 1..2 && route.floor in listOf("F7", "M7") &&
        route.phase in listOf("P1", "P2", "P3", "P4", "P5") && route.frames.isNotEmpty() && route.frames.size <= 12000 &&
        (route.camera == null || (route.camera.size <= 1000000 && route.camera.all { it.tick.isFinite() && it.tick >= 0 && it.yaw.isFinite() && it.pitch.isFinite() && it.pitch in -90f..90f } && route.camera.zipWithNext().all { (a,b) -> b.tick > a.tick })) &&
        route.frames.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.yaw.isFinite() && it.pitch.isFinite() && it.pitch in -90f..90f && it.slot in 0..8 }
}
