package quoi.api.skyblock.dungeon

import com.google.gson.JsonParser
import quoi.api.skyblock.dungeon.enums.Puzzle
import kotlin.test.*

@Suppress("unused")
object OtherModsScanner {
    val uniqueRooms = mutableMapOf<String, Any>()
}

@Suppress("unused")
object ScannerWithAList {
    val uniqueRooms = mutableListOf<String>()
}

class PuzzleRoomsTest {
    private val puzzleRooms = PuzzleRooms::class.java.getResourceAsStream("/assets/quoi/odon_rooms.json")!!
        .reader().use { JsonParser.parseReader(it) }.asJsonArray.map { it.asJsonObject }
        .filter { it["type"].asString == "PUZZLE" }.map { it["name"].asString }

    @Test
    fun `every puzzle room belongs to one puzzle`() {
        assertEquals(11, puzzleRooms.size)
        for (room in puzzleRooms) assertEquals(1, PuzzleRooms.puzzlesIn { it == room }.size, room)
        assertEquals(setOf(Puzzle.BLAZE), PuzzleRooms.puzzlesIn { it == "Lower Blaze" })
        assertEquals(setOf(Puzzle.BLAZE), PuzzleRooms.puzzlesIn { it == "Higher Blaze" })
        assertEquals(
            Puzzle.entries.toSet() - Puzzle.UNKNOWN - Puzzle.BOMB_DEFUSE,
            PuzzleRooms.puzzlesIn { it in puzzleRooms }
        )
    }

    @Test
    fun `other rooms aren't puzzles`() {
        assertEquals(emptySet(), PuzzleRooms.puzzlesIn { it in listOf("Fairy", "Unknown", "Blood", "Trap", "Blaze") })
    }

    @Test
    fun `follows the rooms of another mod's scanner`() {
        val rooms = assertNotNull(PuzzleRooms.roomsOf(OtherModsScanner::class.java.name))
        assertEquals(emptySet(), PuzzleRooms.puzzlesIn { rooms().containsKey(it) })

        OtherModsScanner.uniqueRooms += mapOf("Lower Blaze" to Any(), "Quiz" to Any(), "Long Hall" to Any())
        assertEquals(setOf(Puzzle.BLAZE, Puzzle.QUIZ), PuzzleRooms.puzzlesIn { rooms().containsKey(it) })

        OtherModsScanner.uniqueRooms.clear()
        assertEquals(emptySet(), PuzzleRooms.puzzlesIn { rooms().containsKey(it) })
    }

    @Test
    fun `does without a scanner that isn't there or has changed`() {
        assertNull(PuzzleRooms.roomsOf("some.mod.that.is.not.installed.Scanner"))
        assertNull(PuzzleRooms.roomsOf(PuzzleRoomsTest::class.java.name))
        assertNull(PuzzleRooms.roomsOf(ScannerWithAList::class.java.name))
    }
}
