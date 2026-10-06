package quoi.module.impl.floor7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutoP5SpawnOrderTest {
    @Test
    fun firstSpawnStartsWithoutWaitingForAPair() {
        val order = AutoP5SpawnOrder<String>()
        order.add("Blue")
        assertEquals("Blue", order.current)
    }

    @Test
    fun laterSpawnsAndDuplicateSignalsDoNotInterruptCurrentDragon() {
        val order = AutoP5SpawnOrder<String>()
        order.add("Blue")
        order.add("Red")
        order.add("Blue")
        assertEquals("Blue", order.current)
        order.complete("Blue")
        assertEquals("Red", order.current)
        order.complete("Red")
        assertNull(order.current)
        order.add("Blue")
        assertEquals("Blue", order.current)
        order.clear()
        assertNull(order.current)
    }
}
