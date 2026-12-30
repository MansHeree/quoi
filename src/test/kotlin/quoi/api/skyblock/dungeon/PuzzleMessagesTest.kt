package quoi.api.skyblock.dungeon

import quoi.api.skyblock.dungeon.enums.Puzzle
import quoi.api.skyblock.dungeon.enums.PuzzleStatus.Completed
import quoi.api.skyblock.dungeon.enums.PuzzleStatus.Failed
import quoi.api.skyblock.dungeon.enums.PuzzleStatus.Incomplete
import kotlin.test.*

/** The lines are real ones, with other names. */
class PuzzleMessagesTest {
    @BeforeTest
    @AfterTest
    fun reset() = Puzzle.entries.forEach { it.reset() }

    private fun hear(message: String) = PuzzleMessages.read(message)?.let {
        it.puzzle.announce(it.status, it.player, it.official)
    }

    private fun state(puzzle: Puzzle) = puzzle.status to puzzle.player

    @Test
    fun `reads what teammates' mods send to party chat`() {
        val messages = mapOf(
            "Blaze done!" to Puzzle.BLAZE,
            "Blaze done" to Puzzle.BLAZE,
            "Blaze Done!" to Puzzle.BLAZE,
            "Blaze puzzle solved!" to Puzzle.BLAZE,
            "Blaze finished!" to Puzzle.BLAZE,
            "SomeMod » Higher Blaze solved in 12.34s! (15.6)" to Puzzle.BLAZE,
            "Tic Tac Toe done" to Puzzle.TTT,
            "Tic Tac Toe done!" to Puzzle.TTT,
            "ttt done" to Puzzle.TTT,
            "Beams done!" to Puzzle.BEAMS,
            "Creeper Beams done" to Puzzle.BEAMS,
            "Creeper done" to Puzzle.BEAMS,
            "SomeMod » Ice Fill solved in 7.05s! (New PB) Old PB was 8.4" to Puzzle.ICE_FILL,
            "SomeMod » Quiz solved in 28.1s! (25.3)" to Puzzle.QUIZ,
            "Water Board done!" to Puzzle.WATER_BOARD
        )
        for ((text, puzzle) in messages) {
            assertEquals(
                PuzzleNews(puzzle, Completed, "Player1", false),
                PuzzleMessages.read("Party > [MVP+] Player1: $text"),
                text
            )
        }
    }

    @Test
    fun `reads a sender without a rank and one with an emblem`() {
        for (sender in listOf("Player1", "[VIP] Player1", "[MVP++] Player1", "[MVP+] Player1 ♲", "♲ [MVP+] Player1")) {
            assertEquals("Player1", PuzzleMessages.read("Party > $sender: Blaze done!")?.player, sender)
        }
    }

    @Test
    fun `leaves ordinary chat alone`() {
        val chat = listOf(
            "blaze?",
            "blaze done?",
            "is blaze done",
            "blaze not done",
            "i havent really done any blaze",
            "bcs i did blaze without blessing skip",
            "mb i did not see quiz on my split",
            "Blood done!",
            "Simon Says took 12.3s",
            "Melody line 2 done!",
            "done",
            "i hate water puzzle"
        )
        for (text in chat) assertNull(PuzzleMessages.read("Party > [VIP+] Player1: $text"), text)
        assertNull(PuzzleMessages.read("Guild > [VIP+] Player1: Blaze done!"))
        assertNull(PuzzleMessages.read("[213] [VIP+] Player1: Blaze done!"))
    }

