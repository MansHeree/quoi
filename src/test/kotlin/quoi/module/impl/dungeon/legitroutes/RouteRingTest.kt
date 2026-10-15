package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteRingTest {
    @Test fun sneakIntentionSurvivesMiningToEtherwarpAndCrouchedWalking() {
        val mine = RouteRing("mine","room:Test","mine",1.0,70.0,3.0,25f,12f,crouch=true)
        assertTrue(mine.wantsSneak)
        assertTrue(mine.copy(action="etherwarp",crouch=null).wantsSneak)
        assertTrue(mine.copy(action="walk").wantsSneak)
        assertFalse(mine.copy(action="aotv").wantsSneak)
        assertFalse(mine.copy(crouch=false).wantsSneak)
    }
    @Test fun crouchedEdgeWalkSurvivesReloadAndDiffersFromStandingWalk() {
        val gson = com.google.gson.Gson()
        val walk = RouteRing("edge","room:Test","walk",-1.5,70.0,3.5,25f,12f,tx=-1.02,tz=3.98,crouch=true,edgeWalk=true)
        val restored = gson.fromJson(gson.toJson(walk),RouteRing::class.java)
        assertEquals(walk,restored)
        assertTrue(restored.valid())
        assertTrue(restored.wantsSneak)
        assertFalse(restored.samePlacement(restored.copy(crouch=false)))
    }
    @Test fun queuedMiningEntryCanBeConsumedDuringHandoffExactlyOnce() {
        val next = RouteRingGate(false)
        assertFalse(next.update(true,false))
        assertTrue(next.awaitingEntry)
        assertTrue(next.update(true,true))
        assertFalse(next.awaitingEntry)
        assertFalse(next.update(true,true))
    }
    @Test fun handoffDoesNotUseAnEntryThePlayerHasLeft() {
        val next = RouteRingGate(false)
        next.update(true,false)
        next.update(false,false)
        assertFalse(next.awaitingEntry)
    }
    @Test fun crouchedMiningPersistsWithoutChangingOldRoutes() {
        val gson = com.google.gson.Gson()
        val mine = RouteRing("mine","room:Test","mine",1.0,70.0,3.0,25f,12f)
        assertFalse(mine.miningCrouched)
        val crouched = gson.fromJson(gson.toJson(mine.copy(crouch=true)),RouteRing::class.java)
        assertTrue(crouched.miningCrouched)
        assertEquals(mine.yaw,crouched.yaw)
        assertEquals(mine.pitch,crouched.pitch)
        assertFalse(mine.samePlacement(crouched))
        assertFalse(crouched.copy(action="aotv").miningCrouched)
    }
    @Test fun oldFilesDefaultToPrimaryRouteAndSecondRouteSurvivesReload() {
        val gson = com.google.gson.Gson()
        val legacy = """{"name":"old","context":"room:Test","action":"look","x":1.2,"y":70,"z":3.4,"yaw":0,"pitch":0,"radius":1,"tx":1.2,"ty":70,"tz":3.4}"""
        val ring = gson.fromJson(legacy,RouteRing::class.java)
        assertEquals(1,ring.routeSlot)
        assertTrue(ring.valid())
        val second = gson.fromJson(gson.toJson(ring.copy(route=2,action="etherwarp",item="ASPECT_OF_THE_VOID")),RouteRing::class.java)
        assertEquals(2,second.routeSlot)
        assertEquals("etherwarp",second.action)
        assertTrue(second.valid())
        assertFalse(second.copy(route=3).valid())
    }
    @Test fun placementInsideDoesNotTriggerAndReentryWaitsForRelease() {
        val gate = RouteRingGate()
        assertFalse(gate.update(true, true))
        assertFalse(gate.update(false, true))
        assertFalse(gate.update(true, false))
        assertTrue(gate.update(true, true))
        assertFalse(gate.update(true, true))
        assertFalse(gate.update(false, true))
        assertTrue(gate.update(true, true))
    }
    @Test fun leavingBeforeReleaseCancelsPendingAction() {
        val gate = RouteRingGate()
        gate.update(false, true)
        gate.update(true, false)
        assertFalse(gate.update(false, false))
        assertFalse(gate.update(false, true))
    }
    @Test fun exactFractionalPositionRadiusAndVerticalBounds() {
        val ring = RouteRing("mine", "boss:M7:P3", "mine", -1.23,119.0,90.74,0f,0f)
        assertTrue(ring.valid())
        assertTrue(ring.contains(-1.23,119.0,90.74))
        assertFalse(ring.contains(-1.23,120.0,90.74))
        assertFalse(ring.contains(0.0,119.0,90.74))
        assertFalse(ring.copy(radius=Double.NaN).valid())
        assertFalse(ring.copy(action="command").valid())
    }
}
