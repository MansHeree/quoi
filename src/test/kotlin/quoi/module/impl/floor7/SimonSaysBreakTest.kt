package quoi.module.impl.floor7

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimonSaysBreakTest {
    private fun stopped(
        lit: Boolean = false,
        up: Boolean = false,
        sequence: Int = 2,
        progress: Int = 0,
        dark: Int? = null,
        afterButtons: Boolean = true,
        sincePress: Int? = null,
    ) = SimonSaysBreak.stopped(lit, up, sequence, progress, dark, afterButtons, sincePress)

    @Test
    fun buttonsLeftUpAfterTheRoundWasPressed() {
        assertFalse(stopped(up = true, sequence = 2, progress = 2, sincePress = 19))
        assertTrue(stopped(up = true, sequence = 2, progress = 2, sincePress = 20))
        assertTrue(stopped(up = true, sequence = 3, progress = 3, sincePress = 25))
    }

    @Test
    fun waitingOnPressesIsNotABreak() {
        assertFalse(stopped(up = true, sequence = 3, progress = 1, sincePress = 200))
        assertFalse(stopped(up = true, sequence = 2, progress = 2, sincePress = null))
        assertFalse(stopped(up = true, sequence = 0, progress = 0, sincePress = 200))
    }

    @Test
    fun aLitLanternMeansItsRunning() {
        assertFalse(stopped(lit = true, up = true, sequence = 2, progress = 2, sincePress = 200))
        assertFalse(stopped(lit = true, sequence = 2, progress = 2, dark = 200))
    }

    @Test
    fun theFinalRoundEndsTheDevice() {
        assertFalse(stopped(up = true, sequence = 4, progress = 4, sincePress = 200))
        assertFalse(stopped(sequence = 4, progress = 4, dark = 200))
        assertFalse(stopped(up = true, sequence = 4, progress = 3, sincePress = 200))
    }

    @Test
    fun darkWallWithNoButtons() {
        assertFalse(stopped(dark = 19, afterButtons = true))
        assertTrue(stopped(dark = 20, afterButtons = true))
        assertFalse(stopped(dark = 59, afterButtons = false))
        assertTrue(stopped(dark = 60, afterButtons = false))
    }
}
