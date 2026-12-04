package quoi.module.impl.dungeon.recorder

import kotlin.test.*

class ServerMoveGuardTest {
    @Test fun noWaitWhenTheServerHasntMovedYou() {
        val guard = ServerMoveGuard(settleTicks = 10)
        guard.startAligning()
        assertFalse(guard.settling)
        assertEquals(ServerMoveGuard.Verdict.CARRY_ON, guard.check())
    }

    @Test fun aLeapJustBeforeTheRingHoldsTheFirstStepUntilItSettles() {
        val guard = ServerMoveGuard(settleTicks = 10)
        guard.moved(aligning = false) // the leap's teleport lands you in the ring
        guard.startAligning()
        repeat(9) {
            assertTrue(guard.settling, "tick $it")
            guard.tick()
        }
        assertTrue(guard.settling)
        guard.tick()
        assertFalse(guard.settling)
        // (that teleport came before the line-up: nothing to start over)
        assertEquals(ServerMoveGuard.Verdict.CARRY_ON, guard.check())
    }

    @Test fun aPullBackWhileLiningUpStartsItOverInsteadOfMissing() {
        val guard = ServerMoveGuard(settleTicks = 10)
        guard.startAligning()
        guard.moved(aligning = true) // the steps went out, then the server put you back
        assertTrue(guard.settling)
        assertEquals(ServerMoveGuard.Verdict.RESTART, guard.check())
        assertEquals(1, guard.restarts)
        // (once per move)
        assertEquals(ServerMoveGuard.Verdict.CARRY_ON, guard.check())
    }

    @Test fun givesUpAfterTooManyMoves() {
        val guard = ServerMoveGuard(settleTicks = 10, maxRestarts = 3)
        guard.startAligning()
        repeat(3) {
            guard.moved(aligning = true)
            assertEquals(ServerMoveGuard.Verdict.RESTART, guard.check())
        }
        guard.moved(aligning = true)
        assertEquals(ServerMoveGuard.Verdict.GIVE_UP, guard.check())
    }

    @Test fun aNewLineUpOwesNothingFromTheLastOne() {
        val guard = ServerMoveGuard(settleTicks = 10, maxRestarts = 1)
        guard.startAligning()
        guard.moved(aligning = true)
        assertEquals(ServerMoveGuard.Verdict.RESTART, guard.check())
        guard.moved(aligning = true)
        guard.startAligning()
        assertEquals(ServerMoveGuard.Verdict.CARRY_ON, guard.check())
        assertEquals(0, guard.restarts)
    }
}
