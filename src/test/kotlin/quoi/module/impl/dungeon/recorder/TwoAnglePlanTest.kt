package quoi.module.impl.dungeon.recorder

import kotlin.math.*
import kotlin.test.*

class TwoAnglePlanTest {
    @Test fun twoStepsSumToSmallTargetAtLargeStepSizes() {
        for (step in listOf(0.06, 0.35, 0.65, 1.2)) {
            for ((x, z) in listOf(0.005 to 0.005, -0.02 to 0.04, 0.03 to -0.01)) {
                val angles = TwoAnglePlan.angles(x, z, step)
                assertEquals(2, angles.size)
                val actualX = angles.sumOf { -sin(Math.toRadians(it.toDouble())) * step }
                val actualZ = angles.sumOf { cos(Math.toRadians(it.toDouble())) * step }
                assertEquals(x, actualX, 0.000001)
                assertEquals(z, actualZ, 0.000001)
            }
        }
    }

    @Test fun rejectsUnreachableOrInvalidPlans() {
        assertTrue(TwoAnglePlan.angles(3.0, 0.0, 1.0).isEmpty())
        assertTrue(TwoAnglePlan.angles(0.0, 0.0, 1.0).isEmpty())
        assertTrue(TwoAnglePlan.angles(Double.NaN, 0.0, 1.0).isEmpty())
        assertTrue(TwoAnglePlan.angles(0.1, 0.0, 0.0).isEmpty())
    }
}
