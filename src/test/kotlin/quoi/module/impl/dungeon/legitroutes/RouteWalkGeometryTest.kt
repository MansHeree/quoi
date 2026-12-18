package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteWalkGeometryTest {
    @Test fun linkedWalkCanBeRecordedFromAboveTheFutureStart() {
        assertTrue(RouteWalkGeometry.canPlace(2.0, -2.0, 0.0, linked = true))
        assertFalse(RouteWalkGeometry.canPlace(2.0, -2.0, 0.0, linked = false))
        assertTrue(RouteWalkGeometry.canPlace(2.0, 0.0, 0.0, linked = false))
    }

    @Test fun linkedWalkDefersDistanceToActualStartButRejectsInvalidCoordinates() {
        assertTrue(RouteWalkGeometry.canPlace(100.0, -2.0, 0.0, linked = true))
        assertFalse(RouteWalkGeometry.canPlace(100.0, 0.0, 0.0, linked = false))
        assertFalse(RouteWalkGeometry.canPlace(Double.NaN, 0.0, 0.0, linked = true))
    }

    @Test fun walkWaitsForLandingOnTheLowerFloor() {
        assertFalse(RouteWalkGeometry.landed(69.0, 67.0, true))
        assertFalse(RouteWalkGeometry.landed(67.1, 67.0, false))
        assertTrue(RouteWalkGeometry.landed(67.0, 67.0, true))
    }

    @Test fun edgeFollowsMinecraftYawAndKeepsFractionalPosition() {
        val south = RouteWalkGeometry.edge(3.25, 7.4, 0f)
        assertEquals(3.25, south.first, 1e-9)
        assertEquals(7.98, south.second, 1e-9)
        val west = RouteWalkGeometry.edge(3.25, 7.4, 90f)
        assertEquals(3.02, west.first, 1e-9)
        assertEquals(7.4, west.second, 1e-9)
    }

    @Test fun negativeCoordinatesUseTheirActualBlock() {
        val north = RouteWalkGeometry.edge(-1.25, -9.4, 180f)
        assertEquals(-1.25, north.first, 1e-9)
        assertEquals(-9.98, north.second, 1e-9)
        val diagonal = RouteWalkGeometry.edge(-1.5, -9.5, -45f)
        assertEquals(-1.02, diagonal.first, 1e-9)
        assertEquals(-9.02, diagonal.second, 1e-9)
    }

    @Test fun beingAlreadyAtEdgeDoesNotSendPlayerBackwards() {
        val edge = RouteWalkGeometry.edge(1.99, 2.5, -90f)
        assertEquals(1.99, edge.first, 1e-9)
        assertEquals(2.5, edge.second, 1e-9)
    }

    @Test fun passingTargetStopsWithoutTurningBackButOffPathDoesNotFinish() {
        assertFalse(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.98, 0.5, 0.8, 0.025))
        assertTrue(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.98, 0.5, 1.02, 0.025))
        assertFalse(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.98, 0.7, 1.02, 0.025))
        assertTrue(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.98, 0.5, 0.97, 0.025))
    }

    @Test fun zeroLengthWalkStillRequiresBeingAtDestination() {
        assertFalse(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.5, 0.9, 0.9, 0.025))
        assertTrue(RouteWalkGeometry.reached(0.5, 0.5, 0.5, 0.5, 0.5, 0.5, 0.025))
    }
}
