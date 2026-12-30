package quoi.module.settings

import org.junit.jupiter.api.Test
import quoi.module.settings.impl.bindsFor
import kotlin.test.assertEquals

class KeybindTest {
    private val sneak = "LShift"
    private val sprint = "LCtrl"

    private val plain = setOf<String>()
    private val withShift = setOf("LShift")
    private val withCtrl = setOf("LCtrl")

    private fun pressed(vararg binds: Set<String>, held: Set<String> = emptySet(), playing: Boolean = true) =
        bindsFor(binds.toList(), held, if (playing) setOf(sneak, sprint) else emptySet()) { it }

    @Test
    fun `a bind goes on its own keys`() {
        assertEquals(listOf(plain), pressed(plain, withShift))
        assertEquals(listOf(withShift), pressed(plain, withShift, held = withShift))
        assertEquals(listOf(plain, plain), pressed(plain, plain))
    }

    @Test
    fun `an extra modifier keeps it from going`() {
        assertEquals(emptyList(), pressed(plain, held = setOf("LAlt")))
        assertEquals(emptyList(), pressed(withShift, held = setOf("LShift", "RCtrl")))
        assertEquals(emptyList(), pressed(plain, held = withShift, playing = false))
    }

    @Test
    fun `a missing modifier keeps it from going`() {
        assertEquals(emptyList(), pressed(withShift))
        assertEquals(emptyList(), pressed(setOf("LCtrl", "LShift"), held = withCtrl))
    }

    @Test
    fun `sneaking or sprinting doesn't get in the way`() {
        assertEquals(listOf(plain), pressed(plain, held = withShift))
        assertEquals(listOf(plain), pressed(plain, held = setOf(sneak, sprint)))
        assertEquals(listOf(setOf("LAlt")), pressed(setOf("LAlt"), held = setOf("LAlt", sneak)))
    }

    @Test
    fun `the bind with the most of the held keys goes first`() {
        assertEquals(listOf(withShift), pressed(plain, withShift, held = setOf(sneak, sprint)))
        assertEquals(
            listOf(setOf("LShift", "LCtrl")),
            pressed(plain, withShift, setOf("LShift", "LCtrl"), held = setOf(sneak, sprint))
        )
    }
}
