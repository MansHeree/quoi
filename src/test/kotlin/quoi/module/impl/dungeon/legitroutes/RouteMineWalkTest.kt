package quoi.module.impl.dungeon.legitroutes

import com.google.gson.Gson
import kotlin.test.*

class RouteMineWalkTest {
    @Test fun lastBlockFinishesAtExactSavedPointBeforeItsNextAction() {
        val mine = RouteRing("last","room:Test","mine",0.5,83.0,0.5,270f,25.6f,
            next="use",crouch=true,mineWalkX=-114.69999998807907,mineWalkY=83.0,mineWalkZ=-80.45766084532848)
        val walk = RouteMineWalk.finishWalk(mine)
        assertEquals("walk",walk.action)
        assertEquals(mine.mineWalkX,walk.tx)
        assertEquals(mine.mineWalkY,walk.ty)
        assertEquals(mine.mineWalkZ,walk.tz)
        assertEquals("use",walk.next)
        assertEquals(true,walk.crouch)
        assertFalse(walk.walksWhileMining)
        assertFalse(RouteMineWalk.continues(mine,null))
        assertFalse(RouteMineWalk.continues(mine,mine.copy(name="use",action="use")))
    }
    @Test fun endpointFinishRunsOnlyAtEndOfTheSameMiningGroup() {
        val a = RouteRing("a","room:Test","mine",0.5,83.0,0.5,270f,25.6f,
            mineWalkX=5.125,mineWalkY=83.0,mineWalkZ=0.4321)
        assertTrue(RouteMineWalk.continues(a,a.copy(name="b",pitch=30f)))
        assertFalse(RouteMineWalk.continues(a,a.copy(name="b",mineWalkX=8.5)))
        assertFalse(RouteMineWalk.continues(a,a.copy(name="b",mineWalkX=null,mineWalkY=null,mineWalkZ=null)))
    }
    @Test fun subMillimeterEndpointDriftDoesNotSplitMiningGroup() {
        val a = RouteRing("a","room:Flags","mine",0.5,87.0,0.5,91.1482f,3.37f,
            mineWalkX=52.30005230426313,mineWalkY=87.0,mineWalkZ=39.69999998807907)
        assertTrue(RouteMineWalk.continues(a,a.copy(name="b",mineWalkX=52.30020999664883)))
        assertFalse(RouteMineWalk.continues(a,a.copy(name="b",mineWalkX=53.0)))
        assertFalse(RouteMineWalk.continues(a,a.copy(name="b",mineWalkY=89.0)))
    }
    @Test fun pirateTunnelUsesWorldAimAndWorldStopPointTogether() {
        // Latest log: local x decreases while world x increases along the saved aim.
        val savedYaw = -90.132385f
        assertTrue(RouteMineWalk.reached(savedYaw,16.5,47.5,20.5,47.5))
        assertFalse(RouteMineWalk.reached(savedYaw,-89.5,-120.5,-93.5,-120.5))
        assertTrue(RouteMineWalk.reached(savedYaw,-89.5,-120.5,-89.45,-120.5))
    }
    @Test fun stopsAtEndPlaneEvenIfFastMovementOvershoots() {
        assertFalse(RouteMineWalk.reached(0f,0.5,5.5,0.5,4.0))
        assertTrue(RouteMineWalk.reached(0f,0.5,5.5,0.5,5.45))
        assertTrue(RouteMineWalk.reached(0f,0.5,5.5,0.6,6.2))
    }
    @Test fun handlesOtherDirectionsAndNegativeCoordinates() {
        assertFalse(RouteMineWalk.reached(90f,-10.5,-2.5,-8.0,-2.5))
        assertTrue(RouteMineWalk.reached(90f,-10.5,-2.5,-11.0,-2.5))
        assertTrue(RouteMineWalk.validDestination(90f,-8.5,69.0,-2.5,-10.5,69.0,-2.5))
        assertTrue(RouteMineWalk.validDestination(180f,-8.5,69.0,-2.5,-8.5,69.0,-4.5))
    }
    @Test fun acceptsStopPlaneOffsetsButRejectsInvalidOrTooFarCoordinates() {
        assertTrue(RouteMineWalk.validDestination(0f,0.5,69.0,0.5,1.5,69.0,5.5))
        assertTrue(RouteMineWalk.validDestination(0f,0.5,69.0,0.5,0.5,69.0,-5.5))
        assertFalse(RouteMineWalk.validDestination(0f,0.5,69.0,0.5,0.5,69.0,40.5))
        assertTrue(RouteMineWalk.validDestination(0f,0.5,69.0,0.5,0.5,72.0,5.5))
        assertFalse(RouteMineWalk.validDestination(0f,0.5,69.0,0.5,Double.NaN,69.0,5.5))
    }
    @Test fun validatesActualMiningStartAfterTeleportNotTheRootRing() {
        val mine=RouteRing("mine","room:Test","mine",100.5,69.0,100.5,90f,0f,
            mineWalkX=0.5,mineWalkY=75.0,mineWalkZ=5.5)
        assertFalse(RouteMineWalk.canStart(mine,mine.x,mine.y,mine.z))
        assertTrue(RouteMineWalk.canStart(mine,4.5,75.0,5.5))
        assertFalse(RouteMineWalk.reached(mine.yaw,0.5,5.5,4.5,5.5))
        assertTrue(RouteMineWalk.reached(mine.yaw,0.5,5.5,0.4,5.5))
        // Once the player crosses the plane, later mines must stay stationary, not fail validation.
        assertTrue(RouteMineWalk.canStart(mine,0.4,75.0,5.5))
    }
    @Test fun jumpAndAotvIgnoreInheritedMiningEndpointFields() {
        val node=RouteRing("a","room:Test","mine",100.5,69.0,100.5,0f,0f,
            mineWalkX=0.5,mineWalkY=75.0,mineWalkZ=5.5)
        assertTrue(RouteMineWalk.canStart(node.copy(action="jump"),100.5,69.0,100.5))
        assertTrue(RouteMineWalk.canStart(node.copy(action="aotv"),100.5,69.0,100.5))
    }
    @Test fun oldRoutesStayStationaryAndNewStopPointRoundTrips() {
        val node = RouteRing("a","room:Test","mine",0.5,69.0,0.5,0f,10f)
        val gson = Gson()
        assertFalse(gson.fromJson(gson.toJson(node),RouteRing::class.java).walksWhileMining)
        val moving = node.copy(mineWalkX=0.5,mineWalkY=69.0,mineWalkZ=5.5,crouch=true)
        val saved = gson.fromJson(gson.toJson(moving),RouteRing::class.java)
        assertEquals(moving,saved)
        assertTrue(saved.walksWhileMining)
        assertTrue(saved.miningCrouched)
        assertTrue(saved.valid())
        assertFalse(node.copy(mineWalkX=0.5).valid())
        assertFalse(moving.copy(mineWalkZ=Double.NaN).valid())
        assertFalse(moving.copy(action="etherwarp").walksWhileMining)
    }
    @Test fun insertedMiningTargetInheritsStopPointAndCrouch() {
        val a = RouteRing("a","room:Test","mine",0.5,69.0,0.5,0f,10f,next="ew",crouch=true,mineWalkX=0.5,mineWalkY=69.0,mineWalkZ=5.5)
        val ew = a.copy(name="ew",action="etherwarp",next=null)
        val b = a.copy(name="b",tz=2.5,next=null)
        val edited = RouteEditing.insertAfter(listOf(a,ew),a,b)
        assertEquals(listOf("a","b","ew"),RouteEditing.sequence(edited,edited.first()).map { it.name })
        assertTrue(edited.first { it.name=="b" }.walksWhileMining)
        assertEquals(a.mineWalkZ,edited.first { it.name=="b" }.mineWalkZ)
    }
}
