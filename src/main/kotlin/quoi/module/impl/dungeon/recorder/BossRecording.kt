package quoi.module.impl.dungeon.recorder

import kotlin.math.abs

data class BossFrame(
    val x: Double, val y: Double, val z: Double,
    val yaw: Float, val pitch: Float,
    val forward: Boolean, val backward: Boolean, val left: Boolean, val right: Boolean,
    val jump: Boolean, val sneak: Boolean, val sprint: Boolean,
    val slot: Int, val item: String?, val attack: Boolean, val use: Boolean,
    val mineTarget: BossMineTarget? = null,
)

data class BossCameraSample(val tick: Double, val yaw: Float, val pitch: Float)

data class BossLeap(val tick: Int, val role: String)

/** A secret collected while recording: [type] is "chest" (any clicked secret block), "item" or "bat". */
data class BossSecret(val tick: Int, val type: String)

data class BossRecording(val version: Int = 1, val floor: String, val phase: String, val frames: List<BossFrame>, val camera: List<BossCameraSample>? = null, val terminalWaits: List<Int>? = null, val leaps: List<BossLeap>? = null, val loadoutSwaps: List<Int>? = null, val loadoutCommands: List<String?>? = null, val knockbacks: List<Int>? = null, val secrets: List<BossSecret>? = null)

internal fun hasRecordedChanges(original: BossRecording?, frames: List<BossFrame>, terminals: List<Int>, leaps: List<BossLeap>, loadoutSwaps: List<Int> = emptyList()) =
    original == null || frames != original.frames || terminals != original.terminalWaits.orEmpty() || leaps != original.leaps.orEmpty() ||
        loadoutSwaps != original.loadoutSwaps.orEmpty()

internal object BossCameraTrack {
    fun sample(samples: List<BossCameraSample>, tick: Double, smooth: Boolean = false): BossCameraSample? {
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
        if (!smooth) return BossCameraSample(tick, a.yaw+delta*fraction, a.pitch+(b.pitch-a.pitch)*fraction)
        val previous = samples.getOrNull(low-1)
        val next = samples.getOrNull(high+1)
        val endYaw = a.yaw + delta
        return BossCameraSample(tick,
            cubic(previous?.let { a.yaw - yawDelta(it.yaw, a.yaw) }, a.yaw, endYaw, next?.let { endYaw + yawDelta(b.yaw, it.yaw) }, previous?.tick, a.tick, b.tick, next?.tick, fraction),
            cubic(previous?.pitch, a.pitch, b.pitch, next?.pitch, previous?.tick, a.tick, b.tick, next?.tick, fraction).coerceIn(-90f,90f))
    }
    private fun yawDelta(a: Float, b: Float) = ((b-a+180f)%360f+360f)%360f-180f
    private fun tangent(a: Double, b: Double, ha: Double, hb: Double): Double {
        if (a*b <= 0) return 0.0
        val w1 = 2*hb+ha
        val w2 = hb+2*ha
        return (w1+w2)/(w1/a+w2/b)
    }
    private fun cubic(p0: Float?, p1: Float, p2: Float, p3: Float?, t0: Double?, t1: Double, t2: Double, t3: Double?, f: Float): Float {
        val h = t2-t1
        val d = (p2-p1)/h
        val m1 = if (p0 != null && t0 != null) tangent((p1-p0)/(t1-t0), d, t1-t0, h) else d
        val m2 = if (p3 != null && t3 != null) tangent(d, (p3-p2)/(t3-t2), h, t3-t2) else d
        val u = f.toDouble()
        return ((2*u*u*u-3*u*u+1)*p1+(u*u*u-2*u*u+u)*h*m1+(-2*u*u*u+3*u*u)*p2+(u*u*u-u*u)*h*m2).toFloat()
    }

}

internal object BossReplayChecks {
    fun distance(frame: BossFrame, x: Double, y: Double, z: Double): Double =
        kotlin.math.sqrt((frame.x-x)*(frame.x-x) + (frame.y-y)*(frame.y-y) + (frame.z-z)*(frame.z-z))
    fun yawError(a: Float, b: Float): Float = abs(((a-b+180f)%360f+360f)%360f-180f)
    fun alignedStart(frame: BossFrame, x: Double, y: Double, z: Double, yaw: Float, pitch: Float, speedSquared: Double) =
        distance(frame,x,y,z) <= 0.025 && speedSquared < 0.000025 && yawError(yaw,frame.yaw)<1f && abs(pitch-frame.pitch)<1f
    /** Recorded tick near [index] closest to the player, if it is within [limit]; looks further back than ahead since lag makes you late. */
    fun resync(frames: List<BossFrame>, index: Int, x: Double, y: Double, z: Double, limit: Double, back: Int = 10, ahead: Int = 3): Int? {
        val range = (index - back).coerceAtLeast(0)..(index + ahead).coerceAtMost(frames.lastIndex)
        val best = range.minByOrNull { distance(frames[it], x, y, z) } ?: return null
        return best.takeIf { it != index && distance(frames[it], x, y, z) <= limit }
    }
    // Superboom and Infiniboom do the same thing in a route.
    private val itemAliases = mapOf("INFINITE_SUPERBOOM_TNT" to "SUPERBOOM_TNT")
    fun sameItem(held: String?, recorded: String?) = (itemAliases[held] ?: held) == (itemAliases[recorded] ?: recorded)
    /**
     * A strong push that landed just before this tick ([ticksSinceBounce] <= 1) while a recorded bounce is up to [window]
     * ticks ahead: the recorded bounce tick to carry on from (you're bouncing now), else null.
     */
    fun earlyBounceTick(knockbacks: List<Int>, index: Int, ticksSinceBounce: Int, window: Int = 3): Int? =
        if (ticksSinceBounce > 1) null else knockbacks.firstOrNull { it > index && it - index <= window }
    /** Whether the recording was crouched for a click on tick [i]: the pose follows the sneak key a tick late, so it's the tick before's. */
    fun crouchedAt(frames: List<BossFrame>, i: Int): Boolean = (frames.getOrNull(i - 1) ?: frames[i]).sneak
    /** F7 boss phase (1-5) a block at this height belongs to; matches Floor7.getPhaseAt. */
    fun phaseAtY(y: Int) = when { y > 210 -> 1; y > 155 -> 2; y > 100 -> 3; y > 45 -> 4; else -> 5 }
    /** Hotbar slot holding [item]: the recorded slot if it still has it, else the first match, else null. */
    fun findSlot(hotbar: List<String?>, recordedSlot: Int, item: String?): Int? =
        recordedSlot.takeIf { sameItem(hotbar.getOrNull(it), item) } ?: hotbar.indexOfFirst { sameItem(it, item) }.takeIf { it >= 0 }
    /**
     * Tick where the recording comes to rest after a click at [lever]: the first standing frame within 10 ticks, else the
     * click. Only a slide on the click's own height counts: a jump or a drop after the click has to be played, not skipped.
     */
    fun restIndex(frames: List<BossFrame>, lever: Int): Int {
        for (i in lever + 1..minOf(lever + 10, frames.size - 2)) {
            if (frames[i].y != frames[lever].y) return lever
            if (distance(frames[i], frames[i + 1].x, frames[i + 1].y, frames[i + 1].z) < 0.001) return i
        }
        return lever
    }

