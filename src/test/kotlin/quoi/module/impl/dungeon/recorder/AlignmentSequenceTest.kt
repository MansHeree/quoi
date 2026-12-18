package quoi.module.impl.dungeon.recorder

import quoi.api.input.MutableInput
import kotlin.test.*

class AlignmentSequenceTest {
    @Test fun executesPlannedBrakeBeforeWaitingForRest() {
        val sequence = AlignmentSequence()
        val brake = MutableInput(backward = true, shift = true)
        sequence.start(brake)
        assertEquals(brake, sequence.next(0.01))
        repeat(8) { assertEquals(MutableInput(shift = true), sequence.next(0.001)) }
        assertNull(sequence.next(0.000001))
        assertNull(sequence.next(0.0))
    }

    @Test fun secondActionIsNotDiscardedEvenWhenFirstStepEndsAtRest() {
        val sequence = AlignmentSequence()
        val correction = MutableInput(left = true, shift = true)
        sequence.start(correction)
        assertEquals(correction, sequence.next(0.0))
        assertEquals(MutableInput(shift = true), sequence.next(0.01))
        assertNull(sequence.next(0.0))
    }
}