    @Test
    fun `reads the game's own lines`() {
        val lines = mapOf(
            "PUZZLE SOLVED! Player1 wasn't fooled by Eveleth! Good job!" to (Puzzle.WEIRDOS to Completed),
            "PUZZLE SOLVED! Player1 tied Tic Tac Toe! Good job!" to (Puzzle.TTT to Completed),
            "[STATUE] Oruo the Omniscient: Player1 answered the final question correctly!" to
                (Puzzle.QUIZ to Completed),
            "PUZZLE FAIL! Player1 killed a Blaze in the wrong order! Yikes!" to (Puzzle.BLAZE to Failed),
            "PUZZLE FAIL! Player1 lost Tic Tac Toe! Yikes!" to (Puzzle.TTT to Failed),
            "PUZZLE FAIL! Player1 was fooled by Hugo! Yikes!" to (Puzzle.WEIRDOS to Failed),
            "PUZZLE FAIL! Player1 pushed the silverfish into a Trap! That's a whoopsie!" to (Puzzle.ICE_PATH to Failed),
            "[STATUE] Oruo the Omniscient: Player1 chose the wrong answer! " +
                "I shall never forget this moment of misrememberance." to (Puzzle.QUIZ to Failed)
        )
        for ((line, news) in lines) {
            assertEquals(PuzzleNews(news.first, news.second, "Player1", true), PuzzleMessages.read(line), line)
        }
        assertNull(PuzzleMessages.read("[STATUE] Oruo the Omniscient: Player1 answered Question #1 correctly!"))
        assertNull(PuzzleMessages.read("There are no failed puzzles to reset... for now ;)"))
    }

    @Test
    fun `a draft opens the puzzle again`() {
        for (line in listOf(
            "You used the Architect's First Draft to reset Higher Or Lower!",
            "Party > [MVP+] Player2: Used draft to reset Higher Or Lower",
            "Party > [MVP+] Player2: Used Draft to Reset Higher Or Lower (2)"
        )) {
            hear("PUZZLE FAIL! Player1 killed a Blaze in the wrong order! Yikes!")
            hear(line)
            assertEquals(Incomplete to null, state(Puzzle.BLAZE), line)
        }
    }

    @Test
    fun `a finished Blaze stays done while the tab list shows it as open`() {
        Puzzle.BLAZE.onTab(Incomplete)
        hear("Party > [MVP+] Player1: Blaze done!")
        Puzzle.BLAZE.onTab(Incomplete)
        hear("Party > [MVP+] Player2: Blaze puzzle solved!")
        assertEquals(Completed to "Player1", state(Puzzle.BLAZE))
        Puzzle.BLAZE.onTab(Completed)
        assertEquals(Completed to "Player1", state(Puzzle.BLAZE))
    }

    @Test
    fun `a failed Blaze stays failed when a mod calls it done, until it's reset`() {
        hear("PUZZLE FAIL! Player1 killed a Blaze in the wrong order! Yikes!")
        hear("Party > [MVP+] Player1: Blaze done!")
        assertEquals(Failed to "Player1", state(Puzzle.BLAZE))
        Puzzle.BLAZE.onTab(Failed, "Player1")
        assertEquals(Failed to "Player1", state(Puzzle.BLAZE))

        Puzzle.BLAZE.onTab(Incomplete)
        assertEquals(Incomplete to null, state(Puzzle.BLAZE))
        hear("Party > [MVP+] Player1: Blaze done!")
        assertEquals(Completed to "Player1", state(Puzzle.BLAZE))
    }

    @Test
    fun `the game's line counts after a fail`() {
        hear("PUZZLE FAIL! Player1 lost Tic Tac Toe! Yikes!")
        hear("PUZZLE SOLVED! Player2 tied Tic Tac Toe! Good job!")
        assertEquals(Completed to "Player2", state(Puzzle.TTT))
    }

    @Test
    fun `the game's line corrects the name`() {
        hear("Party > [MVP+] Player2: Tic Tac Toe done")
        assertEquals(Completed to "Player2", state(Puzzle.TTT))
        hear("PUZZLE SOLVED! Player1 tied Tic Tac Toe! Good job!")
        assertEquals(Completed to "Player1", state(Puzzle.TTT))
        hear("Party > [MVP+] Player2: Tic Tac Toe done")
        assertEquals(Completed to "Player1", state(Puzzle.TTT))
    }

    @Test
    fun `the tab list alone is enough, and a later message adds the name`() {
        Puzzle.WATER_BOARD.onTab(Incomplete)
        Puzzle.WATER_BOARD.onTab(Completed)
        assertEquals(Completed to null, state(Puzzle.WATER_BOARD))

        Puzzle.TTT.onTab(Completed)
        hear("Party > Player1: Tic Tac Toe done")
        assertEquals(Completed to "Player1", state(Puzzle.TTT))

        Puzzle.QUIZ.onTab(Failed, "Player2")
        assertEquals(Failed to "Player2", state(Puzzle.QUIZ))
    }
}
