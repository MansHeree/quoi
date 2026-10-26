package quoi.module.impl.dungeon.autorouter

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WaypointConverterTest {
    private val routes by lazy {
        val json = javaClass.getResourceAsStream("/assets/quoi/autorouter/waypoints.json")!!.bufferedReader().readText()
        WaypointConverter.convert(json)
    }

    @Test
    fun `numbered rooms keep their order and skip alternatives`() {
        val flags = assertNotNull(routes["Purple Flags"])
        assertEquals(listOf(32, 67, 10), flags.start)
        assertEquals((1..8).toList(), flags.steps.map { it.order })
        assertEquals(RouterStep.Kind.SECRET, flags.steps[0].kind)
        assertEquals(RouterStep.Kind.WARP, flags.steps[1].kind)
        assertTrue(flags.steps[7].mine)
    }

    @Test
    fun `hints and duplicate yellow alternatives`() {
        val pipes = assertNotNull(routes["Pipes"])
        val sixteen = pipes.steps.filter { it.order == 16 }
        assertEquals(1, sixteen.size)
        assertEquals(118, sixteen[0].x)
        assertTrue(pipes.steps.first { it.order == 15 }.bat)
        assertTrue(pipes.steps.first { it.order == 4 }.item)
    }

    @Test
    fun `unnumbered rooms are ordered from the start`() {
        val sloth = assertNotNull(routes["Sloth"])
        assertEquals(1, sloth.steps.size)
        assertTrue(routes.size > 90)
    }
}
