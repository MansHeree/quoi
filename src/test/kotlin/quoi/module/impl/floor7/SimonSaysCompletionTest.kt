package quoi.module.impl.floor7

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimonSaysCompletionTest {
    @Test
    fun finalClickAloneDoesNotComplete() {
        assertFalse(SimonSaysCompletion.clearedFinalRound(5, 5, false))
    }

    @Test
    fun clearedBoardAfterFinalClickCompletes() {
        assertTrue(SimonSaysCompletion.clearedFinalRound(5, 5, true))
    }

    @Test
    fun earlierRoundOrIncompleteSequenceDoesNotComplete() {
        for (size in 0..4) {
            assertFalse(SimonSaysCompletion.clearedFinalRound(size, size, true))
        }
        assertFalse(SimonSaysCompletion.clearedFinalRound(4, 5, true))
    }
}
