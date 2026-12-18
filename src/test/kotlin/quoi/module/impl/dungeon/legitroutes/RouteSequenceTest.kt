package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteSequenceTest {
    private fun chain() =
        RouteSequence.digDown(listOf("ring_1", "ring_2", "ring_3"), "room:Test", 1, -175.5, 69, -112.5, 0f, 1.0)

    @Test fun twoBlocksAreDirectlyUnderTheStartingFeetWithUnchangedDownwardAim() {
        val nodes = chain()
        assertEquals(listOf("mine", "mine", "etherwarp"), nodes.map { it.action })
        assertEquals(listOf(69.5, 68.5), nodes.take(2).map { it.ty })
        assertTrue(
            nodes.all {
                it.x == -175.5 && it.y == 70.0 && it.z == -112.5 && it.pitch == 90f && it.wantsSneak &&
                    it.valid()
            }
        )
        assertEquals("ring_2", nodes[0].next)
        assertEquals("ring_3", nodes[1].next)
        assertTrue(nodes[2].etherwarpDown == true)
        assertNull(nodes[2].next)
    }

    @Test fun fallingOutOfTheRingDoesNotLoseExplicitSuccessor() {
        val nodes = chain()
        assertFalse(nodes[1].contains(-175.5, 67.0, -112.5))
        assertEquals(nodes[1], RouteSequence.next(nodes[0], nodes, emptySet(), -175.5, 67.0, -112.5))
        assertEquals(nodes[2], RouteSequence.next(nodes[1], nodes, emptySet(), -175.5, 66.0, -112.5))
    }

    @Test fun missingLinkCannotSelectAnUnrelatedRingOrAnotherRoomRoute() {
        val nodes = chain()
        val unrelated = nodes[0].copy(name = "other", next = null)
        val otherRoute = nodes[1].copy(route = 2)
        val otherRoom = nodes[1].copy(context = "room:Elsewhere")
        assertNull(
            RouteSequence.next(
                nodes[0],
                listOf(nodes[0], unrelated, otherRoute, otherRoom),
                setOf("other"),
                -175.5,
                70.0,
                -112.5
            )
        )
    }

    @Test fun chainChildrenDoNotBecomeUnrelatedAutomaticHandoffs() {
        val nodes = chain()
        val unrelated = nodes[0].copy(name = "other", next = null)
        assertNull(RouteSequence.next(unrelated, nodes + unrelated, setOf("ring_2", "ring_3"), -175.5, 70.0, -112.5))
        assertEquals(nodes[0], RouteSequence.next(unrelated, nodes + unrelated, setOf("ring_1"), -175.5, 70.0, -112.5))
    }

    @Test fun linksAndDownwardModeSurviveConfigReload() {
        val gson = com.google.gson.Gson()
        for (node in chain()) assertEquals(node, gson.fromJson(gson.toJson(node), RouteRing::class.java))
        assertFalse(chain()[0].copy(next = "ring_1").valid())
        val gate = RouteRingGate(false)
        gate.update(true, false)
        gate.consume()
        assertFalse(gate.awaitingEntry)
        assertFalse(gate.update(true, true))
    }

    @Test fun removingMiddleNodeReconnectsOnlyItsOwnRoomRoute() {
        val nodes = chain()
        val otherRoute = nodes[0].copy(route = 2)
        val edited = RouteSequence.remove(nodes + otherRoute, nodes[1])
        assertEquals(listOf("ring_1", "ring_3", "ring_1"), edited.map { it.name })
        assertEquals("ring_3", edited[0].next)
        assertEquals("ring_2", edited[2].next)
        assertNull(RouteSequence.remove(nodes, nodes[2])[1].next)
    }
}
