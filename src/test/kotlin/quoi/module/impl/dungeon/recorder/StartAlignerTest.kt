package quoi.module.impl.dungeon.recorder

import kotlin.test.*

class StartAlignerTest {
    @Test fun brakesBeforeMomentumCarriesPlayerPastTarget() {
        val choice = StartAligner().choose(0.0, 0.03, 0.0, 0.12, 0.0, 0.0294, 0.546)
        assertEquals(-1, choice.forward)
    }

    @Test fun requiresTwoConsecutiveSettledTicks() {
        val aligner = StartAligner()
        assertFalse(aligner.settled(true))
        assertFalse(aligner.settled(false))
        assertFalse(aligner.settled(true))
        assertTrue(aligner.settled(true))
    }

    @Test fun stopsPressingWhenCoastingWillReachTarget() {
        val velocity = 0.01
        val result = StartAligner().choose(0.0, velocity / (1 - 0.546), 0.0, velocity, 0.0, 0.0294, 0.546)
        assertEquals(StartAligner.Input(0, 0), result)
    }

    @Test fun shortCorrectionsConvergeInGroundMotionModel() {
        for (target in listOf(0.08, 0.15, 0.3, -0.2)) {
            val aligner = StartAligner()
            var pos = 0.0
            var velocity = 0.0
            repeat(120) {
                val input = aligner.choose(0.0, target - pos, 0.0, velocity, 0.0, 0.0294, 0.546)
                velocity += input.forward * 0.0294
                pos += velocity
                velocity *= 0.546
                if (kotlin.math.abs(velocity) < 0.003) velocity = 0.0
            }
            assertTrue(kotlin.math.abs(target - pos) <= 0.03, "target=$target actual=$pos")
            assertTrue(kotlin.math.abs(velocity) < 0.005)
        }
    }
}
