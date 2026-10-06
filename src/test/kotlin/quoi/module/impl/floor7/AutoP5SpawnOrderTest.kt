package quoi.module.impl.floor7

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutoP5SpawnOrderTest {
    @Test
    fun adgSkipsOnlyTheFirstOpeningDragon() {
        val order = AutoP5SpawnOrder<String>()
        order.add("Blue", true)
        assertNull(order.current)
        order.add("Blue", true)
        assertNull(order.current)
        order.add("Red", true)
        assertEquals("Red", order.current)
        order.complete("Red")
        assertNull(order.current)
        order.add("Green", true)
        assertEquals("Green", order.current)
        order.add("Blue", true)
        order.complete("Green")
        assertEquals("Blue", order.current)
    }

    @Test
    fun adgResetsForTheNextRunAndDoesNotChangeMidOpening() {
        val order = AutoP5SpawnOrder<String>()
        order.add("Blue", true)
        order.add("Red", false)
        assertEquals("Red", order.current)
        order.clear()
        order.add("Green", true)
        assertNull(order.current)
        order.add("Purple", true)
        assertEquals("Purple", order.current)
        order.clear()
        order.add("Blue", false)
        assertEquals("Blue", order.current)
    }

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
