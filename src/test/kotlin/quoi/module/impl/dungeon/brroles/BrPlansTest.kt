package quoi.module.impl.dungeon.brroles

import kotlin.test.*

class BrPlansTest {
    // (the shape of undonecoffee.com/adr/api/brroles, cut down)
    private val doc = """
        {
          "rooms": {
            "Altar": {
              "15,63": { "2": { "roles": [[6, 3, 5], [1, 2, 4]], "stacks": [[], []] }, "3": { "roles": [[3, 5], [4], [1, 6, 2]] } },
              "-1,15": { "2": { "roles": [[2, 4], [5, 3, 6, 1]], "stacks": [[], [9]] } }
            }
          },
          "m7": { "Altar": { "15,-1": { "2": { "roles": [[1, 2, 3, 6], [5, 4]], "stacks": [[4], []] } } } },
          "mini": { "Cathedral": true, "Altar": false },
          "doorer": {},
          "doorerM7": { "Altar": { "15,-1>-1,15": { "3": { "roles": [[3, 2, 1, 6], [4], [5]], "stacks": [[], [], []] } } } },
          "updatedAt": 1792454948137
        }
    """.trimIndent()

    private val book = assertNotNull(BrPlanBook.parse(doc))

    private fun plan(
        door: Pair<Int, Int>,
        n: Int = 2,
        wither: Pair<Int, Int>? = null,
        master: Boolean = false,
        doorer: Boolean = false
    ) = book.plan("Altar", door, wither, n, master, doorer)

    @Test fun aRoomsPlanByItsDoorAndTheNumberKilling() {
        assertEquals(listOf(listOf(6, 3, 5), listOf(1, 2, 4)), plan(15 to 63)?.roles)
        assertEquals(listOf(listOf(3, 5), listOf(4), listOf(1, 6, 2)), plan(15 to 63, n = 3)?.roles)
        assertNull(plan(15 to 63, n = 4))
        assertNull(book.plan("Nowhere", 15 to 63, null, 2, master = false, doorerKills = false))
    }

    @Test fun theSitesDoorNearestWithinThreeBlocks() {
        assertNotNull(plan(16 to 62))
        assertNull(plan(19 to 63))
    }

    @Test fun noStacksIsAnEmptyStackForEachRole() {
        assertEquals(listOf(emptyList(), emptyList(), emptyList<Int>()), plan(15 to 63, n = 3)?.stacks)
    }

    @Test fun masterModeTakesM7sPlanAndFallsBackOnTheOtherFloors() {
        assertEquals(listOf(listOf(1, 2, 3, 6), listOf(5, 4)), plan(15 to -1, master = true)?.roles)
        assertEquals(listOf(listOf(6, 3, 5), listOf(1, 2, 4)), plan(15 to 63, master = true)?.roles)
        assertNull(plan(15 to -1))
    }

    @Test fun theDoorRunnersPlanGoesByTheWitherDoorToo() {
        assertNull(plan(15 to -1, n = 3, master = true, doorer = true))
        assertEquals(
            listOf(listOf(3, 2, 1, 6), listOf(4), listOf(5)),
            plan(15 to -1, n = 3, wither = -1 to 16, master = true, doorer = true)?.roles
        )
        assertNull(plan(15 to -1, n = 3, wither = -1 to 47, master = true, doorer = true))
        assertNull(plan(15 to -1, n = 3, wither = -1 to 16, master = false, doorer = true))
    }

    @Test fun minibossRoomsAreTheOnesMarkedTrue() {
        assertTrue(book.isMini("Cathedral"))
        assertFalse(book.isMini("Altar"))
        assertEquals(1, book.roomCount)
    }

    @Test fun aBadDocumentIsNone() {
        assertNull(BrPlanBook.parse("not json"))
        assertNull(BrPlanBook.parse("{}"))
        assertNull(BrPlanBook.parse("[1, 2]"))
        assertNotNull(BrPlanBook.parse("""{ "rooms": {} }"""))
    }

    @Test fun whatABoxIsToYou() {
        val p = BrPlan(listOf(listOf(6, 3, 5), listOf(1, 2, 4)), listOf(listOf(4), emptyList()))
        assertEquals(BrLook.Mine(2), p.look(3, role = 1))
        assertEquals(BrLook.Stack, p.look(4, role = 1))
        assertEquals(BrLook.Mine(3), p.look(4, role = 2))
        assertEquals(BrLook.Theirs(1), p.look(6, role = 2))
        assertEquals(BrLook.Theirs(2), p.look(1, role = null))
        assertNull(p.look(9, role = 1))
        // (only in a stack: nobody's to kill)
        assertEquals(BrLook.Theirs(0), BrPlan(listOf(listOf(1)), listOf(listOf(7))).look(7, role = null))
    }
}
