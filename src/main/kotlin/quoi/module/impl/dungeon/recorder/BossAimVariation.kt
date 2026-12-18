package quoi.module.impl.dungeon.recorder

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

/**
 * A slight, smooth look off the recorded aim for one play of a route: a few slow waves with their own random lengths and
 * starts, so no two plays turn alike. It's one function of time, used for the tick's aim and for the camera between ticks.
 *
 * It's nothing at the start and the end of the route, and around every tick where the aim does something: a click or use,
 * a mining block (recorded, or one the recorded look is on: [aimTicks]), a leap, a terminal, a loadout swap, a secret or a
 * push. There the aim is the recording's own, so everything still lands where it was recorded. The yaw is also exact on
 * every tick a movement key is held, since it steers where you walk; the pitch never steers, so it varies throughout.
 */
internal class BossAimVariation(
    route: BossRecording,
    private val amount: Float,
    aimTicks: Set<Int> = emptySet(),
    random: Random = Random.Default
) {
    private class Wave(random: Random) {
        val period = 24.0 + random.nextDouble() * 56.0
        val start = random.nextDouble() * 2 * PI
        val weight = 0.5 + random.nextDouble() * 0.5
    }

    private val yawWaves = List(3) { Wave(random) }
    private val pitchWaves = List(3) { Wave(random) }
    private val yawWeight: FloatArray
    private val pitchWeight: FloatArray

    init {
        val frames = route.frames
        val n = frames.size
        val marks = HashSet<Int>(aimTicks)
        frames.forEachIndexed { i, f -> if (f.use || f.attack || f.mineTarget != null) marks += i }
        route.terminalWaits?.let(marks::addAll)
        route.leaps?.forEach { marks += it.tick }
        route.loadoutSwaps?.let(marks::addAll)
        route.knockbacks?.let(marks::addAll)
        route.secrets?.forEach { marks += it.tick }
        val toMark = distances(n) { it in marks }
        val toMove = distances(n) { frames[it].let { f -> f.forward || f.backward || f.left || f.right } }
        pitchWeight = FloatArray(n) { i -> ease(toMark[i] / RAMP) * ease(i / START) * ease((n - 1 - i) / END) }
        yawWeight = FloatArray(n) { i -> pitchWeight[i] * ease(toMove[i] / MOVE_RAMP) }
    }

    /** The (yaw, pitch) to add to the recorded aim at [tick] (fractional between ticks). */
    fun at(tick: Double): FloatArray {
        if (yawWeight.isEmpty() || amount <= 0f) return floatArrayOf(0f, 0f)
        return floatArrayOf(
            amount * weight(yawWeight, tick) * wave(yawWaves, tick),
            amount * weight(pitchWeight, tick) * wave(pitchWaves, tick)
        )
    }

    private fun weight(w: FloatArray, tick: Double): Float {
        val t = tick.coerceIn(0.0, (w.size - 1).toDouble())
        val i = floor(t).toInt()
        val j = (i + 1).coerceAtMost(w.size - 1)
        val f = (t - i).toFloat()
        return w[i] + (w[j] - w[i]) * f
    }

    // (each wave's sum stays within -1..1)
    private fun wave(waves: List<Wave>, tick: Double): Float =
        (waves.sumOf { it.weight * sin(2 * PI * tick / it.period + it.start) } / waves.sumOf { it.weight }).toFloat()

    companion object {
        /** Ticks from an aim that does something (and from the start, and the end) to the full variation. */
        const val RAMP = 6f
        const val START = 10f
        const val END = 6f

        /** Ticks from a held movement key to the full yaw variation. */
        const val MOVE_RAMP = 4f

        /** For each of [n] ticks, how many ticks away the nearest tick [hit] is (a large number when there's none). */
        fun distances(n: Int, hit: (Int) -> Boolean): FloatArray {
            val far = 1_000_000f
            val d = FloatArray(n) { far }
            var last = -1
            for (i in 0 until n) {
                if (hit(i)) last = i
                if (last >= 0) d[i] = (i - last).toFloat()
            }
            last = -1
            for (i in n - 1 downTo 0) {
                if (hit(i)) last = i
                if (last >= 0) d[i] = minOf(d[i], (last - i).toFloat())
            }
            return d
        }

        private fun ease(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    }
}
