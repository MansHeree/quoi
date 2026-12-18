package quoi.module.impl.dungeon.recorder

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BossAimVariationTest {
    private fun frame(move: Boolean = false, use: Boolean = false, attack: Boolean = false) =
        BossFrame(0.0, 0.0, 0.0, 0f, 0f, move, false, false, false, false, false, false, 0, null, attack, use)

    private fun route(frames: List<BossFrame>, terminals: List<Int>? = null, leaps: List<BossLeap>? = null) =
        BossRecording(
            version = 6,
            floor = "F7",
            phase = "P3",
            frames = frames,
            terminalWaits = terminals,
            leaps = leaps
        )

    @Test
    fun staysWithinTheAmount() {
        val v = BossAimVariation(route(List(400) { frame() }), 2f, random = Random(1))
        var t = 0.0
        while (t < 399) {
            val (yaw, pitch) = v.at(t).let { it[0] to it[1] }
            assertTrue(abs(yaw) <= 2f + 1e-4f && abs(pitch) <= 2f + 1e-4f, "($yaw, $pitch) at $t")
            t += 0.37
        }
    }

    @Test
    fun exactAtTheStartTheEndAndWhereTheAimDoesSomething() {
        val frames = List(300) { i -> frame(use = i == 100, attack = i == 150) }
        val v =
            BossAimVariation(
                route(frames, terminals = listOf(200), leaps = listOf(BossLeap(250, "healer"))),
                3f,
                aimTicks = setOf(60),
                random = Random(2)
            )
        for (tick in listOf(0, 60, 100, 150, 200, 250, 299)) {
            val (yaw, pitch) = v.at(tick.toDouble()).let { it[0] to it[1] }
            assertTrue(yaw == 0f, "yaw at $tick: $yaw")
            assertTrue(pitch == 0f, "pitch at $tick: $pitch")
        }
    }

    @Test
    fun yawExactWhileWalkingPitchStillVaries() {
        val frames = List(300) { i -> frame(move = i in 50..250) }
        val v = BossAimVariation(route(frames), 3f, random = Random(3))
        for (tick in 50..250) assertTrue(v.at(tick.toDouble())[0] == 0f, "yaw at $tick")
        assertTrue((50..250).any { abs(v.at(it.toDouble())[1]) > 0.5f }, "pitch never varied while walking")
        assertTrue((15..40).any { abs(v.at(it.toDouble())[0]) > 0.3f }, "yaw never varied standing still")
    }

    @Test
    fun theSameSeedTurnsTheSameAndAnotherDoesnt() {
        val r = route(List(200) { frame() })
        val a = BossAimVariation(r, 2f, random = Random(7)).at(90.0)
        val b = BossAimVariation(r, 2f, random = Random(7)).at(90.0)
        val c = BossAimVariation(r, 2f, random = Random(8)).at(90.0)
        assertTrue(a.contentEquals(b))
        assertTrue(!a.contentEquals(c))
    }

    @Test
    fun distancesToTheNearestHit() {
        val d = BossAimVariation.distances(6) { it == 2 }
        assertEquals(listOf(2f, 1f, 0f, 1f, 2f, 3f), d.toList())
    }
}
