package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteEditingTest {
    @Test fun insertedActionRenumbersInChainOrderAndPreservesSuccessor() {
        val nodes = chain
        val added = nodes[0].copy(name = "extra", action = "use", x = 12.345, z = 67.89, next = null)
        val numbered = RouteEditing.renumber(RouteEditing.insertAfter(nodes, nodes[0], added), "room:Test", 1)
        assertEquals(listOf("ring_1", "ring_2", "ring_3", "ring_4"), numbered.nodes.map { it.name })
        assertEquals(listOf("mine", "use", "mine", "etherwarp"), numbered.nodes.map { it.action })
        assertEquals(listOf("ring_2", "ring_3", "ring_4", null), numbered.nodes.map { it.next })
        assertEquals("ring_2", numbered.names["extra"])
        assertEquals(12.345, numbered.nodes[1].x)
        assertEquals(67.89, numbered.nodes[1].z)
    }

    @Test fun deletingThenRenumberingClosesGapsAndRetainsRouteLinks() {
        val nodes = chain
        val result = RouteEditing.renumber(RouteSequence.remove(nodes, nodes[1]), "room:Test", 1)
        assertEquals(listOf("ring_1", "ring_2"), result.nodes.map { it.name })
        assertEquals("ring_2", result.nodes[0].next)
        assertNull(result.nodes[1].next)
        assertEquals("ring_2", result.names["c"])
        assertNull(result.names["b"])
    }

    @Test fun moveRenumbersSelectionIdentityRatherThanSelectingOldNumber() {
        val nodes = chain
        val result = RouteEditing.renumber(RouteEditing.move(nodes, nodes[1], -1), "room:Test", 1)
        assertEquals("ring_1", result.names["b"])
        assertEquals(nodes[1].ty, result.nodes[0].ty)
        assertEquals(nodes[0].ty, result.nodes[1].ty)
        assertEquals(listOf("ring_2", "ring_3", null), result.nodes.map { it.next })
    }

    @Test fun numberingIsScopedToRoomAndRouteAndLeavesIndependentRootsIndependent() {
        val nodes = chain
        val others = nodes.map { it.copy(route = 2) } + nodes.map { it.copy(context = "room:Other") }
        val result = RouteEditing.renumber(nodes.map { it.copy(next = null) } + others, "room:Test", 1)
        assertEquals(others, result.nodes.filter { it.context == "room:Other" || it.routeSlot == 2 })
        assertTrue(result.nodes.take(3).all { it.next == null })
        assertEquals(listOf("ring_1", "ring_2", "ring_3"), result.nodes.take(3).map { it.name })
        assertEquals(result.nodes, RouteEditing.renumber(result.nodes, "room:Test", 1).nodes)
    }

    @Test fun existingRingNamesCanBeReusedWithoutRewiringToTheWrongAction() {
        val old = chain.mapIndexed { index, node ->
            node.copy(
                name = listOf("ring_3", "ring_1", "ring_2")[index],
                next = listOf("ring_1", "ring_2", null)[index],
                awaitSecrets = index,
                crouch = true,
                isStart = index == 0,
                mineWalkX = 0.123,
                mineWalkY = 68.0,
                mineWalkZ = 9.876
            )
        }
        val result = RouteEditing.renumber(old, "room:Test", 1)
        result.nodes.forEachIndexed { index, node ->
            assertEquals(
                old[index].copy(name = "ring_${index + 1}", next = if (index == 2) null else "ring_${index + 2}"),
                node
            )
        }
        assertEquals("ring_1", result.names["ring_3"])
        assertEquals("ring_2", result.names["ring_1"])
    }
    private val chain get() = RouteSequence.digDown(listOf("a", "b", "c"), "room:Test", 1, -175.5, 69, -112.5, 0f, 1.0)

    @Test fun insertMiningTargetKeepsFollowingEtherwarpAndSavedAim() {
        val nodes = chain
        val added = nodes[1].copy(name = "extra", ty = 67.5, yaw = 12.345f, pitch = 89.321f, next = null)
        val result = RouteEditing.insertAfter(nodes, nodes[1], added)
        assertEquals(listOf("a", "b", "extra", "c"), RouteEditing.sequence(result, result.first()).map { it.name })
        val saved = result.first { it.name == "extra" }
        assertEquals(12.345f, saved.yaw)
        assertEquals(89.321f, saved.pitch)
        assertEquals(nodes[0].x, saved.x)
        assertTrue(saved.wantsSneak)
    }

    @Test fun selectingChildFindsFullSequenceAndReorderUpdatesDisplayAndLinks() {
        val nodes = chain
        assertEquals(nodes, RouteEditing.sequence(nodes, nodes[1]))
        val moved = RouteEditing.move(nodes, nodes[1], -1)
        assertEquals(listOf("b", "a", "c"), RouteEditing.ordered(moved).map { it.name })
        assertEquals("a", moved.first { it.name == "b" }.next)
        assertNull(moved.first { it.name == "c" }.next)
        assertEquals(nodes, RouteEditing.move(nodes, nodes[0], -1))
    }

    @Test fun unlinkedNodeOrderCanChangeWithoutLinkingIndependentRings() {
        val nodes = chain.map { it.copy(next = null) }
        val moved = RouteEditing.move(nodes, nodes[1], -1)
        assertEquals(listOf("b", "a", "c"), moved.map { it.name })
        assertTrue(moved.all { it.next == null })
    }

    @Test fun linksRejectLoopsMultipleParentsAndDifferentRoomSlots() {
        val nodes = chain
        assertFailsWith<IllegalArgumentException> { RouteEditing.link(nodes, nodes[2], nodes[0]) }
        assertFailsWith<IllegalArgumentException> { RouteEditing.link(nodes, nodes[0], nodes[0]) }
        assertFailsWith<IllegalArgumentException> { RouteEditing.link(nodes, nodes[2], nodes[1]) }
        assertFailsWith<IllegalArgumentException> { RouteEditing.link(nodes, nodes[0], nodes[1].copy(route = 2)) }
        assertFailsWith<IllegalArgumentException> { RouteEditing.insertAfter(nodes, nodes[0], nodes[1]) }
        assertNull(RouteEditing.link(nodes, nodes[0], null)[0].next)
    }

    @Test fun miningGroupStopsAtOtherActions() {
        val nodes = chain
        val after = nodes[0].copy(name = "after", next = null)
        val extended = nodes.map { if (it.name == "c") it.copy(next = "after") else it } + after
        assertEquals(listOf("a", "b"), RouteEditing.miningGroup(extended, extended[1]).map { it.name })
        assertEquals(listOf("after"), RouteEditing.miningGroup(extended, after).map { it.name })
        assertTrue(RouteEditing.miningGroup(extended, extended[2]).isEmpty())
    }

    @Test fun roomAndAlternateRouteNamesDoNotCollideDuringReorder() {
        val nodes = chain
        val others = nodes.map { it.copy(route = 2) } + nodes.map { it.copy(context = "room:Other") }
        val moved = RouteEditing.move(nodes + others, nodes[1], -1)
        assertEquals(others, moved.filter { it.routeSlot == 2 || it.context == "room:Other" })
        assertEquals(
            listOf("b", "a", "c"),
            RouteEditing.ordered(
                moved.filter {
                    it.context == "room:Test" && it.routeSlot == 1
                }
            ).map { it.name }
        )
    }

    @Test fun oldRoutesAndNewStartMarkersRoundTripWithoutInventingLinks() {
        val gson = com.google.gson.Gson()
        val legacy = chain.first().copy(next = null, isStart = null)
        val restored = gson.fromJson(gson.toJson(legacy), RouteRing::class.java)
        assertNull(restored.isStart)
        assertNull(restored.next)
        assertEquals(
            legacy.copy(isStart = true),
            gson.fromJson(gson.toJson(legacy.copy(isStart = true)), RouteRing::class.java)
        )
    }
}
