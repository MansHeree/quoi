package quoi.module.impl.floor7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BossAggroTest {
    @Test
    fun throughTheClosestWhenItIsSomeoneElse() {
        assertEquals(5.0 to false, BossAggro.radius(listOf(true to 8.0, false to 5.0, false to 12.0)))
    }

    @Test
    fun yourMarginWhenYouAreTheClosest() {
        assertEquals(7.0 to true, BossAggro.radius(listOf(false to 9.0, true to 3.0, false to 7.0)))
    }

    @Test
    fun nothingToMeasure() {
        assertNull(BossAggro.radius(emptyList()))
        assertNull(BossAggro.radius(listOf(true to 4.0)))
    }
}
