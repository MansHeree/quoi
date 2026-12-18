package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class BoomTermProgressTest {
    @Test fun instantlyKilledMobCompletesWithoutPrinceChatOrEarlierAcquisition() {
        val state = BoomTermProgress()
        state.attempt()
        state.observe(10, dead = true)
        assertEquals(10, state.targetId)
        assertTrue(state.complete)
    }

    @Test fun observingLiveMobWaitsForItsDeath() {
        val state = BoomTermProgress()
        state.attempt()
        state.observe(10, dead = false)
        assertFalse(state.complete)
        state.observe(10, dead = true)
        assertTrue(state.complete)
    }

    @Test fun unrelatedDeadMobCannotReplaceLiveTarget() {
        val state = BoomTermProgress()
        state.attempt()
        state.observe(10, dead = false)
        state.observe(20, dead = true)
        assertEquals(10, state.targetId)
        assertFalse(state.complete)
    }

    @Test fun deadMobBeforeBoomDoesNotComplete() {
        val state = BoomTermProgress()
        state.observe(10, dead = true)
        assertNull(state.targetId)
        assertFalse(state.complete)
        state.attempt()
        assertFalse(state.complete)
    }

    @Test fun princeDeathBetweenSpawnPollsCompletesOnlyAfterBoomAttempt() {
        val state = BoomTermProgress()
        state.princeDeath()
        assertFalse(state.complete)
        state.attempt()
        state.princeDeath()
        assertTrue(state.complete)
        assertNull(state.targetId)
    }

    @Test fun emptySpawnWaitDoesNotComplete() {
        val state = BoomTermProgress()
        state.acquire(1)
        assertNull(state.targetId)
        state.attempt()
        state.death(1)
        assertFalse(state.complete)
        assertNull(state.targetId)
    }

    @Test fun onlyTrackedMobDeathCompletesAndTargetCannotSwitch() {
        val state = BoomTermProgress()
        state.attempt()
        state.acquire(10)
        state.acquire(20)
        assertEquals(10, state.targetId)
        state.death(20)
        assertFalse(state.complete)
        state.death(10)
        assertTrue(state.complete)
    }

    @Test fun comboUsesSuperboomThenTerminatorAndPersists() {
        assertTrue(RouteActionItems.matches("boom-term", "SUPERBOOM_TNT", false))
        assertFalse(RouteActionItems.matches("boom-term", "TERMINATOR", false))
        assertTrue(RouteActionItems.matches("term", "TERMINATOR", false))
        assertFalse(RouteActionItems.matches("term", "JUJU_SHORTBOW", false))
        val ring = RouteRing("crypt", "room:Test", "boom-term", 1.0, 70.0, 2.0, 10f, 30f)
        val gson = com.google.gson.Gson()
        assertTrue(gson.fromJson(gson.toJson(ring), RouteRing::class.java).valid())
    }
}