    /**
     * Tick in [from]..[lever] at which letting go of movement makes you slide to rest closest to [rest] (ground friction
     * 0.546 per tick), or null to follow the recording right up to the click and wait there. It's only planned on flat
     * ground: letting go in the air, or before a jump, a step or a landing on the way, changes where you end up (an EE2
     * lever hit while landing from a jump was let go 6 ticks early, mid-jump, and fell short of the lever's ledge).
     */
    fun plannedStopTick(frames: List<BossFrame>, from: Int, lever: Int, rest: BossFrame): Int? {
        val y = frames[lever].y
        if (lever < 1 || rest.y != y || frames[lever - 1].y != y) return null
        // the flat stretch leading up to the click
        var first = lever
        while (first - 1 >= maxOf(from, 1) && frames[first - 2].y == y) first--
        val k = 0.546 / (1 - 0.546)
        return (first..lever).minBy { j ->
            val prev = frames[j - 1]
            val sx = frames[j].x + (frames[j].x - prev.x) * k
            val sz = frames[j].z + (frames[j].z - prev.z) * k
            (sx - rest.x) * (sx - rest.x) + (sz - rest.z) * (sz - rest.z)
        }
    }

    /** Ticks a recording lands from a teleport (etherwarp, AOTV): its position jumps more than 3 blocks in one tick. */
    fun teleportTicks(frames: List<BossFrame>): List<Int> =
        (1 until frames.size).filter { distance(frames[it], frames[it - 1].x, frames[it - 1].y, frames[it - 1].z) > 3.0 }

    fun validName(name: String) = name.matches(Regex("[A-Za-z0-9_-]{1,64}"))
    fun validate(route: BossRecording): Boolean = route.version in 1..6 &&
        ((route.floor in listOf("F7", "M7") && route.phase in listOf("P1", "P2", "P3", "P4", "P5")) ||
            (route.floor == RoomFrames.ROOM && route.phase.length in 1..64)) &&
        route.frames.isNotEmpty() && route.frames.size <= 12000 &&
        (route.terminalWaits == null || route.terminalWaits.all { it in 0..route.frames.size }) &&
        (route.loadoutSwaps == null || route.loadoutSwaps.all { it in 0..route.frames.size }) &&
        (route.knockbacks == null || route.knockbacks.all { it in 0..route.frames.size }) &&
        (route.secrets == null || route.secrets.all { it.tick in 0..route.frames.size && it.type in listOf("chest", "item", "bat") }) &&
        (route.leaps == null || (route.leaps.all { it.tick in 0..route.frames.size && it.role in listOf("Healer", "Mage", "Berserk", "Archer", "Tank") } && route.leaps.map { it.tick }.distinct().size == route.leaps.size)) &&
        (route.camera == null || (route.camera.size <= 1000000 && route.camera.all { it.tick.isFinite() && it.tick >= 0 && it.yaw.isFinite() && it.pitch.isFinite() && it.pitch in -90f..90f } && route.camera.zipWithNext().all { (a,b) -> b.tick > a.tick })) &&
        route.frames.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.yaw.isFinite() && it.pitch.isFinite() && it.pitch in -90f..90f && it.slot in 0..8 }
}


data class BossStartRing(val name: String, val floor: String, val phase: String, val x: Double, val y: Double, val z: Double, val yaw: Float, val radius: Double? = null)

internal class BossRingEntry {
    private var inside = true
    fun update(nowInside: Boolean): Boolean {
        val entered = nowInside && !inside
        inside = nowInside
        return entered
    }
    fun reset() { inside = false }
}

internal class BossRingInputs {
    private var ignored = 0
    fun arm(held: Int) { ignored = held }
    fun isManual(held: Int): Boolean {
        ignored = ignored and held
        return held and ignored.inv() != 0
    }
}
