package quoi.module.impl.dungeon.legitroutes

import kotlin.test.*

class RouteEditHistoryTest {
    private val node = RouteRing("a", "room:Test", "mine", 1.5, 70.0, 2.5, 0f, 90f, crouch = true)

    @Test fun undoRedoRestoresChangesAndDeletionWithoutLosingExactFields() {
        val history = RouteEditHistory()
        val before = listOf(node)
        val edited =
            listOf(
                node.copy(x = 1.234567, yaw = 12.345f, awaitSecrets = 2, next = "b"),
                node.copy(name = "b", route = 2)
            )
        history.record("room:Test", before, edited)
        assertEquals(before, history.peekUndo("room:Test"))
        history.commitUndo("room:Test", edited)
        assertNull(history.peekUndo("room:Test"))
        assertEquals(edited, history.peekRedo("room:Test"))
        history.commitRedo("room:Test", before)
        assertEquals(before, history.peekUndo("room:Test"))
        history.record("room:Test", edited, emptyList())
        assertEquals(edited, history.peekUndo("room:Test"))
    }

    @Test fun merelyPeekingDoesNotConsumeHistoryWhenSavingFails() {
        val history = RouteEditHistory()
        history.record("room:Test", listOf(node), emptyList())
        repeat(3) { assertEquals(listOf(node), history.peekUndo("room:Test")) }
        assertNull(history.peekRedo("room:Test"))
    }

    @Test fun roomHistoriesAreIndependentAndNewEditsClearOnlyTheirRedo() {
        val history = RouteEditHistory()
        history.record("room:Test", listOf(node), emptyList())
        history.record("room:Other", emptyList(), listOf(node.copy(context = "room:Other")))
        history.commitUndo("room:Test", emptyList())
        assertEquals(emptyList(), history.peekUndo("room:Other"))
        history.record("room:Test", listOf(node), listOf(node.copy(radius = 2.0)))
        assertNull(history.peekRedo("room:Test"))
        assertEquals(emptyList(), history.peekUndo("room:Other"))
    }

    @Test fun historyIsBoundedAndNoOpEditsDoNotEraseRedo() {
        val history = RouteEditHistory(2)
        for (i in 1..3) history.record("room:Test", listOf(node.copy(radius = i.toDouble())), emptyList())
        history.commitUndo("room:Test", emptyList())
        history.record("room:Test", listOf(node), listOf(node))
        assertEquals(emptyList(), history.peekRedo("room:Test"))
        assertEquals(listOf(node.copy(radius = 2.0)), history.peekUndo("room:Test"))
        history.commitUndo("room:Test", listOf(node))
        assertNull(history.peekUndo("room:Test"))
    }
}
