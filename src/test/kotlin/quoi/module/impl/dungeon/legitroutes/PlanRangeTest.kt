package quoi.module.impl.dungeon.legitroutes

import quoi.api.pathfinding.util.EtherwarpRaycaster
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

class PlanRangeTest {
    private fun longest(distance: Double): Double {
        val random = Random(7)
        return (1..200_000).maxOf {
            val yaw = random.nextDouble(-Math.PI, Math.PI)
            val pitch = random.nextDouble(-Math.PI / 2, Math.PI / 2)
            EtherwarpRaycaster.reach(
                random.nextDouble(-200.0, 200.0),
                random.nextDouble(0.0, 200.0),
                random.nextDouble(-200.0, 200.0),
                -sin(yaw) * cos(pitch),
                -sin(pitch),
                cos(yaw) * cos(pitch),
                distance
            )
        }
    }

    @Test
    fun plannedWarpsStayWithinTheRoutesOwnCheck() {
        assertTrue(longest(RsaEther.PLAN_RANGE) <= 61.0)
        // (the pathfinder's own range doesn't, which is why the routes ask for less)
        assertTrue(longest(61.0) > 61.0)
    }
}
