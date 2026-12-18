package quoi.module.impl.dungeon.recorder

import kotlin.test.*

class TerminalWaitTimeoutTest {
    @Test fun skipsOnlyAfterHalfSecondAndTenServerTicks() {
        assertFalse(TerminalWaitTimeout.shouldSkip(false, false, 9, 500_000_000L))
        assertFalse(TerminalWaitTimeout.shouldSkip(false, false, 10, 499_999_999L))
        assertTrue(TerminalWaitTimeout.shouldSkip(false, false, 10, 500_000_000L))
    }

    @Test fun serverStallAndOpenScreensDoNotResumePlayback() {
        assertFalse(TerminalWaitTimeout.shouldSkip(false, false, 0, 10_000_000_000L))
        assertFalse(TerminalWaitTimeout.shouldSkip(false, true, 200, 10_000_000_000L))
        assertFalse(TerminalWaitTimeout.shouldSkip(true, false, 200, 10_000_000_000L))
    }
}
